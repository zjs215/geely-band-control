package com.otrong.carcontrol.phone;

import java.util.ArrayDeque;
import java.util.Arrays;

/** Consumes only samples for the selected vehicle, using the phone's monotonic clock. */
final class GalaxyProximityPolicy {
    record Tuning(
            long sampleAgeMs,
            long filterWindowMs,
            long nearDwellMs,
            long farDwellMs,
            long leaveGuardMs,
            long returnDwellMs,
            long requestAgeMs,
            int minSamples,
            int farDbm,
            int nearHysteresisDb,
            int farHysteresisDb,
            long gapRetainMs,
            long lateHandoffAgeMs,
            boolean resolveFallbackProfile
    ) {
        static final Tuning DEFAULT = new Tuning(
                3_000, 2_500, 1_000, 2_000, 6_000, 8_000, 12_000, 3, -85, 3, 2, 15_000, 12_000, false
        );
        /** Tuned for real-vehicle multipath fluctuations (e.g., Galaxy Starship 8). */
        static final Tuning VEHICLE_TUNED = new Tuning(
                3_000, 3_000, 1_000, 2_500, 6_000, 8_000, 12_000, 3, -85, 3, 2, 15_000, 30_000, true
        );
        /** Resilient tuning with hysteresis and brief-gap state retention for unstable phone BLE radios. */
        static final Tuning VEHICLE_RESILIENT = new Tuning(
                5_000, 3_500, 800, 2_000, 4_500, 4_000, 15_000, 3, -85, 4, 3, 20_000L, 30_000, true
        );

        Tuning withFarDbm(int limit) {
            return new Tuning(sampleAgeMs, filterWindowMs, nearDwellMs, farDwellMs, leaveGuardMs,
                    returnDwellMs, requestAgeMs, minSamples, limit,
                    nearHysteresisDb, farHysteresisDb, gapRetainMs, lateHandoffAgeMs, resolveFallbackProfile);
        }
    }

    static final int NEAR_DBM = GalaxyUnlockProfiles.DEFAULT_DBM;
    static final int FAR_DBM = Tuning.DEFAULT.farDbm();
    static final long SAMPLE_AGE_MS = Tuning.DEFAULT.sampleAgeMs();
    private static final double APPROACH_TIME_CONSTANT_MS = 350.0;
    private static final double DEPARTURE_TIME_CONSTANT_MS = 750.0;
    private static final long APPROACH_WINDOW_MS = 8_000L;
    private static final long RELOCK_RECOVERY_MIN_NEAR_AGE_MS = 3_000L;
    private static final long QUICK_RELOCK_AWAY_MS = 1_500L;
    private static final long QUICK_RELOCK_NEAR_MS = 2_500L;
    private static final long LOCK_READBACK_WAIT_MS = 45_000L;

    enum Visit { WAITING, AWAY, NEAR, LEFT }
    enum Band {
        NEAR("近场"), MIDDLE("过渡区"), FAR("远场");

        final String label;

        Band(String label) { this.label = label; }
    }
    private record Sample(long at, int rssi) {}
    enum ProposalSource {
        STANDARD, APPROACH_FALLBACK, LATE_CONNECTION, RECONNECTED_RETURN, POCKET_UNLOCK, POCKET_RESUME,
        POCKET_DEPARTURE, QUICK_RELOCK_RETURN
    }
    record Proposal(ControlDirection direction, long at, ProposalSource source, long readbackSince) {
        Proposal(ControlDirection direction, long at, ProposalSource source) { this(direction, at, source, at); }
        Proposal(ControlDirection direction, long at) { this(direction, at, ProposalSource.STANDARD); }
        boolean approachFallback() { return source == ProposalSource.APPROACH_FALLBACK; }
        boolean reconnectedReturn() { return source == ProposalSource.RECONNECTED_RETURN; }
        boolean lateConnection() { return source == ProposalSource.LATE_CONNECTION || reconnectedReturn(); }
        long minimumLockObservedAt(long wall, long elapsed) { return lateConnection() ? wall - (elapsed - readbackSince) : 0L; }
        boolean pocketUnlock() { return source == ProposalSource.POCKET_UNLOCK; }
        boolean pocketResume() { return source == ProposalSource.POCKET_RESUME; }
        boolean pocketDeparture() { return source == ProposalSource.POCKET_DEPARTURE; }
        boolean quickRelock() { return source == ProposalSource.QUICK_RELOCK_RETURN; }
        long maxAge(Tuning tuning, boolean waitingForLock) {
            return waitingForLock && source == ProposalSource.STANDARD ? LOCK_READBACK_WAIT_MS : tuning.requestAgeMs();
        }
    }

