package com.otrong.carcontrol.phone;

import org.junit.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class GalaxyKeyPeerTest {
    private static final String CAR = "02:00:00:00:12:" + "AB";
    private static final String OTHER_CAR = "02:00:00:00:12:" + "CD";
    private static final String BAND = "02:00:00:00:12:" + "EF";

    @Test public void recognizesOneVehicleAlongsideWearable() {
        GalaxyKeyPeer car = new GalaxyKeyPeer(CAR, "GeelyAuto", true);
        GalaxyKeyPeer band = new GalaxyKeyPeer(BAND, "Mi Band", true);
        assertEquals(List.of(car), GalaxyKeyPeer.vehicleCandidates(List.of(band, car)));
    }

    @Test public void mergesTheSameVehicleFromBothGattProfiles() {
        GalaxyKeyPeer car = new GalaxyKeyPeer(CAR, "Geely_Auto", true);
        GalaxyKeyPeer duplicate = new GalaxyKeyPeer(CAR.toLowerCase(Locale.ROOT), " geely_auto ", true);
        assertEquals(List.of(car), GalaxyKeyPeer.vehicleCandidates(List.of(car, duplicate)));
    }

    @Test public void retainsSeparateVehiclesForAmbiguityCheck() {
        GalaxyKeyPeer car = new GalaxyKeyPeer(CAR, "GeelyAuto", true);
        GalaxyKeyPeer other = new GalaxyKeyPeer(OTHER_CAR, "GeelyVehicleA23", true);
        assertEquals(List.of(car, other), GalaxyKeyPeer.vehicleCandidates(List.of(car, other)));
    }

    @Test public void rejectsUnnamedUnrecognizedAndNonLePeersForBinding() {
        assertTrue(GalaxyKeyPeer.vehicleCandidates(List.of(
                new GalaxyKeyPeer(CAR, null, true),
                new GalaxyKeyPeer(OTHER_CAR, "GeelyAuto accessory", true),
                new GalaxyKeyPeer(BAND, "GeelyVehicleA23", false))).isEmpty());
    }

    @Test public void prefersAFullVehicleNameButRejectsConflictingNamesOnTheSameAddress() {
        GalaxyKeyPeer common = new GalaxyKeyPeer(CAR, "GeelyAuto", true);
        GalaxyKeyPeer named = new GalaxyKeyPeer(CAR, "GeelyVehicleA23", true);
        GalaxyKeyPeer conflicting = new GalaxyKeyPeer(CAR, "GeelyVehicleB23", true);
        assertEquals(List.of(named), GalaxyKeyPeer.vehicleCandidates(List.of(common, named)));
        assertEquals(List.of(named, conflicting), GalaxyKeyPeer.vehicleCandidates(List.of(named, conflicting)));
    }

    @Test public void rotationNeedsPreviousConfirmationOrExactIndependentEvidence() {
        String name = "GeelyVehicleA23";
        GalaxyKeyPeer next = new GalaxyKeyPeer(OTHER_CAR, name, true);
        GalaxyKeyAddresses legacy = new GalaxyKeyAddresses(CAR, "");
        assertFalse(legacy.canRestore(next, name, false));
        assertTrue(legacy.canRestore(next, name, true));
        assertFalse(legacy.canRestore(next, "GeelyVehicleB23", true));
        assertFalse(legacy.canRestore(next, "GeelyAuto", true));
        assertFalse(legacy.canRestore(new GalaxyKeyPeer(OTHER_CAR, "GeelyAuto", true), "GeelyAuto", true));
        GalaxyKeyAddresses confirmed = new GalaxyKeyAddresses(OTHER_CAR, legacy.encode());
        assertTrue(confirmed.canRestore(new GalaxyKeyPeer(CAR, name, true), name, false));
        assertFalse(confirmed.canRestore(new GalaxyKeyPeer(CAR, "GeelyVehicleX23", true), name, false));
    }

    @Test public void confirmedAddressHistoryIsDeduplicatedAndBounded() {
        String saved = "invalid," + CAR.toLowerCase(Locale.ROOT) + "," + OTHER_CAR + "," + BAND
                + ",02:00:00:00:12:01,02:00:00:00:12:02";
        GalaxyKeyAddresses history = new GalaxyKeyAddresses(CAR, saved);
        assertEquals(String.join(",", CAR, OTHER_CAR, BAND, "02:00:00:00:12:01"), history.encode());
    }

    @Test public void onlyTheUnambiguousOriginalAddressMigratesAsReviewedForLongReturns() {
        var original = new GalaxyKeyAddresses(CAR, "");
        assertTrue(GalaxyKeyAddresses.reviewedForReturn(CAR, original, null).contains(CAR));
        var rotated = new GalaxyKeyAddresses(OTHER_CAR, original.encode());
        assertEquals("", GalaxyKeyAddresses.reviewedForReturn(OTHER_CAR, rotated, null).encode());
        var reviewed = GalaxyKeyAddresses.reviewedForReturn(OTHER_CAR, rotated, CAR);
        assertTrue(reviewed.contains(CAR));
        assertFalse(reviewed.contains(OTHER_CAR));
        assertEquals("", GalaxyKeyAddresses.reviewedForReturn(CAR, original, "").encode());
    }

    @Test public void nameBasedRotationRequiresAnExactThreeCharacterSuffixOnALePeer() {
        GalaxyKeyPeer named = new GalaxyKeyPeer(CAR, " GeelyVehicle948 ", true);
        assertTrue(named.matchesFullVehicleName("geelyvehicle948"));
        assertFalse(named.matchesFullVehicleName("GeelyVehicle849"));
        assertFalse(new GalaxyKeyPeer(CAR, "GeelyVehicle48", true).matchesFullVehicleName("GeelyVehicle48"));
        assertFalse(new GalaxyKeyPeer(CAR, "GeelyAuto", true).matchesFullVehicleName("GeelyAuto"));
        assertFalse(new GalaxyKeyPeer(CAR, "GeelyVehicle948", false).matchesFullVehicleName("GeelyVehicle948"));
    }

    @Test public void acceptsGattTypesExceptClassicOnly() {
        assertTrue(CarKeyConnections.isGattCompatibleType(android.bluetooth.BluetoothDevice.DEVICE_TYPE_LE));
        assertTrue(CarKeyConnections.isGattCompatibleType(android.bluetooth.BluetoothDevice.DEVICE_TYPE_UNKNOWN));
        assertTrue(CarKeyConnections.isGattCompatibleType(android.bluetooth.BluetoothDevice.DEVICE_TYPE_DUAL));
        assertFalse(CarKeyConnections.isGattCompatibleType(android.bluetooth.BluetoothDevice.DEVICE_TYPE_CLASSIC));
    }

    @Test public void promotesConnectedUnnamedOrGenericPeerMatchingAdvertisedVehicleName() {
        String rotated = "64:F8:E7:55:F4:6D";
        String savedName = "GeelyVehicle464";

        // Case 1: unbonded peer appears in GATT snapshot without a cached OS name.
        var unnamedSnapshot = new CarKeyConnections(CarKeyConnections.State.READY,
                List.of(new GalaxyKeyPeer(rotated, null, true)));
        var promotedFromSnapshot = GalaxyProximity.resolveConnectedAdvertisedPeer(
                unnamedSnapshot, null, CAR, savedName, rotated, addr -> false);
        assertEquals(new GalaxyKeyPeer(rotated, savedName, true), promotedFromSnapshot);

        // Case 2: GATT snapshot omits peer, but connection state reports the rotated address connected.
        var emptySnapshot = new CarKeyConnections(CarKeyConnections.State.NO_GATT_CONNECTION);
        var promotedFromState = GalaxyProximity.resolveConnectedAdvertisedPeer(
                emptySnapshot, null, CAR, savedName, rotated, rotated::equalsIgnoreCase);
        assertEquals(new GalaxyKeyPeer(rotated, savedName, true), promotedFromState);

        // Case 3: cached generic GeelyAuto name on the same rotated MAC promotes to saved full suffix.
        var genericPeer = new GalaxyKeyPeer(rotated, "GeelyAuto", true);
        assertEquals(new GalaxyKeyPeer(rotated, savedName, true),
                GalaxyProximity.resolveConnectedAdvertisedPeer(
                        emptySnapshot, genericPeer, CAR, savedName, rotated, addr -> false));

        // Case 4: unconnected nearby broadcast or different connected vehicle must not be promoted.
        assertEquals(null, GalaxyProximity.resolveConnectedAdvertisedPeer(
                emptySnapshot, null, CAR, savedName, rotated, addr -> false));
        var otherCar = new GalaxyKeyPeer(OTHER_CAR, "GeelyVehicle999", true);
        assertEquals(otherCar, GalaxyProximity.resolveConnectedAdvertisedPeer(
                emptySnapshot, otherCar, CAR, savedName, rotated, addr -> true));
    }

}
