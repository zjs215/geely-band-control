package com.otrong.carcontrol.phone;

import org.junit.Test;

import static com.otrong.carcontrol.phone.VehicleBeaconVerifier.Verdict.*;
import static org.junit.Assert.assertEquals;

public final class VehicleBeaconVerifierTest {
    private static final String OWN_NAME = "GeelyVehicle1A2";
    private static final String BOUND = "bound";
    private static final String NEW = "new";

    @Test public void supportedManufacturersRequireTheBoundTailAndAgreeWithTheVehicleName() {
        var verifier = new VehicleBeaconVerifier();
        byte[] mine = payload('A', '2');
        byte[] neighbor = payload('B', '6');
        assertEquals(MATCHED, verifier.verifyGalaxy(BOUND, 1L, OWN_NAME, OWN_NAME, true, mine, null, null));
        assertEquals(MATCHED, verifier.verifyGalaxy(BOUND, 2L, OWN_NAME, null, true, null, mine, null));
        assertEquals(MATCHED, verifier.verifyGalaxy(NEW, 3L, OWN_NAME, "geelyvehicle1a2", false, null, null, mine));
        assertEquals(OTHER_VEHICLE, verifier.verifyGalaxy(NEW, 4L, OWN_NAME, OWN_NAME, false, neighbor, null, null));
        assertEquals(OTHER_VEHICLE, verifier.verifyGalaxy(NEW, 5L, OWN_NAME, "GeelyVehicle2A2", false, mine, null, null));
        assertEquals(OTHER_VEHICLE, verifier.verifyGalaxy(BOUND, 6L, OWN_NAME, OWN_NAME, true, mine, neighbor, null));
        assertEquals(REJECTED, verifier.verifyGalaxy(NEW, 7L, OWN_NAME, null, false, mine));
    }

    @Test public void bareServiceAndMalformedFramesCannotRangeAndGenericNameOnlyHints() {
        var verifier = new VehicleBeaconVerifier();
        assertEquals(REJECTED, verifier.verifyGalaxy(BOUND, 1L, OWN_NAME, null, true, null, null, null));
        assertEquals(REJECTED, verifier.verifyGalaxy(BOUND, 2L, OWN_NAME, OWN_NAME, true, new byte[]{6, 1, 0, 0, 'A'}));
        assertEquals(REJECTED, verifier.verifyGalaxy(BOUND, 3L, OWN_NAME, OWN_NAME, true, new byte[]{6, 0, 0, 0, 'A', '2'}));
        assertEquals(DISCOVERY_HINT, verifier.verifyGalaxy(BOUND, 4L, OWN_NAME, "Geely_Auto", true, null, null, null));
        assertEquals(DISCOVERY_HINT, verifier.verifyGalaxy(NEW, 5L, OWN_NAME, "GeelyAuto", false, payload('A', '2')));
    }

    @Test public void timestampsAreMonotonicPerAddressAtNanosecondPrecision() {
        var verifier = new VehicleBeaconVerifier();
        var mine = payload('A', '2');
        assertEquals(MATCHED, verifier.verifyGalaxy(BOUND, 1_500_001L, OWN_NAME, OWN_NAME, true, mine));
        assertEquals(CACHED, verifier.verifyGalaxy(BOUND, 1_500_001L, OWN_NAME, OWN_NAME, true, mine));
        assertEquals(CACHED, verifier.verifyGalaxy(BOUND, 1_500_000L, OWN_NAME, OWN_NAME, true, mine));
        assertEquals(MATCHED, verifier.verifyGalaxy(BOUND, 1_500_002L, OWN_NAME, OWN_NAME, true, mine));
        assertEquals(MATCHED, verifier.verifyGalaxy(NEW, 1_500_001L, OWN_NAME, OWN_NAME, false, mine));
    }

    private static byte[] payload(char first, char second) {
        return new byte[]{6, 1, 0, 0, (byte) first, (byte) second};
    }
}
