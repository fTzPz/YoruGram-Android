package app.arigram.vpn;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class VpnRoutingTest {
    private static int checks;
    private static void check(boolean value, String name) { if (!value) throw new AssertionError(name); checks++; }
    private static final class Routes implements VpnRoutingPolicy.Routes {
        final List<String> included = new ArrayList<>(), excluded = new ArrayList<>();
        public void include(String name) { included.add(name); }
        public void exclude(String name) { excluded.add(name); }
    }
    private interface Failing { void run() throws Exception; }
    private static void rejects(Failing task, String name) throws Exception {
        try { task.run(); throw new AssertionError(name); }
        catch (IOException expected) { checks++; }
    }
    public static void main(String[] args) throws Exception {
        String self = "app.arigram.vpn.debug";
        Routes all = new Routes(); VpnRoutingPolicy.all().apply(self, all);
        check(all.included.isEmpty() && all.excluded.isEmpty(), "All-app mode has no hidden exclusions");
        VpnRoutingPolicy selected = VpnRoutingPolicy.of(VpnRoutingPolicy.Mode.INCLUDE, List.of("org.telegram.messenger", "com.example.browser"));
        Routes include = new Routes(); selected.apply(self, include);
        check(include.included.equals(List.of(self, "com.example.browser", "org.telegram.messenger")) && include.excluded.isEmpty(), "Selected apps and own HTTPS probe are tunneled");
        Routes exclude = new Routes(); VpnRoutingPolicy.of(VpnRoutingPolicy.Mode.EXCLUDE, List.of("com.example.browser")).apply(self, exclude);
        check(exclude.excluded.equals(List.of("com.example.browser")) && exclude.included.isEmpty(), "Excluded applications alone bypass VPN");
        Routes own = new Routes(); VpnRoutingPolicy.of(VpnRoutingPolicy.Mode.INCLUDE, List.of(self)).apply(self, own);
        check(own.included.equals(List.of(self)), "Own app never added twice");
        rejects(() -> VpnRoutingPolicy.of(VpnRoutingPolicy.Mode.EXCLUDE, List.of(self)).apply(self, new Routes()), "Own probe cannot bypass VPN");
        check(VpnRoutingPolicy.decode(selected.encode()).encode().equals(selected.encode()), "Durable policy round trip");
        check(VpnRoutingPolicy.decode(VpnRoutingPolicy.all().encode()).mode == VpnRoutingPolicy.Mode.ALL, "All-app durable policy round trip");
        rejects(() -> VpnRoutingPolicy.of(VpnRoutingPolicy.Mode.INCLUDE, List.of()), "Empty selected list cannot silently mean all apps");
        rejects(() -> VpnRoutingPolicy.of(VpnRoutingPolicy.Mode.EXCLUDE, List.of()), "Empty excluded list is explicit all-app mode instead");
        rejects(() -> VpnRoutingPolicy.of(VpnRoutingPolicy.Mode.ALL, List.of(self)), "All-app mode rejects an ignored list");
        rejects(() -> VpnRoutingPolicy.of(VpnRoutingPolicy.Mode.INCLUDE, List.of(self, self)), "Duplicate packages rejected");
        rejects(() -> VpnRoutingPolicy.decode("ARIVPN-ROUTES-1\nUNKNOWN"), "Unknown mode rejected");
        rejects(() -> VpnRoutingPolicy.decode("ARIVPN-ROUTES-1\nALL\n"), "Trailing data rejected");
        rejects(() -> VpnRoutingPolicy.decode(null), "Missing service routing policy rejected");
        rejects(() -> VpnRoutingPolicy.decode("x".repeat(26001)), "Oversized policy rejected");
        for (String invalid : List.of("org.telegram.*", "org.telegram\nALL", "org..telegram", "com.example/app", "x".repeat(256)))
            rejects(() -> VpnRoutingPolicy.of(VpnRoutingPolicy.Mode.INCLUDE, List.of(invalid)), "Invalid package rejected");
        List<String> many = new ArrayList<>(); for (int i = 0; i < 101; i++) many.add("com.example.app" + i);
        rejects(() -> VpnRoutingPolicy.of(VpnRoutingPolicy.Mode.INCLUDE, many), "Unbounded app collection rejected");
        try {
            selected.apply(self, new VpnRoutingPolicy.Routes() {
                public void include(String name) throws Exception { throw new IOException(); }
                public void exclude(String name) throws Exception { throw new IOException(); }
            });
            throw new AssertionError("Missing application must abort establishment");
        } catch (IOException expected) { checks++; }
        String abc = VpnIntegrity.sha256(new ByteArrayInputStream("abc".getBytes(StandardCharsets.US_ASCII)));
        check(abc.equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"), "Installed-file SHA-256 known vector");
        check(VpnIntegrity.trustedSigner(abc, List.of(abc)), "Exact pinned signing certificate accepted");
        check(!VpnIntegrity.trustedSigner("", List.of(abc)), "Unconfigured reference cannot be trusted");
        check(!VpnIntegrity.trustedSigner(abc, List.of("0".repeat(64))), "Resigned package mismatch reported");
        check(!VpnIntegrity.trustedSigner(abc, List.of(abc, "0".repeat(64))), "Unexpected additional signer not ignored");
        check(!VpnIntegrity.trustedSigner(abc, List.of()), "No signing evidence cannot pass");
        System.out.println("AriVPN routing and integrity: " + checks + " JVM checks passed; no Android runtime claim.");
    }
}
