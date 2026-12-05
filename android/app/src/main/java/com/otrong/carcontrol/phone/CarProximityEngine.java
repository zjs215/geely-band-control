package com.otrong.carcontrol.phone;

import com.otrong.carcontrol.phone.GalaxyKeyAcl.GattState;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Brand-agnostic proximity engine encapsulating dual-policy RSSI smoothing, dwell/cooldown
 * arbitration, lock readback, and geofenced profile selection.
 */
final class CarProximityEngine {
    static final int TRANSITION_LIMIT = 50;
    private static final long SIGNAL_LOSS_MS = 20_000L;
    private static final long ABANDONED_WAKE_SILENCE_MS = 30_000L;

    record TransitionEntry(long timeMs, String fromState, String toState, String detail) {}
    private record FarEvidence(long atMs, GalaxyUnlockProfiles.Choice profile, boolean awaitingNewAddressSample) {
        boolean freshAt(long now, long maxAgeMs) { return now >= atMs && now - atMs <= maxAgeMs; }
    }

    private final GalaxyProximityPolicy.Tuning tuning;
    private final List<TransitionEntry> transitions = new ArrayList<>();
    private GalaxyProximityPolicy lockPolicy;
    private GalaxyProximityPolicy unlockPolicy;
    private long revision = -1;
    private long unlockSelectionRevision = -1;
    private long acceptAfterElapsedMs;
    private int lastRssi;
    private long lastSampleAtMs = -1;
    private GalaxyUnlockProfiles.Choice upcoming;
    private GalaxyUnlockProfiles.Choice lockProfile;
    private GalaxyProximityPolicy.Proposal observed;
    private enum UnlockPath { NONE, OFFICIAL_WAKE, REGULAR_UNLOCK, POCKET_UNLOCK }

    private String waitingReason = "";
    private boolean waitingForLockReadback;
    private String unlockEndReason = "";
    private GattState boundLink = GattState.UNKNOWN;
    private UnlockPath unlockPath = UnlockPath.NONE;
    private boolean unlockPathReachedNear;
    private long wakeRearmAfterMs = -1L;
    // Starts at wake acceptance and advances on range samples or loss of the bound link.
    private long lastWakeActivityAtMs = -1L;
    private boolean departureFarRun;
    private FarEvidence addressChangeFar;
    private final LateConnectionApproach lateConnection = new LateConnectionApproach();
    private final ReconnectVisit reconnectVisit = new ReconnectVisit();
    private final PocketApproach pocketApproach = new PocketApproach();
    private GalaxyUnlockProfiles.Choice pocketPlan;
    private GalaxyUnlockProfiles.Choice pocketBroadcastFar;
    private boolean pocketSuppressed;
    private long pocketFarSince = -1;
    private long pocketRearmAfter = -1;
    private PocketDeparture pocketDeparture;
    private boolean pocketConfirmedUnlocked;
    private long rangingRevision;
    private long lastOwnBroadcastAt = -1L;
    private long linkLostAt = -1L;
    private long retainedGapCount;
    private long expiredLockStateCount;

    CarProximityEngine() {
        this(GalaxyProximityPolicy.Tuning.DEFAULT);
    }

    CarProximityEngine(GalaxyProximityPolicy.Tuning tuning) {
        this.tuning = tuning == null ? GalaxyProximityPolicy.Tuning.DEFAULT : tuning;
        this.lockPolicy = new GalaxyProximityPolicy(this.tuning);
        this.unlockPolicy = new GalaxyProximityPolicy(this.tuning);
    }

    void syncSettings(long nextRevision, long nowElapsedMs) {
        if (revision == nextRevision) return;
        revision = nextRevision;
        acceptAfterElapsedMs = nowElapsedMs;
        clearConnectionApproaches();
        unlockEndReason = "";
        addressChangeFar = null;
        cancelPocketDeparture();
        resetDistanceEvidence();
        recordTransition("ANY", "WAITING", "sync_revision=" + nextRevision);
    }

    void syncUnlockSelection(long nextRevision) {
        if (unlockSelectionRevision == nextRevision) return;
        unlockSelectionRevision = nextRevision;
        clearConnectionApproaches();
        unlockEndReason = "";
        unlockPolicy = new GalaxyProximityPolicy(tuning);
        upcoming = null;
        addressChangeFar = null;
        clearPocketApproach();
        pocketBroadcastFar = null;
        pocketFarSince = -1;
    }

    long unlockSelectionRevision() { return unlockSelectionRevision; }

    void resetDistanceEvidence() {
        lateConnection.interruptConnection();
        reconnectVisit.interruptSamples();
        lockPolicy = new GalaxyProximityPolicy(tuning.withFarDbm(farDbm()));
        unlockPolicy = new GalaxyProximityPolicy(tuning);
        lastSampleAtMs = -1;
        departureFarRun = false;
        resetPocketSamples();
    }

    void resetRanging(long nowElapsedMs) {
        reconnectVisit.clear();
        resetRangingWindow(nowElapsedMs);
    }

    /** Clears measurements and commands. A recorded departure still needs an actual link loss and new verification. */
    void resetRangingWindow(long nowElapsedMs) {
        lateConnection.clear();
        reconnectVisit.interruptConnection();
        unlockEndReason = "";
        acceptAfterElapsedMs = nowElapsedMs;
        resetDistanceEvidence();
        upcoming = null;
        addressChangeFar = null;
        observed = null;
        clearWaitState();
    }

