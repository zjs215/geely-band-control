package com.otrong.carcontrol.phone;

/** A recent system connection event may bridge an empty GATT profile list for the bound key. */
final class GalaxyKeyAcl {
    enum GattState { PRESENT, ABSENT, UNKNOWN }
    private static final long ATTACH_AGE_MS = 12_000L;
    private final String address;
    private long connectedAt = -1;
    private long disconnectedAt = -1;
    private boolean disconnected;
    private boolean observedAbsent;

    GalaxyKeyAcl(String address) { this.address = address; }

    boolean observe(String observedAddress, boolean connected, long now) {
        if (!address.equalsIgnoreCase(observedAddress)) return false;
        connectedAt = connected ? now : -1;
        disconnectedAt = connected ? -1 : now;
        disconnected = !connected;
        observedAbsent = false;
        return true;
    }

    /** Returns the bound-link evidence this snapshot can contribute to the current visit. */
    GattState observeGatt(GattState state, long now) {
        if (disconnected) {
            if (state != GattState.PRESENT) {
                observedAbsent = state == GattState.ABSENT;
                return state;
            }
            // Allow sustained post-disconnect GATT presence (> ATTACH_AGE_MS) to recover if ACL reconnect dropped.
            boolean agedOut = disconnectedAt >= 0 && now >= disconnectedAt && now - disconnectedAt >= ATTACH_AGE_MS;
            if (!observedAbsent && !agedOut) return GattState.UNKNOWN;
            observe(address, true, now);
        }
        if (state == GattState.ABSENT && recentlyConnected(now)) return GattState.UNKNOWN;
        return state;
    }

    boolean recentlyConnected(long now) {
        return connectedAt >= 0 && now >= connectedAt && now - connectedAt <= ATTACH_AGE_MS;
    }

    boolean disconnected() { return disconnected; }

    boolean allowsConnectedRssi(boolean notificationRoute, boolean notificationReady) {
        return !disconnected && (!notificationRoute || notificationReady);
    }
}
