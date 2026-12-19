package app.arigram.vpn;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Converts approved fields into core configuration; never executes downloaded JSON. */
public final class VpnXrayConfig {
    public static final String CORE_VERSION = "26.11.9";
    private VpnXrayConfig() { }

    public static String localSocks(VpnSubscription subscription, String nodeId, int port, long now) throws VpnInputException {
        if (port < 1 || port > 65535) throw VpnSubscription.invalid();
        JsonObject config = base(subscription, nodeId, now);
        JsonObject inbound = new JsonObject();
        inbound.addProperty("tag", "arivpn-local");
        inbound.addProperty("listen", "127.0.0.1");
        inbound.addProperty("port", port);
        inbound.addProperty("protocol", "socks");
        JsonObject settings = new JsonObject();
        settings.addProperty("auth", "noauth");
        settings.addProperty("udp", false);
        inbound.add("settings", settings);
        JsonArray inbounds = new JsonArray(); inbounds.add(inbound);
        config.add("inbounds", inbounds);
        return config.toString();
    }

    /** For a protected Android VpnService FD, owned by the calling private process. */
    public static String protectedTun(VpnSubscription subscription, String nodeId, int fd, long now) throws VpnInputException {
        return protectedTun(subscription, nodeId, fd, now, TunnelOptions.parse(TunnelOptions.DEFAULT_MTU, "", ""));
    }

    static String protectedTun(VpnSubscription subscription, String nodeId, int fd, long now,
                               TunnelOptions options) throws VpnInputException {
        if (fd < 0) throw VpnSubscription.invalid();
        JsonObject config = base(subscription, nodeId, now);
        JsonObject environment = new JsonObject();
        environment.addProperty("xray.tun.fd", Integer.toString(fd));
        config.add("env", environment);
        JsonObject inbound = new JsonObject();
        inbound.addProperty("tag", "arivpn-tun"); inbound.addProperty("protocol", "tun");
        JsonObject settings = new JsonObject(); settings.addProperty("mtu", options.mtu);
        inbound.add("settings", settings);
        JsonArray inbounds = new JsonArray(); inbounds.add(inbound); config.add("inbounds", inbounds);
        JsonObject dns = new JsonObject();
        JsonArray servers = new JsonArray(); servers.add("https://1.1.1.1/dns-query");
        if (!options.zones.isEmpty()) {
            JsonObject internal = new JsonObject();
            internal.addProperty("address", options.resolver);
            internal.addProperty("skipFallback", true);
            JsonArray domains = new JsonArray();
            for (String zone : options.zones) domains.add("domain:" + zone);
            internal.add("domains", domains);
            servers.add(internal);
            dns.addProperty("disableFallbackIfMatch", true);
        }
        dns.add("servers", servers); dns.addProperty("queryStrategy", "UseIP"); config.add("dns", dns);
        JsonObject dnsOutbound = new JsonObject();
        dnsOutbound.addProperty("tag", "arivpn-dns"); dnsOutbound.addProperty("protocol", "dns");
        JsonObject dnsSettings = new JsonObject(); dnsSettings.addProperty("nonIPQuery", "reject");
        dnsOutbound.add("settings", dnsSettings); config.getAsJsonArray("outbounds").add(dnsOutbound);
        JsonObject dnsRule = new JsonObject();
        dnsRule.addProperty("type", "field"); dnsRule.addProperty("port", "53");
        // Resolver queries must leave through VLESS, never recurse into the DNS outbound.
        JsonArray fromTun = new JsonArray(); fromTun.add("arivpn-tun");
        dnsRule.add("inboundTag", fromTun);
        dnsRule.addProperty("outboundTag", "arivpn-dns");
        JsonArray rules = new JsonArray(); rules.add(dnsRule);
        JsonObject routing = new JsonObject(); routing.add("rules", rules); config.add("routing", routing);
        return config.toString();
    }

    private static JsonObject base(VpnSubscription subscription, String nodeId, long now) throws VpnInputException {
        if (subscription == null || subscription.find(nodeId) == null) throw VpnSubscription.invalid();
        if (subscription.isExpired(now)) throw VpnSubscription.error(VpnInputException.Code.EXPIRED);
        VpnSubscription.Node node = subscription.find(nodeId);
        JsonObject config = new JsonObject();
        JsonObject log = new JsonObject();
        log.addProperty("loglevel", "none"); log.addProperty("access", "none"); log.addProperty("error", "none");
        config.add("log", log);
        JsonObject outbound = new JsonObject();
        outbound.addProperty("tag", "arivpn-vless"); outbound.addProperty("protocol", "vless");
        JsonObject settings = new JsonObject();
        settings.addProperty("address", node.host); settings.addProperty("port", node.port);
        settings.addProperty("id", node.userId); settings.addProperty("encryption", "none");
        settings.addProperty("flow", "xtls-rprx-vision");
        outbound.add("settings", settings);
        JsonObject reality = new JsonObject();
        reality.addProperty("serverName", node.serverName); reality.addProperty("fingerprint", "chrome");
        reality.addProperty("password", node.publicKey); reality.addProperty("shortId", node.shortId);
        JsonObject stream = new JsonObject();
        stream.addProperty("network", "raw"); stream.addProperty("security", "reality");
        stream.add("realitySettings", reality); outbound.add("streamSettings", stream);
        JsonArray outbounds = new JsonArray(); outbounds.add(outbound); config.add("outbounds", outbounds);
        return config;
    }
}