    void resetRangingAfterDisconnect(long now) {
        FarEvidence confirmedFar = recentFarForAddressChange(now);
        resetRangingWindow(now);
        addressChangeFar = confirmedFar;
    }

    ReconnectVisit.AddressChange returnForAddressChange(String previous, String next, boolean verified) {
        return reconnectVisit.forAddressChange(previous, next, verified);
    }

    void restoreDisconnectedVisit(ReconnectVisit.AddressChange visit) {
        reconnectVisit.restore(visit, unlockSelectionRevision);
    }

    void cancelReconnectVisit() {
        reconnectVisit.clear();
        unlockPolicy.cancelReconnectedReturn();
    }

    private void clearConnectionApproaches() {
        lateConnection.clear();
        reconnectVisit.clear();
    }

    void resetRangingForAddressChange(long nextRevision, long now) {
        FarEvidence confirmedFar = recentFarForAddressChange(now);
        syncSettings(nextRevision, now);
        resetRanging(now);
        if (confirmedFar != null) {
            addressChangeFar = new FarEvidence(confirmedFar.atMs(), confirmedFar.profile(), true);
        }
    }

    void observeOwnBroadcast(long at) {
        lastOwnBroadcastAt = Math.max(lastOwnBroadcastAt, at);
    }

    boolean resetAfterSignalLoss(long now, BooleanSupplier stillConnected) {
        long lastSeen = Math.max(lastOwnBroadcastAt, linkLostAt);
        if (boundLink != GattState.ABSENT || lastSeen < 0L || now - lastSeen < SIGNAL_LOSS_MS
                || stillConnected.getAsBoolean()) return false;
        lastOwnBroadcastAt = -1L;
        linkLostAt = -1L;
        resetRangingWindow(now);
        clearUnlockPath();
        cancelPocketDeparture();
        recordTransition("LINK_ABSENT", "UNKNOWN", "signal_lost_20s");
        return true;
    }

    void suspendAutomation(long now) {
        resetRanging(now);
        clearUnlockPath();
        cancelPocketDeparture();
        boundLink = GattState.UNKNOWN;
        lastOwnBroadcastAt = -1L;
        linkLostAt = -1L;
    }

    void recordChargingSuppression(ChargingGate.Plug plug, long count) {
        recordTransition("AUTOMATION", "SUPPRESSED_BY_CHARGING", "plug=" + plug + ", count=" + count);
    }

    void recordExpiredLockState() {
        recordTransition("PROPOSAL:UNLOCK", "STALE_LOCK_REJECTED", "cached_lock_age_outside_90s, count=" + ++expiredLockStateCount);
    }

    private FarEvidence recentFarForAddressChange(long now) {
        FarEvidence far = addressChangeFar;
        return far != null && !far.awaitingNewAddressSample() && !unlockPathChosenThisApproach()
                && far.freshAt(now, tuning.requestAgeMs()) ? far : null;
    }

    void changeSampleSource() {
        lateConnection.interruptConnection();
        reconnectVisit.interruptSamples();
        lockPolicy.changeSampleSource();
        unlockPolicy.changeSampleSource();
        departureFarRun = false;
        resetPocketSamples();
    }

    boolean sampleFresh(long now) {
        return lastSampleAtMs >= 0 && now >= lastSampleAtMs && now - lastSampleAtMs <= tuning.sampleAgeMs();
    }

    int lastRssi() { return lastRssi; }

    int smoothedRssi(ControlDirection direction) {
        int smoothed = activePolicy(direction).smoothedRssi();
        return smoothed == Integer.MIN_VALUE ? lastRssi : smoothed;
    }

    int farDbm() { return lockProfile == null ? tuning.farDbm() : lockProfile.dbm(); }

    GalaxyUnlockProfiles.Choice lockProfile() { return lockProfile; }

    void selectLockProfile(GalaxyUnlockProfiles.Choice choice) {
        if (Objects.equals(lockProfile, choice)) return;
        lockProfile = choice;
        lockPolicy = new GalaxyProximityPolicy(tuning.withFarDbm(farDbm()));
        departureFarRun = false;
        clearPocketApproach();
        cancelPocketDeparture();
    }

    void markUnlocked() {
        clearConnectionApproaches();
        unlockEndReason = "";
        unlockPolicy.markUnlocked();
        unlockPath = UnlockPath.REGULAR_UNLOCK;
        unlockPathReachedNear = true;
        clearPocketApproach();
        pocketBroadcastFar = null;
        pocketFarSince = -1;
        cancelPocketDeparture();
    }

    void markOfficialWakeChosen(long nowElapsedMs) {
        reconnectVisit.clear();
        clearPocketApproach();
        unlockPath = UnlockPath.OFFICIAL_WAKE;
        unlockPathReachedNear = sampleFresh(nowElapsedMs) && unlockPolicy.visit() == GalaxyProximityPolicy.Visit.NEAR;
        wakeRearmAfterMs = -1L;
        lastWakeActivityAtMs = nowElapsedMs;
        recordTransition("WAKE", "CHOSEN", "official_wake_accepted");
    }

