package com.otrong.carcontrol.phone;

import org.junit.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.Assert.*;

public class LateConnectionApproachTest {
    private static final String BOUND = "bound";
    private static final GalaxyUnlockProfiles.Choice PLAN = GalaxyUnlockProfiles.fallback(-75);

    @Test public void sameEngineCanRecoverAfterAllIntermediateBroadcastsWereMissed() {
        var engine = new CarProximityEngine();
        scanFar(engine, engine, PLAN);
        engine.resetDistanceEvidence();
        assertLateUnlockOnce(engine, PLAN);
    }

    @Test public void connectedEngineCanRetainConfirmedFarAcrossABroadcastGap() {
        var engine = new CarProximityEngine();
        var radio = new CarProximityEngine();
        scanFar(engine, radio, PLAN);
        engine.markOfficialWakeChosen(12_000);
        recordBroadcast(engine, radio, PLAN, -81, 13_500);
        assertLateUnlockOnce(engine, PLAN);
    }

    @Test public void anEligibleStandardUnlockKeepsItsOwnPath() {
        var engine = new CarProximityEngine();
        scanFar(engine, engine, PLAN);
        engine.changeSampleSource();
        connect(engine, PLAN, BOUND, 11_000);
        var proposal = engine.nextProposal(13_000);
        assertNotNull(proposal);
        assertEquals(GalaxyProximityPolicy.ProposalSource.STANDARD, proposal.source());
    }

    @Test public void officialWakeStillAllowsTheLateUnlockInsteadOfABlockedStandardUnlock() {
        var engine = new CarProximityEngine();
        scanFar(engine, engine, PLAN);
        engine.markOfficialWakeChosen(10_000);
        engine.changeSampleSource();
        connect(engine, PLAN, BOUND, 11_000);
        var proposal = engine.nextProposal(13_000);
        assertNotNull(proposal);
        assertTrue(proposal.lateConnection());
        assertFalse(engine.blocksUnlockProposal(proposal));
    }

    @Test public void verifiedHandoffCanFinishNearDwellAfterTheBroadcastDeadline() {
        var engine = new CarProximityEngine();
        scanApproach(engine, engine, PLAN);
        engine.resetDistanceEvidence();
        // Last confirmed far at 9s. The first verified sample is still fresh at 20.5s.
        connect(engine, PLAN, BOUND, 20_500);
        var proposal = engine.nextProposal(22_500);
        assertNotNull(proposal);
        assertTrue(proposal.lateConnection());
        assertEquals(21_500, proposal.at());
    }

    @Test public void aNewerBroadcastDoesNotRefreshTheFarDeadline() {
        var engine = new CarProximityEngine();
        scanFar(engine, engine, PLAN);
        recordBroadcast(engine, engine, PLAN, -81, 20_500);
        engine.resetDistanceEvidence();
        connect(engine, PLAN, BOUND, 21_500);
        assertNull(engine.nextProposal(23_500));
        assertTrue(BluetoothKeyDisplay.distanceStatus(engine, 23_500, false, true)
                .contains("连接前的远场记录已过期"));
    }

    @Test public void interruptedConnectionCannotReuseTheVerifiedHandoff() {
        var engine = new CarProximityEngine();
        scanApproach(engine, engine, PLAN);
        engine.resetDistanceEvidence();
        recordConnected(engine, PLAN, BOUND, 20_500, -66);
        engine.changeSampleSource();
        connect(engine, PLAN, BOUND, 21_000);
        assertNull(engine.nextProposal(23_000));
        assertTrue(BluetoothKeyDisplay.distanceStatus(engine, 23_000, false, true)
                .contains("连接态测距中断"));
    }

    @Test public void slowNearConfirmationEndsEvenWhileTheConnectionRemainsFresh() {
        var engine = new CarProximityEngine();
        scanApproach(engine, engine, PLAN);
        engine.resetDistanceEvidence();
        for (long at = 20_500; at <= 23_500; at += 500) recordConnected(engine, PLAN, BOUND, at, -80);
        connect(engine, PLAN, BOUND, 24_000);
        assertNull(engine.nextProposal(26_000));
        assertTrue(BluetoothKeyDisplay.distanceStatus(engine, 26_000, false, true)
                .contains("连接后确认近场超时"));
    }

    @Test public void lockReadbackTimeoutRemainsVisibleAfterTheProposalExpires() {
        var engine = new CarProximityEngine();
        scanApproach(engine, new CarProximityEngine(), PLAN);
        connect(engine, PLAN, BOUND, 14_000);
        var proposal = engine.nextProposal(16_000);
        assertNotNull(proposal);
        engine.observeProposal(proposal, 16_000);
        engine.setWaitingReason("等待官方卡片返回新鲜车况");
        engine.markWaitingForLockReadback();
        for (long at = 16_500; at <= 29_000; at += 500) recordConnected(engine, PLAN, BOUND, at, -66);
        var next = engine.nextProposal(29_000);
        assertNull(next);
        engine.observeProposal(next, 29_000);
        assertTrue(BluetoothKeyDisplay.distanceStatus(engine, 29_000, false, true)
                .contains("等待官方锁态回传超时"));
        engine.resetRanging(30_000);
        assertEquals("", engine.unlockEndReason());
    }

    @Test public void strongConnectedReadingsStillNeedConfirmedFar() {
        var engine = new CarProximityEngine();
        for (long at = 0; at <= 1_000; at += 500) recordBroadcast(engine, engine, PLAN, -97, at);
        engine.resetDistanceEvidence();
        connect(engine, PLAN, BOUND, 14_000);
        assertNull(engine.nextProposal(16_000));
        assertTrue(BluetoothKeyDisplay.distanceStatus(engine, 16_000, false, true)
                .contains("缺少已确认的远场记录"));
    }

