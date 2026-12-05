package com.otrong.carcontrol.phone;

/**
 * Safeguards automatic lock delivery when relying on a stale official notification snapshot,
 * and gates secondary unlock recovery on fresh confirmed LOCKED state.
 */
final class GalaxyKeyLockDeliveryPolicy {
    static final long STALE_NOTICE_MS = 60_000L;
    static final long RETRY_DELAY_MS = 6_000L;
    static final long MAX_RETRY_WINDOW_MS = 15_000L;
    static final long MAX_CONFIRMED_LOCK_AGE_MS = 90_000L;
    static final long UNLOCK_REFRESH_WAIT_MS = 3_500L;
    static final long PRE_REFRESH_COOLDOWN_MS = 20_000L;

    record LockEvidence(boolean known, boolean locked, boolean conflict, long observedWallMs) {
        static final LockEvidence UNKNOWN = new LockEvidence(false, false, false, 0L);
        static final LockEvidence CONFLICT = new LockEvidence(false, false, true, 0L);

        LockEvidence(boolean known, boolean locked, long observedWallMs) {
            this(known, locked, false, observedWallMs);
        }
    }

    static final class PendingRetry {
        final long sentAtMs;
        final long sentWallMs;
        final long manualDispatchSeq;
        final int departureLimitDbm;

        PendingRetry(long sentAtMs, long sentWallMs, long manualDispatchSeq, int departureLimitDbm) {
            this.sentAtMs = sentAtMs;
            this.sentWallMs = sentWallMs;
            this.manualDispatchSeq = manualDispatchSeq;
            this.departureLimitDbm = departureLimitDbm;
        }
    }

    private GalaxyKeyLockDeliveryPolicy() {}

    /** Picks the newer valid reading between official notification and widget; returns CONFLICT on same-time mismatch. */
    static LockEvidence resolveLockEvidence(LockEvidence notice, LockEvidence widget) {
        boolean hasNotice = notice != null && notice.known() && notice.observedWallMs() > 0L;
        boolean hasWidget = widget != null && widget.known() && widget.observedWallMs() > 0L;
        if (hasNotice && hasWidget) {
            if (notice.observedWallMs() == widget.observedWallMs() && notice.locked() != widget.locked()) {
                return LockEvidence.CONFLICT;
            }
            return notice.observedWallMs() >= widget.observedWallMs() ? notice : widget;
        }
        if (hasNotice) return notice;
        if (hasWidget) return widget;
        return LockEvidence.UNKNOWN;
    }

    static boolean isStaleNotification(long postedAtWallMs, long nowWallMs) {
        return postedAtWallMs <= 0L || nowWallMs < postedAtWallMs
                || (nowWallMs - postedAtWallMs) >= STALE_NOTICE_MS;
    }

    static boolean shouldScheduleRetry(ControlDirection direction, boolean deliveredViaNotification,
                                       boolean staleNotification, boolean autoLockEnabled,
                                       boolean confirmedLocked) {
        return direction == ControlDirection.LOCK
                && deliveredViaNotification
                && staleNotification
                && autoLockEnabled
                && !confirmedLocked;
    }

    static boolean shouldCancelRetry(boolean signalFresh, int rawRssi, int farDbm,
                                     boolean inFarBand, boolean confirmedLocked,
                                     boolean manualControlIntervened) {
        return !signalFresh || !inFarBand || rawRssi > farDbm || confirmedLocked || manualControlIntervened;
    }

    static boolean canRetryNow(boolean retryUsed, boolean autoLockEnabled,
                               boolean officialConnected, boolean signalFresh,
                               int rawRssi, int smoothedRssi, int farDbm,
                               boolean inFarBand, boolean inSameDepartureRun,
                               boolean confirmedUnlockedAfterDispatch, boolean manualControlIntervened,
                               long elapsedSinceDeliveryMs) {
        return !retryUsed
                && autoLockEnabled
                && officialConnected
                && signalFresh
                && inFarBand
                && inSameDepartureRun
                && confirmedUnlockedAfterDispatch
                && !manualControlIntervened
                && elapsedSinceDeliveryMs >= RETRY_DELAY_MS
                && elapsedSinceDeliveryMs <= MAX_RETRY_WINDOW_MS
                && rawRssi <= farDbm
                && smoothedRssi <= farDbm;
    }

    static boolean hasFreshConfirmedLock(boolean confirmedLocked, long lockObservedAtMs,
                                         long unlockDispatchedAtMs, long nowMs) {
        return confirmedLocked
                && lockObservedAtMs > 0L
                && unlockDispatchedAtMs > 0L
                && lockObservedAtMs > unlockDispatchedAtMs
                && nowMs >= lockObservedAtMs
                && (nowMs - lockObservedAtMs) <= MAX_CONFIRMED_LOCK_AGE_MS;
    }

    static boolean confirmsUnlockedAfter(LockEvidence evidence, long afterWallMs, long nowWallMs) {
        return hasFreshConfirmedLock(evidence.known() && !evidence.conflict() && !evidence.locked(),
                evidence.observedWallMs(), afterWallMs, nowWallMs);
    }

    static boolean canStartPreRefresh(boolean unlockEnabled, boolean unlockChosen,
                                      boolean signatureReady, boolean controlReady,
                                      boolean approaching, boolean refreshInFlight,
                                      long lastRefreshStartedAtMs, long nowElapsedMs) {
        if (!unlockEnabled || unlockChosen || !signatureReady || !controlReady
                || !approaching || refreshInFlight) {
            return false;
        }
        return lastRefreshStartedAtMs <= 0L
                || nowElapsedMs < lastRefreshStartedAtMs
                || (nowElapsedMs - lastRefreshStartedAtMs) >= PRE_REFRESH_COOLDOWN_MS;
    }

    static boolean allowStaleUnlockFallback(boolean unlockDirection,
                                            boolean refreshAttempted,
                                            boolean refreshFinishedWithoutFreshReading,
                                            long refreshStartedAtMs,
                                            long nowElapsedMs) {
        if (!unlockDirection || !refreshAttempted) return false;
        if (refreshFinishedWithoutFreshReading) return true;
        return refreshStartedAtMs > 0L
                && nowElapsedMs >= refreshStartedAtMs
                && (nowElapsedMs - refreshStartedAtMs) >= UNLOCK_REFRESH_WAIT_MS;
    }
}