    private void clearUnlockPath() {
        unlockPath = UnlockPath.NONE;
        unlockPathReachedNear = false;
        wakeRearmAfterMs = -1L;
        lastWakeActivityAtMs = -1L;
    }

    boolean officialWakeChosen() {
        return unlockPath == UnlockPath.OFFICIAL_WAKE;
    }

    boolean blocksUnlockProposal(GalaxyProximityPolicy.Proposal proposal) {
        return unlockPathChosenThisApproach()
                && !(proposal.quickRelock() && unlockPath == UnlockPath.REGULAR_UNLOCK)
                && !(proposal.source() == GalaxyProximityPolicy.ProposalSource.LATE_CONNECTION && officialWakeChosen());
    }

    boolean unlockDispatchedThisApproach() {
        return unlockPath == UnlockPath.REGULAR_UNLOCK || unlockPath == UnlockPath.POCKET_UNLOCK;
    }

    boolean unlockPathChosenThisApproach() {
        return unlockPath != UnlockPath.NONE;
    }

    boolean shouldPreRefreshForUnlock(long nowElapsedMs) {
        if (unlockPathChosenThisApproach() || upcoming == null) return false;
        if (reconnectVisit.isRechecking() || lateConnection.isConfirming()) return true;
        return pocketApproach.isApproaching(nowElapsedMs) || unlockPolicy.approachingNear(nowElapsedMs);
    }

    void recordStaleUnlockFallback(GalaxyProximityPolicy.Proposal proposal) {
        if (proposal != null && proposal.direction() == ControlDirection.UNLOCK) {
            recordTransition("PROPOSAL:UNLOCK", "STALE_FALLBACK", "刷新超时，按刷新前已锁状态执行");
        }
    }

    void beginDepartureFarRun() {
        departureFarRun = lockPolicy.signalBand() == GalaxyProximityPolicy.Band.FAR;
    }

    boolean inDepartureFarRun() {
        return departureFarRun;
    }

    void clearDepartureFarRun() {
        departureFarRun = false;
    }

    boolean unlockedThisVisit() {
        return unlockPolicy.unlockedThisVisit();
    }

    boolean tryRelockRecovery(boolean confirmedLocked, long lockObservedWallMs, long unlockDispatchedWallMs,
                              long wallNow, long nowElapsedMs, boolean quickRelockEnabled) {
        if (unlockPolicy.tryRelockRecovery(confirmedLocked, lockObservedWallMs, unlockDispatchedWallMs,
                wallNow, nowElapsedMs, quickRelockEnabled)) {
            recordTransition("UNLOCK:NEAR", "UNLOCK:WAITING", "relock_recovery");
            return true;
        }
        return false;
    }

    void cancelQuickRelock() { unlockPolicy.cancelQuickRelock(); }

    void setAclConnected(boolean connected, long at) {
        // A connection event timestamps the end of the wait, even before the next range sample.
        if (connected) observeWakeSilence(at);
        observeBoundLink(connected ? GattState.PRESENT : GattState.ABSENT, at);
    }

    void observeBoundLink(GattState state, long at) {
        if (state == GattState.UNKNOWN) return;
        if (state == GattState.PRESENT) reconnectVisit.connected(at);
        if (state == GattState.ABSENT) {
            if (boundLink == GattState.PRESENT && officialWakeChosen()) {
                // Radio silence while the link was up does not count towards an abandoned wake.
                lastWakeActivityAtMs = Math.max(lastWakeActivityAtMs, at);
            } else {
                observeWakeSilence(at);
            }
        }
        if (state != boundLink) {
            if (state == GattState.ABSENT) {
                linkLostAt = at;
                clearPocketApproach();
                stopWaitingForOfficialLock();
                unlockPolicy.cancelReconnectedReturn();
                if (boundLink == GattState.PRESENT) {
                    reconnectVisit.disconnected();
                    if (reconnectVisit.offline() != null) {
                        recordTransition("UNLOCK:AWAY", "UNLOCK:DISCONNECTED", "已确认离开，等待本车重连");
                    }
                }
            }
            recordTransition("LINK_" + boundLink, "LINK_" + state, "bound_link_changed");
            boundLink = state;
        }
    }

    long revision() {
        return revision;
    }

    GalaxyUnlockProfiles.Choice upcoming() {
        return upcoming;
    }

    void armUnlockFromConfirmedFar(GalaxyUnlockProfiles.Choice profile) {
        upcoming = profile;
        unlockPolicy.armFromConfirmedFar(profile);
    }

    void selectUnlockProfile(Supplier<GalaxyUnlockProfiles.Choice> chooser) {
        GalaxyUnlockProfiles.Choice next = chooser.get();
        boolean allowMigration = tuning.resolveFallbackProfile();
        lateConnection.selectPlan(next, allowMigration);
        reconnectVisit.selectPlan(next, allowMigration);
        boolean fallbackResolved = allowMigration && upcoming != null && next != null
                && upcoming.fallback() && !next.fallback();
        if (!Objects.equals(next, upcoming)) {
            if (fallbackResolved) {
                unlockPolicy.migrateFallbackSensitivity(next);
            } else {
                clearPocketApproach();
                unlockPolicy.stopWaitingForLock();
            }
        }
        if (next == null && upcoming != null) unlockPolicy = new GalaxyProximityPolicy(tuning);
        if (addressChangeFar != null && !addressChangeFar.profile().equals(next)) {
            if (fallbackResolved && addressChangeFar.profile().equals(upcoming)) {
                addressChangeFar = new FarEvidence(addressChangeFar.atMs(), next,
                        addressChangeFar.awaitingNewAddressSample());
            } else {
                addressChangeFar = null;
            }
        }
        upcoming = next;
    }

