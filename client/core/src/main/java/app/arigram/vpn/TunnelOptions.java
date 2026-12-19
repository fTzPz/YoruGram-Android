package app.arigram.vpn;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Local-only configuration. Never derived from a downloaded subscription. */
final class TunnelOptions {
    static final int DEFAULT_MTU = 1380;
    final int mtu;
    final String resolver;
    final List<String> zones;

    private TunnelOptions(int mtu, String resolver, List<String> zones) {
        this.mtu = mtu;
        this.resolver = resolver;
        this.zones = Collections.unmodifiableList(zones);
    }

    static TunnelOptions parse(int mtu, String resolver, String domains) throws VpnInputException {
        if (mtu < 1280 || mtu > 1500 || resolver == null || domains == null
                || resolver.length() > 15 || domains.length() > 1024) throw invalid();
        List<String> zones = new ArrayList<>();
        if (resolver.isEmpty() && domains.isEmpty()) return new TunnelOptions(mtu, "", zones);
        // No DNS lookup, alternate numeric formats, loopback, public resolver or TUN range.
        String[] parts = resolver.split("[.]", -1);
        if (parts.length != 4) throw invalid();
        for (String part : parts) {
            if (!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part) > 255) throw invalid();
        }
        int second = Integer.parseInt(parts[1]);
        if (!(parts[0].equals("10") || (parts[0].equals("172") && second >= 16 && second <= 31)
                || (parts[0].equals("192") && second == 168)) || resolver.startsWith("10.73.0.")) throw invalid();
        for (String raw : domains.split(",", -1)) {
            String name = raw.trim().toLowerCase(Locale.ROOT);
            if (zones.size() >= 16 || zones.contains(name) || name.length() > 253
                    || !(name.endsWith(".internal") || name.endsWith(".lan") || name.endsWith(".home.arpa"))) throw invalid();
            for (String label : name.split("[.]", -1)) {
                if (!label.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) throw invalid();
            }
            zones.add(name);
        }
        return new TunnelOptions(mtu, resolver, zones);
    }

    private static VpnInputException invalid() {
        return new VpnInputException(VpnInputException.Code.ROUTING_UNAVAILABLE);
    }
}
