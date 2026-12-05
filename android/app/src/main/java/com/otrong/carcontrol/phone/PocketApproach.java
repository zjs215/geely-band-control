package com.otrong.carcontrol.phone;

import java.util.Objects;

/** Uses the original filter outputs. The pocket threshold never feeds back into the raw state machine. */
final class PocketApproach {
    static final long COVER_DWELL_MS = 800L;
    private static final int MAX_COMPENSATION_DB = 8;
    private static final int FAR_MARGIN_DB = 2;
    private static final long CONFIRMATION_MS = 5_000L;

    private GalaxyUnlockProfiles.Choice profile;
    private long coveredSince = -1;
    private int threshold;
    private boolean seenBelow;
    private long nearSince = -1;
    private int nearCount;
    private long lastAt = -1;
    private GalaxyProximityPolicy.Proposal proposal;
    private long qualifiedAt = -1;
    private long confirmationUntil = -1;

    static int threshold(int nearDbm, int farDbm) {
        return Math.max(GalaxyUnlockProfiles.MIN_DBM,
                Math.max(nearDbm - MAX_COMPENSATION_DB, farDbm + FAR_MARGIN_DB));
    }

    void record(GalaxyUnlockProfiles.Choice choice, long coveredAt, int nearDbm, int raw, int median, int smooth,
                long at, GalaxyProximityPolicy.Tuning tuning) {
        if (choice == null || nearDbm >= choice.dbm()) {
            clear();
            return;
        }
        if (!Objects.equals(profile, choice) || threshold != nearDbm
                || qualifiedAt >= 0 && at - qualifiedAt > tuning.requestAgeMs() && confirmationUntil < 0) {
            clear();
            profile = choice;
            threshold = nearDbm;
        }
        if (coveredSince != coveredAt || lastAt >= 0 && at - lastAt > GalaxyProximityPolicy.SAMPLE_AGE_MS) {
            boolean confirming = confirmationUntil >= 0;
            suspend();
            if (confirming) return;
            coveredSince = coveredAt;
        }
        if (coveredAt < 0 || at < coveredAt) return;
        lastAt = at;
        if (raw < threshold || median < threshold || smooth < threshold) {
            if (confirmationUntil >= 0) {
                clear();
                return;
            }
            seenBelow |= raw < threshold;
            nearSince = -1;
            nearCount = 0;
            proposal = null;
            return;
        }
        if ((!seenBelow && qualifiedAt < 0) || proposal != null) return;
        if (nearSince < 0) nearSince = at;
        if (nearCount < tuning.minSamples()) nearCount++;
        if (nearCount >= tuning.minSamples() && at - nearSince >= tuning.nearDwellMs()
                && at - coveredSince >= COVER_DWELL_MS) {
            if (qualifiedAt < 0) qualifiedAt = at;
            proposal = new GalaxyProximityPolicy.Proposal(ControlDirection.UNLOCK, qualifiedAt,
                    GalaxyProximityPolicy.ProposalSource.POCKET_UNLOCK);
        }
    }

    GalaxyProximityPolicy.Proposal pending(long now, long requestAgeMs) {
        if (confirmationUntil >= 0 || proposal == null) return null;
        if (qualifiedAt(now, requestAgeMs) < 0) clear();
        else if (!fresh(now)) suspend();
        return proposal;
    }

    long qualifiedAt(long now, long requestAgeMs) {
        return confirmationUntil < 0 && qualifiedAt >= 0 && now >= qualifiedAt && now - qualifiedAt <= requestAgeMs
                ? qualifiedAt : -1;
    }

    void updateCover(long coveredAt) {
        if (coveredSince >= 0 && coveredSince != coveredAt) suspend();
    }

    boolean canConfirm(GalaxyProximityPolicy.Proposal expected, GalaxyUnlockProfiles.Choice choice,
                       long coveredAt, long now) {
        return confirmationPending(now) && proposal == expected && matches(choice, coveredAt);
    }

    boolean matches(GalaxyUnlockProfiles.Choice choice, long coveredAt) {
        return coveredSince >= 0 && coveredSince == coveredAt && Objects.equals(profile, choice);
    }

    boolean confirmationPending(long now) {
        return confirmationUntil >= now && fresh(now);
    }

    boolean isApproaching(long now) {
        return confirmationPending(now) || proposal != null || (nearSince >= 0 && fresh(now));
    }

    boolean delivered(GalaxyProximityPolicy.Proposal sent, long now, boolean awaitConfirmation) {
        if (proposal != sent || !fresh(now)) return false;
        if (awaitConfirmation) confirmationUntil = now + CONFIRMATION_MS;
        else clear();
        return true;
    }

    private boolean fresh(long now) {
        return lastAt >= 0 && now >= lastAt && now - lastAt <= GalaxyProximityPolicy.SAMPLE_AGE_MS;
    }

    /** A brief sensor or sample interruption invalidates the run and any previously issued proposal. */
    void suspend() {
        if (confirmationUntil >= 0) {
            clear();
            return;
        }
        resetNearRun();
    }

    private void resetNearRun() {
        coveredSince = -1;
        seenBelow = false;
        nearSince = -1;
        nearCount = 0;
        lastAt = -1;
        proposal = null;
    }

    void clear() {
        profile = null;
        qualifiedAt = -1;
        confirmationUntil = -1;
        resetNearRun();
    }
}
