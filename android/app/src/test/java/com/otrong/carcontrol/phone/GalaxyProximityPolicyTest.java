package com.otrong.carcontrol.phone;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class GalaxyProximityPolicyTest {
    @Test public void signalBandUsesThePolicyAndClearsWithOldSamples() {
        GalaxyProximityPolicy policy = new GalaxyProximityPolicy();
        assertNull(policy.signalBand());
        samples(policy, -87, 0);
        assertEquals(GalaxyProximityPolicy.Band.FAR, policy.signalBand());
        samples(policy, -79, 1_000);
        assertEquals(GalaxyProximityPolicy.Band.MIDDLE, policy.signalBand());
        policy.changeSampleSource();
        assertNull(policy.signalBand());
        samples(policy, -66, 2_000);
        assertEquals(GalaxyProximityPolicy.Band.NEAR, policy.signalBand());
        assertNull(policy.pending(5_001));
        assertFalse(policy.hasFreshSample(5_001));
        assertNull(policy.pending(17_001));
        assertNull(policy.signalBand());
    }

    @Test public void startingNextToCarDoesNotUnlock() {
        GalaxyProximityPolicy policy = new GalaxyProximityPolicy();
        samples(policy, -70, 0, 500, 1_000);
        assertEquals(GalaxyProximityPolicy.Visit.NEAR, policy.visit());
        assertNull(policy.pending(1_000));
    }

    @Test public void sustainedApproachOffersOneUnlockPerVisit() {
        GalaxyProximityPolicy policy = new GalaxyProximityPolicy();
        samples(policy, -90, 0, 1_000, 2_000, 3_000, 4_000, 5_000, 6_000, 7_000, 8_000);
        assertEquals(GalaxyProximityPolicy.Visit.AWAY, policy.visit());
        samples(policy, -70, 9_000, 10_000, 11_000, 12_000);
        assertEquals(ControlDirection.UNLOCK, policy.pending(12_000).direction());
        policy.consume();
        samples(policy, -70, 12_000, 12_000, 12_000, 13_000);
        assertNull(policy.pending(13_000));
    }

    @Test public void silenceAndLateSamplesCannotBeInterpretedAsDeparture() {
        GalaxyProximityPolicy policy = new GalaxyProximityPolicy();
        samples(policy, -70, 0, 500, 1_000);
        samples(policy, -90, 2_000, 3_000, 4_000);
        assertNull(policy.pending(4_000));
        assertNull(policy.pending(8_000));
        policy.receive(-90, 4_500, 8_000);
        samples(policy, -90, 8_100, 9_100, 10_100, 11_100);
        assertEquals(ControlDirection.LOCK, policy.pending(11_100).direction());
    }

    @Test public void sameVehicleSourceChangeKeepsArmingButRequiresNewNearSamples() {
        GalaxyProximityPolicy policy = new GalaxyProximityPolicy();
        samples(policy, -90, 0, 1_000, 2_000, 3_000, 4_000, 5_000, 6_000, 7_000, 8_000);
        policy.changeSampleSource();
        assertEquals(GalaxyProximityPolicy.Visit.AWAY, policy.visit());
        samples(policy, -70, 8_500, 9_000);
        assertNull(policy.pending(9_000));
        samples(policy, -70, 9_500);
        assertEquals(ControlDirection.UNLOCK, policy.pending(9_500).direction());
    }

    @Test public void sourceChangeDiscardsPendingActionUntilNewSamplesConfirmIt() {
        GalaxyProximityPolicy policy = new GalaxyProximityPolicy();
        samples(policy, -90, 0, 1_000, 2_000, 3_000, 4_000, 5_000, 6_000, 7_000, 8_000);
        samples(policy, -70, 9_000, 10_000, 11_000, 12_000);
        assertEquals(ControlDirection.UNLOCK, policy.pending(12_000).direction());
        policy.changeSampleSource();
        assertNull(policy.pending(12_000));
        samples(policy, -70, 12_500, 13_000, 13_500);
        assertEquals(ControlDirection.UNLOCK, policy.pending(13_500).direction());
    }

    @Test public void departureNeedsContinuousFarEvidenceAndCancelsOnReturn() {
        GalaxyProximityPolicy policy = new GalaxyProximityPolicy();
        samples(policy, -70, 0, 500, 1_000);
        samples(policy, -90, 2_000, 3_000, 4_000, 5_000, 6_000);
        assertNull(policy.pending(6_000));
        samples(policy, -90, 7_000);
        assertEquals(ControlDirection.LOCK, policy.pending(7_000).direction());
        samples(policy, -73, 7_100, 7_500, 8_100, 8_500);
        assertNull(policy.pending(8_500));
    }

    @Test public void changingProfileInTheMiddleOfAnApproachDoesNotUnlock() {
        GalaxyProximityPolicy policy = new GalaxyProximityPolicy();
        var home = new GalaxyUnlockProfiles.Choice("家里", -65, List.of());
        var work = new GalaxyUnlockProfiles.Choice("公司", -78, List.of());
        for (long at = 0; at <= 8_000; at += 1_000) policy.receive(-90, at, at, home);
        for (long at = 9_000; at <= 13_000; at += 1_000) policy.receive(-72, at, at, work);
        assertEquals(home, policy.sensitivity());
        assertNull(policy.pending(13_000));
        for (long at = 14_000; at <= 22_000; at += 1_000) policy.receive(-92, at, at, work);
        for (long at = 23_000; at <= 26_000; at += 1_000) policy.receive(-72, at, at, work);
        assertEquals(work, policy.sensitivity());
        assertEquals(ControlDirection.UNLOCK, policy.pending(26_000).direction());
    }

    @Test public void unlockSliderDoesNotChangeTheBaselineUsedForLeavingLock() {
        GalaxyProximityPolicy lock = new GalaxyProximityPolicy();
        GalaxyProximityPolicy unlock = new GalaxyProximityPolicy();
        var earlier = new GalaxyUnlockProfiles.Choice("公司", -78, List.of());
        for (long at = 0; at <= 12_000; at += 1_000) {
            int rssi = at <= 8_000 ? -90 : -77;
            lock.receive(rssi, at, at);
            unlock.receive(rssi, at, at, earlier);
        }
        assertEquals(ControlDirection.UNLOCK, unlock.pending(12_000).direction());
        assertEquals(GalaxyProximityPolicy.Visit.AWAY, lock.visit());
        assertNull(lock.pending(12_000));
        samples(lock, -90, 13_000, 14_000, 15_000, 16_000, 17_000, 18_000, 19_000);
        assertNull(lock.pending(19_000));
    }

    @Test public void coldStartNearLockedCarNeverTriggersUnlockWithoutLeaving() {
        GalaxyProximityPolicy policy = new GalaxyProximityPolicy();
        samples(policy, -70, 0, 500, 1_000, 2_000, 3_000, 4_000);
        assertEquals(GalaxyProximityPolicy.Visit.NEAR, policy.visit());
        assertFalse(policy.tryRelockRecovery(true, 5_000L, 1_000L, 4_500L));
        assertNull(policy.pending(4_500L));
    }

    @Test public void relockRecoveryRequiresPriorUnlockNewerLockAndFreshFarReturn() {
        GalaxyProximityPolicy policy = new GalaxyProximityPolicy();
        samples(policy, -90, 0, 1_000, 2_000, 3_000, 4_000, 5_000, 6_000, 7_000, 8_000);
        samples(policy, -70, 9_000, 10_000, 11_000, 12_000);
        assertEquals(ControlDirection.UNLOCK, policy.pending(12_000).direction());
        policy.markUnlocked();
        policy.consume();
        samples(policy, -70, 13_000, 14_000, 15_000);
        // Lock reading older than unlock cannot trigger recovery.
        assertFalse(policy.tryRelockRecovery(true, 11_000L, 12_000L, 15_500L));
        // Newer confirmed LOCKED resets to WAITING (not directly AWAY), requiring far + return.
        assertTrue(policy.tryRelockRecovery(true, 15_000L, 12_000L, 15_500L));
        assertEquals(GalaxyProximityPolicy.Visit.WAITING, policy.visit());
        samples(policy, -70, 16_000, 17_000, 18_000);
        assertNull(policy.pending(18_000));
        // Leaving to FAR transitions NEAR -> LEFT (24s) -> AWAY (32s), then returning triggers the second UNLOCK.
        for (long at = 19_000; at <= 32_000; at += 1_000) policy.receive(-90, at, at);
        assertEquals(GalaxyProximityPolicy.Visit.AWAY, policy.visit());
        samples(policy, -70, 33_000, 34_000, 35_000, 36_000);
        assertEquals(ControlDirection.UNLOCK, policy.pending(36_000).direction());
    }

    @Test public void resilientTuningAppliesHysteresisAndGapRetentionForLock() {
        GalaxyProximityPolicy policy = new GalaxyProximityPolicy(GalaxyProximityPolicy.Tuning.VEHICLE_RESILIENT);
        samples(policy, -70, 0, 500, 1_000, 2_000);
        assertEquals(GalaxyProximityPolicy.Band.NEAR, policy.signalBand());
        assertEquals(GalaxyProximityPolicy.Visit.NEAR, policy.visit());
        // Within 4 dB exit hysteresis keeps NEAR stable despite brief multipath fade.
        samples(policy, -78, 2_500, 3_000, 3_500);
        assertEquals(GalaxyProximityPolicy.Band.NEAR, policy.signalBand());
        // A 7s radio gap (> 5s sampleAgeMs, <= 20s gapRetainMs) preserves Visit.NEAR and lastNearAt for departure lock.
        samples(policy, -88, 10_500, 11_000, 11_500, 13_500);
        assertEquals(GalaxyProximityPolicy.Visit.LEFT, policy.visit());
        assertEquals(ControlDirection.LOCK, policy.pending(13_500).direction());
    }

    @Test public void resilientAwayVisitSurvivesScanGapAndAwaitingLockHandlesBounce() {
        GalaxyProximityPolicy unlockPolicy = new GalaxyProximityPolicy(GalaxyProximityPolicy.Tuning.VEHICLE_RESILIENT);
        for (long at = 0; at <= 5_000; at += 1_000) unlockPolicy.receive(-90, at, at);
        assertEquals(GalaxyProximityPolicy.Visit.AWAY, unlockPolicy.visit());
        // 7s scan gap preserves Visit.AWAY so walking up still unlocks.
        samples(unlockPolicy, -70, 12_000, 12_500, 13_000, 14_000);
        assertEquals(ControlDirection.UNLOCK, unlockPolicy.pending(14_000).direction());
        assertNull(unlockPolicy.pending(36_000));
        assertEquals(GalaxyProximityPolicy.Visit.WAITING, unlockPolicy.visit());

        GalaxyProximityPolicy lockPolicy = new GalaxyProximityPolicy(GalaxyProximityPolicy.Tuning.VEHICLE_RESILIENT);
        samples(lockPolicy, -70, 0, 500, 1_000, 2_000);
        samples(lockPolicy, -90, 5_500, 6_000, 6_500, 7_500, 8_500);
        var lockProposal = lockPolicy.pending(8_500);
        assertEquals(ControlDirection.LOCK, lockProposal.direction());
        lockPolicy.waitForLock(lockProposal);
        samples(lockPolicy, -80, 9_500, 10_000, 10_500);
        assertTrue(lockPolicy.recheckingRange(lockProposal));
        assertNull(lockPolicy.pending(10_500));
        samples(lockPolicy, -90, 11_500, 12_500, 13_500, 15_000);
        assertEquals(lockProposal, lockPolicy.pending(15_000));
        assertNull(lockPolicy.pending(26_000));
    }

    @Test public void vehicleTuningRetainsNearAcrossAnEightDbDipAndAwayAcrossTwelveSeconds() {
        var policy = new GalaxyProximityPolicy(GalaxyProximityPolicy.Tuning.VEHICLE_TUNED);
        samples(policy, -70, 0, 500, 1_000, 1_500);
        samples(policy, -78, 2_000);
        assertEquals(GalaxyProximityPolicy.Visit.NEAR, policy.visit());
        assertNull(policy.pending(2_000));

        var away = new GalaxyProximityPolicy(GalaxyProximityPolicy.Tuning.VEHICLE_TUNED);
        for (long at = 0L; at <= 8_000L; at += 500L) away.receive(-92, at, at);
        assertEquals(GalaxyProximityPolicy.Visit.AWAY, away.visit());
        samples(away, -67, 20_000, 20_500);
        assertNull(away.pending(20_500));
        samples(away, -67, 21_000);
        assertEquals(ControlDirection.UNLOCK, away.pending(21_000).direction());
        assertEquals(1L, away.retainedGaps());
    }

    private static void samples(GalaxyProximityPolicy policy, int rssi, long... times) {
        for (long at : times) policy.receive(rssi, at, at);
    }
}
