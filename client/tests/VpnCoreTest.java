package app.arigram.vpn;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class VpnCoreTest {
    private static final String USER = "de305d54-75b4-431b-adb2-eb6b9e546014";
    private static final String KEY = "hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo";
    private static final String LINK = "vless://" + USER + "@vpn.example.com:443?type=tcp&security=reality&pbk=" + KEY
            + "&sni=www.example.com&sid=deadbeef&fp=chrome&flow=xtls-rprx-vision&encryption=none#Test%20node";
    private static final String JSON = "{\"version\":1,\"title\":\"AriVPN\",\"expires_at\":4000000000,\"servers\":["
            + "{\"id\":\"test-node\",\"name\":\"Test node\",\"country\":\"DE\",\"tier\":\"FREE\",\"transport\":\"vless_reality\",\"uri\":\"" + LINK + "\"}]}";
    private static int checks;
    interface Checked { void run() throws Exception; }
    private static void check(boolean condition, String name) { checks++; if (!condition) throw new AssertionError(name); }
    private static void reject(String name, Checked action) throws Exception {
        try { action.run(); throw new AssertionError(name + ": accepted"); }
        catch (VpnInputException expected) {
            check(expected.getCause() == null && expected.getMessage().matches("[A-Z_]+"), name + ": unsafe error");
        }
    }
    private static void invalid(String name, String text) throws Exception { reject(name, () -> VpnSubscription.parse(text)); }

    public static void main(String[] args) throws Exception {
        VpnSubscription subscription = VpnSubscription.parse(JSON);
        check(subscription.nodes.size() == 1 && subscription.expiresAt == 4000000000L, "backend manifest");
        check(subscription.find("test-node").name.equals("Test node"), "name metadata");
        check(subscription.nodes.get(0).matchesChecks("", "", 100), "v1 remains visible in unfiltered list");
        check(!subscription.nodes.get(0).matchesChecks("wifi", "", 100), "v1 has no tested networks");
        String orbit = JSON.replace("\"version\":1", "\"version\":2").replace("\"country\":\"DE\"",
                "\"country\":\"DE\",\"checks\":{\"wifi\":[\"youtube\"],\"t2_mobile\":[\"access\"]},\"checks_until\":200");
        VpnSubscription.Node tested = VpnSubscription.parse(orbit).find("test-node");
        check(tested.matchesChecks("wifi", "youtube", 100), "fresh wifi streaming result");
        check(tested.matchesChecks("t2_mobile", "", 100), "t2 has independent connectivity result");
        check(!tested.matchesChecks("t2_mobile", "youtube", 100), "no cross-network streaming label");
        check(!tested.matchesChecks("wifi", "youtube", 200), "hide stale labels");
        String services = orbit.replace("\"version\":2", "\"version\":3").replace("\"youtube\"", "\"youtube\",\"chatgpt\",\"discord\",\"telegram\",\"tiktok\"");
        check(VpnSubscription.parse(services).find("test-node").matchesChecks("wifi", "chatgpt", 100), "service v3 qualification");
        check(!VpnSubscription.parse(services).find("test-node").matchesChecks("t2_mobile", "chatgpt", 100), "service network isolation");
        invalid("v2 extended service rejected", services.replace("\"version\":3", "\"version\":2"));
        String games = services.replace("\"version\":3", "\"version\":4")
                .replace("\"youtube\"", "\"minecraft\",\"youtube\"")
                .replace("\"access\"", "\"access\",\"microsoft\"");
        VpnSubscription.Node qualified = VpnSubscription.parse(games).find("test-node");
        check(VpnSubscription.parse(games).nextChange(199) == 200, "refresh at the service deadline");
        check(VpnSubscription.parse(games).nextChange(200) == 4000000000L, "ignore stale checks");
        check(VpnSubscription.parse(games).nextChange(4000000000L) == Long.MAX_VALUE, "expired catalog does not redraw continuously");
        check(qualified.matchesChecks("wifi", "minecraft", 199), "Minecraft Wi-Fi");
        check(!qualified.matchesChecks("wifi", "microsoft", 100), "Minecraft does not prove sign-in");
        check(qualified.matchesChecks("t2_mobile", "microsoft", 100), "Microsoft sign-in on t2");
        check(!qualified.matchesChecks("t2_mobile", "minecraft", 100), "network isolation");
        check(!qualified.matchesChecks("", "minecraft", 200), "hide expired game checks");
        check(!qualified.matchesChecks("", "gaming", 100), "no implied generic gaming mark");
        invalid("v3 rejects game extensions", games.replace("\"version\":4", "\"version\":3"));
        invalid("v4 rejects unknown games", games.replace("minecraft", "minecraft2"));
        invalid("future version", games.replace("\"version\":4", "\"version\":6"));
        String video = games.replace("youtube", "streaming");
        invalid("streaming needs v5", video);
        VpnSubscription.Node streaming = VpnSubscription.parse(video.replace("\"version\":4", "\"version\":5")).find("test-node");
        check(streaming.matchesChecks("wifi", "streaming", 100), "independent v5 streaming");
        check(!streaming.matchesChecks("mobile", "streaming", 100), "Wi-Fi is not cellular");
        check(streaming.matchesChecks("mobile", "microsoft", 100), "mobile result");
        check(!streaming.matchesChecks("mobile", "microsoft", 200), "expired mobile result");
        invalid("unknown network", orbit.replace("\"wifi\"", "\"fabricated\""));
        invalid("duplicate qualification", orbit.replace("\"youtube\"", "\"youtube\",\"youtube\""));
        check(!subscription.toString().contains(USER) && !subscription.nodes.get(0).toString().contains(KEY), "safe metadata strings");
        VpnSubscription raw = VpnSubscription.parse(LINK);
        check(raw.expiresAt == 0 && !raw.isExpired(Long.MAX_VALUE), "raw expiry is unknown");
        String base64 = java.util.Base64.getEncoder().encodeToString(LINK.getBytes(StandardCharsets.UTF_8));
        String base64Url = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(LINK.getBytes(StandardCharsets.UTF_8));
        String expectedId = raw.nodes.get(0).id;
        check(VpnSubscription.parse(base64).nodes.get(0).id.equals(expectedId), "Base64 list preserves stable identity");
        check(VpnSubscription.parse(base64Url).nodes.get(0).id.equals(expectedId), "URL-safe Base64 list");
        check(VpnSubscription.parse(base64.substring(0, 40) + "\r\n" + base64.substring(40)).nodes.get(0).id.equals(expectedId), "wrapped Base64 list");
        invalid("encoded managed JSON", java.util.Base64.getEncoder().encodeToString(JSON.getBytes(StandardCharsets.UTF_8)));
        invalid("nested Base64", java.util.Base64.getEncoder().encodeToString(base64.getBytes(StandardCharsets.UTF_8)));
        invalid("encoded insecure profile", java.util.Base64.getEncoder().encodeToString(LINK.replace("security=reality", "security=tls").getBytes(StandardCharsets.UTF_8)));
        invalid("encoded duplicate profile", java.util.Base64.getEncoder().encodeToString((LINK + "\n" + LINK).getBytes(StandardCharsets.UTF_8)));
        invalid("mixed alphabet", "+_AA");
        invalid("invalid padding", "AAAA=");
        invalid("noncanonical trailing bits", "AB==");
        invalid("invalid Base64 UTF-8", java.util.Base64.getEncoder().encodeToString(new byte[]{(byte) 0xc0, (byte) 0xaf}));

        check(VpnSubscription.parse(subscription.selectedDocument("test-node")).expiresAt == subscription.expiresAt, "IPC preserves expiry");
        check(VpnSubscription.parse(raw.selectedDocument(raw.nodes.get(0).id)).nodes.get(0).id.equals(raw.nodes.get(0).id), "raw roundtrip stable selection");
        check(VpnSubscription.parse(LINK.replace("vpn.example.com", "[2001:db8::2]")).nodes.get(0).host.equals("2001:db8::2"), "IPv6 endpoint");
        check(VpnSubscription.parse(LINK.replace("Test%20node", "%D0%A3%D0%B7%D0%B5%D0%BB")).nodes.get(0).name.equals("Узел"), "UTF-8 label");
        invalid("duplicate JSON key", JSON.replace("\"version\":1", "\"version\":1,\"version\":1"));
        invalid("duplicate node id", JSON.replace("}]}", "}," + JSON.substring(JSON.indexOf("[{\"") + 1, JSON.length() - 2) + "]}"));
        invalid("wrong schema", JSON.replace("\"version\":1", "\"version\":2"));
        invalid("string version", JSON.replace("\"version\":1", "\"version\":\"1\""));
        invalid("fractional expiry", JSON.replace("4000000000", "4000000000.0"));
        invalid("unknown root setting", JSON.replace("\"version\":1", "\"routing\":{},\"version\":1"));
        invalid("unknown server setting", JSON.replace("\"country\":\"DE\"", "\"allowInsecure\":true,\"country\":\"DE\""));
        invalid("JSON comments", JSON.replace("\"version\"", "/* comment */\"version\""));
        invalid("trailing JSON", JSON + "{}");
        invalid("trailing comma", JSON.replace("\"title\":\"AriVPN\"", "\"title\":\"AriVPN\", "));
        invalid("mismatched node label", JSON.replace("\"name\":\"Test node\"", "\"name\":\"Other\""));
        invalid("bidi label", LINK.replace("Test%20node", "%E2%80%AEhidden"));
        invalid("bad UTF-8", LINK.replace("Test%20node", "%C0%AF"));
        invalid("insecure extra", LINK.replace("#", "&allowInsecure=1#"));
        invalid("duplicate query", LINK.replace("#", "&fp=chrome#"));
        invalid("encoded duplicate query", LINK.replace("#", "&%66p=chrome#"));
        invalid("non-REALITY transport", LINK.replace("security=reality", "security=tls"));
        invalid("unsupported transport", LINK.replace("type=tcp", "type=ws"));
        invalid("wrong flow", LINK.replace("xtls-rprx-vision", "xtls-rprx-direct"));
        invalid("incorrect key bits", LINK.replace(KEY, KEY.substring(0, 42) + "p"));
        invalid("zero key", LINK.replace(KEY, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"));
        invalid("UUID not version 4", LINK.replace("431b-adb2", "531b-adb2"));
        invalid("port zero", LINK.replace(":443?", ":0?"));
        invalid("missing port", LINK.replace(":443?", "?"));
        invalid("IPv6 zone", LINK.replace("vpn.example.com", "[fe80::1%25eth0]"));
        invalid("ambiguous IPv4", LINK.replace("vpn.example.com", "127.01.0.1"));
        invalid("path", LINK.replace(":443?", ":443/path?"));
        invalid("odd short id", LINK.replace("deadbeef", "abc"));
        invalid("IP SNI", LINK.replace("sni=www.example.com", "sni=1.1.1.1"));
        StringBuilder largeList = new StringBuilder();
        for (int i = 0; i < VpnSubscription.MAX_LOCAL_NODES; i++) {
            largeList.append(LINK.replace("vpn.example.com", "node" + i + ".example.com")).append('\n');
        }
        VpnSubscription large = VpnSubscription.parse(largeList.toString());
        check(large.nodes.size() == VpnSubscription.MAX_LOCAL_NODES, "bounded large local catalogue");
        check(VpnSubscription.parse(java.util.Base64.getEncoder().encodeToString(largeList.toString().getBytes(StandardCharsets.UTF_8))).nodes.size()
                == VpnSubscription.MAX_LOCAL_NODES, "bounded large Base64 catalogue");
        invalid("too many distinct local profiles", largeList + LINK);
        invalid("oversize", "x".repeat(VpnSubscription.MAX_BYTES + 1));
        reject("invalid UTF-8 stream", () -> VpnSubscription.read(new ByteArrayInputStream(new byte[]{(byte) 0xc0, (byte) 0xaf})));
        VpnSubscription expired = VpnSubscription.parse(JSON.replace("4000000000", "1"));
        check(expired.isExpired(2), "expired catalogue remains viewable");
        reject("expired connection", () -> VpnXrayConfig.localSocks(expired, "test-node", 1080, 2));
        reject("expired TUN connection", () -> VpnXrayConfig.protectedTun(expired, "test-node", 5, 2));
        reject("negative TUN fd", () -> VpnXrayConfig.protectedTun(subscription, "test-node", -1, 2));
        reject("unknown node", () -> VpnXrayConfig.localSocks(subscription, "missing", 1080, 2));
        JsonObject socks = JsonParser.parseString(VpnXrayConfig.localSocks(subscription, "test-node", 1080, 2)).getAsJsonObject();
        check(socks.getAsJsonArray("inbounds").get(0).getAsJsonObject().get("listen").getAsString().equals("127.0.0.1"), "SOCKS loopback only");
        check(socks.getAsJsonArray("outbounds").size() == 1 && !socks.has("routing"), "no imported direct route");
        JsonObject tun = JsonParser.parseString(VpnXrayConfig.protectedTun(subscription, "test-node", 5, 2)).getAsJsonObject();
        check(tun.getAsJsonObject("env").get("xray.tun.fd").getAsString().equals("5"), "TUN FD inside config");
        check(!tun.toString().contains("allowInsecure") && !tun.toString().contains("autoOutboundsInterface"), "no insecure TLS or Android auto interface");

        TunnelOptions local = TunnelOptions.parse(1280, "10.1.0.53", "Office.internal, lab.home.arpa");
        JsonObject split = JsonParser.parseString(VpnXrayConfig.protectedTun(subscription, "test-node", 5, 2, local)).getAsJsonObject();
        JsonObject dns = split.getAsJsonObject("dns");
        check(dns.get("disableFallbackIfMatch").getAsBoolean(), "no public DNS fallback on a zone match");
        JsonObject resolver = dns.getAsJsonArray("servers").get(1).getAsJsonObject();
        check(resolver.get("skipFallback").getAsBoolean(), "no general queries to private resolver");
        check(resolver.getAsJsonArray("domains").get(0).getAsString().equals("domain:office.internal"), "bounded suffix match");
        check(split.getAsJsonArray("inbounds").get(0).getAsJsonObject().getAsJsonObject("settings").get("mtu").getAsInt() == 1280, "minimum IPv6 MTU");
        for (String host : new String[]{"", "example.com", "127.0.0.1", "10.73.0.2", "8.8.8.8", "10.0.0.300", "010.0.0.1", "172.32.0.1"})
            reject("resolver", () -> TunnelOptions.parse(1380, host, "office.internal"));
        for (String zones : new String[]{"", "com", "example.org", "office.lan,", "*.lan", "a.lan,A.lan", "x..lan", "regexp:.*.lan"})
            reject("zone", () -> TunnelOptions.parse(1380, "192.168.1.1", zones));
        reject("small MTU", () -> TunnelOptions.parse(1279, "", ""));
        reject("large MTU", () -> TunnelOptions.parse(1501, "", ""));
        String url = "https://account.example.com/v1/vpn/sub/" + "a".repeat(43);
        VpnSubscriptionSource source = VpnSubscriptionSource.parse(url + "?format=vless");
        check(VpnSubscriptionSource.parse(url + "?format=plain").addressForEncryptedStorage().equals(url + "?format=arigram"), "plain link normalizes to managed JSON");
        check(source.origin.equals("https://account.example.com") && !source.toString().contains("a".repeat(43)), "redacted source");
        for (String bad : new String[]{url.replace("https:", "http:"), url + "#fragment", url + "?format=arigram&format=vless",
                url.replace("account.example.com", "user@account.example.com"), url.replace("account.example.com", "127.0.0.1"),
                url.replace("account.example.com", "account.example.com:443"), url.replace("/v1/vpn/sub/", "/v1/vpn/sub/../"), url + "/"}) {
            reject("source policy", () -> VpnSubscriptionSource.parse(bad));
        }

        VpnSubscriptionState state = new VpnSubscriptionState();
        long first = state.begin(); state.apply(first, subscription, source, 10);
        check(state.selected().id.equals("test-node") && state.canUse(11), "initial selection");
        long older = state.begin(), newer = state.begin();
        check(!state.apply(older, expired, null, 12), "ignore stale success");
        state.fail(newer, VpnInputException.Code.FETCH_FAILED);
        check(state.subscription() == subscription && state.source() == source && state.canUse(11), "failed refresh preserves valid profile");
        long rejected = state.begin(); state.fail(rejected, VpnInputException.Code.SUBSCRIPTION_UNAVAILABLE);
        check(!state.canUse(11), "server withdrawal prevents reconnect with saved profile");
        long retry = state.begin();
        check(!state.canUse(11), "retry does not clear a server withdrawal");
        state.fail(retry, VpnInputException.Code.FETCH_FAILED);
        check(!state.canUse(11), "network failure after withdrawal does not enable reconnect");
        long restored = state.begin(); state.apply(restored, subscription, source, 13);
        check(state.canUse(14) && state.selected().id.equals("test-node"), "restore after validated update");
        long pending = state.begin(); state.fail(pending, VpnInputException.Code.NODES_PENDING);
        check(!state.canUse(14), "the backend must confirm that an assigned node is ready");
        long forgotten = state.begin(); state.forget();
        check(!state.apply(forgotten, subscription, source, 14) && state.subscription() == null, "forget invalidates in-flight result");

        SavedVpnSubscription savedLocal = SavedVpnSubscription.decode(
                new SavedVpnSubscription(subscription, null, "test-node", 123).encode());
        state.restore(savedLocal);
        check(state.canUse(124) && !state.canUse(4000000000L) && state.updatedAt() == 123,
                "local catalogue restores selection, update time and expiry");
        check(state.selected().id.equals("test-node") && state.source() == null, "local catalogue restores its selected node");
        byte[] managedPayload = new SavedVpnSubscription(subscription, source, "test-node", 456).encode();
        check(!new String(managedPayload, StandardCharsets.UTF_8).contains(USER), "managed cache omits node credentials");
        SavedVpnSubscription savedManaged = SavedVpnSubscription.decode(managedPayload);
        VpnSubscriptionState afterRestart = new VpnSubscriptionState();
        afterRestart.restore(savedManaged);
        check(!afterRestart.canUse(457) && afterRestart.subscription() == null && afterRestart.selectedId().equals("test-node"),
                "managed subscription needs fresh server confirmation after restart");
        check(afterRestart.source().addressForEncryptedStorage().equals(url + "?format=arigram"), "restores confirmed source");
        afterRestart.apply(afterRestart.begin(), subscription, source, 457);
        check(afterRestart.canUse(458) && afterRestart.selected().id.equals("test-node"), "validated refresh uses restored selection");
        byte[] rawPayload = new SavedVpnSubscription(raw, null, raw.nodes.get(0).id, 1).encode();
        check(SavedVpnSubscription.decode(rawPayload).local.expiresAt == 0, "raw local profile restores unknown expiry");

        try (VpnEngineLifecycle lifecycle = new VpnEngineLifecycle(() -> {}, 5000, 1000)) {
            lifecycle.beginStart(); check(lifecycle.mayCloseOriginalFd(), "fd owned before native attempt");
            lifecycle.nativeAttempted(); lifecycle.beginStop();
            check(!lifecycle.mayCloseOriginalFd(), "stop during failed native start must not double close fd");
            lifecycle.nativeSucceeded(); check(lifecycle.mayCloseOriginalFd(), "successful native run restores borrowed fd contract");
        }
        CountDownLatch blocked = new CountDownLatch(1), release = new CountDownLatch(1), killed = new CountDownLatch(1);
        var worker = Executors.newSingleThreadExecutor();
        worker.execute(() -> { blocked.countDown(); try { release.await(); } catch (InterruptedException ignored) {} });
        check(blocked.await(1, TimeUnit.SECONDS), "native worker blocked");
        try (VpnEngineLifecycle lifecycle = new VpnEngineLifecycle(killed::countDown, 5000, 50)) {
            lifecycle.beginStart(); lifecycle.nativeAttempted(); lifecycle.beginStop();
            check(killed.await(2, TimeUnit.SECONDS) && release.getCount() == 1, "independent stop deadline while worker blocked");
        } finally { release.countDown(); worker.shutdownNow(); }
        CountDownLatch startupKilled = new CountDownLatch(1);
        try (VpnEngineLifecycle lifecycle = new VpnEngineLifecycle(startupKilled::countDown, 50, 5000)) {
            lifecycle.beginStart(); check(startupKilled.await(2, TimeUnit.SECONDS), "independent startup deadline");
        }
        CountDownLatch expiryKilled = new CountDownLatch(1);
        try (VpnEngineLifecycle lifecycle = new VpnEngineLifecycle(expiryKilled::countDown, 5000, 50)) {
            lifecycle.beginStart(); lifecycle.nativeAttempted(); lifecycle.nativeSucceeded();
            lifecycle.expireAfter(20, () -> { /* Android main looper has not processed the posted stop. */ });
            check(expiryKilled.await(2, TimeUnit.SECONDS), "grant expiry tears down without Android looper cooperation");
        }
        if (args.length == 1) {
            Path output = Path.of(args[0]);
            Files.writeString(output.resolve("socks.json"), socks.toString(), StandardCharsets.UTF_8);
            // Exercise the real DNS + routing parser with a Linux-compatible inbound.
            split.add("inbounds", socks.getAsJsonArray("inbounds"));
            Files.writeString(output.resolve("split.json"), split.toString(), StandardCharsets.UTF_8);
            Files.writeString(output.resolve("tun.json"), tun.toString(), StandardCharsets.UTF_8);
        }
        System.out.println("AriVPN core: " + checks + " meaningful checks passed (parser, source policy, expiry, atomic updates, protected config, lifecycle deadlines).");
    }
}
