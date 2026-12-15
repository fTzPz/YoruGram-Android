package app.arigram.vpn;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;

/** One-time, explicitly approved external import. Never a managed account source. */
public final class VpnExternalSubscription {
    private final URI address;
    public final String origin;

    private VpnExternalSubscription(URI address, String origin) {
        this.address = address;
        this.origin = origin;
    }

    public static VpnExternalSubscription parse(String input) throws VpnInputException {
        try {
            if (input == null || input.length() > 2048) throw VpnSubscription.invalid();
            URI uri = new URI(input.trim());
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || uri.getPort() != -1 || uri.getRawPath() == null || uri.getRawPath().length() < 2
                    || uri.getRawPath().startsWith("/v1/vpn/sub/")) throw VpnSubscription.invalid();
            String host = VpnSubscription.host(uri.getHost());
            if (host.indexOf(':') >= 0 || host.matches("[0-9.]+") || !host.contains("."))
                throw VpnSubscription.invalid();
            return new VpnExternalSubscription(uri, "https://" + host.toLowerCase(Locale.ROOT));
        } catch (Exception e) {
            throw VpnSubscription.error(VpnInputException.Code.SOURCE_NOT_ALLOWED);
        }
    }

    public VpnSubscription fetch() throws VpnInputException {
        return fetch(uri -> (HttpsURLConnection) uri.toURL().openConnection(Proxy.NO_PROXY));
    }

    VpnSubscription fetch(VpnSubscriptionSource.ConnectionFactory connections) throws VpnInputException {
        HttpsURLConnection connection = null;
        try {
            long deadline = System.nanoTime() + 25_000_000_000L;
            connection = connections.open(address);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(10_000);
            connection.setRequestProperty("Accept", "text/plain, application/octet-stream");
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (connection.getResponseCode() != 200)
                throw VpnSubscription.error(VpnInputException.Code.FETCH_FAILED);
            if (connection.getContentLengthLong() > VpnSubscription.MAX_BYTES)
                throw VpnSubscription.error(VpnInputException.Code.INPUT_TOO_LARGE);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (System.nanoTime() >= deadline)
                        throw VpnSubscription.error(VpnInputException.Code.FETCH_FAILED);
                    if (bytes.size() + count > VpnSubscription.MAX_BYTES)
                        throw VpnSubscription.error(VpnInputException.Code.INPUT_TOO_LARGE);
                    bytes.write(buffer, 0, count);
                }
            }
            String document = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            // The external server cannot set managed expiry, tier, checks or an account identity.
            if (document.trim().startsWith("{")) throw VpnSubscription.invalid();
            VpnSubscription result = VpnSubscription.parse(document);
            if (result.expiresAt != 0) throw VpnSubscription.invalid();
            return result;
        } catch (VpnInputException e) {
            throw e;
        } catch (Exception e) {
            throw VpnSubscription.error(VpnInputException.Code.FETCH_FAILED);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    @Override public String toString() { return origin + " (external import)"; }
}
