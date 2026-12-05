package com.otrong.carcontrol.phone;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class KeyLockRefreshCoordinatorTest {
    @Test public void attachesRunningPreRefreshAndFallsBackAfterUnlockWaitBudget() {
        var coordinator = new KeyLockRefreshCoordinator();
        long preToken = coordinator.startPreRefresh(1_000L);
        assertTrue(preToken > 0L);
        assertTrue(coordinator.inFlight());

        var proposal = new GalaxyProximityPolicy.Proposal(
                ControlDirection.UNLOCK, 4_000L, GalaxyProximityPolicy.ProposalSource.RECONNECTED_RETURN, 1_000L);
        assertEquals(0L, coordinator.startOrAdoptProposalRefresh(proposal, 4_000L));
        assertTrue(coordinator.inFlightFor(proposal));
        assertTrue(coordinator.shouldWaitWhileRefreshing(proposal, 4_000L));
        assertFalse(coordinator.canFallbackAfterRefresh(proposal, 4_499L));
        assertTrue(coordinator.shouldWaitWhileRefreshing(proposal, 4_499L));

        assertTrue(coordinator.canFallbackAfterRefresh(proposal, 4_500L));
        assertFalse(coordinator.shouldWaitWhileRefreshing(proposal, 4_500L));

        // Reset invalidates late callback tokens and prepares a fresh next visit.
        coordinator.resetAll();
        coordinator.complete(preToken, false);
        assertFalse(coordinator.canFallbackAfterRefresh(proposal, 5_000L));
    }

    @Test public void failedPreRefreshImmediatelyAllowsFallbackWithoutRepeatingSlowWait() {
        var coordinator = new KeyLockRefreshCoordinator();
        long preToken = coordinator.startPreRefresh(1_000L);
        coordinator.complete(preToken, false);
        assertFalse(coordinator.inFlight());

        var proposal = new GalaxyProximityPolicy.Proposal(ControlDirection.UNLOCK, 3_000L);
        assertEquals(0L, coordinator.startOrAdoptProposalRefresh(proposal, 3_000L));
        assertTrue(coordinator.canFallbackAfterRefresh(proposal, 3_000L));

        // A pre-refresh failure from UNLOCK must not bypass wait on LOCK.
        var lockProposal = new GalaxyProximityPolicy.Proposal(ControlDirection.LOCK, 3_100L);
        assertFalse(coordinator.canFallbackAfterRefresh(lockProposal, 3_100L));
        long lockToken = coordinator.startOrAdoptProposalRefresh(lockProposal, 3_100L);
        assertTrue(lockToken > 0L);
        assertTrue(coordinator.shouldWaitWhileRefreshing(lockProposal, 10_000L));
        coordinator.complete(lockToken, false);
        assertFalse(coordinator.canFallbackAfterRefresh(lockProposal, 10_000L));
    }

    @Test public void clearingCanceledProposalPreservesRunningPreRefreshUntilReset() {
        var coordinator = new KeyLockRefreshCoordinator();
        long preToken = coordinator.startPreRefresh(2_000L);
        assertEquals(2_000L, coordinator.lastPreRefreshStartedAtMs());
        coordinator.clearProposalOnly();
        assertTrue(coordinator.inFlight());
        assertEquals(2_000L, coordinator.lastPreRefreshStartedAtMs());

        coordinator.complete(preToken, true);
        assertFalse(coordinator.inFlight());
        var unlock = new GalaxyProximityPolicy.Proposal(ControlDirection.UNLOCK, 5_000L);
        assertFalse(coordinator.canFallbackAfterRefresh(unlock, 5_000L));
    }

    @Test public void fallbackRequiresATimestampWithinNinetySecondsAndUnlockDirection() {
        long wall = 200_000L;
        assertTrue(KeyLockRefreshCoordinator.canFallbackToStaleState(ControlDirection.UNLOCK, wall, wall - 30_000L));
        assertTrue(KeyLockRefreshCoordinator.canFallbackToStaleState(ControlDirection.UNLOCK, wall, wall - 90_000L));
        assertFalse(KeyLockRefreshCoordinator.canFallbackToStaleState(ControlDirection.UNLOCK, wall, wall - 120_000L));
        assertFalse(KeyLockRefreshCoordinator.canFallbackToStaleState(ControlDirection.UNLOCK, wall, wall + 1L));
        assertFalse(KeyLockRefreshCoordinator.canFallbackToStaleState(ControlDirection.UNLOCK, wall, 0L));
        assertFalse(KeyLockRefreshCoordinator.canFallbackToStaleState(ControlDirection.LOCK, wall, wall - 30_000L));
    }
}
