package app.arigram.vpn;

import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;

/** Fixed-route native AriVPN protocol. Exceptions contain only an HTTP status and retry delay. */
final class VpnPairingClient {
    private static final String PAIR = "/v1/vpn/pairings";
    private static final String SUBSCRIPTION = "/v1/vpn/native/subscription";
    private static final String SECRET_PATTERN = "[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]";
    private static final SecureRandom RANDOM = new SecureRandom();

    interface ConnectionFactory { HttpsURLConnection open(URI uri) throws IOException; }
    private final ConnectionFactory connections;
    final String origin;

    VpnPairingClient(String origin) throws IOException {
        this(origin, uri -> (HttpsURLConnection) uri.toURL().openConnection());
    }

    VpnPairingClient(String origin, ConnectionFactory connections) throws IOException {
        this.origin = origin(origin);
        this.connections = connections;
    }

    static String origin(String input) throws IOException {
        try {
            if (input.length() > 300) throw new IOException();
            URI uri = URI.create(input);
            String host = VpnSubscription.host(uri.getHost());
            int port = uri.getPort();
            String authority = uri.getHost() + (port == -1 ? "" : ":" + port);
            if (!"https".equals(uri.getScheme()) || host.indexOf(':') >= 0 || host.matches("[0-9.]+")
                    || port == 0 || port > 65535 || !authority.equals(uri.getRawAuthority())
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"))) throw new IOException();
            return "https://" + host + (port == -1 ? "" : ":" + port);
        } catch (RuntimeException e) {
            throw new IOException();
        }
    }

    static final class Access {
        final String origin;
        private final String token;

        private Access(String origin, String token) { this.origin = origin; this.token = token; }

        byte[] encode() { return (origin + "\n" + token).getBytes(StandardCharsets.US_ASCII); }
        String tokenDigest() throws IOException { return digest(token); }

        static Access decode(byte[] payload) throws IOException {
            if (payload.length > 345) throw new IOException();
            String[] parts = new String(payload, StandardCharsets.US_ASCII).split("\n", -1);
            if (parts.length != 2 || !parts[1].matches(SECRET_PATTERN)) throw new IOException();
            return new Access(origin(parts[0]), parts[1]);
        }
    }

    Access prepareCloudAccess() { return new Access(origin, secret()); }

    /** Separate capability on a fixed Cloud-only route set. No VPN bearer scope is expanded. */
    Reply cloudRequest(String method, String operation, JsonObject body, Access access) throws IOException {
        if (!(operation.equals("requests") && method.equals("POST"))
                && !(operation.equals("access") && (method.equals("GET") || method.equals("DELETE")))
                && !(operation.equals("settings") && (method.equals("GET") || method.equals("PUT")))) throw new IOException();
        if (access == null) throw new IOException();
        return request(method, "/v1/cloud/native/" + operation, body, access);
    }

    static final class Pairing {
        final String code;
        final String verificationUrl;
        final int expiresIn;
        final int interval;
        private final String proof;
        private final Access access;

        private Pairing(String code, String url, int expiresIn, int interval, String proof, Access access) {
            this.code = code;
            this.verificationUrl = url;
            this.expiresIn = expiresIn;
            this.interval = interval;
            this.proof = proof;
            this.access = access;
        }
    }

    /** Encrypted local journal payload; no approval code or URL is needed to close an attempt. */
    static final class Recovery {
        private static final String HEADER = "ARIVPN-RECOVERY-1\n";
        final Pairing pairing;
        final Access access;

        private Recovery(Pairing pairing, Access access) { this.pairing = pairing; this.access = access; }
        static Recovery pairing(Pairing pairing) { return new Recovery(pairing, pairing.access); }
        static Recovery revoke(Access access) { return new Recovery(null, access); }

        byte[] encode() {
            return (HEADER + (pairing == null ? "revoke\n" : "pair\n" + pairing.proof + "\n")
                    + access.origin + "\n" + access.token).getBytes(StandardCharsets.US_ASCII);
        }

        static Recovery decode(byte[] payload) throws IOException {
            if (payload.length > 420) throw new IOException();
            for (byte value : payload) if (value < 0) throw new IOException();
            String value = new String(payload, StandardCharsets.US_ASCII);
            if (!value.startsWith(HEADER)) throw new IOException();
            String[] parts = value.substring(HEADER.length()).split("\n", -1);
            if (parts.length == 3 && parts[0].equals("revoke")) {
                return revoke(Access.decode((parts[1] + "\n" + parts[2]).getBytes(StandardCharsets.US_ASCII)));
            }
            if (parts.length != 4 || !parts[0].equals("pair") || !parts[1].matches(SECRET_PATTERN)) throw new IOException();
            Access access = Access.decode((parts[2] + "\n" + parts[3]).getBytes(StandardCharsets.US_ASCII));
            return pairing(new Pairing(null, null, 0, 0, parts[1], access));
        }
    }

    static final class Failure extends IOException {
        final int status;
        final int retryAfter;

        private Failure(int status, int retryAfter) {
            super("VPN_PAIRING_REQUEST_FAILED");
            this.status = status;
            this.retryAfter = retryAfter;
        }
    }

    Pairing start(String deviceName) throws IOException {
        return start(deviceName, prepare());
    }

    Pairing prepare() {
        return new Pairing(null, null, 0, 0, secret(), new Access(origin, secret()));
    }

    /** Caller durably saves Recovery.pairing(prepared) before making this network request. */
    Pairing start(String deviceName, Pairing prepared) throws IOException {
        if (!origin.equals(prepared.access.origin) || prepared.code != null) throw new IOException();
        JsonObject body = new JsonObject();
        body.addProperty("name", deviceName);
        body.addProperty("platform", "android");
        body.addProperty("proof_digest", digest(prepared.proof));
        body.addProperty("token_digest", digest(prepared.access.token));
        Reply reply = request("POST", PAIR, body, null);
        if (reply.status != 201) throw reply.failure();
        Map<String, Object> response = VpnSubscription.strictObject(reply.body, "code", "verification_url", "expires_in", "interval");
        Object code = response.get("code");
        String verificationUrl = origin + "/#vpn-pairing";
        if (!(code instanceof String) || !((String) code).matches("[0-9A-HJKMNP-TV-Z]{4}(?:-[0-9A-HJKMNP-TV-Z]{4}){2}")
                || !verificationUrl.equals(response.get("verification_url"))) throw new IOException();
        int expiresIn = seconds(response.get("expires_in"), 300);
        int interval = seconds(response.get("interval"), expiresIn);
        return new Pairing((String) code, verificationUrl, expiresIn, interval, prepared.proof, prepared.access);
    }

    Access exchange(Pairing pairing) throws IOException {
        if (!origin.equals(pairing.access.origin)) throw new IOException();
        JsonObject body = new JsonObject();
        body.addProperty("proof", pairing.proof);
        Reply reply = request("POST", PAIR + "/exchange", body, null);
        if (reply.status == 404) {
            // A previous exchange may have registered the token before its response was lost.
            try {
                subscription(pairing.access);
                return pairing.access;
            } catch (Failure e) {
                if (e.status == 503) return pairing.access;
                if (e.status != 401) throw e;
                throw reply.failure();
            }
        }
        if (reply.status != 200) throw reply.failure();
        Map<String, Object> result = VpnSubscription.strictObject(reply.body, "device_id", "expires_at", "state");
        Object device = result.get("device_id"), expiry = result.get("expires_at");
        if (!(device instanceof String) || !((String) device).matches("[a-f0-9]{32}")
                || !(expiry instanceof Long) || (Long) expiry <= 0 || !"pending".equals(result.get("state"))) throw new IOException();
        return pairing.access;
    }

    VpnSubscription subscription(Access access) throws IOException {
        Reply reply = request("GET", SUBSCRIPTION, null, access);
        if (reply.status == 200) return VpnSubscription.nativeManifest(reply.body);
        if (reply.status == 503) {
            Map<String, Object> error = VpnSubscription.strictObject(reply.body, "detail");
            if (!"Waiting for confirmed VPN nodes".equals(error.get("detail"))) throw new IOException();
        }
        throw reply.failure();
    }

    void cancel(Pairing pairing) throws IOException {
        if (!origin.equals(pairing.access.origin)) throw new IOException();
        IOException failure = null;
        try {
            JsonObject body = new JsonObject();
            body.addProperty("proof", pairing.proof);
            Reply reply = request("POST", PAIR + "/cancel", body, null);
            if (reply.status != 202) throw reply.failure();
            Map<String, Object> result = VpnSubscription.strictObject(reply.body, "state");
            if (!"canceled".equals(result.get("state"))) throw new IOException();
        } catch (IOException e) {
            failure = e;
        }
        // The server's proof-to-device receipt is intentionally short-lived. The token can
        // still revoke an exchanged device if cancellation was delayed beyond that window.
        try { revoke(pairing.access); }
        catch (IOException e) { if (failure == null) failure = e; }
        if (failure != null) throw failure;
    }

    boolean revoke(Access access) throws IOException {
        Reply reply = request("DELETE", SUBSCRIPTION, null, access);
        if (reply.status != 202 && reply.status != 401) throw reply.failure();
        return reply.status == 202;
    }

    private Reply request(String method, String path, JsonObject body, Access access) throws IOException {
        HttpsURLConnection connection = null;
        try {
            if (access != null && !origin.equals(access.origin)) throw new IOException();
            connection = connections.open(URI.create(origin + path));
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(6000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Accept", SUBSCRIPTION.equals(path) ? OrbitChecks.ACCEPT : "application/json");
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (access != null) connection.setRequestProperty("Authorization", "Bearer " + access.token);
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                connection.setRequestProperty("Content-Type", "application/json");
                try (OutputStream output = connection.getOutputStream()) { output.write(bytes); }
                finally { java.util.Arrays.fill(bytes, (byte) 0); }
            }
            int status = connection.getResponseCode();
            int retry = 0;
            String retryHeader = connection.getHeaderField("Retry-After");
            if (retryHeader != null && retryHeader.matches("[0-9]{1,9}")) retry = Integer.parseInt(retryHeader);
            String result = "";
            if (status == 200 || status == 201 || (status == 503 && method.equals("GET"))
                    || (status == 202 && (path.equals(PAIR + "/cancel") || path.equals("/v1/cloud/native/access")))) {
                if (connection.getContentLengthLong() > VpnSubscription.MAX_BYTES) throw new IOException();
                try (InputStream input = status == 503 ? connection.getErrorStream() : connection.getInputStream()) {
                    if (input == null) throw new IOException();
                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    long deadline = System.nanoTime() + 15_000_000_000L;
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        if (System.nanoTime() >= deadline || output.size() + count > VpnSubscription.MAX_BYTES) throw new IOException();
                        output.write(buffer, 0, count);
                    }
                    result = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(output.toByteArray())).toString();
                }
            }
            return new Reply(status, retry, result);
        } catch (Exception e) {
            throw new IOException("VPN_PAIRING_NETWORK_FAILED");
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String secret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        try { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
        finally { java.util.Arrays.fill(bytes, (byte) 0); }
    }

    private static String digest(String value) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
            char[] hex = "0123456789abcdef".toCharArray();
            StringBuilder output = new StringBuilder(64);
            for (byte item : digest) output.append(hex[(item & 255) >>> 4]).append(hex[item & 15]);
            return output.toString();
        } catch (Exception e) {
            throw new IOException();
        }
    }

    private static int seconds(Object value, int maximum) throws IOException {
        if (!(value instanceof Long) || (Long) value < 1 || (Long) value > maximum) throw new IOException();
        return ((Long) value).intValue();
    }

    static final class Reply {
        final int status, retry;
        final String body;

        Reply(int status, int retry, String body) { this.status = status; this.retry = retry; this.body = body; }
        Failure failure() { return new Failure(status, retry); }
    }
}
