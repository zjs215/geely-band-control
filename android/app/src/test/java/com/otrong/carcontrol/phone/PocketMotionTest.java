package com.otrong.carcontrol.phone;

import org.junit.Test;

import static org.junit.Assert.*;

public final class PocketMotionTest {
    @Test public void stationaryAndShortFaceDownMovementDoNotQualify() {
        var motion = new PocketMotion();
        for (long at = 0L; at <= 4_000L; at += 200L) {
            motion.receive(at, at == 1_000L || at == 1_200L ? 3f : 0.04f);
        }
        assertFalse(motion.recent(4_000L));
    }

    @Test public void movementSpanningTheWindowExpiresAfterFifteenSeconds() {
        var motion = new PocketMotion();
        for (long at = 0L; at <= 2_000L; at += 200L) motion.receive(at, at % 400L == 0L ? 1.4f : 0.12f);
        assertTrue(motion.recent(2_000L));
        assertTrue(motion.recent(16_999L));
        assertFalse(motion.recent(17_000L));
        motion.reset();
        assertFalse(motion.recent(2_500L));
    }
}
