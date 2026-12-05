package com.otrong.carcontrol.phone;

import java.util.function.BooleanSupplier;

/** Remembers a confirmed departure within one monitoring session. Range samples never cross a disconnect. */
final class ReconnectVisit {
    static final int MAX_TRANSIENT_GAPS = 2;
    static final int MAX_ADDRESS_ROTATIONS = 8;
    record Departure(String address, GalaxyUnlockProfiles.Choice plan, long selectionRevision, int rotationCount) {}
    record AddressChange(Departure departure, long requestStartedAt, int transientGaps) {}

    private Departure far;
    private Departure offline;
    private long requestStartedAt = -1;
    private boolean connected;
    private long lastSampleAt = -1;
    private long verifiedSince = -1;
    private int verifiedSamples;
    private int transientGaps;
    private String reason = "";

    void clear() {
        far = null;
        offline = null;
        requestStartedAt = -1;
        connected = false;
        transientGaps = 0;
        resetSamples();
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
                        departure.rotationCount());
                if (offline != null) offline = migrated;
                else far = migrated;
            } else {
                clear();
            }
        }
    }

    void reachedNear() { far = null; }

    void rememberFar(String address, GalaxyUnlockProfiles.Choice choice, long revision) {
        if (offline != null) return;
        far = new Departure(address, choice, revision, 0);
    }

    void disconnected() {
        if (offline != null) {
            interruptConnection();
            return;
        }
        var departure = far;
        clear();
        offline = departure;
    }

    Departure offline() { return connected ? null : offline; }
    boolean confirming() { return offline != null && requestStartedAt >= 0L; }

    void connected(long at) {
        if (offline == null || connected) return;
        connected = true;
        if (requestStartedAt < 0L) requestStartedAt = at;
    }

    AddressChange forAddressChange(String previous, String next, boolean verified) {
        if (!verified || offline == null || connected || offline.rotationCount() >= MAX_ADDRESS_ROTATIONS
                || !offline.address().equals(previous) || previous.equals(next)) return null;
        var moved = new AddressChange(
                new Departure(next, offline.plan(), offline.selectionRevision(), offline.rotationCount() + 1),
                requestStartedAt, transientGaps);
        clear();
        return moved;
    }

    void restore(AddressChange change, long selectionRevision) {
        clear();
        if (change == null || change.departure().selectionRevision() != selectionRevision) return;
        offline = change.departure();
        requestStartedAt = change.requestStartedAt();
        transientGaps = change.transientGaps();
    }

    void interruptSamples() {
        if (confirming() && lastSampleAt >= 0L) transientGap();
    }

    void interruptConnection() {
        if (!confirming() || !connected) return;
        connected = false;
        transientGap();
    }

    void expire(long now, GalaxyProximityPolicy.Tuning tuning) {
        if (confirming() && now - requestStartedAt > tuning.requestAgeMs()) end("重连后确认近场超时");
    }

    String reason() { return reason; }
    String progress() { return offline == null ? "" : reason; }
    boolean isRechecking() { return offline != null && verifiedSince >= 0; }

    /** A return requires the new link's own verified sample window and stable near measurement. */
    long confirmNear(CarTransport.Sample sample, GalaxyUnlockProfiles.Choice choice, long revision,
                     boolean sampleNear, boolean stableNear, boolean sustainedFar, BooleanSupplier verifyPeer,
                     GalaxyProximityPolicy.Tuning tuning) {
        if (offline == null) return -1;
        if (!offline.address().equals(sample.address()) || !offline.plan().equals(choice)
                || offline.selectionRevision() != revision) return end("重连的车机或方案已变化");
        long at = sample.atElapsedMs();
        connected(at);
        expire(sample.nowElapsedMs(), tuning);
        if (offline == null || at < requestStartedAt || at <= lastSampleAt) return -1;
        if (sustainedFar) return end("重连后本车信号仍持续处于远场");
        if (lastSampleAt >= 0 && at - lastSampleAt > tuning.sampleAgeMs()) {
            transientGap();
            if (offline == null) return -1;
        }
        lastSampleAt = at;
        if (!verifyPeer.getAsBoolean()) {
            verifiedSince = -1;
            verifiedSamples = 0;
            reason = "已重连，等待核对本车钥匙";
            return -1;
        }
        reason = "已确认离开和本车重连，正在确认近场";
        if (!sampleNear) {
            verifiedSince = -1L;
            verifiedSamples = 0;
            return -1;
        }
        if (verifiedSince < 0) verifiedSince = at;
        if (verifiedSamples < tuning.minSamples()) verifiedSamples++;
        if (!stableNear || verifiedSamples < tuning.minSamples() || at - verifiedSince < tuning.nearDwellMs()) return -1;
        long readbackSince = verifiedSince;
        clear();
        return readbackSince;
    }

    private void transientGap() {
        resetSamples();
        if (++transientGaps > MAX_TRANSIENT_GAPS) end("重连后测距多次中断");
        else reason = "重连后信号短暂中断，正在重新测距";
    }

    private void resetSamples() {
        lastSampleAt = -1L;
        verifiedSince = -1L;
        verifiedSamples = 0;
    }

    private long end(String detail) {
        clear();
        reason = detail;
        return -1;
    }
}
