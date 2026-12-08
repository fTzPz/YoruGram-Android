package app.arigram.vpn;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

/** Real TLS exchange; this fixture does not emulate Android routing or a native VPN interface. */
public final class VpnPathHttpsTest {
    static int checks;
    static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); checks++; }
    static boolean request(HttpsServer server, String host) {
        HttpsURLConnection connection = null;
        try {
            connection = (HttpsURLConnection) new URI("https", null, host, server.getAddress().getPort(), "/health", null, null).toURL().openConnection();
            return VpnHttpsProbe.exchange(connection);
        } catch (Exception e) { return false; }
        finally { if (connection != null) connection.disconnect(); }
    }
    public static void main(String[] args) throws Exception {
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(Path.of(args[0]))) { keys.load(input, "fixture".toCharArray()); }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); kmf.init(keys, "fixture".toCharArray());
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); tmf.init(keys);
        SSLContext tls = SSLContext.getInstance("TLS"); tls.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
        SSLSocketFactory original = HttpsURLConnection.getDefaultSSLSocketFactory();
        AtomicInteger mode = new AtomicInteger(), redirected = new AtomicInteger(), secretHeaders = new AtomicInteger();
        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext("/redirect", exchange -> { redirected.incrementAndGet(); exchange.sendResponseHeaders(204, -1); exchange.close(); });
        server.createContext("/health", exchange -> {
            String cookie = exchange.getRequestHeaders().getFirst("Cookie"), auth = exchange.getRequestHeaders().getFirst("Authorization");
            if ((cookie != null && !cookie.isEmpty()) || (auth != null && !auth.isEmpty())) secretHeaders.incrementAndGet();
            int current = mode.get();
            int status = current == 1 ? 204 : current == 2 ? 302 : current == 3 ? 503 : 200;
            if (current == 2) exchange.getResponseHeaders().add("Location", "https://subscription.arigram.test:" + server.getAddress().getPort() + "/redirect");
            if (current == 5) exchange.getResponseHeaders().add("Content-Encoding", "gzip");
            byte[] body = (current == 4 || current == 6 ? "x".repeat(VpnHttpsProbe.MAX_BYTES + 1) : "ok").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try {
                exchange.sendResponseHeaders(status, status == 204 ? -1 : current == 6 ? 0 : body.length);
                if (status != 204) exchange.getResponseBody().write(body);
            } catch (java.io.IOException ignored) { } finally { exchange.close(); }
        });
        server.start();
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(tls.getSocketFactory());
            check(request(server, "subscription.arigram.test"), "real valid TLS 200 body completed");
            mode.set(1); check(request(server, "subscription.arigram.test"), "real valid TLS 204 completed");
            mode.set(2); check(!request(server, "subscription.arigram.test") && redirected.get() == 0, "redirect is not data-path success");
            mode.set(3); check(!request(server, "subscription.arigram.test"), "service error rejected");
            mode.set(4); check(!request(server, "subscription.arigram.test"), "declared body bound");
            mode.set(5); check(!request(server, "subscription.arigram.test"), "unexpected encoding rejected");
            mode.set(6); check(!request(server, "subscription.arigram.test"), "streamed body bound");
            mode.set(0); check(!request(server, "wrong.arigram.test"), "TLS hostname is verified");
            HttpsURLConnection.setDefaultSSLSocketFactory(original);
            check(!request(server, "subscription.arigram.test"), "untrusted certificate rejected");
            check(secretHeaders.get() == 0, "no bearer or cookie copied from subscription");
            for (String invalid : new String[]{"http://subscription.arigram.test", "https://subscription.arigram.test/secret", "https://subscription.arigram.test?token=x"}) {
                try { VpnHttpsProbe.url(invalid); throw new AssertionError("unsafe origin"); }
                catch (java.io.IOException expected) { checks++; }
            }
            System.out.println("AriVPN path HTTPS: " + checks + " real TLS/body/redirect/hostname/origin checks passed; no native route claim.");
        } finally { HttpsURLConnection.setDefaultSSLSocketFactory(original); server.stop(0); }
    }
}
