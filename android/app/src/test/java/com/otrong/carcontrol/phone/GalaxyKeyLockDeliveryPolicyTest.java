package com.otrong.carcontrol.phone;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class GalaxyKeyLockDeliveryPolicyTest {
    @Test public void detectsStaleNotificationsAndSchedulesSingleLockRetryOnly() {
        assertTrue(GalaxyKeyLockDeliveryPolicy.isStaleNotification(0L, 100_000L));
        assertTrue(GalaxyKeyLockDeliveryPolicy.isStaleNotification(10_000L, 70_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.isStaleNotification(10_000L, 69_999L));

        assertTrue(GalaxyKeyLockDeliveryPolicy.shouldScheduleRetry(
                ControlDirection.LOCK, true, true, true, false));
        assertFalse(GalaxyKeyLockDeliveryPolicy.shouldScheduleRetry(
                ControlDirection.UNLOCK, true, true, true, false));
        assertFalse(GalaxyKeyLockDeliveryPolicy.shouldScheduleRetry(
                ControlDirection.LOCK, true, false, true, false));
        assertFalse(GalaxyKeyLockDeliveryPolicy.shouldScheduleRetry(
                ControlDirection.LOCK, true, true, true, true));
    }

    @Test public void allowsRetryOnlyAfterSixSecondsWhileStillFarAndConfirmedUnlocked() {
        assertFalse(GalaxyKeyLockDeliveryPolicy.canRetryNow(
                false, true, true, true, -90, -90, -85, true, true, true, false, 5_999L));
        assertTrue(GalaxyKeyLockDeliveryPolicy.canRetryNow(
                false, true, true, true, -90, -90, -85, true, true, true, false, 6_000L));
        // Exceeding 15s max retry window (e.g., 120s suspend) or not in LEFT visit must block retry.
        assertFalse(GalaxyKeyLockDeliveryPolicy.canRetryNow(
                false, true, true, true, -90, -90, -85, true, true, true, false, 15_001L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.canRetryNow(
                false, true, true, true, -90, -90, -85, true, false, true, false, 6_000L));
        // Turning back (raw RSSI -68 / leaving FAR band) must cancel & block retry even if smoothed is -92.
        assertTrue(GalaxyKeyLockDeliveryPolicy.shouldCancelRetry(true, -68, -85, false, false, false));
        assertFalse(GalaxyKeyLockDeliveryPolicy.canRetryNow(
                false, true, true, true, -68, -92, -85, false, true, true, false, 6_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.canRetryNow(
                false, true, true, true, -90, -92, -85, true, true, true, true, 6_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.canRetryNow(
                true, true, true, true, -90, -90, -85, true, true, true, false, 6_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.canRetryNow(
                false, true, true, true, -90, -90, -85, true, true, false, false, 6_000L));
    }

    @Test public void lockRetryRequiresUnlockedReadbackAfterItsOwnDispatch() {
        var pushedUnlocked = new GalaxyKeyLockDeliveryPolicy.LockEvidence(true, false, 101_000L);
        assertTrue(GalaxyKeyLockDeliveryPolicy.confirmsUnlockedAfter(pushedUnlocked, 100_000L, 105_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.confirmsUnlockedAfter(pushedUnlocked, 101_000L, 105_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.confirmsUnlockedAfter(pushedUnlocked, 102_000L, 105_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.confirmsUnlockedAfter(
                GalaxyKeyLockDeliveryPolicy.LockEvidence.UNKNOWN, 100_000L, 105_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.confirmsUnlockedAfter(
                new GalaxyKeyLockDeliveryPolicy.LockEvidence(true, true, 101_000L), 100_000L, 105_000L));
    }

    @Test public void requiresFreshConfirmedLockAfterUnlockForSecondaryUnlockRecovery() {
        assertTrue(GalaxyKeyLockDeliveryPolicy.hasFreshConfirmedLock(true, 15_000L, 10_000L, 105_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.hasFreshConfirmedLock(true, 15_000L, 10_000L, 105_001L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.hasFreshConfirmedLock(true, 10_000L, 10_000L, 20_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.hasFreshConfirmedLock(false, 15_000L, 10_000L, 20_000L));
    }

    @Test public void resolvesLockEvidenceByNewestTimestampAndRejectsSameTimeConflict() {
        var olderLockedNotice = new GalaxyKeyLockDeliveryPolicy.LockEvidence(true, true, 100_000L);
        var newerUnlockedWidget = new GalaxyKeyLockDeliveryPolicy.LockEvidence(true, false, 101_000L);
        var resolved1 = GalaxyKeyLockDeliveryPolicy.resolveLockEvidence(olderLockedNotice, newerUnlockedWidget);
        assertTrue(resolved1.known());
        assertFalse(resolved1.locked());
        assertEquals(101_000L, resolved1.observedWallMs());

        var olderUnlockedNotice = new GalaxyKeyLockDeliveryPolicy.LockEvidence(true, false, 100_000L);
        var newerLockedWidget = new GalaxyKeyLockDeliveryPolicy.LockEvidence(true, true, 101_000L);
        var resolved2 = GalaxyKeyLockDeliveryPolicy.resolveLockEvidence(olderUnlockedNotice, newerLockedWidget);
        assertTrue(resolved2.known());
        assertTrue(resolved2.locked());
        assertEquals(101_000L, resolved2.observedWallMs());

        var sameTimeConflict = GalaxyKeyLockDeliveryPolicy.resolveLockEvidence(
                new GalaxyKeyLockDeliveryPolicy.LockEvidence(true, true, 101_000L), newerUnlockedWidget);
        assertFalse(sameTimeConflict.known());
        assertTrue(sameTimeConflict.conflict());
    }

    @Test public void allowsPreRefreshDuringApproachWithCooldownAndUnlockFallbackAfterWait() {
        assertTrue(GalaxyKeyLockDeliveryPolicy.canStartPreRefresh(
                true, false, true, true, true, false, 0L, 1_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.canStartPreRefresh(
                true, false, true, true, true, false, 1_000L, 20_999L));
        assertTrue(GalaxyKeyLockDeliveryPolicy.canStartPreRefresh(
                true, false, true, true, true, false, 1_000L, 21_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.canStartPreRefresh(
                true, false, true, true, false, false, 0L, 25_000L));

        assertFalse(GalaxyKeyLockDeliveryPolicy.allowStaleUnlockFallback(true, false, true, 1_000L, 5_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.allowStaleUnlockFallback(false, true, true, 1_000L, 5_000L));
        assertFalse(GalaxyKeyLockDeliveryPolicy.allowStaleUnlockFallback(true, true, false, 1_000L, 4_499L));
        assertTrue(GalaxyKeyLockDeliveryPolicy.allowStaleUnlockFallback(true, true, false, 1_000L, 4_500L));
        assertTrue(GalaxyKeyLockDeliveryPolicy.allowStaleUnlockFallback(true, true, true, 1_000L, 1_500L));
    }
}