    boolean acceptsSample(CarTransport.Sample sample) {
        long at = sample.atElapsedMs();
        long now = sample.nowElapsedMs();
        return at >= acceptAfterElapsedMs && at <= now && at > lastSampleAtMs
                && now - at <= tuning.sampleAgeMs() && sample.rssi() > -127 && sample.rssi() < 0;
    }

    boolean recordSample(CarTransport.Sample sample, boolean lockEnabled, boolean unlockEnabled,
                         Supplier<GalaxyUnlockProfiles.Choice> profileChooser) {
        return recordSample(sample, lockEnabled, unlockEnabled, false, profileChooser);
    }

    boolean recordSample(CarTransport.Sample sample, boolean lockEnabled, boolean unlockEnabled,
                         boolean allowApproachFallback, Supplier<GalaxyUnlockProfiles.Choice> profileChooser) {
        if (!acceptsSample(sample)) return false;
        long at = sample.atElapsedMs();
        long now = sample.nowElapsedMs();
        if (lastSampleAtMs >= 0 && at - lastSampleAtMs > tuning.sampleAgeMs()) {
            departureFarRun = false;
            if (pocketApproach.qualifiedAt(now, tuning.requestAgeMs()) >= 0L) unlockPolicy.stopWaitingForLock();
            pocketApproach.suspend();
            unlockPolicy.clearPocketResume();
            resetPocketSampleWindow();
        }
        if (unlockEnabled) {
            restoreFarAfterAddressChange(now, profileChooser);
        } else {
            addressChangeFar = null;
            reconnectVisit.clear();
            unlockPolicy.clearApproach();
            clearPocketApproach();
        }
        GalaxyProximityPolicy.Visit prevLockVisit = lockPolicy.visit();
        GalaxyProximityPolicy.Visit prevUnlockVisit = unlockPolicy.visit();
        int rssi = sample.rssi();
        long retainedBefore = lockPolicy.retainedGaps() + unlockPolicy.retainedGaps();
        if (lockEnabled) lockPolicy.receive(rssi, at, now);
        boolean approachFallback = false;
        if (unlockEnabled) {
            boolean trackApproach = allowApproachFallback && !reconnectVisit.confirming() && !unlockPathChosenThisApproach()
                    && unlockPolicy.canTrackApproach();
            if (upcoming == null || tuning.resolveFallbackProfile() && upcoming.fallback()
                    || rssi <= tuning.farDbm() || trackApproach) {
                selectUnlockProfile(profileChooser);
            }
            if (upcoming != null) {
                unlockPolicy.receive(rssi, at, now, upcoming, trackApproach);
                if (reconnectVisit.confirming()) unlockPolicy.consume();
                observeUnlockPath(at, prevUnlockVisit);
                GalaxyProximityPolicy.Proposal proposal = unlockPolicy.pending(now);
                approachFallback = proposal != null && proposal.approachFallback();
                if (approachFallback || proposal != null && proposal.quickRelock()
                        || (prevUnlockVisit == GalaxyProximityPolicy.Visit.AWAY
                        && unlockPolicy.signalBand() == GalaxyProximityPolicy.Band.NEAR)) {
                    // A returning owner can meet the unlock threshold during the old departure run.
                    lockPolicy.consume();
                    departureFarRun = false;
                }
                if (unlockPolicy.sustainedFarAt(now) && !unlockPathChosenThisApproach()) {
                    addressChangeFar = new FarEvidence(at, unlockPolicy.sensitivity(), false);
                    if (boundLink == GattState.PRESENT && !pocketSuppressed) {
                        reconnectVisit.rememberFar(sample.address(), unlockPolicy.sensitivity(), unlockSelectionRevision);
                    }
                } else if (unlockPolicy.visit() == GalaxyProximityPolicy.Visit.NEAR) {
                    addressChangeFar = null;
                    reconnectVisit.reachedNear();
                }
            }
        }
        if (lockPolicy.retainedGaps() + unlockPolicy.retainedGaps() > retainedBefore) {
            recordTransition("RANGING", "GAP_RETAINED", "count=" + ++retainedGapCount);
        }
        if (lockPolicy.visit() != prevLockVisit) {
            recordTransition("LOCK:" + prevLockVisit, "LOCK:" + lockPolicy.visit(), "rssi=" + rssi);
        }
        if (lockPolicy.signalBand() != GalaxyProximityPolicy.Band.FAR || rssi > farDbm()) {
            departureFarRun = false;
        }
        if (unlockEnabled && unlockPolicy.visit() != prevUnlockVisit) {
            if (unlockPolicy.visit() == GalaxyProximityPolicy.Visit.AWAY) unlockEndReason = "";
            String reason = approachFallback ? "approach_fallback, " : "";
            recordTransition("UNLOCK:" + prevUnlockVisit, "UNLOCK:" + unlockPolicy.visit(), reason + "rssi=" + rssi);
        }
        lastSampleAtMs = at;
        lastRssi = rssi;
        recordPocketDeparture(lockEnabled, at, rssi);
        rearmPocketVisit(unlockEnabled && upcoming != null, at);
        return true;
    }

