package app.arigram.vpn;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import com.wireguard.config.Config;
import com.wireguard.crypto.KeyPair;

public final class WireGuardProfileTest {
    private static Config read(String text) throws Exception {
        return WireGuardProfile.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }
    private static void require(boolean passed) {
        if (!passed) {
            throw new AssertionError();
        }
    }
    public static void main(String[] args) throws Exception {
        String fixture = "[Interface]\nPrivateKey = " + new KeyPair().getPrivateKey().toBase64()
                + "\nAddress = 10.77.0.2/32, fd00::2/128\nDNS = 10.77.0.1\nMTU = 1280\n"
                + "ExcludedApplications = sample.app\n[Peer]\nPublicKey = " + new KeyPair().getPublicKey().toBase64()
                + "\nAllowedIPs = 0.0.0.0/0, ::/0\nEndpoint = 192.0.2.1:51820\n";
        Config profile = read(fixture);
        String packageName = "app.arigram.vpn.debug";
        Config appOnly = WireGuardProfile.route(profile, packageName, true);
        Config allApps = WireGuardProfile.route(profile, packageName, false);
        require(appOnly.getInterface().getIncludedApplications().equals(Set.of(packageName)));
        require(appOnly.getInterface().getExcludedApplications().isEmpty());
        require(allApps.getInterface().getIncludedApplications().isEmpty());
        require(allApps.getInterface().getExcludedApplications().isEmpty());
        require(appOnly.getInterface().getAddresses().size() == 2);
        require(appOnly.getInterface().getMtu().orElse(0) == 1280);
        require(appOnly.getPeers().equals(profile.getPeers()));
        Config selectedApps = WireGuardProfile.route(profile, packageName,
                VpnRoutingPolicy.of(VpnRoutingPolicy.Mode.INCLUDE, Set.of("com.example.browser", "org.telegram.messenger")));
        require(selectedApps.getInterface().getIncludedApplications().equals(Set.of(packageName, "com.example.browser", "org.telegram.messenger")));
        require(selectedApps.getInterface().getExcludedApplications().isEmpty());
        Config excludedApps = WireGuardProfile.route(profile, packageName,
                VpnRoutingPolicy.of(VpnRoutingPolicy.Mode.EXCLUDE, Set.of("com.example.browser")));
        require(excludedApps.getInterface().getExcludedApplications().equals(Set.of("com.example.browser")));
        require(excludedApps.getInterface().getIncludedApplications().isEmpty());
        require(excludedApps.getPeers().equals(profile.getPeers()));
        require(excludedApps.getInterface().getKeyPair().getPrivateKey().equals(profile.getInterface().getKeyPair().getPrivateKey()));
        Config restored = read(profile.toWgQuickString());
        require(restored.getInterface().getKeyPair().getPrivateKey().equals(profile.getInterface().getKeyPair().getPrivateKey()));
        require(restored.getInterface().getAddresses().equals(profile.getInterface().getAddresses()));
        require(restored.getInterface().getDnsServers().equals(profile.getInterface().getDnsServers()));
        require(restored.getPeers().equals(profile.getPeers()));
        try {
            read(fixture.replace("Endpoint", "# Endpoint"));
            throw new AssertionError("Profile without an endpoint was accepted");
        } catch (IOException expected) {
            System.out.println("Missing endpoint rejected");
        }
        try {
            WireGuardProfile.read(new ByteArrayInputStream(new byte[65537]));
            throw new AssertionError("Oversized profile was accepted");
        } catch (IOException expected) {
            System.out.println("Oversized profile rejected");
        }
        System.out.println("Standalone WireGuard profile, all/own/selected/excluded scopes and key/peer preservation passed");
    }
}
