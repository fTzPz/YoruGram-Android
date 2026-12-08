package app.arigram.vpn;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/** One explicit per-app policy shared by REALITY and WireGuard. */
final class VpnRoutingPolicy {
    enum Mode { ALL, INCLUDE, EXCLUDE }
    interface Routes {
        void include(String packageName) throws Exception;
        void exclude(String packageName) throws Exception;
    }
    final Mode mode;
    final List<String> packages;

    private VpnRoutingPolicy(Mode mode, List<String> packages) {
        this.mode = mode;
        this.packages = Collections.unmodifiableList(packages);
    }

    static VpnRoutingPolicy all() { return new VpnRoutingPolicy(Mode.ALL, new ArrayList<>()); }

    static VpnRoutingPolicy of(Mode mode, Collection<String> packages) throws IOException {
        if (mode == null || packages == null || packages.size() > 100) throw new IOException();
        TreeSet<String> unique = new TreeSet<>();
        for (String name : packages) {
            if (!validPackage(name) || !unique.add(name)) throw new IOException();
        }
        if ((mode == Mode.ALL) != unique.isEmpty()) throw new IOException();
        return new VpnRoutingPolicy(mode, new ArrayList<>(unique));
    }

    String encode() { return "ARIVPN-ROUTES-1\n" + mode.name() + (packages.isEmpty() ? "" : "\n" + String.join("\n", packages)); }

    static VpnRoutingPolicy decode(String encoded) throws IOException {
        if (encoded == null || encoded.length() > 26000) throw new IOException();
        String[] parts = encoded.split("\n", -1);
        if (parts.length < 2 || !parts[0].equals("ARIVPN-ROUTES-1")) throw new IOException();
        Mode mode;
        try { mode = Mode.valueOf(parts[1]); } catch (IllegalArgumentException e) { throw new IOException(); }
        List<String> packages = new ArrayList<>();
        for (int i = 2; i < parts.length; i++) packages.add(parts[i]);
        return of(mode, packages);
    }

    void apply(String ownPackage, Routes routes) throws Exception {
        if (!validPackage(ownPackage) || (mode == Mode.EXCLUDE && packages.contains(ownPackage))) throw new IOException();
        if (mode == Mode.INCLUDE) {
            // Probes from AriVPN must follow the tunnel, even with a selected-app allowlist.
            routes.include(ownPackage);
            for (String name : packages) if (!name.equals(ownPackage)) routes.include(name);
        } else if (mode == Mode.EXCLUDE) {
            for (String name : packages) routes.exclude(name);
        }
    }

    private static boolean validPackage(String name) {
        return name != null && name.length() <= 255 && name.matches("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)+");
    }
}
