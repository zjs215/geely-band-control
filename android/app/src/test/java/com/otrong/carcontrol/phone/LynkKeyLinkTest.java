package com.otrong.carcontrol.phone;

import org.junit.Test;
import java.util.List;

import static com.otrong.carcontrol.phone.LynkKeyLink.Match.*;
import static org.junit.Assert.*;

public final class LynkKeyLinkTest {
    private static final String CAR = "02:00:00:00:10:01";
    private static final String SECOND = "02:00:00:00:10:02";
    private static final String WATCH = "02:00:00:00:10:03";
    private static final GalaxyKeyPeer BOUND_CAR = new GalaxyKeyPeer(CAR, "Lynk&CoVehicle007", true);
    private static final GalaxyKeyPeer ROTATED = new GalaxyKeyPeer(SECOND, "LYNK&COVEHICLE007", true);
    private final GalaxyKeyAddresses reviewed = new GalaxyKeyAddresses(CAR, "");
    private final LynkKeyLink link = new LynkKeyLink();

    private static CarKeyConnections connected(GalaxyKeyPeer... peers) {
        return new CarKeyConnections(CarKeyConnections.State.READY, List.of(peers));
    }

    @Test public void uniqueCurrentLeConnectionUsesFullBrandNameAndKeepsLeadingZeros() {
        var watch = new GalaxyKeyPeer(WATCH, "watch", true);
        var stereo = new GalaxyKeyPeer(SECOND, BOUND_CAR.name(), false);
        var snapshot = connected(BOUND_CAR, BOUND_CAR, watch, stereo);
        assertEquals(BOUND_CAR, snapshot.candidate(GalaxyKeyPeer.Names.LYNK).peer());
        assertNull(snapshot.candidate(GalaxyKeyPeer.Names.GALAXY).peer());
        for (String invalid : List.of("Lynk&Co007", "Lynk&CoVehicle", "Lynk&CoVehicle00A", "Lynk&CoVehicle007-Audio",
                "Lynk&CoVehicle 007", "OtherLynk&CoVehicle007", "Lynk&CoVehicle７", "GeelyAuto", "")) {
            assertNull(connected(new GalaxyKeyPeer(CAR, invalid, true)).candidate(GalaxyKeyPeer.Names.LYNK).peer());
        }
        assertEquals(CarKeyConnections.State.MULTIPLE_VEHICLES,
                connected(BOUND_CAR, ROTATED).candidate(GalaxyKeyPeer.Names.LYNK).state());
        assertEquals(CarKeyConnections.State.MULTIPLE_VEHICLES,
                connected(BOUND_CAR, new GalaxyKeyPeer(CAR, "Lynk&CoVehicle008", true)).candidate(GalaxyKeyPeer.Names.LYNK).state());
    }

    @Test public void vehiclePrefixedLynkKeyIsSelectedAmongOtherConnectedDevices() {
        var galaxy = new GalaxyKeyPeer(SECOND, "GeelyVehicle042", true);
        var other = new GalaxyKeyPeer(WATCH, "领克 07", true);
        for (String digits : List.of("7", "007", "1007")) {
            var key = new GalaxyKeyPeer(CAR, "Lynk&CoVehicle" + digits, true);
            var snapshot = connected(galaxy, other, key);
            assertEquals(key, snapshot.candidate(GalaxyKeyPeer.Names.LYNK).peer());
            assertEquals(galaxy, snapshot.candidate(GalaxyKeyPeer.Names.GALAXY).peer());
        }
    }

    @Test public void oldShortNameCannotUseAReviewedAddressOrBePromotedByMatchingDigits() {
        var legacy = new GalaxyKeyPeer(CAR, "Lynk&Co007", true);
        assertEquals(OFFLINE, link.observe(connected(legacy), legacy, reviewed, () -> false, 1));
        assertFalse(LynkKeyLink.canControl(connected(legacy), CAR, legacy.name(), reviewed));
        assertEquals(OFFLINE, link.observe(connected(BOUND_CAR), legacy, reviewed, () -> false, 2));
        assertFalse(LynkKeyLink.matchesConnectedPeer(connected(ROTATED), SECOND, legacy.name()));
        assertFalse(LynkKeyLink.matchesConnectedPeer(connected(BOUND_CAR), CAR, "Lynk&CoVehicle7"));
    }

    @Test public void stableSameNameRotatesRangingAndKeepsTheReviewedControlHistorySeparate() {
        var next = connected(ROTATED);
        assertEquals(BOUND, link.observe(connected(BOUND_CAR), BOUND_CAR, reviewed, () -> false, 1));
        assertEquals(CHECKING_NAME, link.observe(next, BOUND_CAR, reviewed, () -> false, 5));
        assertEquals(CHECKING_NAME, link.observe(next, BOUND_CAR, reviewed, () -> false, 1004));
        assertEquals(RESTORED, link.observe(next, BOUND_CAR, reviewed, () -> false, 1005));
        assertFalse(LynkKeyLink.canControl(next, SECOND, BOUND_CAR.name(), reviewed));
        var bothReviewed = new GalaxyKeyAddresses(SECOND, reviewed.encode());
        assertTrue(LynkKeyLink.canControl(next, SECOND, BOUND_CAR.name(), bothReviewed));
        assertEquals(RESTORED, link.observe(connected(BOUND_CAR), ROTATED, bothReviewed, () -> false, 1100));
    }

