package com.otrong.carcontrol.phone;

import com.otrong.carcontrol.phone.GalaxyKeyAcl.GattState;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class GalaxyKeyAclTest {
    @Test public void onlyIdentifiedBroadcastCanClaimOneBondCheckWithoutSupplyingEncryptionEvidence() {
        var probe = new GalaxyKeyBondProbe();
        assertFalse(probe.claim(1_000));
        probe.observe("neighbor", false);
        assertFalse(probe.claim(1_000));
        probe.observe("new-one", true);
        assertTrue(probe.claim(1_000));
        assertFalse(probe.verified());
        probe.observe("new-one", true);
        assertFalse(probe.claim(90_000));
        probe.observe("", false);
        assertFalse(probe.claim(90_000));
        probe.observe("new-two", true);
        assertTrue(probe.claim(90_000));
        probe.observe("new-three", true);
        assertFalse(probe.claim(90_010));
        probe.encryptionChanged(true);
        assertTrue(probe.verified());
        probe.encryptionChanged(false);
        assertFalse(probe.verified());
    }

    @Test public void aFreshGattReconnectionRecoversAMissedAclEvent() {
        GalaxyKeyAcl acl = new GalaxyKeyAcl("bound");
        acl.observe("bound", false, 1_000);
        assertEquals(GattState.UNKNOWN, acl.observeGatt(GattState.PRESENT, 2_000));
        assertEquals(GattState.ABSENT, acl.observeGatt(GattState.ABSENT, 3_000));
        assertEquals(GattState.UNKNOWN, acl.observeGatt(GattState.UNKNOWN, 4_000));
        assertEquals(GattState.UNKNOWN, acl.observeGatt(GattState.PRESENT, 5_000));
        assertTrue(acl.disconnected());
        assertEquals(GattState.ABSENT, acl.observeGatt(GattState.ABSENT, 6_000));
        assertEquals(GattState.PRESENT, acl.observeGatt(GattState.PRESENT, 7_000));
        assertTrue(acl.recentlyConnected(7_100));
        assertFalse(acl.disconnected());
    }

    @Test public void pollingReportsBoundPresenceWithoutRenewingTheAclGracePeriod() {
        GalaxyKeyAcl acl = new GalaxyKeyAcl("bound");
        assertEquals(GattState.PRESENT, acl.observeGatt(GattState.PRESENT, 1_000));
        assertFalse(acl.recentlyConnected(1_000));
        acl.observe("bound", true, 2_000);
        assertEquals(GattState.UNKNOWN, acl.observeGatt(GattState.ABSENT, 2_500));
        assertEquals(GattState.PRESENT, acl.observeGatt(GattState.PRESENT, 14_000));
        assertEquals(GattState.ABSENT, acl.observeGatt(GattState.ABSENT, 14_001));
        assertFalse(acl.recentlyConnected(14_001));
    }

    @Test public void onlyBoundAddressCanSupplyRecentLinkEvidence() {
        GalaxyKeyAcl acl = new GalaxyKeyAcl("bound");
        assertFalse(acl.observe("other", true, 1_000));
        assertFalse(acl.recentlyConnected(1_001));
        assertTrue(acl.observe("BOUND", true, 2_000));
        assertTrue(acl.recentlyConnected(2_001));
        assertFalse(acl.recentlyConnected(14_001));
    }

    @Test public void widgetRangingDoesNotNeedNotificationButBothRoutesRejectADisconnect() {
        GalaxyKeyAcl acl = new GalaxyKeyAcl("bound");
        assertTrue(acl.allowsConnectedRssi(false, false));
        assertFalse(acl.allowsConnectedRssi(true, false));
        assertTrue(acl.allowsConnectedRssi(true, true));

        acl.observe("bound", false, 1_000);
        assertFalse(acl.allowsConnectedRssi(false, false));
        assertFalse(acl.allowsConnectedRssi(true, true));

        acl.observe("bound", true, 2_000);
        assertTrue(acl.allowsConnectedRssi(false, false));
    }

    @Test public void sameVehicleDisconnectRevokesLinkEvidence() {
        GalaxyKeyAcl acl = new GalaxyKeyAcl("bound");
        acl.observe("bound", true, 1_000);
        assertFalse(acl.observe("other", false, 2_000));
        assertTrue(acl.recentlyConnected(2_001));
        assertTrue(acl.observe("bound", false, 3_000));
        assertFalse(acl.recentlyConnected(3_001));
        assertTrue(acl.disconnected());
        assertTrue(acl.observe("bound", true, 4_000));
        assertFalse(acl.disconnected());
    }

    @Test public void sustainedGattPresenceAfterAttachAgeRecoversMissedAclConnect() {
        GalaxyKeyAcl acl = new GalaxyKeyAcl("bound");
        acl.observe("bound", false, 1_000);
        assertEquals(GattState.UNKNOWN, acl.observeGatt(GattState.PRESENT, 5_000));
        assertTrue(acl.disconnected());
        assertEquals(GattState.PRESENT, acl.observeGatt(GattState.PRESENT, 13_000));
        assertFalse(acl.disconnected());
    }
}
