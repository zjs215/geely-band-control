package com.otrong.carcontrol.phone;

/** Gates proactive wakeups of the official digital-key service on vehicle advertisements or screen-on. */
final class GalaxyKeyWakePolicy {
    static final int NORMAL_WAKE_DBM = -95;
    static final int LONG_ABSENCE_WAKE_DBM = -102;
    static final long LONG_ABSENCE_MS = 5 * 60 * 1000L;
    static final long MIN_RETRY_GAP_MS = 5_000L;
    static final long FAILURE_COOLDOWN_MS = 60_000L;
    static final long MAX_INTERACTIVE_AD_AGE_MS = 30_000L;
    static final long ACL_AUTH_GRACE_MS = 1_500L;

    private GalaxyKeyWakePolicy() {}

    enum Result { STARTED, UNAVAILABLE, BLOCKED }

    static final class Backoff {
        private long retryAt;

        boolean ready(long now) { return now >= retryAt; }
        boolean canAttempt(boolean packageAvailable, long now) { return packageAvailable && ready(now); }

        void record(long now, Result result) {
            retryAt = result == Result.STARTED ? 0L : now + FAILURE_COOLDOWN_MS;
        }

        void reset() { retryAt = 0L; }
    }

    static int wakeThresholdDbm(long lastVehicleActivityAtMs, long nowMs) {
        boolean longAbsence = lastVehicleActivityAtMs <= 0L
                || (nowMs >= lastVehicleActivityAtMs && nowMs - lastVehicleActivityAtMs >= LONG_ABSENCE_MS);
        return longAbsence ? LONG_ABSENCE_WAKE_DBM : NORMAL_WAKE_DBM;
    }

    static boolean shouldWakeOnBeacon(boolean officialConnected, boolean aclConnected,
                                      int rssi, long lastVehicleActivityAtMs,
                                      long lastWakeAttemptAtMs, long nowMs) {
        if (officialConnected || aclConnected) return false;
        if (rssi <= -127 || rssi >= 0 || rssi < wakeThresholdDbm(lastVehicleActivityAtMs, nowMs)) return false;
        return lastWakeAttemptAtMs <= 0L || nowMs < lastWakeAttemptAtMs
                || nowMs - lastWakeAttemptAtMs >= MIN_RETRY_GAP_MS;
    }

    static boolean shouldWakeOnScreenOn(boolean serviceRunning, boolean officialConnected,
                                        boolean aclConnected, long lastAdAtMs,
                                        long lastWakeAttemptAtMs, long nowMs) {
        if (!serviceRunning || officialConnected || aclConnected) return false;
        if (lastAdAtMs <= 0L || nowMs < lastAdAtMs || nowMs - lastAdAtMs > MAX_INTERACTIVE_AD_AGE_MS) {
            return false;
        }
        return lastWakeAttemptAtMs <= 0L || nowMs < lastWakeAttemptAtMs
                || nowMs - lastWakeAttemptAtMs >= MIN_RETRY_GAP_MS;
    }
}
