package com.otrong.carcontrol.phone;

import android.os.BatteryManager;
import org.junit.Test;

import static org.junit.Assert.*;

public final class ChargingGateTest {
    @Test public void wiredAndWirelessChargingBlockBothDirectionsUntilUnplugged() {
        var gate = new ChargingGate();
        int[] plugs = {BatteryManager.BATTERY_PLUGGED_AC, BatteryManager.BATTERY_PLUGGED_USB,
                BatteryManager.BATTERY_PLUGGED_WIRELESS};
        for (int plug : plugs) {
            assertTrue(gate.updatePlug(plug));
            assertTrue(gate.blocksAutomation(true));
            assertFalse(gate.blocksAutomation(false));
        }
        assertFalse(gate.updatePlug(BatteryManager.BATTERY_PLUGGED_WIRELESS));
        assertTrue(gate.updatePlug(0));
        assertFalse(gate.blocksAutomation(true));
        assertEquals(ChargingGate.Plug.NONE, gate.plug());
    }
}