    @Test public void ignoresExpiredApproachesDifferentAddressesAndNewPlans() {
        var engine = new CarProximityEngine();
        scanApproach(engine, new CarProximityEngine(), PLAN);
        connect(engine, PLAN, BOUND, 24_000);
        assertNull(engine.nextProposal(26_000));

        engine = new CarProximityEngine();
        scanApproach(engine, new CarProximityEngine(), PLAN);
        connect(engine, PLAN, "another", 14_000);
        assertNull(engine.nextProposal(16_000));

        engine = new CarProximityEngine();
        scanApproach(engine, new CarProximityEngine(), PLAN);
        var newPlan = new GalaxyUnlockProfiles.Choice("其他地点", -75, List.of(), false, "other",
                false, false);
        connect(engine, newPlan, BOUND, 14_000);
        assertNull(engine.nextProposal(16_000));
    }

    @Test public void manualInterventionClearsThePendingLateUnlock() {
        var engine = new CarProximityEngine();
        scanApproach(engine, new CarProximityEngine(), PLAN);
        connect(engine, PLAN, BOUND, 14_000);
        var pending = engine.nextProposal(16_000);
        assertNotNull(pending);
        assertTrue(pending.lateConnection());
        engine.suppressPocketVisit(16_000);
        assertNull(engine.nextProposal(16_000));
    }

    private static void assertLateUnlockOnce(CarProximityEngine engine, GalaxyUnlockProfiles.Choice choice) {
        connect(engine, choice, BOUND, 14_000);
        var proposal = engine.nextProposal(16_000);
        assertNotNull(proposal);
        assertTrue(proposal.lateConnection());
        assertFalse(engine.blocksUnlockProposal(proposal));
        assertEquals(98_000 + proposal.at(), proposal.minimumLockObservedAt(114_000, 16_000));
        assertTrue(engine.isProposalValid(ControlDirection.UNLOCK, -1, 16_000, proposal, LocalDateTime.now()));
        engine.observeProposal(proposal, 16_000);
        assertTrue(BluetoothKeyDisplay.distanceStatus(engine, 16_000, false, true).contains("正在核对锁态"));
        engine.consumeProposal(proposal);
        connect(engine, choice, BOUND, 16_500);
        assertNull(engine.nextProposal(18_500));
        long rangingRevision = engine.rangingRevision();
        engine.markUnlocked();
        assertEquals(rangingRevision, engine.rangingRevision());
        assertTrue(BluetoothKeyDisplay.distanceStatus(engine, 18_500, false, true).contains("已发出解锁请求"));
        engine.changeSampleSource();
        assertNotEquals(rangingRevision, engine.rangingRevision());
    }

    @Test public void resilientEngineSupportsExtendedWalkUpAndGpsFallbackConvergence() {
        var engine = new CarProximityEngine(GalaxyProximityPolicy.Tuning.VEHICLE_RESILIENT);
        var radio = new CarProximityEngine(GalaxyProximityPolicy.Tuning.VEHICLE_RESILIENT);
        for (long at = 0; at <= 5_000; at += 1_000) recordBroadcast(engine, radio, PLAN, -94, at);
        for (long at = 7_000; at <= 19_000; at += 2_000) recordBroadcast(engine, radio, PLAN, -81, at);
        var namedPlan = new GalaxyUnlockProfiles.Choice("地库", -75, List.of(), false, "garage",
                false, false);
        for (long at = 20_000; at <= 22_000; at += 500) {
            recordConnected(engine, namedPlan, BOUND, at, -66);
        }
        var proposal = engine.nextProposal(22_000);
        assertNotNull(proposal);
        assertTrue(proposal.lateConnection());
    }

    private static void scanApproach(CarProximityEngine engine, CarProximityEngine radio, GalaxyUnlockProfiles.Choice choice) {
        scanFar(engine, radio, choice);
        for (long at = 9_500; at <= 11_500; at += 500) recordBroadcast(engine, radio, choice, -81, at);
    }

    private static void scanFar(CarProximityEngine engine, CarProximityEngine radio, GalaxyUnlockProfiles.Choice choice) {
        for (long at = 0; at <= 9_000; at += 500) recordBroadcast(engine, radio, choice, -96, at);
    }

    private static void recordBroadcast(CarProximityEngine engine, CarProximityEngine radio, GalaxyUnlockProfiles.Choice choice,
                                        int rssi, long at) {
        var sample = new CarTransport.Sample(BOUND, rssi, at, at, "broadcast");
        assertTrue(radio.recordSample(sample, false, true, () -> choice));
        engine.recordLateConnectionBroadcast(radio, sample, choice);
    }

    private static void connect(CarProximityEngine engine, GalaxyUnlockProfiles.Choice choice, String address, long start) {
        for (long at = start; at <= start + 2_000; at += 500) {
            recordConnected(engine, choice, address, at, -66);
        }
    }

    private static void recordConnected(CarProximityEngine engine, GalaxyUnlockProfiles.Choice choice,
                                        String address, long at, int rssi) {
        var sample = new CarTransport.Sample(address, rssi, at, at, "connection");
        assertTrue(engine.recordSample(sample, false, true, true, () -> choice));
        engine.offerLateConnectionUnlock(sample, choice, () -> true);
    }
}