    private final Tuning tuning;
    private final ArrayDeque<Sample> samples;
    private long lastSampleAt = -1;
    private long lastNearAt = -1;
    private long nearEnteredAt = -1;
    private long bandSince;
    private long rearmAfter;
    private int bandCount;
    private int strongestFarDbm;
    private Band band = Band.MIDDLE;
    private Visit visit = Visit.WAITING;
    private Proposal pending;
    private Proposal awaitingLock;
    private long rangeLostAt = -1;
    private boolean smoothInitialized;
    private double smoothDbm;
    private int medianRssi;
    private boolean relockRecoveryUsed;
    private long quickRelockUntil = -1L;
    private long quickAwaySince = -1L;
    private int quickAwaySamples;
    private boolean quickAwayConfirmed;
    private boolean unlockedThisVisit;
    private long approachWeakSince = -1;
    private long approachWeakAt = -1;
    private boolean approachCrossedMiddle;
    private long retainedGaps;
    private static final GalaxyUnlockProfiles.Choice STANDARD = GalaxyUnlockProfiles.fallback(NEAR_DBM);
    private GalaxyUnlockProfiles.Choice sensitivity = STANDARD;

    GalaxyProximityPolicy() {
        this(Tuning.DEFAULT);
    }

    GalaxyProximityPolicy(Tuning tuning) {
        this.tuning = tuning == null ? Tuning.DEFAULT : tuning;
        this.samples = new ArrayDeque<>(this.tuning.minSamples());
    }

    Visit visit() { return visit; }

    boolean canTrackApproach() { return visit == Visit.WAITING || visit == Visit.LEFT; }

    boolean unlockedThisVisit() { return unlockedThisVisit; }

    Band signalBand() { return lastSampleAt < 0 ? null : band; }

    boolean hasFreshSample(long now) {
        return lastSampleAt >= 0 && now >= lastSampleAt && now - lastSampleAt <= tuning.sampleAgeMs();
    }

    long retainedGaps() { return retainedGaps; }

    boolean stableNearFor(GalaxyUnlockProfiles.Choice choice, long now) {
        return visit == Visit.NEAR && band == Band.NEAR && hasFreshSample(now) && bandCount >= tuning.minSamples()
                && lastSampleAt - bandSince >= tuning.nearDwellMs() && sensitivity.equals(choice);
    }

    boolean approachingNear(long now) {
        return hasFreshSample(now) && band == Band.NEAR
                && (visit == Visit.AWAY || (canTrackApproach() && approachCrossedMiddle));
    }

    void proposeLateConnection(long at, long returnSince) {
        pending = returnSince < 0 ? new Proposal(ControlDirection.UNLOCK, at, ProposalSource.LATE_CONNECTION)
                : new Proposal(ControlDirection.UNLOCK, at, ProposalSource.RECONNECTED_RETURN, returnSince);
    }

    void cancelReconnectedReturn() {
        if (pending != null && pending.reconnectedReturn()) consume();
    }

    void resumePocketApproach(long at) {
        pending = new Proposal(ControlDirection.UNLOCK, at, ProposalSource.POCKET_RESUME);
    }

