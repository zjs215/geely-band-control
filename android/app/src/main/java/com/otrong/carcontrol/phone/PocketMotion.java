package com.otrong.carcontrol.phone;

import java.util.ArrayDeque;

/** Qualifies a short run of movement and rejects isolated acceleration spikes. */
final class PocketMotion {
    static final long RECENT_MS = 15_000L;
    private static final long WINDOW_MS = 2_000L;
    private static final long MIN_SAMPLE_INTERVAL_MS = 100L;
    private static final long MIN_MOVEMENT_SPAN_MS = 600L;
    private static final float MOVING_MAGNITUDE = 0.65f;
    private static final double MIN_VARIANCE = 0.18;

    private record Reading(long at, float magnitude) {}
    private final ArrayDeque<Reading> readings = new ArrayDeque<>();
    private long latestMovementAt = -1L;
    private long latestSampleAt = -1L;

    void receive(long at, float magnitude) {
        if (!Float.isFinite(magnitude) || magnitude < 0f
                || latestSampleAt >= 0L && at - latestSampleAt < MIN_SAMPLE_INTERVAL_MS) return;
        latestSampleAt = at;
        readings.addLast(new Reading(at, magnitude));
        while (at - readings.getFirst().at() > WINDOW_MS) readings.removeFirst();

        int moving = 0;
        long first = -1L;
        long last = -1L;
        double sum = 0.0;
        double squares = 0.0;
        for (var reading : readings) {
            double value = reading.magnitude();
            sum += value;
            squares += value * value;
            if (value >= MOVING_MAGNITUDE) {
                if (moving++ == 0) first = reading.at();
                last = reading.at();
            }
        }
        double mean = sum / readings.size();
        double variance = squares / readings.size() - mean * mean;
        if (moving >= 3 && last - first >= MIN_MOVEMENT_SPAN_MS && variance >= MIN_VARIANCE) {
            latestMovementAt = last;
        }
    }

    boolean recent(long now) {
        return latestMovementAt >= 0L && now >= latestMovementAt && now - latestMovementAt < RECENT_MS;
    }

    void reset() {
        readings.clear();
        latestSampleAt = -1L;
        latestMovementAt = -1L;
    }
}
