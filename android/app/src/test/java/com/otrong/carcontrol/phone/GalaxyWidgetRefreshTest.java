package com.otrong.carcontrol.phone;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class GalaxyWidgetRefreshTest {
    @Test public void sameMinuteRequiresObservedLoadingBeforeAValidResponse() {
        assertFalse(GalaxyWidgets.refreshResponseConfirmed(60_000, 60_000, false));
        assertTrue(GalaxyWidgets.refreshResponseConfirmed(60_000, 60_000, true));
        assertTrue(GalaxyWidgets.refreshResponseConfirmed(60_000, 120_000, false));
        assertFalse(GalaxyWidgets.refreshResponseConfirmed(60_000, 0, true));
        assertFalse(GalaxyWidgets.refreshResponseConfirmed(60_000, 1, true));
    }

    @Test public void confirmedResponseKeepsAnOldReportedTimeUsableForFortyFiveSeconds() {
        assertEquals(75_000, GalaxyWidgets.lockObservedAt(60_000, 75_000, 10_000, 120_000, 55_000));
        assertEquals(0, GalaxyWidgets.lockObservedAt(60_000, 75_000, 10_000, 120_000, 55_001));
        assertEquals(0, GalaxyWidgets.lockObservedAt(60_000, 0, -1, 120_000, 10_000));
        assertEquals(0, GalaxyWidgets.lockObservedAt(0, 75_000, 10_000, 120_000, 10_000));
    }

    @Test public void independentlyFreshOfficialTimeIsStillUsable() {
        assertEquals(60_000, GalaxyWidgets.lockObservedAt(60_000, 0, -1, 90_000, 10_000));
        assertEquals(0, GalaxyWidgets.lockObservedAt(60_000, 0, -1, 59_999, 10_000));
        assertEquals(0, GalaxyWidgets.lockObservedAt(60_000, 65_000, 10_000, 59_999, 10_001));
    }

    @Test public void currentMinutePushRequiresANewerOfficialTimestamp() {
        assertTrue(GalaxyWidgets.confirmedCurrentPush(60_000, 120_000, 179_999));
        assertFalse(GalaxyWidgets.confirmedCurrentPush(120_000, 120_000, 155_000));
        assertFalse(GalaxyWidgets.confirmedCurrentPush(60_000, 120_000, 180_000));
        assertFalse(GalaxyWidgets.confirmedCurrentPush(0, 120_000, 140_000));
        assertFalse(GalaxyWidgets.confirmedCurrentPush(60_000, 120_000, 119_999));
    }

    @Test public void livePushAcceptsMinuteBoundaryAndSameMinuteLockFlips() {
        assertTrue(GalaxyWidgets.confirmedLivePush(60_000, 120_000, 185_000, false));
        assertFalse(GalaxyWidgets.confirmedLivePush(60_000, 120_000, 196_000, false));
        assertTrue(GalaxyWidgets.confirmedLivePush(120_000, 120_000, 155_000, true));
        assertFalse(GalaxyWidgets.confirmedLivePush(120_000, 120_000, 155_000, false));
    }

    @Test public void cardSignatureToleratesRefreshedInstallTimestampForSameAppVersionAndCarImage() {
        assertTrue(GalaxyWidgets.sameAppVersionAndCarImage("1590:100:imgA", "1590:100:imgA"));
        assertTrue(GalaxyWidgets.sameAppVersionAndCarImage("1590:100:imgA", "1590:999:imgA"));
        assertTrue(GalaxyWidgets.sameAppVersionAndCarImage("1590:100:0:imgA", "1590:999:imgA"));
        assertFalse(GalaxyWidgets.sameAppVersionAndCarImage("1590:100:imgA", "1591:999:imgA"));
        assertFalse(GalaxyWidgets.sameAppVersionAndCarImage("1590:100:imgA", "1590:999:imgB"));
        assertFalse(GalaxyWidgets.sameAppVersionAndCarImage("", "1590:999:imgA"));
    }
}