    void clearPocketResume() {
        if (pending != null && pending.pocketResume()) pending = null;
    }

    boolean confirmedFarAt(long now) {
        return hasFreshSample(now) && visit == Visit.AWAY && band == Band.FAR;
    }

    boolean sustainedFarAt(long now) {
        return confirmedFarAt(now) && bandCount >= tuning.minSamples()
                && lastSampleAt - bandSince >= tuning.returnDwellMs();
    }

    boolean confirmedFarFor(long now, GalaxyUnlockProfiles.Choice choice) {
        int requiredFar = farThreshold(choice);
        if (requiredFar >= farThreshold(sensitivity)) return confirmedFarAt(now);
        return sustainedFarAt(now) && strongestFarDbm <= requiredFar;
    }

    int farThreshold(GalaxyUnlockProfiles.Choice choice) {
        return Math.min(tuning.farDbm(), choice.dbm() - GalaxyUnlockProfiles.MIN_DISTANCE_GAP_DBM);
    }

    void armFromConfirmedFar(GalaxyUnlockProfiles.Choice profile) {
        visit = Visit.AWAY;
        sensitivity = profile;
    }

    boolean migrateFallbackSensitivity(GalaxyUnlockProfiles.Choice next) {
        if (!tuning.resolveFallbackProfile() || next == null || !sensitivity.fallback() || next.fallback()) return false;
        if (visit == Visit.AWAY) {
            sensitivity = next;
            return true;
        }
        return false;
    }

    int smoothedRssi() { return smoothInitialized ? (int) Math.round(smoothDbm) : Integer.MIN_VALUE; }
    int medianRssi() { return medianRssi; }
    long lastNearAt() { return lastNearAt; }

    GalaxyUnlockProfiles.Choice sensitivity() { return sensitivity; }

    void receive(int rssi, long at, long now) {
        receive(rssi, at, now, STANDARD);
    }

    void receive(int rssi, long at, long now, GalaxyUnlockProfiles.Choice nextSensitivity) {
        receive(rssi, at, now, nextSensitivity, false);
    }

