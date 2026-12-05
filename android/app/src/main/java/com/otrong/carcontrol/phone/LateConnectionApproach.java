package com.otrong.carcontrol.phone;

/** Hands recent, confirmed far evidence for this vehicle to the verified connection. */
final class LateConnectionApproach {
    private String address;
    private GalaxyUnlockProfiles.Choice plan;
    private long farAt = -1;
    private long lastBroadcastAt;
    private long lastConnectionAt = -1;
    private long confirmUntil = -1;
    private String endedReason = "";

    void record(CarTransport.Sample sample, GalaxyUnlockProfiles.Choice choice, boolean confirmedFar,
                GalaxyProximityPolicy.Tuning tuning) {
        long at = sample.atElapsedMs();
        if (plan != null && at <= lastBroadcastAt) return;
        interruptConnection();
        if (plan != null) {
            if (!matches(sample, choice)) end("解锁方案或本车地址已变化");
            else if (tuning.gapRetainMs() > 0 && at - lastBroadcastAt > tuning.gapRetainMs()) {
                end("连接前的测距广播中断");
            } else if (at - farAt > preConnectionLimitMs(tuning)) {
                end("连接前的远场记录已过期");
            }
        }
        if (choice == null) return;
        if (confirmedFar) {
            address = sample.address();
            plan = choice;
            farAt = at;
            endedReason = "";
        }
        if (plan != null) lastBroadcastAt = at;
    }

    boolean confirm(CarTransport.Sample sample, GalaxyUnlockProfiles.Choice choice, boolean stableNear,
                    GalaxyProximityPolicy.Tuning tuning) {
        if (plan == null) {
            if (endedReason.isEmpty()) endedReason = "缺少已确认的远场记录";
            return false;
        }
        if (!matches(sample, choice)) return end("解锁方案或本车地址已变化");
        long at = sample.atElapsedMs();
        long now = sample.nowElapsedMs();
        if (lastConnectionAt < 0) {
            if (at <= lastBroadcastAt) return false;
            if (now - farAt > preConnectionLimitMs(tuning)) return end("连接前的远场记录已过期");
            confirmUntil = tuning.gapRetainMs() > 0
                    ? now + Math.max(tuning.requestAgeMs(), tuning.sampleAgeMs())
                    : Math.max(farAt + tuning.requestAgeMs(), now + tuning.sampleAgeMs());
        } else {
            if (at <= lastConnectionAt) return false;
            if (at - lastConnectionAt > tuning.sampleAgeMs()) return end("连接态测距中断");
            if (now > confirmUntil) return end("连接后确认近场超时");
        }
        lastConnectionAt = at;
        if (!stableNear) return false;
        clear();
        return true;
    }

    void selectPlan(GalaxyUnlockProfiles.Choice choice) {
        selectPlan(choice, false);
    }

    void selectPlan(GalaxyUnlockProfiles.Choice choice, boolean allowFallbackMigration) {
        if (plan != null && !plan.equals(choice)) {
            if (allowFallbackMigration && choice != null && plan.fallback() && !choice.fallback()) plan = choice;
            else end("解锁方案已变化");
        }
    }

    private static long preConnectionLimitMs(GalaxyProximityPolicy.Tuning tuning) {
        return tuning.gapRetainMs() > 0 ? Math.max(tuning.requestAgeMs() * 2L, 30_000L) : tuning.requestAgeMs();
    }

    void interruptConnection() {
        if (lastConnectionAt >= 0) end("连接态测距中断");
    }

    boolean isConfirming() { return plan != null && lastConnectionAt >= 0; }

    String endedReason() { return endedReason; }

    private boolean matches(CarTransport.Sample sample, GalaxyUnlockProfiles.Choice choice) {
        return plan.equals(choice) && address.equals(sample.address());
    }

    private boolean end(String reason) {
        clear();
        endedReason = reason;
        return false;
    }

    void clear() {
        address = null;
        plan = null;
        farAt = -1;
        lastBroadcastAt = -1;
        lastConnectionAt = -1;
        confirmUntil = -1;
        endedReason = "";
    }
}