    @Test public void ambiguityPermissionLossAndOldConnectionCancelTheObservation() {
        var next = connected(ROTATED);
        assertEquals(CHECKING_NAME, link.observe(next, BOUND_CAR, reviewed, () -> false, 1));
        assertEquals(OFFLINE, link.observe(connected(BOUND_CAR, ROTATED), BOUND_CAR, reviewed, () -> false, 1700));
        assertFalse(LynkKeyLink.canControl(connected(BOUND_CAR, ROTATED), CAR, BOUND_CAR.name(), reviewed));
        assertEquals(CHECKING_NAME, link.observe(next, BOUND_CAR, reviewed, () -> false, 2000));
        var unavailable = new CarKeyConnections(CarKeyConnections.State.PERMISSION_REQUIRED);
        assertEquals(OFFLINE, link.observe(unavailable, BOUND_CAR, reviewed, () -> false, 2600));
        assertEquals(CHECKING_NAME, link.observe(next, BOUND_CAR, reviewed, () -> false, 3500));
        assertEquals(OFFLINE, link.observe(next, BOUND_CAR, reviewed, () -> true, 4600));
        assertEquals(CHECKING_NAME, link.observe(next, BOUND_CAR, reviewed, () -> false, 4900));
        assertEquals(CHECKING_NAME, link.observe(next, BOUND_CAR, reviewed, () -> false, 18_000));
        var conflicting = new GalaxyKeyPeer(SECOND, "Lynk&CoVehicle008", true);
        assertEquals(OFFLINE, link.observe(connected(conflicting), BOUND_CAR, reviewed, () -> false, 19_500));
    }

    @Test public void officialAddressEvidenceMustMatchTheOnlyLivePeerAndFullSavedName() {
        var fresh = new OfficialKeyNotifications.KeyNotice(null, null, true, SECOND, 1000L);
        assertTrue(fresh.identifies(SECOND, 1500L));
        assertTrue(LynkKeyLink.matchesConnectedPeer(connected(ROTATED), SECOND, BOUND_CAR.name()));
        assertFalse(fresh.identifies(CAR, 1500L));
        assertFalse(fresh.identifies(SECOND, 32_000L));
        assertFalse(LynkKeyLink.matchesConnectedPeer(connected(ROTATED, BOUND_CAR), SECOND, BOUND_CAR.name()));
        assertFalse(LynkKeyLink.matchesConnectedPeer(connected(ROTATED), SECOND, "Lynk&CoVehicle999"));
        assertFalse(LynkKeyLink.matchesConnectedPeer(connected(BOUND_CAR), SECOND, BOUND_CAR.name()));
    }

    @Test public void aReviewedAddressStillNeedsTheMatchingLiveName() {
        for (String other : List.of("", "Lynk&Co007", "领克 07", "Lynk&CoVehicle022")) {
            var snapshot = connected(new GalaxyKeyPeer(CAR, other, true));
            assertFalse(LynkKeyLink.canControl(snapshot, CAR, BOUND_CAR.name(), reviewed));
            assertEquals(OFFLINE, link.observe(snapshot, BOUND_CAR, reviewed, () -> false, 1));
        }
        assertTrue(LynkKeyLink.canControl(connected(BOUND_CAR), CAR, BOUND_CAR.name(), reviewed));
        assertFalse(LynkKeyLink.canControl(new CarKeyConnections(CarKeyConnections.State.NO_GATT_CONNECTION),
                CAR, BOUND_CAR.name(), reviewed));
    }

    @Test public void onlyThePreviouslyReviewedTopCardIsEligibleAcrossAnUpgradeOrSwitch() {
        var top = new LynkKeyAutomation.ReviewedWidget(12, "vehicle-image");
        assertEquals(LynkKeyAutomation.CardState.READY, LynkKeyAutomation.CardState.compare(top, 12, "vehicle-image"));
        assertEquals(LynkKeyAutomation.CardState.NEEDS_REVIEW, LynkKeyAutomation.CardState.compare(top, -1, ""));
        assertEquals(LynkKeyAutomation.CardState.NEEDS_REVIEW, LynkKeyAutomation.CardState.compare(top, 13, "vehicle-image"));
        assertEquals(LynkKeyAutomation.CardState.NEEDS_REVIEW, LynkKeyAutomation.CardState.compare(top, 12, "other-vehicle"));
        var loading = new LynkKeyAutomation.ReviewedWidget(12, "");
        assertEquals(LynkKeyAutomation.CardState.LOADING, LynkKeyAutomation.CardState.compare(loading, 12, "vehicle-image"));

        var timestampOnlyUpdate = new LynkKeyAutomation.ReviewedWidget(12, "431:999999:car-hash");
        assertEquals(LynkKeyAutomation.CardState.READY,
                LynkKeyAutomation.CardState.compare(timestampOnlyUpdate, 12, "431:100000:car-hash"));
        assertEquals(LynkKeyAutomation.CardState.NEEDS_REVIEW,
                LynkKeyAutomation.CardState.compare(timestampOnlyUpdate, 12, "430:100000:car-hash"));
        assertEquals(LynkKeyAutomation.CardState.NEEDS_REVIEW,
                LynkKeyAutomation.CardState.compare(timestampOnlyUpdate, 12, "431:100000:other-car"));
    }

    @Test public void upgradeReusesReviewedAddressesOnlyForAnAcceptedSavedName() {
        assertTrue(LynkKeyLink.reviewedAddresses(BOUND_CAR.name(), CAR).contains(CAR));
        assertFalse(LynkKeyLink.reviewedAddresses(BOUND_CAR.name(), "").contains(CAR));
        assertFalse(LynkKeyLink.reviewedAddresses("Lynk&Co007", CAR).contains(CAR));
        assertFalse(LynkKeyLink.reviewedAddresses("", CAR).contains(CAR));
    }
}