    void receive(int rssi, long at, long now, GalaxyUnlockProfiles.Choice nextSensitivity,
                 boolean allowApproachFallback) {
        if (at <= lastSampleAt || at > now || now - at > tuning.sampleAgeMs() || rssi <= -127 || rssi >= 0) return;
        if (lastSampleAt >= 0 && at - lastSampleAt > tuning.sampleAgeMs()) {
            if (tuning.gapRetainMs() > 0 && at - lastSampleAt <= tuning.gapRetainMs()
                    && (visit == Visit.AWAY || visit == Visit.NEAR)) {
                retainedGaps++;
                clearSampleWindowForGap(at);
            } else {
                resetEvidence();
            }
        }
        // An owner can return after a confirmed departure while the standard far rearm is still pending.
        boolean trackApproach = allowApproachFallback && canTrackApproach()
                && (visit == Visit.WAITING || sensitivity.equals(nextSensitivity));
        // The first broadcast and the following connection must use the same selected near threshold.
        if (visit == Visit.WAITING && !sensitivity.equals(nextSensitivity)) {
            clearSampleWindow();
            sensitivity = nextSensitivity;
        } else if (tuning.resolveFallbackProfile() && visit == Visit.AWAY && sensitivity.fallback()
                && !nextSensitivity.fallback()) {
            sensitivity = nextSensitivity;
        }
        long prevSampleAt = lastSampleAt;
        lastSampleAt = at;
        while (!samples.isEmpty() && at - samples.getFirst().at() > tuning.filterWindowMs()) samples.removeFirst();
        if (samples.size() == tuning.minSamples()) samples.removeFirst();
        samples.addLast(new Sample(at, rssi));
        int[] values = samples.stream().mapToInt(Sample::rssi).toArray();
        Arrays.sort(values);
        int median = values[values.length / 2];
        medianRssi = median;
        if (!smoothInitialized || prevSampleAt < 0) {
            smoothDbm = rssi;
            smoothInitialized = true;
        } else {
            double tau = median >= smoothDbm ? APPROACH_TIME_CONSTANT_MS : DEPARTURE_TIME_CONSTANT_MS;
            double alpha = 1.0 - Math.exp(-(at - prevSampleAt) / tau);
            smoothDbm += alpha * (median - smoothDbm);
        }
        int smoothed = (int) Math.round(smoothDbm);
        int strongest = Math.max(rssi, Math.max(smoothed, median));
        int farLimit = Math.min(farThreshold(sensitivity), farThreshold(nextSensitivity));
        int nextNearDbm = sensitivity.dbm();
        int farExitLimit = farLimit + tuning.farHysteresisDb();
        if (sensitivity.pocketUnlock()) {
            farExitLimit = Math.min(farExitLimit, PocketApproach.threshold(nextNearDbm, farLimit) - 1);
        }
        boolean far = tuning.farHysteresisDb() > 0 && band == Band.FAR
                ? strongest <= farExitLimit && rssi < nextNearDbm
                : tuning.farHysteresisDb() > 0
                        ? smoothed <= farLimit && median <= farLimit
                                && rssi <= farLimit + Math.min(2, tuning.farHysteresisDb())
                        : strongest <= farLimit;
        if (far) sensitivity = nextSensitivity;
        int nearDbm = sensitivity.dbm();
        int updatedFarLimit = Math.min(farThreshold(sensitivity), farThreshold(nextSensitivity));
        if (!trackApproach || prevSampleAt < 0 || at - prevSampleAt > SAMPLE_AGE_MS
                || approachWeakAt >= 0 && at - approachWeakAt > APPROACH_WINDOW_MS) clearApproach();
        if (trackApproach) observeApproach(rssi, Math.max(smoothed, values[values.length - 1]), nearDbm, at);
        boolean near;
        if (tuning.nearHysteresisDb() > 0 && band == Band.NEAR) {
            near = smoothed >= nearDbm - tuning.nearHysteresisDb()
                    && median >= nearDbm - tuning.nearHysteresisDb() && rssi > updatedFarLimit;
        } else if (tuning.nearHysteresisDb() > 0) {
            near = rssi >= nearDbm - (tuning.nearHysteresisDb() / 2)
                    && smoothed >= nearDbm && median >= nearDbm;
        } else {
            near = rssi >= nearDbm && smoothed >= nearDbm && median >= nearDbm;
        }
        Band next = near ? Band.NEAR : far ? Band.FAR : Band.MIDDLE;

        if (rssi >= nearDbm && smoothed >= nearDbm) lastNearAt = at;
        if (pending != null && pending == awaitingLock) {
            boolean unlock = pending.direction() == ControlDirection.UNLOCK;
            boolean reversed = unlock ? rssi <= farThreshold(sensitivity) : rssi >= nearDbm;
            if (reversed || !sensitivity.equals(nextSensitivity)) consume();
            else if (next == Band.MIDDLE && rangeLostAt < 0) rangeLostAt = at;
        }
        if (next != band) {
            band = next;
            bandCount = 0;
            bandSince = at;
            strongestFarDbm = strongest;
            if (pending != awaitingLock) consume();
        }
        if (band == Band.FAR) strongestFarDbm = Math.max(strongestFarDbm, strongest);
        if (bandCount < tuning.minSamples()) bandCount++;
        if (bandCount >= tuning.minSamples() && rangeLostAt >= 0 && pending != null) {
            boolean unlock = pending.direction() == ControlDirection.UNLOCK;
            if (band == (unlock ? Band.NEAR : Band.FAR)
                    && at - bandSince >= (unlock ? tuning.nearDwellMs() : tuning.farDwellMs())) rangeLostAt = -1;
        }
        expirePending(at);
        if (observeQuickRelock(at)) return;
        if (bandCount < tuning.minSamples()) return;

        if (band == Band.NEAR && visit != Visit.NEAR && at - bandSince >= tuning.nearDwellMs()) {
            if (visit == Visit.AWAY) pending = new Proposal(ControlDirection.UNLOCK, at);
            else if (trackApproach && approachCrossedMiddle) {
                pending = new Proposal(ControlDirection.UNLOCK, at, ProposalSource.APPROACH_FALLBACK);
            }
            clearApproach();
            visit = Visit.NEAR;
            nearEnteredAt = at;
        } else if (band == Band.FAR && at - bandSince >= tuning.farDwellMs()) {
            if (visit == Visit.NEAR && lastNearAt >= 0 && at - lastNearAt >= tuning.leaveGuardMs()) {
                pending = new Proposal(ControlDirection.LOCK, at);
                rearmAfter = at + tuning.returnDwellMs();
                visit = Visit.LEFT;
                relockRecoveryUsed = false;
                unlockedThisVisit = false;
            } else if ((visit == Visit.WAITING || visit == Visit.LEFT)
                    && at >= rearmAfter && at - bandSince >= tuning.returnDwellMs()) {
                visit = Visit.AWAY;
                cancelQuickRelock();
                relockRecoveryUsed = false;
                unlockedThisVisit = false;
            }
        }
    }

