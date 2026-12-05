package com.otrong.carcontrol.phone;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Filters discovery and ranging inputs. A public beacon can never authenticate a BLE link. */
final class VehicleBeaconVerifier {
    static final int GEELY = 0x01FE;
    static final int COMPAT = 0x06FE;
    static final int LEGACY = 0xFF15;
    private static final int MAX_TRACKED_ADDRESSES = 64;
    private static final Pattern NAME = Pattern.compile("GeelyVehicle([A-Z0-9]{2,3})", Pattern.CASE_INSENSITIVE);
    private final Map<String, Long> seenNanos = new LinkedHashMap<>();

    enum Verdict { MATCHED, DISCOVERY_HINT, OTHER_VEHICLE, REJECTED, CACHED }

    boolean newTimestamp(String address, long timestampNanos) {
        if (timestampNanos <= 0L) return false;
        Long previous = seenNanos.get(address);
        if (previous != null && timestampNanos <= previous) return false;
        if (previous != null) seenNanos.remove(address);
        seenNanos.put(address, timestampNanos);
        if (seenNanos.size() > MAX_TRACKED_ADDRESSES) seenNanos.remove(seenNanos.keySet().iterator().next());
        return true;
    }

    Verdict verifyGalaxy(String address, long timestampNanos, String savedName, String advertisedName,
                         boolean boundAddress, byte[]... manufacturerPayloads) {
        if (!newTimestamp(address, timestampNanos)) return Verdict.CACHED;
        boolean genericName = "Geely_Auto".equalsIgnoreCase(advertisedName) || "GeelyAuto".equalsIgnoreCase(advertisedName);
        String expected = nameTail(savedName);
        String advertised = nameTail(advertisedName);
        if (expected.isEmpty()) return genericName ? Verdict.DISCOVERY_HINT : Verdict.REJECTED;
        if (advertised.isEmpty() && !genericName && advertisedName != null && !advertisedName.isBlank()) return Verdict.REJECTED;
        if (!advertised.isEmpty() && !expected.endsWith(advertised) && !advertised.endsWith(expected)) {
            return Verdict.OTHER_VEHICLE;
        }
        String tail = expected.substring(expected.length() - 2);
        boolean found = false;
        for (byte[] payload : manufacturerPayloads) {
            if (payload == null || payload.length < 6 || payload[0] != 6 || payload[1] == 0
                    || !asciiVin(payload[4]) || !asciiVin(payload[5])) continue;
            if (tail.charAt(0) != Character.toUpperCase((char) payload[4])
                    || tail.charAt(1) != Character.toUpperCase((char) payload[5])) return Verdict.OTHER_VEHICLE;
            found = true;
        }
        if (!found || !boundAddress && (advertised.length() != 3 || !advertised.equals(expected))) {
            return genericName ? Verdict.DISCOVERY_HINT : Verdict.REJECTED;
        }
        return Verdict.MATCHED;
    }

    private static String nameTail(String name) {
        if (name == null) return "";
        var match = NAME.matcher(name.trim());
        return match.matches() ? match.group(1).toUpperCase(Locale.ROOT) : "";
    }

    private static boolean asciiVin(byte value) {
        return value >= '0' && value <= '9' || value >= 'A' && value <= 'Z' || value >= 'a' && value <= 'z';
    }

    void clear() { seenNanos.clear(); }
}
