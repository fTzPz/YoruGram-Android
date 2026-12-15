package app.arigram.vpn;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;

/** An explicitly approved HTTPS source. Tokens are never used as display text. */
public final class VpnSubscriptionSource {
    private final URI address;
    public final String origin;

    private VpnSubscriptionSource(URI address, String origin) {
        this.address = address;
        this.origin = origin;
    }

    public static VpnSubscriptionSource parse(String input) throws VpnInputException {
        try {
            if (input == null || input.length() > 2048) throw VpnSubscription.invalid();
            URI uri = new URI(input.trim());
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getPort() != -1 || uri.getRawFragment() != null
                    || !uri.getRawPath().matches("/v1/vpn/sub/[A-Za-z0-9_-]{43}")
                    || !(uri.getRawQuery() == null || uri.getRawQuery().equals("format=arigram")
                         || uri.getRawQuery().equals("format=vless") || uri.getRawQuery().equals("format=plain"))) throw VpnSubscription.invalid();
            String host = VpnSubscription.host(uri.getHost());
            // Service origins use public DNS names, matching the backend HTTPS-origin contract.
            if (host.indexOf(':') >= 0 || host.matches("[0-9.]+")) throw VpnSubscription.invalid();
            String origin = "https://" + host.toLowerCase(Locale.ROOT);
            return new VpnSubscriptionSource(new URI(origin + uri.getRawPath() + "?format=arigram"), origin);
        } catch (Exception e) {
            throw VpnSubscription.error(VpnInputException.Code.SOURCE_NOT_ALLOWED);
        }
    }

    public VpnSubscription fetch() throws VpnInputException {
        return fetch(uri -> (HttpsURLConnection) uri.toURL().openConnection());
    }

    String addressForEncryptedStorage() { return address.toString(); }

    // Package-private seam for real loopback TLS tests on an unprivileged port.
    interface ConnectionFactory { HttpsURLConnection open(URI address) throws Exception; }

    VpnSubscription fetch(ConnectionFactory connections) throws VpnInputException {
        HttpsURLConnection connection = null;
        try {
            long deadline = System.nanoTime() + 25_000_000_000L;
            connection = connections.open(address);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(10_000);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", OrbitChecks.ACCEPT);
            connection.setRequestProperty("Accept-Encoding", "identity");
            int status = connection.getResponseCode();
            if (status == 401 || status == 403 || status == 404 || status == 410) {
                throw VpnSubscription.error(VpnInputException.Code.SUBSCRIPTION_UNAVAILABLE);
            }
            if (status == 503) throw VpnSubscription.error(VpnInputException.Code.NODES_PENDING);
            if (status != 200) {
                throw VpnSubscription.error(VpnInputException.Code.FETCH_FAILED);
            }
            if (connection.getContentLengthLong() > VpnSubscription.MAX_BYTES) {
                throw VpnSubscription.error(VpnInputException.Code.INPUT_TOO_LARGE);
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (System.nanoTime() >= deadline) throw VpnSubscription.error(VpnInputException.Code.FETCH_FAILED);
                    if (bytes.size() + count > VpnSubscription.MAX_BYTES) {
                        throw VpnSubscription.error(VpnInputException.Code.INPUT_TOO_LARGE);
                    }
                    bytes.write(buffer, 0, count);
                }
            }
            String document = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            if (!document.trim().startsWith("{")) throw VpnSubscription.invalid();
            return VpnSubscription.parse(document);
        } catch (VpnInputException e) {
            throw e;
        } catch (Exception e) {
            throw VpnSubscription.error(VpnInputException.Code.FETCH_FAILED);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    @Override public String toString() { return origin + " (subscription)"; }
}
