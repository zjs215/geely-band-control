package com.otrong.carcontrol.phone;

import org.junit.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.Assert.*;

public class ReconnectVisitTest {
    private static final GalaxyUnlockProfiles.Choice PLAN = GalaxyUnlockProfiles.fallback(-70);
    private static final GalaxyProximityPolicy.Tuning LYNK =
            new GalaxyProximityPolicy.Tuning(
                    4_000, 3_000, 1_000, 2_500, 6_000, 3_500, 12_000, 3, -85, 0, 0, 0, 12_000, false);

    @Test public void ninetyTwoSecondsOfflineThenVerifiedRotationStartsOneFreshUnlockRequest() {
        for (var tuning : List.of(GalaxyProximityPolicy.Tuning.VEHICLE_TUNED, LYNK)) {
            var rig = new Visit(tuning);
            rig.depart();
            rig.offline(92_000);
            rig.rotate("original", "returned", tuning == LYNK);
            rig.reconnect();
            long first = rig.now + 500;
            rig.connected(-66, 2, true);
            assertNull(rig.proposal());
            rig.connected(-66, 1, true);
            var request = rig.proposal();
            assertNotNull(request);
            assertTrue(request.reconnectedReturn());
            assertTrue(request.lateConnection());
            assertEquals(ControlDirection.UNLOCK, request.direction());
            assertEquals(rig.now, request.at());
            assertEquals(100_000L + first, request.minimumLockObservedAt(100_000L + rig.now, rig.now));
            assertTrue(rig.engine.isProposalValid(ControlDirection.UNLOCK, 2, rig.now, request, LocalDateTime.now()));
            rig.engine.consumeProposal(request);
            rig.engine.markUnlocked();
            rig.connected(-62, 5, true);
            assertNull(rig.proposal());
            rig.offline(92_000);
            rig.reconnect();
            rig.connected(-62, 5, true);
            assertNull(rig.proposal());
        }
    }

    @Test public void unverifiedReturnAndPassiveNearCannotAuthorizeUnlock() {
        var rig = new Visit(GalaxyProximityPolicy.Tuning.DEFAULT);
        rig.depart();
        rig.offline(92_000);
        rig.rotate("original", "returned", false);
        rig.reconnect();
        rig.broadcast(-65, 4);
        assertNull(rig.proposal());
        rig.engine.changeSampleSource();
        rig.connected(-65, 4, false);
        assertNull(rig.proposal());
        assertTrue(BluetoothKeyDisplay.distanceStatus(rig.engine, rig.now, true, true).contains("等待核对本车钥匙"));
        rig.connected(-65, 2, true);
        assertNull(rig.proposal());
        rig.connected(-65, 1, true);
        var request = rig.proposal();
        assertNotNull(request);
        assertTrue(request.reconnectedReturn());
    }

    @Test public void farVisitSurvivesRadioSilenceAndNormalEncryptionShutdownInEitherOrder() {
        for (boolean shutdownFirst : List.of(false, true)) {
            var rig = new Visit(GalaxyProximityPolicy.Tuning.VEHICLE_TUNED);
            rig.depart();
            rig.now += 17 * 60_000L;
            assertNull(rig.proposal());
            if (shutdownFirst) rig.engine.resetRangingWindow(rig.now);
            rig.offline(92_000);
            if (!shutdownFirst) rig.engine.resetRangingWindow(rig.now);
            rig.rotate("original", "returned", false);
            rig.reconnect();
            rig.connected(-66, 4, true);
            assertTrue(rig.proposal().reconnectedReturn());
        }
    }

    @Test public void energyOrSourceLossAloneCannotStandInForDisconnect() {
        var rig = new Visit(GalaxyProximityPolicy.Tuning.DEFAULT);
        rig.depart();
        rig.engine.resetRangingWindow(rig.now);
        rig.now += 92_000;
        rig.engine.changeSampleSource();
        assertNull(rig.engine.returnForAddressChange("original", "new", true));
        rig.connected(-66, 5, true);
        assertNull(rig.proposal());
    }

    @Test public void unverifiedConnectionCannotExtendTheConfirmationDeadline() {
        var late = new Visit(GalaxyProximityPolicy.Tuning.DEFAULT);
        late.depart();
        late.offline(92_000);
        late.reconnect();
        late.connected(-60, 26, false);
        late.connected(-60, 5, true);
        assertNull(late.proposal());
    }

    @Test public void twoFourSecondGapsResetSamplesButRetainDeparture() {
        var rig = new Visit(GalaxyProximityPolicy.Tuning.VEHICLE_TUNED);
        rig.depart();
        rig.offline(92_000);
        rig.reconnect();
        rig.connected(-66, 2, true);
        rig.now += 3_500L;
        rig.connected(-66, 2, true);
        rig.now += 3_500L;
        rig.connected(-66, 2, true);
        assertNull(rig.proposal());
        rig.connected(-66, 1, true);
        assertTrue(rig.proposal().reconnectedReturn());
    }

    @Test public void thirdLinkInterruptionEndsTheReturn() {
        var rig = new Visit(GalaxyProximityPolicy.Tuning.VEHICLE_TUNED);
        rig.depart();
        rig.offline(92_000);
        rig.reconnect();
        for (int i = 0; i < 3; i++) {
            rig.connected(-66, 1, true);
            rig.offline(500);
            rig.reconnect();
        }
        rig.connected(-66, 4, true);
        assertNull(rig.proposal());
    }

