package com.otrong.carcontrol.phone;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class MiHomeNotificationListenerTest {
    @Test public void enforcesCooldownBeforeTogglingComponentBinding() {
        assertTrue(MiHomeNotificationListener.canRecover(1_000L, -1L));
        assertFalse(MiHomeNotificationListener.canRecover(10_000L, 1_000L));
        assertFalse(MiHomeNotificationListener.canRecover(300_999L, 1_000L));
        assertTrue(MiHomeNotificationListener.canRecover(301_000L, 1_000L));
    }
}
