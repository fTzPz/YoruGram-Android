package app.arigram.vpn;

import java.io.InputStream;
import java.net.URL;
import java.util.List;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;

/** A bounded HTTPS exchange on a connection supplied by the VPN-network adapter. */
final class VpnHttpsProbe {
    static final int MAX_BYTES = 65_536;
    private VpnHttpsProbe() { }
    static URL url(String origin) throws Exception {
        return new URL(VpnPairingClient.origin(origin) + "/health");
    }
    static boolean exchange(HttpsURLConnection connection) throws Exception {
        URL url = connection.getURL();
        if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null || url.getQuery() != null
                || url.getRef() != null || !"/health".equals(url.getPath())) return false;
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(8_000); connection.setReadTimeout(8_000);
        connection.setRequestMethod("GET");
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setRequestProperty("Cookie", "");
        connection.setRequestProperty("Authorization", "");
        int status = connection.getResponseCode();
        if (status != 200 && status != 204) return false;
        int headers = 0;
        for (Map.Entry<String, List<String>> entry : connection.getHeaderFields().entrySet()) {
            if (entry.getKey() != null) headers += entry.getKey().length();
            for (String value : entry.getValue()) headers += value.length();
            if (headers > 16_384) return false;
        }
        String encoding = connection.getContentEncoding();
        if (encoding != null && !"identity".equalsIgnoreCase(encoding)) return false;
        long length = connection.getContentLengthLong();
        if (length > MAX_BYTES) return false;
        int total = 0;
        try (InputStream input = connection.getInputStream()) {
            byte[] buffer = new byte[4_096];
            for (int count; (count = input.read(buffer)) != -1;) {
                total += count;
                if (total > MAX_BYTES) return false;
            }
        }
        return true;
    }
}