    void recordLateConnectionBroadcast(CarProximityEngine radio, CarTransport.Sample sample,
                                       GalaxyUnlockProfiles.Choice choice) {
        var policy = radio.unlockPolicy;
        boolean far = choice != null && choice.equals(policy.sensitivity()) && policy.sustainedFarAt(sample.nowElapsedMs());
        if (far) unlockEndReason = "";
        if (far && sample.atElapsedMs() - pocketRearmAfter >= tuning.returnDwellMs()) {
            if (unlockDispatchedThisApproach()) clearUnlockPath();
            pocketSuppressed = false;
        }
        if (pocketSuppressed || unlockDispatchedThisApproach()) return;
        lateConnection.record(sample, choice, far, tuning);
    }

    void offerLateConnectionUnlock(CarTransport.Sample sample, GalaxyUnlockProfiles.Choice choice, BooleanSupplier verifyReturnPeer) {
        if (choice == null || pocketSuppressed || unlockDispatchedThisApproach()) return;
        long now = sample.nowElapsedMs();
        var pending = unlockPolicy.pending(now);
        if (pending != null && pending.direction() == ControlDirection.UNLOCK && !blocksUnlockProposal(pending)) {
            clearConnectionApproaches();
            return;
        }
        boolean stableNear = unlockPolicy.stableNearFor(choice, now);
        long returnSince = -1L;
        if (boundLink == GattState.PRESENT && !unlockPathChosenThisApproach() && lastSampleAtMs == sample.atElapsedMs()) {
            String previousReason = reconnectVisit.reason();
            boolean sampleNear = unlockPolicy.signalBand() == GalaxyProximityPolicy.Band.NEAR;
            returnSince = reconnectVisit.confirmNear(sample, choice, unlockSelectionRevision, sampleNear, stableNear,
                    unlockPolicy.sustainedFarAt(now), verifyReturnPeer, tuning);
            String reason = reconnectVisit.reason();
            if (!reason.isEmpty() && !reason.equals(previousReason)) {
                recordTransition("UNLOCK:DISCONNECTED", "UNLOCK:RECHECK", reason);
            }
        }
        if (returnSince < 0 && (reconnectVisit.confirming() || !lateConnection.confirm(sample, choice, stableNear, tuning))) return;
        clearConnectionApproaches();
        unlockEndReason = "";
        clearPocketApproach();
        pocketBroadcastFar = null;
        lockPolicy.consume();
        departureFarRun = false;
        unlockPolicy.proposeLateConnection(sample.atElapsedMs(), returnSince);
        if (returnSince >= 0) recordTransition("UNLOCK:NEAR", "UNLOCK:RECONNECTED_RETURN", "同车重连后重新确认近场");
        else recordTransition("UNLOCK:NEAR", "UNLOCK:LATE_CONNECTION", "verified_connection_after_confirmed_far");
    }

    void selectPocketPlan(GalaxyUnlockProfiles.Choice choice) {
        var next = choice != null && choice.pocketUnlock() ? choice : null;
        if (Objects.equals(pocketPlan, next)) return;
        pocketPlan = next;
        clearPocketApproach();
        pocketBroadcastFar = null;
    }

    boolean pocketMonitoring(long now) {
        return pocketPlan != null && !pocketSuppressed
                && (!unlockPathChosenThisApproach() || pocketApproach.confirmationPending(now));
    }

    void observePocketFar(CarProximityEngine broadcast, GalaxyUnlockProfiles.Choice choice, long now) {
        if (choice != null && choice.equals(pocketPlan) && broadcast.unlockPolicy.confirmedFarFor(now, choice)) {
            pocketBroadcastFar = choice;
        }
    }

    void recordPocketApproach(long coveredAt, long now) {
        var choice = pocketPlan;
        if (!pocketMonitoring(now) || !sampleFresh(now) || choice == null || !Objects.equals(upcoming, choice)) {
            clearPocketApproach();
            return;
        }
        long qualifiedAt = pocketApproach.qualifiedAt(now, tuning.requestAgeMs());
        if (qualifiedAt >= 0 && unlockPolicy.signalBand() == GalaxyProximityPolicy.Band.FAR) {
            clearPocketApproach();
            qualifiedAt = -1;
        }
        boolean far = choice.equals(pocketBroadcastFar)
                || unlockPolicy.visit() == GalaxyProximityPolicy.Visit.AWAY && choice.equals(unlockPolicy.sensitivity());
        if (!far && qualifiedAt < 0 && !pocketApproach.confirmationPending(now)) {
            clearPocketApproach();
            return;
        }
        int farDbm = unlockPolicy.farThreshold(choice);
        if (lockProfile != null) farDbm = Math.max(farDbm, lockProfile.dbm());
        int threshold = PocketApproach.threshold(choice.dbm(), farDbm);
        var previous = pocketApproach.pending(now, tuning.requestAgeMs());
        pocketApproach.record(choice, coveredAt, threshold, lastRssi, unlockPolicy.medianRssi(),
                unlockPolicy.smoothedRssi(), lastSampleAtMs, tuning);
        if (qualifiedAt >= 0 && qualifiedAt == pocketApproach.qualifiedAt(now, tuning.requestAgeMs())
                && unlockPolicy.stableNearFor(choice, now) && unlockPolicy.pending(now) == null) {
            // Recover only an approach already witnessed on the bound link, using a new ordinary near dwell.
            unlockPolicy.resumePocketApproach(qualifiedAt);
            recordTransition("UNLOCK", "POCKET_RESUME", "稳定近场，继续本轮解锁");
            return;
        }
        var next = pocketApproach.pending(now, tuning.requestAgeMs());
        if (next != null && next != previous) {
            recordTransition("UNLOCK", "POCKET_NEAR",
                    "原始 " + lastRssi + " dBm · 滤波 " + unlockPolicy.smoothedRssi()
                            + " dBm · 门槛 " + threshold + " dBm");
        }
    }

