package com.otrong.carcontrol.phone;

/** Coordinates pre-refresh and proposal-level lock-state refreshes across proximity services. */
final class KeyLockRefreshCoordinator {
    private long activeToken;
    private GalaxyProximityPolicy.Proposal refreshingProposal;
    private GalaxyProximityPolicy.Proposal failedProposal;
    private long preRefreshStartedAtMs;
    private long proposalRefreshStartedAtMs;
    private boolean inFlight;
    private boolean preRefreshFailed;

    boolean inFlight() {
        return inFlight;
    }

    boolean inFlightFor(GalaxyProximityPolicy.Proposal proposal) {
        return inFlight && proposal != null && refreshingProposal == proposal;
    }

    long lastPreRefreshStartedAtMs() {
        return preRefreshStartedAtMs;
    }

    long activeStartedAtMs() {
        return proposalRefreshStartedAtMs > 0L ? proposalRefreshStartedAtMs : preRefreshStartedAtMs;
    }

    boolean failedForLock(GalaxyProximityPolicy.Proposal proposal) {
        return proposal != null && proposal.direction() == ControlDirection.LOCK && failedProposal == proposal;
    }

    boolean allowStaleForUnlock(GalaxyProximityPolicy.Proposal proposal, long nowMs) {
        if (proposal == null || proposal.direction() != ControlDirection.UNLOCK) return false;
        boolean attempted = refreshingProposal == proposal || failedProposal == proposal
                || hasRecentPreRefresh(nowMs);
        boolean failed = failedProposal == proposal
                || (!inFlight && preRefreshFailed && hasRecentPreRefresh(nowMs));
        return GalaxyKeyLockDeliveryPolicy.allowStaleUnlockFallback(
                true, attempted, failed, activeStartedAtMs(), nowMs);
    }

    boolean shouldWaitWhileRefreshing(GalaxyProximityPolicy.Proposal proposal, long nowMs) {
        if (!inFlightFor(proposal)) return false;
        return proposal.direction() != ControlDirection.UNLOCK || !allowStaleForUnlock(proposal, nowMs);
    }

    long startPreRefresh(long nowMs) {
        activeToken++;
        inFlight = true;
        refreshingProposal = null;
        failedProposal = null;
        preRefreshStartedAtMs = nowMs;
        preRefreshFailed = false;
        return activeToken;
    }

    /** Returns a positive token if a new widget refresh should be started, or 0 when adopted/not needed. */
    long startOrAdoptProposalRefresh(GalaxyProximityPolicy.Proposal proposal, long nowMs) {
        if (proposal == null) return 0L;
        if (inFlight && refreshingProposal == null) {
            refreshingProposal = proposal;
            failedProposal = null;
            proposalRefreshStartedAtMs = preRefreshStartedAtMs > 0L ? preRefreshStartedAtMs : nowMs;
            return 0L;
        }
        if (inFlight && refreshingProposal == proposal) return 0L;
        if (!inFlight && failedProposal == proposal) return 0L;
        if (!inFlight && proposal.direction() == ControlDirection.UNLOCK
                && preRefreshFailed && hasRecentPreRefresh(nowMs)) {
            failedProposal = proposal;
            proposalRefreshStartedAtMs = preRefreshStartedAtMs;
            preRefreshFailed = false;
            return 0L;
        }
        activeToken++;
        inFlight = true;
        refreshingProposal = proposal;
        failedProposal = null;
        proposalRefreshStartedAtMs = nowMs;
        preRefreshStartedAtMs = 0L;
        preRefreshFailed = false;
        return activeToken;
    }

    void complete(long token, boolean refreshed) {
        if (token == 0L || token != activeToken) return;
        inFlight = false;
        if (refreshingProposal != null) {
            if (!refreshed) failedProposal = refreshingProposal;
        } else if (!refreshed && preRefreshStartedAtMs > 0L) {
            preRefreshFailed = true;
        }
    }

    void clearProposalOnly() {
        refreshingProposal = null;
        failedProposal = null;
        proposalRefreshStartedAtMs = 0L;
    }

    void resetAll() {
        activeToken++;
        inFlight = false;
        preRefreshStartedAtMs = 0L;
        preRefreshFailed = false;
        clearProposalOnly();
    }

    private boolean hasRecentPreRefresh(long nowMs) {
        return preRefreshStartedAtMs > 0L
                && nowMs >= preRefreshStartedAtMs
                && (nowMs - preRefreshStartedAtMs) < GalaxyKeyLockDeliveryPolicy.PRE_REFRESH_COOLDOWN_MS;
    }
}