    private boolean observeQuickRelock(long at) {
        if (quickRelockUntil < 0L || pending != null) return false;
        if (at > quickRelockUntil) {
            cancelQuickRelock();
            return false;
        }
        if (band != Band.NEAR) {
            if (quickAwaySince < 0L) quickAwaySince = at;
            if (quickAwaySamples < tuning.minSamples()) quickAwaySamples++;
            quickAwayConfirmed |= quickAwaySamples >= tuning.minSamples() && at - quickAwaySince >= QUICK_RELOCK_AWAY_MS;
        } else if (!quickAwayConfirmed) {
            quickAwaySince = -1L;
            quickAwaySamples = 0;
        } else if (bandCount >= tuning.minSamples() && at - bandSince >= QUICK_RELOCK_NEAR_MS) {
            pending = new Proposal(ControlDirection.UNLOCK, at, ProposalSource.QUICK_RELOCK_RETURN);
            visit = Visit.NEAR;
            nearEnteredAt = at;
            return true;
        }
        return false;
    }

    void cancelQuickRelock() {
        quickRelockUntil = -1L;
        quickAwaySince = -1L;
        quickAwaySamples = 0;
        quickAwayConfirmed = false;
        if (pending != null && pending.quickRelock()) consume();
    }

    private void observeApproach(int rssi, int strongest, int nearDbm, long at) {
        int weakDbm = nearDbm - GalaxyUnlockProfiles.MIN_DISTANCE_GAP_DBM;
        if (rssi <= weakDbm) {
            approachCrossedMiddle = false;
            if (strongest > weakDbm) {
                approachWeakSince = -1;
                return;
            }
            if (approachWeakSince < 0) approachWeakSince = at;
            if (samples.size() >= tuning.minSamples() && at - approachWeakSince >= tuning.nearDwellMs()) {
                approachWeakAt = at;
            }
        } else {
            approachWeakSince = -1;
            if (rssi < nearDbm && approachWeakAt >= 0) approachCrossedMiddle = true;
        }
    }

    void clearApproach() {
        approachWeakSince = -1;
        approachWeakAt = -1;
        approachCrossedMiddle = false;
    }

    Proposal pending(long now) {
        long staleMs = Math.max(tuning.sampleAgeMs(), tuning.gapRetainMs());
        if (lastSampleAt >= 0 && now - lastSampleAt > staleMs) resetEvidence();
        if (quickRelockUntil >= 0L && now > quickRelockUntil) cancelQuickRelock();
        expirePending(now);
        return hasFreshSample(now) && rangeLostAt < 0 ? pending : null;
    }

