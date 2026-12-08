package app.arigram.vpn;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** Loopback TLS and a test-only replica of the pinned backend wire contract. */
public final class VpnPairingHttpsTest {
    private static final String UUID = "de305d54-75b4-431b-adb2-eb6b9e546014";
    private static final String MANIFEST = """
            {"version":1,"title":"AriVPN","expires_at":4000000000,"servers":[{
              "id":"test-node","name":"Test node","country":"DE","tier":"FREE","host":"2001:db8::1",
              "port":443,"server_name":"www.example.com","public_key":"hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo",
              "short_id":"deadbeef","transport":"vless_reality","uuid":"%s","fingerprint":"chrome","flow":"xtls-rprx-vision"
            }]}
            """.formatted(UUID);

    private static int checks;
    private static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
        checks++;
    }

    interface Call { void run() throws IOException; }
    private static void rejects(Call call) throws Exception {
        try { call.run(); throw new AssertionError("Invalid request was accepted"); }
        catch (IOException expected) { checks++; }
    }

    private static void fails(int status, int retry, Call call) throws Exception {
        try { call.run(); throw new AssertionError("Request did not return expected status"); }
        catch (VpnPairingClient.Failure e) { check(e.status == status && e.retryAfter == retry, "status and delay"); }
    }

    static final class Fixture {
        volatile String origin;
        volatile String proofDigest, tokenDigest;
        volatile int startStatus = 201, exchangeStatus = 202, subscriptionStatus = 503;
        volatile boolean registered, wrongVerification, cancelled, cancelWrongBody, expiredReceipt;
        volatile int cancelStatus = 202;
        volatile int followedRedirects, cancelRequests, revokeRequests;

        void handle(HttpExchange event) throws IOException {
            String path = event.getRequestURI().getRawPath();
            if (event.getRequestURI().getRawQuery() != null) { reply(event, 400, "{}"); return; }
            String bearer = event.getRequestHeaders().getFirst("Authorization");
            String method = event.getRequestMethod();
            JsonObject data = null;
            if (method.equals("POST")) {
                try (var input = event.getRequestBody()) {
                    data = JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                }
                if (bearer != null) { reply(event, 400, "{}"); return; }
            }
            switch (path) {
                case "/v1/vpn/pairings":
                    if (startStatus == 429) {
                        event.getResponseHeaders().set("Retry-After", "300");
                        reply(event, 429, "{}");
                        return;
                    }
                    proofDigest = data.get("proof_digest").getAsString();
                    tokenDigest = data.get("token_digest").getAsString();
                    if (data.size() != 4 || !"android".equals(data.get("platform").getAsString())
                            || !proofDigest.matches("[a-f0-9]{64}") || !tokenDigest.matches("[a-f0-9]{64}")
                            || proofDigest.equals(tokenDigest)) { reply(event, 400, "{}"); return; }
                    String verified = wrongVerification ? "https://wrong.arigram.test" : origin;
                    registered = false;
                    cancelled = false;
                    reply(event, 201, "{\"code\":\"ABCD-0123-EFGH\",\"verification_url\":\"" + verified
                            + "/#vpn-pairing\",\"expires_in\":300,\"interval\":3}");
                    return;
                case "/v1/vpn/pairings/cancel":
                    cancelRequests++;
                    if (data.size() != 1 || !proofDigest.equals(digest(data.get("proof").getAsString()))) {
                        reply(event, 400, "{}"); return;
                    }
                    if (cancelStatus == 202) {
                        cancelled = true;
                        if (!expiredReceipt) registered = false;
                    }
                    if (cancelStatus == 302) event.getResponseHeaders().set("Location", origin.replace("subscription", "wrong") + "/redirect");
                    reply(event, cancelStatus, cancelWrongBody ? "{\"state\":\"pending\"}" : "{\"state\":\"canceled\"}");
                    return;
                case "/v1/vpn/pairings/exchange":
                    if (cancelled) { reply(event, 404, "{}"); return; }
                    if (data.size() != 1 || !proofDigest.equals(digest(data.get("proof").getAsString()))) {
                        reply(event, 400, "{}"); return;
                    }
                    if (exchangeStatus == 202) event.getResponseHeaders().set("Retry-After", "7");
                    if (exchangeStatus == 200) registered = true;
                    reply(event, exchangeStatus, "{\"device_id\":\"0123456789abcdef0123456789abcdef\",\"expires_at\":4000000000,\"state\":\"pending\"}");
                    return;
                case "/v1/vpn/native/subscription":
                    if (method.equals("DELETE")) revokeRequests++;
                    if (!registered || bearer == null || !bearer.startsWith("Bearer ")
                            || !tokenDigest.equals(digest(bearer.substring(7)))) { reply(event, 401, "{}"); return; }
                    if (method.equals("DELETE")) { registered = false; reply(event, 202, "{}"); return; }
                    if (subscriptionStatus == 302) event.getResponseHeaders().set("Location", origin.replace("subscription", "wrong") + "/redirect");
                    reply(event, subscriptionStatus, subscriptionStatus == 503
                            ? "{\"detail\":\"Waiting for confirmed VPN nodes\"}" : MANIFEST);
                    return;
                case "/redirect":
                    followedRedirects++;
                    reply(event, 200, "{}");
                    return;
                default:
                    reply(event, 404, "{}");
            }
        }
    }

    public static void main(String[] args) throws Exception {
        var fixture = new Fixture();
        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(Path.of(args[0]))) { keys.load(input, "fixture".toCharArray()); }
        var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, "fixture".toCharArray());
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(keys);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(managers.getKeyManagers(), trust.getTrustManagers(), null);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext("/", fixture::handle);
        server.start();
        fixture.origin = "https://subscription.arigram.test:" + server.getAddress().getPort();
        var original = HttpsURLConnection.getDefaultSSLSocketFactory();
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(tls.getSocketFactory());
            VpnPairingClient client = new VpnPairingClient(fixture.origin + "/");
            VpnPairingClient.Pairing pairing = client.start("Test Android");
            check(pairing.code.equals("ABCD-0123-EFGH") && pairing.expiresIn == 300 && pairing.interval == 3
                    && pairing.verificationUrl.equals(fixture.origin + "/#vpn-pairing"), "approved origin, verified port and code");
            fixture.startStatus = 429;
            fails(429, 300, () -> client.start("Throttled Android"));
            fixture.startStatus = 201;
            fails(202, 7, () -> client.exchange(pairing));
            fixture.exchangeStatus = 409;
            fails(409, 0, () -> client.exchange(pairing));
            fixture.exchangeStatus = 200;
            VpnPairingClient.Access access = client.exchange(pairing);
            VpnPairingClient.Access restored = VpnPairingClient.Access.decode(access.encode());
            fails(503, 0, () -> client.subscription(restored));
            fixture.subscriptionStatus = 200;
            var subscription = client.subscription(restored);
            check(subscription.nodes.size() == 1 && subscription.expiresAt == 4000000000L
                    && subscription.nodes.get(0).host.equals("2001:db8::1")
                    && VpnSubscription.parse(subscription.selectedDocument("test-node")).nodes.get(0).userId.equals(UUID),
                    "native credential reconstructed under existing validation");
            fixture.exchangeStatus = 404;
            check(client.exchange(pairing).origin.equals(fixture.origin), "recovery after lost exchange response");
            fixture.subscriptionStatus = 503;
            check(client.exchange(pairing).origin.equals(fixture.origin), "recovery while awaiting node ACK");
            fixture.subscriptionStatus = 302;
            fails(302, 0, () -> client.subscription(restored));
            check(fixture.followedRedirects == 0, "bearer was not redirected");
            check(client.revoke(restored), "remote sign-out");
            fails(401, 0, () -> client.subscription(restored));
            fails(404, 0, () -> client.exchange(pairing));
            VpnPairingClient.Pairing cancelled = client.start("Canceled attempt");
            client.cancel(cancelled);
            fails(404, 0, () -> client.exchange(cancelled));
            int repeated = fixture.cancelRequests;
            client.cancel(cancelled);
            check(fixture.cancelRequests == repeated + 1 && !fixture.registered, "idempotent pending cancellation");
            VpnPairingClient.Pairing late = client.start("Late cancellation");
            fixture.exchangeStatus = 200;
            VpnPairingClient.Access lateAccess = client.exchange(late);
            client.cancel(late);
            fails(401, 0, () -> client.subscription(lateAccess));
            fails(404, 0, () -> client.exchange(late));
            VpnPairingClient.Pairing delayed = client.start("Expired cancellation receipt");
            VpnPairingClient.Access delayedAccess = client.exchange(delayed);
            fixture.expiredReceipt = true;
            int beforeFallback = fixture.revokeRequests;
            client.cancel(delayed);
            check(fixture.revokeRequests == beforeFallback + 1 && !fixture.registered, "token fallback after proof receipt expires");
            fails(401, 0, () -> client.subscription(delayedAccess));
            fixture.expiredReceipt = false;
            VpnPairingClient.Pairing cancelledRedirect = client.start("Cancellation redirect");
            fixture.cancelStatus = 302;
            fails(302, 0, () -> client.cancel(cancelledRedirect));
            check(fixture.followedRedirects == 0, "cancellation proof was not redirected");
            fixture.cancelStatus = 202;
            fixture.cancelWrongBody = true;
            rejects(() -> client.cancel(cancelledRedirect));
            fixture.cancelWrongBody = false;
            fixture.wrongVerification = true;
            rejects(() -> client.start("New attempt"));
            rejects(() -> new VpnPairingClient(fixture.origin.replace("subscription", "wrong")).start("Wrong hostname"));
            HttpsURLConnection.setDefaultSSLSocketFactory(original);
            rejects(() -> client.start("Untrusted CA"));
            rejects(() -> new VpnPairingClient("https://different.arigram.test").subscription(restored));
            for (String bad : new String[]{"http://vpn.example.com", "https://vpn.example.com@wrong.arigram.test",
                    "https://vpn.example.com?token=secret", "https://vpn.example.com/#vpn-pairing",
                    "https://vpn.example.com/path", "https://vpn.example.com:", "https://vpn.example.com:65536"}) {
                rejects(() -> new VpnPairingClient(bad));
            }
            rejects(() -> VpnSubscription.nativeManifest(MANIFEST.replace("\"uuid\":", "\"uuid\":\"bad\",\"uuid\":")));
            rejects(() -> VpnSubscription.nativeManifest(MANIFEST.replace("\"port\":443", "\"port\":\"443\"")));
            System.out.println("AriVPN native pairing: " + checks + " checks passed with local TLS backend fixtures.");
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(original);
            server.stop(0);
        }
    }

    private static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII))); }
        catch (Exception e) { throw new AssertionError(); }
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        try {
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        } finally { exchange.close(); }
    }
}
