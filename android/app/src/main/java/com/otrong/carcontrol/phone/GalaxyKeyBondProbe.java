package com.otrong.carcontrol.phone;

/** An unfamiliar connected peer may prompt a check of the original bond, once per appearance. */
final class GalaxyKeyBondProbe {
    private static final long COOLDOWN_MS = 60_000L;
    private String candidate = "";
    private boolean attempted;
    private boolean encrypted;
    private long nextAllowedAt;

    void observe(String address, boolean matchesVehicleBeacon) {
        if (!matchesVehicleBeacon) address = "";
        if (!candidate.equals(address)) {
            candidate = address;
            attempted = false;
        }
    }

    boolean present() { return !candidate.isEmpty(); }
    boolean attempted() { return attempted; }

    boolean claim(long now) {
        if (!present() || attempted || now < nextAllowedAt) return false;
        attempted = true;
        nextAllowedAt = now + COOLDOWN_MS;
        return true;
    }

    void encryptionChanged(boolean enabled) { encrypted = enabled; }
    boolean verified() { return encrypted; }
}
