package app.arigram.vpn;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

/** Real loopback TLS, a private test CA, and normal hostname verification. */
public final class VpnHttpsTest {
    private static final String URL = "https://subscription.arigram.test/v1/vpn/sub/" + "a".repeat(43);
    private static String document() {
        String link = "vless://de305d54-75b4-431b-adb2-eb6b9e546014@vpn.example.com:443?type=tcp&security=reality"
                + "&pbk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&sni=www.example.com&sid=deadbeef&fp=chrome"
                + "&flow=xtls-rprx-vision&encryption=none#Test%20node";
        return "{\"version\":1,\"title\":\"AriVPN\",\"expires_at\":4000000000,\"servers\":[{\"id\":\"test-node\","
                + "\"name\":\"Test node\",\"country\":\"DE\",\"tier\":\"FREE\",\"transport\":\"vless_reality\",\"uri\":\"" + link + "\"}]}";
    }
    private static int checks;
    private static VpnSubscriptionSource.ConnectionFactory connectionFactory;
    private static void reject(VpnSubscriptionSource source, VpnInputException.Code code) throws Exception {
        try { source.fetch(connectionFactory); throw new AssertionError("request should fail"); }
        catch (VpnInputException e) {
            if (e.code != code || e.getCause() != null) throw new AssertionError("unexpected safe error code");
            checks++;
        }
    }
    public static void main(String[] args) throws Exception {
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(Path.of(args[0]))) { keys.load(input, "fixture".toCharArray()); }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keys, "fixture".toCharArray());
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); tmf.init(keys);
        SSLContext tls = SSLContext.getInstance("TLS"); tls.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
        SSLSocketFactory original = HttpsURLConnection.getDefaultSSLSocketFactory();
        AtomicInteger mode = new AtomicInteger(), redirects = new AtomicInteger();
        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        connectionFactory = address -> (HttpsURLConnection) new URI("https", null, address.getHost(),
                server.getAddress().getPort(), address.getPath(), address.getQuery(), null).toURL().openConnection();
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext("/redirect-target", exchange -> { redirects.incrementAndGet(); exchange.sendResponseHeaders(200, -1); exchange.close(); });
        server.createContext("/v1/vpn/sub/", exchange -> {
            int current = mode.get(), status = current == 1 ? 302 : current == 2 ? 401 : current == 3 ? 503 : 200;
            String body = current == 4 ? "x".repeat(VpnSubscription.MAX_BYTES + 1) : current == 5 ? "vless://invalid" : document();
            exchange.getResponseHeaders().add("Connection", "close");
            if (status == 302) exchange.getResponseHeaders().add("Location", "https://subscription.arigram.test/redirect-target");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try {
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (java.io.IOException ignored) { } finally { exchange.close(); }
        });
        server.createContext("/external-fixture", exchange -> {
            int current = mode.get();
            int status = current == 1 ? 302 : current == 2 ? 403 : 200;
            String link = "vless://de305d54-75b4-431b-adb2-eb6b9e546014@vpn.example.com:443?type=tcp&security=reality"
                    + "&pbk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&sni=www.example.com&sid=deadbeef&fp=chrome"
                    + "&flow=xtls-rprx-vision&encryption=none#Test";
            String body = current == 4 ? "x".repeat(VpnSubscription.MAX_BYTES + 1)
                    : current == 5 ? document() : java.util.Base64.getEncoder().encodeToString(link.getBytes(StandardCharsets.UTF_8));
            if (status == 302) exchange.getResponseHeaders().add("Location", "https://subscription.arigram.test/redirect-target");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try {
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (java.io.IOException ignored) {} finally { exchange.close(); }
        });
        server.start();
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(tls.getSocketFactory());
            VpnSubscriptionSource source = VpnSubscriptionSource.parse(URL);
            if (source.fetch(connectionFactory).nodes.size() != 1) throw new AssertionError("actual HTTPS import failed"); checks++;
            mode.set(1); reject(source, VpnInputException.Code.FETCH_FAILED);
            if (redirects.get() != 0) throw new AssertionError("redirect was followed"); checks++;
            mode.set(2); reject(source, VpnInputException.Code.SUBSCRIPTION_UNAVAILABLE);
            mode.set(3); reject(source, VpnInputException.Code.NODES_PENDING);
            mode.set(4); reject(source, VpnInputException.Code.INPUT_TOO_LARGE);
            mode.set(5); reject(source, VpnInputException.Code.INVALID_INPUT);
            mode.set(0);
            VpnExternalSubscription external = VpnExternalSubscription.parse("https://subscription.arigram.test/external-fixture?token=fixture-only");
            VpnSubscription local = external.fetch(connectionFactory);
            if (local.nodes.size() != 1 || local.expiresAt != 0 || external.toString().contains("fixture-only"))
                throw new AssertionError("external import metadata"); checks++;
            for (int bad : new int[]{1, 2, 4, 5}) {
                mode.set(bad);
                try { external.fetch(connectionFactory); throw new AssertionError("external rejection expected"); }
                catch (VpnInputException e) {
                    if (e.getCause() != null || e.code == VpnInputException.Code.SUBSCRIPTION_UNAVAILABLE)
                        throw new AssertionError("external failure cannot revoke managed access");
                    checks++;
                }
            }
            if (redirects.get() != 0) throw new AssertionError("external redirect followed");
            for (String invalid : new String[]{URL, "http://subscription.arigram.test/external-fixture",
                    "https://127.0.0.1/external-fixture", "https://subscription.arigram.test:443/external-fixture",
                    "https://user@subscription.arigram.test/external-fixture", "https://subscription.arigram.test/external-fixture#fragment"}) {
                try { VpnExternalSubscription.parse(invalid); throw new AssertionError("external source allowed"); }
                catch (VpnInputException expected) { checks++; }
            }
            mode.set(0);
            reject(VpnSubscriptionSource.parse(URL.replace("subscription.arigram.test", "wrong.arigram.test")), VpnInputException.Code.FETCH_FAILED);
            HttpsURLConnection.setDefaultSSLSocketFactory(original);
            reject(source, VpnInputException.Code.FETCH_FAILED);
            System.out.println("AriVPN HTTPS: " + checks + " real TLS checks passed (import, no redirect, revoked/pending, size/schema, hostname and CA rejection).");
        } finally { HttpsURLConnection.setDefaultSSLSocketFactory(original); server.stop(0); }
    }
}