    private void expirePending(long now) {
        if (pending == null) return;
        if (now - pending.at() > pending.maxAge(tuning, pending == awaitingLock)
                || rangeLostAt >= 0 && now - rangeLostAt > tuning.leaveGuardMs()) consume();
    }

    void waitForLock(Proposal proposal) {
        if (pending == proposal && proposal != null && proposal.source() == ProposalSource.STANDARD) awaitingLock = proposal;
    }

    boolean recheckingRange(Proposal proposal) { return rangeLostAt >= 0 && pending == proposal; }

    boolean waitingForFreshRange(Proposal proposal, long now) {
        return pending == proposal && awaitingLock == proposal
                && (rangeLostAt >= 0L || !hasFreshSample(now));
    }

    void stopWaitingForLock() {
        if (awaitingLock != null && awaitingLock == pending) consume();
    }

    void consume() {
        boolean quick = pending != null && pending.quickRelock();
        pending = null;
        awaitingLock = null;
        rangeLostAt = -1;
        if (quick) cancelQuickRelock();
    }

    void markUnlocked() {
        if (visit == Visit.NEAR || pending != null && pending.direction() == ControlDirection.UNLOCK) {
            unlockedThisVisit = true;
        }
    }

    /**
     * Allows at most one re-arm to WAITING (requiring a fresh far+approach cycle) only when
     * an unlock was delivered in this visit and a newer confirmed LOCKED reading arrives.
     */
    boolean tryRelockRecovery(boolean confirmedLocked, long lockObservedWallMs, long unlockDispatchedWallMs,
                              long wallNow, long now, boolean quickRelockEnabled) {
        if (!unlockedThisVisit || relockRecoveryUsed
                || visit != Visit.NEAR || pending != null) {
            return false;
        }
        if (!GalaxyKeyLockDeliveryPolicy.hasFreshConfirmedLock(
                confirmedLocked, lockObservedWallMs, unlockDispatchedWallMs, wallNow)) return false;
        if (nearEnteredAt < 0 || now - nearEnteredAt < RELOCK_RECOVERY_MIN_NEAR_AGE_MS) return false;
        relockRecoveryUsed = true;
        unlockedThisVisit = false;
        visit = Visit.WAITING;
        if (quickRelockEnabled) {
            quickRelockUntil = now + (GalaxyKeyLockDeliveryPolicy.MAX_CONFIRMED_LOCK_AGE_MS - (wallNow - lockObservedWallMs));
        }
        return true;
    }

    /** A new source must establish its own dwell. Keep the confirmed visit for the same vehicle. */
    void changeSampleSource() {
        if (pending != null && (pending.approachFallback() || pending.reconnectedReturn())) visit = Visit.WAITING;
        else if (pending != null) visit = pending.direction() == ControlDirection.UNLOCK ? Visit.AWAY : Visit.NEAR;
        clearSampleWindow();
    }

    private void resetEvidence() {
        lastNearAt = -1;
        nearEnteredAt = -1;
        visit = Visit.WAITING;
        relockRecoveryUsed = false;
        unlockedThisVisit = false;
        clearSampleWindow();
    }

    private void clearSampleWindow() {
        cancelQuickRelock();
        clearApproach();
        resetFilterWindowState();
        consume();
    }

    private void clearSampleWindowForGap(long at) {
        cancelQuickRelock();
        clearApproach();
        resetFilterWindowState();
        if (pending != awaitingLock) consume();
        else if (pending != null && rangeLostAt < 0L) rangeLostAt = at;
    }

    private void resetFilterWindowState() {
        samples.clear();
        lastSampleAt = -1;
        smoothInitialized = false;
        smoothDbm = 0;
        band = Band.MIDDLE;
        bandCount = 0;
    }
}
