package com.otrong.carcontrol.phone;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Recent verified addresses scoped to one vehicle card, most recent first. */
final class GalaxyKeyAddresses {
    private static final int LIMIT = 4;
    private static final Pattern ADDRESS = Pattern.compile("[0-9A-F]{2}(:[0-9A-F]{2}){5}");
    private final List<String> confirmed;

    GalaxyKeyAddresses(String active, String saved) {
        List<String> addresses = new ArrayList<>(LIMIT);
        add(addresses, active);
        if (saved != null) {
            for (String address : saved.split(",")) {
                if (addresses.size() == LIMIT) break;
                add(addresses, address);
            }
        }
        confirmed = List.copyOf(addresses);
    }

    private static void add(List<String> addresses, String address) {
        if (address == null) return;
        String normalized = address.toUpperCase(Locale.ROOT);
        if (ADDRESS.matcher(normalized).matches() && !addresses.contains(normalized)) addresses.add(normalized);
    }

    static boolean isValidAddress(String address) {
        return address != null && ADDRESS.matcher(address.toUpperCase(Locale.ROOT)).matches();
    }

    boolean contains(String address) { return confirmed.contains(address); }

    static GalaxyKeyAddresses reviewedForReturn(String active, GalaxyKeyAddresses legacy, String saved) {
        if (saved != null) return new GalaxyKeyAddresses("", saved);
        return new GalaxyKeyAddresses(legacy.encode().equalsIgnoreCase(active) ? active : "", "");
    }

    String mostRecent() { return confirmed.isEmpty() ? "" : confirmed.get(0); }

    boolean canRestore(GalaxyKeyPeer live, String savedName, boolean officialConfirmsAddress) {
        if (GalaxyKeyPeer.namesConflict(savedName, live.name())) return false;
        return contains(live.address()) || officialConfirmsAddress && live.hasVehicleSuffix()
                && live.name().equalsIgnoreCase(savedName);
    }

    String encode() { return String.join(",", confirmed); }
}
