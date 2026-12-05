package com.otrong.carcontrol.phone;

import java.util.function.BooleanSupplier;

/** Remembers a confirmed departure within one monitoring session. Range samples never cross a disconnect. */
final class ReconnectVisit {
    record Departure(String address, GalaxyUnlockProfiles.Choice plan, long selectionRevision, boolean rotated) {}

    private Departure far;
    private Departure offline;
    private long connectedAt = -1;
    private long lastSampleAt = -1;
    private long verifiedSince = -1;
    private int verifiedSamples;
    private String reason = "";

    void clear() {
        far = null;
        offline = null;
        connectedAt = -1;
        lastSampleAt = -1;
        verifiedSince = -1;
        verifiedSamples = 0;
        reason = "";
    }

    void selectPlan(GalaxyUnlockProfiles.Choice choice) {
        selectPlan(choice, false);
    }

    void selectPlan(GalaxyUnlockProfiles.Choice choice, boolean allowFallbackMigration) {
        var departure = offline != null ? offline : far;
        if (departure != null && !departure.plan().equals(choice)) {
            if (allowFallbackMigration && choice != null && departure.plan().fallback() && !choice.fallback()) {
                var migrated = new Departure(departure.address(), choice, departure.selectionRevision(),
                        departure.rotated());
                if (offline != null) offline = migrated;
                else far = migrated;
            } else {
                clear();
            }
        }
    }

    void reachedNear() { far = null; }

    void rememberFar(String address, GalaxyUnlockProfiles.Choice choice, long revision) {
        if (far == null || !far.address().equals(address) || !far.plan().equals(choice) || far.selectionRevision() != revision) {
            clear();
            far = new Departure(address, choice, revision, false);
        }
    }

    void disconnected() {
        var departure = far;
        clear();
        offline = departure;
    }

    Departure offline() { return connectedAt < 0 ? offline : null; }

    void connected(long at) {
        if (offline != null && connectedAt < 0) connectedAt = at;
    }

    Departure forAddressChange(String previous, String next) {
        if (offline == null || offline.rotated() || connectedAt >= 0 || !offline.address().equals(previous)
                || previous.equals(next)) return null;
        var moved = new Departure(next, offline.plan(), offline.selectionRevision(), true);
        clear();
        return moved;
    }

    void restore(Departure departure, long selectionRevision) {
        clear();
        if (departure != null && departure.selectionRevision() == selectionRevision) offline = departure;
    }

    void interruptSamples() {
        if (lastSampleAt >= 0) end("重连后测距中断");
    }

    void interruptConnection() {
        if (connectedAt >= 0) end("重连后蓝牙链路中断");
    }

    String reason() { return reason; }
    String progress() { return offline == null ? "" : reason; }
    boolean isRechecking() { return offline != null && verifiedSince >= 0; }

    /** A return requires the new link's own verified sample window and stable near measurement. */
    long confirmNear(CarTransport.Sample sample, GalaxyUnlockProfiles.Choice choice, long revision,
                     boolean stableNear, BooleanSupplier verifyPeer, GalaxyProximityPolicy.Tuning tuning) {
        if (offline == null) return -1;
        if (!offline.address().equals(sample.address()) || !offline.plan().equals(choice)
                || offline.selectionRevision() != revision) return end("重连的车机或方案已变化");
        long at = sample.atElapsedMs();
        connected(at);
        if (at < connectedAt || at <= lastSampleAt) return -1;
        boolean verifiedPeer = verifyPeer.getAsBoolean();
        if (sample.nowElapsedMs() - connectedAt > tuning.requestAgeMs()) {
            return end(verifiedPeer ? "重连后确认近场超时" : "重连后未能核对本车钥匙");
        }
        if (lastSampleAt >= 0 && at - lastSampleAt > tuning.sampleAgeMs()) return end("重连后测距中断");
        lastSampleAt = at;
        if (!verifiedPeer) {
            verifiedSince = -1;
            verifiedSamples = 0;
            reason = "已重连，等待核对本车钥匙";
            return -1;
        }
        reason = "已确认离开和本车重连，正在确认近场";
        if (verifiedSince < 0) verifiedSince = at;
        if (verifiedSamples < tuning.minSamples()) verifiedSamples++;
        if (!stableNear || verifiedSamples < tuning.minSamples() || at - verifiedSince < tuning.nearDwellMs()) return -1;
        long readbackSince = verifiedSince;
        clear();
        return readbackSince;
    }

    private long end(String detail) {
        clear();
        reason = detail;
        return -1;
    }
}