    void updatePocketCover(long coveredAt) { pocketApproach.updateCover(coveredAt); }

    void clearPocketApproach() {
        pocketApproach.clear();
        unlockPolicy.clearPocketResume();
    }

    void suppressPocketVisit(long now) {
        cancelQuickRelock();
        clearConnectionApproaches();
        var proposal = unlockPolicy.pending(now);
        if (proposal != null && proposal.lateConnection()) {
            recordUnlockEnd(proposal, "其他车控操作已中断本轮补解锁");
            unlockPolicy.consume();
        }
        clearPocketApproach();
        cancelPocketDeparture();
        pocketBroadcastFar = null;
        pocketSuppressed = true;
        pocketFarSince = -1;
        pocketRearmAfter = now;
    }

    boolean matchesPocketApproach(GalaxyUnlockProfiles.Choice choice, long coveredAt) {
        return pocketPlan != null && pocketPlan.equals(choice) && pocketApproach.matches(choice, coveredAt);
    }

    boolean canConfirmPocketUnlock(GalaxyProximityPolicy.Proposal expected, GalaxyUnlockProfiles.Choice choice,
                                   long coveredAt, long now) {
        return pocketPlan != null && pocketPlan.equals(choice)
                && pocketApproach.canConfirm(expected, choice, coveredAt, now);
    }

    void markPocketUnlocked(GalaxyProximityPolicy.Proposal proposal, long now, long wall, boolean awaitConfirmation) {
        clearConnectionApproaches();
        unlockEndReason = "";
        if (!pocketApproach.delivered(proposal, now, awaitConfirmation)) clearPocketApproach();
        unlockPath = UnlockPath.POCKET_UNLOCK;
        pocketFarSince = -1;
        pocketRearmAfter = now;
        pocketBroadcastFar = null;
        observed = null;
        clearWaitState();
        cancelPocketDeparture();
        if (lockProfile != null && lockPolicy.visit() != GalaxyProximityPolicy.Visit.NEAR) {
            pocketDeparture = new PocketDeparture(now, wall, lockProfile);
        }
        recordTransition("UNLOCK", "POCKET_DISPATCHED", "等待官方锁态回读");
    }

    long pocketUnlockDispatchWall() { return pocketDeparture == null ? 0L : pocketDeparture.dispatchedWall; }
    long rangingRevision() { return rangingRevision; }
    int pocketDepartureDbm() { return pocketDeparture == null ? Integer.MIN_VALUE : pocketDeparture.departureDbm(); }

    void updatePocketDepartureEvidence(GalaxyKeyLockDeliveryPolicy.LockEvidence evidence, long nowWall) {
        if (pocketDeparture == null) return;
        if (evidence.conflict() || evidence.known() && evidence.locked()
                && evidence.observedWallMs() > pocketDeparture.dispatchedWall) {
            cancelPocketDeparture();
        } else {
            pocketConfirmedUnlocked = GalaxyKeyLockDeliveryPolicy.confirmsUnlockedAfter(
                    evidence, pocketDeparture.dispatchedWall, nowWall);
        }
    }

    void cancelPocketDeparture() {
        pocketDeparture = null;
        pocketConfirmedUnlocked = false;
    }

    private void resetPocketSamples() {
        clearPocketApproach();
        resetPocketSampleWindow();
    }

    private void resetPocketSampleWindow() {
        rangingRevision++;
        pocketBroadcastFar = null;
        pocketFarSince = -1;
        if (pocketDeparture != null) pocketDeparture.resetSamples();
    }

    private void recordPocketDeparture(boolean lockEnabled, long at, int raw) {
        if (pocketDeparture == null) return;
        if (!lockEnabled || !pocketDeparture.forProfile(lockProfile)
                || lockPolicy.visit() == GalaxyProximityPolicy.Visit.NEAR) {
            cancelPocketDeparture();
        } else {
            pocketDeparture.record(lockPolicy, raw, at, tuning);
        }
    }

    private void rearmPocketVisit(boolean unlockEnabled, long at) {
        if (unlockPath != UnlockPath.POCKET_UNLOCK && !pocketSuppressed) return;
        if (at <= pocketRearmAfter) return;
        boolean far = unlockEnabled && unlockPolicy.signalBand() == GalaxyProximityPolicy.Band.FAR;
        if (!far) pocketFarSince = -1;
        else if (pocketFarSince < 0) pocketFarSince = at;
        else if (at - pocketFarSince >= tuning.returnDwellMs()) {
            if (unlockPath == UnlockPath.POCKET_UNLOCK) clearUnlockPath();
            pocketSuppressed = false;
            pocketFarSince = -1;
            pocketRearmAfter = -1;
            clearPocketApproach();
        }
    }