    @Test public void requiresARealDepartureInTheSameSessionAndSelection() {
        var cold = new Visit(GalaxyProximityPolicy.Tuning.DEFAULT);
        cold.connected(-66, 10, true);
        cold.offline(92_000);
        cold.reconnect();
        cold.connected(-66, 6, true);
        assertNull(cold.proposal());

        var changed = new Visit(GalaxyProximityPolicy.Tuning.DEFAULT);
        changed.depart();
        changed.offline(92_000);
        changed.engine.syncUnlockSelection(8);
        changed.reconnect();
        changed.connected(-66, 6, true);
        assertNull(changed.proposal());

        var manual = new Visit(GalaxyProximityPolicy.Tuning.DEFAULT);
        manual.depart();
        manual.offline(92_000);
        manual.engine.suppressPocketVisit(manual.now);
        manual.reconnect();
        manual.connected(-66, 6, true);
        assertNull(manual.proposal());
    }

    @Test public void eachRotationNeedsVerificationAndLongDepartureSurvivesThreeRotations() {
        var rig = new Visit(GalaxyProximityPolicy.Tuning.DEFAULT);
        rig.depart();
        rig.offline(92_000);
        assertNull(rig.engine.returnForAddressChange("other", "returned", true));
        assertNull(rig.engine.returnForAddressChange("original", "returned", false));
        rig.rotate("original", "returned", false);
        rig.rotate("returned", "third", false);
        rig.rotate("third", "fourth", true);
        rig.reconnect();
        rig.connected(-66, 6, true);
        assertTrue(rig.proposal().reconnectedReturn());
    }

    @Test public void rotationCountIsBoundedAcrossEngineResets() {
        var rig = new Visit(GalaxyProximityPolicy.Tuning.DEFAULT);
        rig.depart();
        rig.offline(92_000);
        for (int i = 0; i < ReconnectVisit.MAX_ADDRESS_ROTATIONS; i++) {
            rig.rotate(rig.address, "vehicle-" + i, true);
        }
        assertNull(rig.engine.returnForAddressChange(rig.address, "another", true));
    }

    @Test public void staleLockReadbackTimesOutAndCannotBeRevivedByALaterPush() {
        var rig = new Visit(GalaxyProximityPolicy.Tuning.DEFAULT);
        rig.depart();
        rig.offline(92_000);
        rig.reconnect();
        rig.connected(-66, 4, true);
        var request = rig.proposal();
        assertNotNull(request);
        assertTrue(request.reconnectedReturn());
        rig.engine.observeProposal(request, rig.now);
        rig.engine.setWaitingReason("已确认靠近，等待官方锁态");
        rig.engine.markWaitingForLockReadback();
        assertTrue(BluetoothKeyDisplay.distanceStatus(rig.engine, rig.now, true, true).contains("等待官方锁态"));
        rig.connected(-66, 25, true);
        assertNull(rig.proposal());
        assertTrue(rig.engine.observeProposal(null, rig.now).contains("等待官方锁态回传超时"));
        assertFalse(rig.engine.isProposalValid(ControlDirection.UNLOCK, 1, rig.now, request, LocalDateTime.now()));
    }

    @Test public void newSourceCannotTurnPendingReturnIntoAnOrdinaryUnlock() {
        var rig = new Visit(GalaxyProximityPolicy.Tuning.DEFAULT);
        rig.depart();
        rig.offline(92_000);
        rig.reconnect();
        rig.connected(-66, 4, true);
        assertTrue(rig.proposal().reconnectedReturn());
        rig.engine.changeSampleSource();
        rig.broadcast(-62, 6);
        assertNull(rig.proposal());
    }

    private static final class Visit {
        final GalaxyProximityPolicy.Tuning tuning;
        CarProximityEngine engine;
        long now = 1_000;
        String address = "original";

        Visit(GalaxyProximityPolicy.Tuning tuning) {
            this.tuning = tuning;
            engine = new CarProximityEngine(tuning);
            engine.syncSettings(1, now);
            engine.syncUnlockSelection(7);
            engine.setAclConnected(true, now);
        }

        void depart() {
            connected(-90, 22, true);
            assertEquals(GalaxyProximityPolicy.Visit.AWAY, engine.activePolicy(ControlDirection.UNLOCK).visit());
        }

        void offline(long gap) {
            engine.setAclConnected(false, now);
            engine.resetRangingAfterDisconnect(now);
            now += gap;
        }

        void rotate(String old, String next, boolean restart) {
            var visit = engine.returnForAddressChange(old, next, true);
            assertNotNull(visit);
            if (restart) {
                engine = new CarProximityEngine(tuning);
                engine.syncSettings(2, now);
                engine.syncUnlockSelection(7);
            } else {
                engine.resetRangingForAddressChange(2, now);
            }
            engine.restoreDisconnectedVisit(visit);
            address = next;
        }

        void reconnect() {
            engine.setAclConnected(true, now);
            engine.resetDistanceEvidence();
        }

        void connected(int rssi, int count, boolean reviewed) {
            for (int i = 0; i < count; i++) {
                var sample = range("connection", rssi, true);
                engine.offerLateConnectionUnlock(sample, PLAN, () -> reviewed);
            }
        }

        void broadcast(int rssi, int count) {
            for (int i = 0; i < count; i++) {
                var sample = range("broadcast", rssi, false);
                engine.recordLateConnectionBroadcast(engine, sample, PLAN);
            }
        }

        private CarTransport.Sample range(String source, int rssi, boolean connected) {
            now += 500;
            var sample = new CarTransport.Sample(address, rssi, now, now, source);
            assertTrue(engine.recordSample(sample, true, true, connected, () -> PLAN));
            return sample;
        }

        GalaxyProximityPolicy.Proposal proposal() { return engine.nextProposal(now); }
    }
}
