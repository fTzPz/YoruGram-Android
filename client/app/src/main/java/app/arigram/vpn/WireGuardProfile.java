package app.arigram.vpn;

import com.wireguard.config.Config;
import com.wireguard.config.Interface;
import com.wireguard.config.Peer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.IOException;

/** The same explicit routing policy as AriGram's existing WireGuard path. */
final class WireGuardProfile {
    private WireGuardProfile() { }

    static Config read(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (output.size() + count > 65536) throw new IOException("profile_too_large");
            output.write(buffer, 0, count);
        }
        Config profile = Config.parse(new ByteArrayInputStream(output.toByteArray()));
        if (profile.getInterface().getAddresses().isEmpty() || profile.getPeers().isEmpty()) {
            throw new IOException("invalid_profile");
        }
        for (Peer peer : profile.getPeers()) {
            if (!peer.getEndpoint().isPresent() || peer.getAllowedIps().isEmpty()) throw new IOException("invalid_profile");
        }
        return profile;
    }

    static Config route(Config profile, String appPackage, boolean appOnly) throws Exception {
        return route(profile, appPackage, appOnly
                ? VpnRoutingPolicy.of(VpnRoutingPolicy.Mode.INCLUDE, java.util.List.of(appPackage)) : VpnRoutingPolicy.all());
    }

    static Config route(Config profile, String appPackage, VpnRoutingPolicy policy) throws Exception {
        Interface original = profile.getInterface();
        Interface.Builder settings = new Interface.Builder()
                .setKeyPair(original.getKeyPair()).addAddresses(original.getAddresses())
                .addDnsServers(original.getDnsServers()).addDnsSearchDomains(original.getDnsSearchDomains());
        if (original.getMtu().isPresent()) settings.setMtu(original.getMtu().get());
        if (original.getListenPort().isPresent()) settings.setListenPort(original.getListenPort().get());
        policy.apply(appPackage, new VpnRoutingPolicy.Routes() {
            public void include(String name) { settings.includeApplication(name); }
            public void exclude(String name) { settings.excludeApplication(name); }
        });
        return new Config.Builder().setInterface(settings.build()).addPeers(profile.getPeers()).build();
    }
}