    private void restoreFarAfterAddressChange(long now, Supplier<GalaxyUnlockProfiles.Choice> profileChooser) {
        FarEvidence far = addressChangeFar;
        if (far == null || !far.awaitingNewAddressSample()) return;
        addressChangeFar = null;
        if (unlockPathChosenThisApproach() || !far.freshAt(now, tuning.requestAgeMs())
                || !far.profile().equals(profileChooser.get())) return;
        armUnlockFromConfirmedFar(far.profile());
        recordTransition("UNLOCK:WAITING", "UNLOCK:AWAY", "same_vehicle_address_change");
    }

    boolean wakeMayBeAbandoned(long at) {
        return officialWakeChosen() && !unlockPathReachedNear && boundLink != GattState.PRESENT
                && wakeRearmAfterMs < 0L && at - lastWakeActivityAtMs >= ABANDONED_WAKE_SILENCE_MS;
    }

    private void observeWakeSilence(long at) {
        if (wakeMayBeAbandoned(at)) wakeRearmAfterMs = lastWakeActivityAtMs + ABANDONED_WAKE_SILENCE_MS;
    }

    private void observeUnlockPath(long at, GalaxyProximityPolicy.Visit previousVisit) {
        if (unlockPath == UnlockPath.NONE || unlockPath == UnlockPath.POCKET_UNLOCK) return;
        // A sample received after a link check can have been taken before the silence threshold.
        if (at < wakeRearmAfterMs) wakeRearmAfterMs = -1L;
        observeWakeSilence(at);
        lastWakeActivityAtMs = Math.max(lastWakeActivityAtMs, at);
        GalaxyProximityPolicy.Visit visit = unlockPolicy.visit();
        if (visit == GalaxyProximityPolicy.Visit.NEAR) unlockPathReachedNear = true;
        // The first far reading may still belong to the approach that already chose a path.
        if ((unlockPathReachedNear || wakeRearmAfterMs >= 0L)
                && previousVisit != visit && visit == GalaxyProximityPolicy.Visit.AWAY) {
            clearUnlockPath();
        }
    }

    GalaxyProximityPolicy.Proposal nextProposal(long nowElapsedMs) {
        reconnectVisit.expire(nowElapsedMs, tuning);
        GalaxyProximityPolicy.Proposal lock = lockPolicy.pending(nowElapsedMs);
        GalaxyProximityPolicy.Proposal unlock = unlockPolicy.pending(nowElapsedMs);
        if (lock != null && lock.direction() == ControlDirection.LOCK) return lock;
        if (pocketDeparture != null) {
            var departure = pocketDeparture.pending(nowElapsedMs, lockPolicy.lastNearAt(), pocketConfirmedUnlocked, tuning);
            if (departure != null) return departure;
        }
        if (unlock != null && unlock.direction() == ControlDirection.UNLOCK) return unlock;
        return pocketPlan != null && !pocketSuppressed && !unlockPathChosenThisApproach()
                ? pocketApproach.pending(nowElapsedMs, tuning.requestAgeMs()) : null;
    }

    GalaxyProximityPolicy activePolicy(ControlDirection direction) {
        return direction == ControlDirection.LOCK ? lockPolicy : unlockPolicy;
    }

    GalaxyProximityPolicy.Proposal observed() {
        return observed;
    }

    String waitingReason() { return waitingReason; }

    String unlockEndReason() { return unlockEndReason; }

    String lateHandoffEndReason() {
        return reconnectVisit.reason().isEmpty() ? lateConnection.endedReason() : reconnectVisit.reason();
    }

    String reconnectProgress() { return reconnectVisit.progress(); }

    void setWaitingReason(String reason) {
        String next = reason == null ? "" : reason;
        if (observed != null && observed.reconnectedReturn() && !next.isEmpty() && !next.equals(waitingReason)) {
            recordTransition("UNLOCK:RECONNECTED_RETURN", "PROPOSAL:WAITING", next);
        }
        waitingReason = next;
        waitingForLockReadback = false;
    }

    void markWaitingForLockReadback() {
        waitingForLockReadback = true;
        if (observed != null) activePolicy(observed.direction()).waitForLock(observed);
    }

    void stopWaitingForOfficialLock() {
        lockPolicy.stopWaitingForLock();
        unlockPolicy.stopWaitingForLock();
    }

    void recordUnlockEnd(GalaxyProximityPolicy.Proposal proposal, String reason) {
        if (proposal.direction() != ControlDirection.UNLOCK || reason == null || reason.isEmpty()) return;
        unlockEndReason = reason;
    }

    /** Returns the reason when an observed request ends while waiting. */
    String observeProposal(GalaxyProximityPolicy.Proposal next, long now) {
        if (observed == next) return "";
        if (observed != null && next == null && activePolicy(observed.direction()).waitingForFreshRange(observed, now)) {
            waitingReason = observed.direction() == ControlDirection.UNLOCK
                    ? "信号波动，正在重新确认靠近" : "信号波动，正在重新确认远离";
            return "";
        }
        long pocketAt = pocketApproach.qualifiedAt(now, tuning.requestAgeMs());
        boolean sameApproach = pocketAt >= 0 && observed != null && observed.direction() == ControlDirection.UNLOCK
                && observed.at() >= pocketAt && (next == null || next.direction() == ControlDirection.UNLOCK);
        if (sameApproach && next == null) {
            // Keep the display attempt through a brief gap. Only nextProposal can authorize dispatch.
            waitingReason = "靠近信号短暂变化，正在重新测距";
            return "";
        }
        String cancelledReason = "";
        if (observed != null && !sameApproach) {
            var band = activePolicy(observed.direction()).signalBand();
            boolean expired = now - observed.at() > observed.maxAge(tuning, waitingForLockReadback);
            String reason;
            if (expired && waitingForLockReadback) reason = "等待官方锁态回传超时";
            else if (expired) reason = "本轮车锁请求已超时";
            else if (!sampleFresh(now) || band == null) reason = "缺少连续的本车测距数据";
            else if (observed.direction() == ControlDirection.UNLOCK && band == GalaxyProximityPolicy.Band.FAR) reason = "本车信号已回到远场";
            else if (observed.direction() == ControlDirection.LOCK && band == GalaxyProximityPolicy.Band.NEAR) reason = "本车信号已回到近场";
            else reason = "本轮距离条件未能再次确认";
            if (!expired && waitingForLockReadback) reason += "，此前在等待官方锁态";
            recordUnlockEnd(observed, reason);
            if (!waitingReason.isEmpty()) cancelledReason = reason;
        }
        observed = next;
        clearWaitState();
        if (next != null && next.direction() == ControlDirection.UNLOCK) unlockEndReason = "";
        if (next != null && next.quickRelock()) {
            recordTransition("UNLOCK:NEAR", "UNLOCK:QUICK_RELOCK_RETURN", "确认短离车后重新靠近");
        }
        return cancelledReason;
    }

    void consumeProposal(ControlDirection direction) {
        recordTransition("PROPOSAL:" + direction, "CONSUMED", waitingReason.isEmpty() ? "completed" : waitingReason);
        activePolicy(direction).consume();
        if (direction == ControlDirection.UNLOCK && unlockPath != UnlockPath.POCKET_UNLOCK) clearPocketApproach();
        else if (direction == ControlDirection.LOCK) cancelPocketDeparture();
        observed = null;
        clearWaitState();
    }

    void consumeProposal(GalaxyProximityPolicy.Proposal proposal) {
        if (proposal.pocketUnlock()) {
            clearPocketApproach();
        } else if (proposal.pocketDeparture()) {
            cancelPocketDeparture();
        } else {
            consumeProposal(proposal.direction());
            return;
        }
        observed = null;
        clearWaitState();
    }

    List<TransitionEntry> recentTransitions() {
        return List.copyOf(transitions);
    }

    private void recordTransition(String fromState, String toState, String detail) {
        transitions.add(new TransitionEntry(System.currentTimeMillis(), fromState, toState,
                detail == null ? "" : detail));
        if (transitions.size() > TRANSITION_LIMIT) transitions.remove(0);
    }

    boolean isProposalValid(ControlDirection direction, long currentRevision, long nowElapsedMs,
                            GalaxyProximityPolicy.Proposal proposal, LocalDateTime wallClockNow) {
        GalaxyProximityPolicy policy = activePolicy(direction);
        if (proposal.pocketUnlock() || proposal.pocketDeparture()) {
            return revision == currentRevision && nextProposal(nowElapsedMs) == proposal
                    && (proposal.pocketDeparture() || upcoming != null && upcoming.activeAt(wallClockNow));
        }
        return revision == currentRevision
                && (!proposal.reconnectedReturn() || boundLink == GattState.PRESENT
                    && policy.stableNearFor(upcoming, nowElapsedMs))
                && (!proposal.quickRelock() || policy.stableNearFor(upcoming, nowElapsedMs))
                && policy.pending(nowElapsedMs) == proposal
                && (direction == ControlDirection.LOCK || policy.sensitivity().activeAt(wallClockNow));
    }

    void reset() {
        clearConnectionApproaches();
        unlockEndReason = "";
        revision = -1;
        unlockSelectionRevision = -1;
        upcoming = null;
        lockProfile = null;
        addressChangeFar = null;
        resetDistanceEvidence();
        observed = null;
        clearWaitState();
        boundLink = GattState.UNKNOWN;
        lastOwnBroadcastAt = -1L;
        linkLostAt = -1L;
        retainedGapCount = 0L;
        expiredLockStateCount = 0L;
        clearUnlockPath();
        pocketPlan = null;
        pocketSuppressed = false;
        pocketRearmAfter = -1;
        cancelPocketDeparture();
        departureFarRun = false;
        transitions.clear();
    }

    GalaxyUnlockProfiles.Choice effectiveUnlockProfile() {
        return upcoming == null || unlockPolicy.visit() == GalaxyProximityPolicy.Visit.WAITING
                ? upcoming : unlockPolicy.sensitivity();
    }

    private void clearWaitState() {
        waitingReason = "";
        waitingForLockReadback = false;
    }
}
