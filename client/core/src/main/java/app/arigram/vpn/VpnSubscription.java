package app.arigram.vpn;

import com.google.gson.Strictness;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Immutable, allowlisted AriGram manifest or a plain list of VLESS links. */
public final class VpnSubscription {
    public static final int MAX_BYTES = 1_048_576;
    public static final int MAX_NODES = 512;
    public static final int MAX_LOCAL_NODES = 1024;
    private static final String DNS = "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
    private static final Set<String> URI_KEYS = keys("type", "security", "pbk", "sni", "sid", "fp", "flow", "encryption");
    public final String title;
    /** Unix seconds, or zero for a raw VLESS list whose expiry is unknown. */
    public final long expiresAt;
    public final List<Node> nodes;
    final String validatedDocument;

    private VpnSubscription(String title, long expiresAt, List<Node> nodes, String validatedDocument) {
        this.title = title;
        this.expiresAt = expiresAt;
        this.nodes = Collections.unmodifiableList(new ArrayList<>(nodes));
        this.validatedDocument = validatedDocument;
    }

    public boolean isExpired(long nowSeconds) {
        return expiresAt != 0 && expiresAt <= nowSeconds;
    }

    public Node find(String id) {
        for (Node node : nodes) if (node.id.equals(id)) return node;
        return null;
    }

    /** Secret-bearing, canonical input for the private engine process, never for logs. */
    public String selectedDocument(String id) throws VpnInputException {
        Node node = find(id);
        if (node == null) throw invalid();
        try {
            String address = node.host.indexOf(':') >= 0 ? "[" + node.host + "]" : node.host;
            String link = "vless://" + node.userId + "@" + address + ":" + node.port
                    + "?type=tcp&security=reality&pbk=" + node.publicKey + "&sni=" + node.serverName
                    + "&sid=" + node.shortId + "&fp=chrome&flow=xtls-rprx-vision&encryption=none#"
                    + URLEncoder.encode(node.name, "UTF-8").replace("+", "%20");
            if (expiresAt == 0) return link;
            JsonObject root = new JsonObject();
            root.addProperty("version", 1); root.addProperty("title", title); root.addProperty("expires_at", expiresAt);
            JsonObject server = new JsonObject();
            server.addProperty("id", node.id); server.addProperty("name", node.name);
            server.addProperty("country", node.country); server.addProperty("tier", node.tier);
            server.addProperty("transport", "vless_reality"); server.addProperty("uri", link);
            JsonArray entries = new JsonArray(); entries.add(server); root.add("servers", entries);
            return root.toString();
        } catch (Exception e) { throw invalid(); }
    }

    /** First boundary at which the catalogue or a service qualification can change. */
    long nextChange(long now) {
        if (isExpired(now)) return Long.MAX_VALUE;
        long deadline = expiresAt > now ? expiresAt : Long.MAX_VALUE;
        for (Node node : nodes) {
            if (node.checksUntil > now) deadline = Math.min(deadline, node.checksUntil);
        }
        return deadline;
    }

    public static final class Node {
        public final String id, name, country, tier, host;
        public final int port;
        private final Map<String, Set<String>> checks;
        private final long checksUntil;
        // Deliberately excluded from toString and UI metadata.
        final String userId, publicKey, serverName, shortId;

        private Node(String id, String name, String country, String tier, String host, int port,
                     String userId, String publicKey, String serverName, String shortId,
                     Map<String, Set<String>> checks, long checksUntil) {
            this.id = id; this.name = name; this.country = country; this.tier = tier;
            this.host = host; this.port = port; this.userId = userId;
            this.publicKey = publicKey; this.serverName = serverName; this.shortId = shortId;
            this.checks = checks;
            this.checksUntil = checksUntil;
        }

        public boolean matchesChecks(String network, String scenario, long now) {
            return (network.isEmpty() && scenario.isEmpty())
                    || (now < checksUntil && OrbitChecks.matches(checks, network, scenario));
        }

        @Override public String toString() { return "VpnNode(" + id + ")"; }
    }

    public static VpnSubscription read(InputStream input) throws VpnInputException {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > MAX_BYTES) throw error(VpnInputException.Code.INPUT_TOO_LARGE);
                bytes.write(buffer, 0, count);
            }
            return parse(decodeUtf8(bytes.toByteArray()));
        } catch (VpnInputException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw invalid();
        }
    }

    public static VpnSubscription parse(String input) throws VpnInputException {
        if (input == null) throw invalid();
        if (input.length() > MAX_BYTES || input.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw error(VpnInputException.Code.INPUT_TOO_LARGE);
        }
        try {
            String text = input.trim();
            if (text.startsWith("{")) return manifest(text);
            if (!text.startsWith("vless://")) text = decodeLocalList(text);
            List<Node> nodes = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            for (String line : text.split("\\r?\\n", -1)) {
                if (line.trim().isEmpty()) continue;
                Node node = vless(line.trim(), null, null, "--", "UNKNOWN", Collections.emptyMap(), 0);
                if (!ids.add(node.id) || nodes.size() >= MAX_LOCAL_NODES) throw invalid();
                nodes.add(node);
            }
            if (nodes.isEmpty()) throw invalid();
            return new VpnSubscription("VLESS", 0, nodes, text);
        } catch (VpnInputException e) {
            throw e;
        } catch (Exception e) {
            throw invalid();
        }
    }


    /**
     * Decode a standard or URL-safe Base64 list without Android API-level dependencies.
     * Only local VLESS lists are accepted: no nested encodings, JSON or remote fetching.
     */
    private static String decodeLocalList(String text) throws IOException {
        String encoded = text.replace(" ", "").replace("\t", "").replace("\r", "").replace("\n", "");
        if (encoded.isEmpty() || !encoded.matches("[A-Za-z0-9+/_-]+={0,2}")) throw invalid();
        boolean standard = encoded.indexOf('+') >= 0 || encoded.indexOf('/') >= 0;
        boolean urlSafe = encoded.indexOf('-') >= 0 || encoded.indexOf('_') >= 0;
        if (standard && urlSafe) throw invalid();
        int end = encoded.indexOf('=');
        if (end < 0) end = encoded.length();
        int padding = encoded.length() - end;
        int remainder = end % 4;
        if (remainder == 1 || (padding != 0 && (encoded.length() % 4 != 0 ||
                (remainder == 2 ? padding != 2 : remainder == 3 ? padding != 1 : true)))) throw invalid();
        ByteArrayOutputStream output = new ByteArrayOutputStream(end * 3 / 4);
        int bits = 0, pending = 0;
        for (int i = 0; i < end; i++) {
            char ch = encoded.charAt(i);
            int digit = ch >= 'A' && ch <= 'Z' ? ch - 'A'
                    : ch >= 'a' && ch <= 'z' ? ch - 'a' + 26
                    : ch >= '0' && ch <= '9' ? ch - '0' + 52
                    : ch == '+' || ch == '-' ? 62 : 63;
            pending = (pending << 6) | digit;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                output.write(pending >> bits);
                pending &= (1 << bits) - 1;
            }
        }
        if (pending != 0) throw invalid();
        String decoded = decodeUtf8(output.toByteArray()).trim();
        if (!decoded.startsWith("vless://")) throw invalid();
        return decoded;
    }

    private static VpnSubscription manifest(String text) throws Exception {
        return manifest(text, false);
    }

    static VpnSubscription nativeManifest(String text) throws VpnInputException {
        try {
            return manifest(text, true);
        } catch (Exception e) {
            throw invalid();
        }
    }

    static Map<String, Object> strictObject(String text, String... fields) throws IOException {
        return object(jsonDocument(text), keys(fields));
    }

    private static Object jsonDocument(String text) throws IOException {
        Object value;
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            value = json(reader, 0);
            if (reader.peek() != JsonToken.END_DOCUMENT) throw invalid();
        }
        return value;
    }

    private static VpnSubscription manifest(String text, boolean nativeAccess) throws Exception {
        Map<String, Object> document = strictObject(text, "version", "title", "expires_at", "servers");
        boolean streaming = Long.valueOf(5).equals(document.get("version"));
        boolean games = streaming || Long.valueOf(4).equals(document.get("version"));
        boolean services = games || Long.valueOf(3).equals(document.get("version"));
        boolean orbit = services || Long.valueOf(2).equals(document.get("version"));
        if (!orbit && !Long.valueOf(1).equals(document.get("version"))) throw invalid();
        String title = label(document.get("title"), 80);
        Object expiry = document.get("expires_at");
        if (!(expiry instanceof Long) || (Long) expiry <= 0 || (Long) expiry > 253402300799L) throw invalid();
        Object entries = document.get("servers");
        if (!(entries instanceof List) || ((List<?>) entries).isEmpty() || ((List<?>) entries).size() > MAX_NODES) throw invalid();
        List<Node> nodes = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<String> fields = nativeAccess
                ? keys("id", "name", "country", "tier", "host", "port", "server_name", "public_key", "short_id",
                       "transport", "uuid", "fingerprint", "flow")
                : keys("id", "name", "country", "tier", "transport", "uri");
        if (orbit) fields.addAll(keys("checks", "checks_until"));
        for (Object entry : (List<?>) entries) {
            Map<String, Object> node = object(entry, fields);
            String id = string(node.get("id"));
            String country = string(node.get("country"));
            String tier = string(node.get("tier"));
            if (!id.matches("[a-z0-9][a-z0-9-]{0,31}") || !ids.add(id)
                    || !country.matches("[A-Z]{2}") || !(tier.equals("FREE") || tier.equals("PREMIUM"))
                    || !"vless_reality".equals(node.get("transport"))) throw invalid();
            String name = label(node.get("name"), 80);
            Map<String, Set<String>> checks = orbit ? OrbitChecks.parse(node.get("checks"), services, games, streaming) : Collections.emptyMap();
            Object deadline = orbit ? node.get("checks_until") : 0L;
            if (!(deadline instanceof Long) || (Long) deadline < 0 || (Long) deadline > 253402300799L
                    || (checks.isEmpty() != ((Long) deadline == 0))) throw invalid();
            nodes.add(vless(nativeAccess ? nativeLink(node, name) : string(node.get("uri")),
                    id, name, country, tier, checks, (Long) deadline));
        }
        return new VpnSubscription(title, (Long) expiry, nodes, nativeAccess ? null : text);
    }

    private static String nativeLink(Map<String, Object> node, String name) throws Exception {
        Object port = node.get("port");
        if (!(port instanceof Long) || (Long) port < 1 || (Long) port > 65535) throw invalid();
        String address = host(string(node.get("host")));
        if (address.indexOf(':') >= 0) address = "[" + address + "]";
        if (!"chrome".equals(node.get("fingerprint")) || !"xtls-rprx-vision".equals(node.get("flow"))) throw invalid();
        return "vless://" + string(node.get("uuid")) + "@" + address + ":" + port
                + "?type=tcp&security=reality&pbk=" + string(node.get("public_key"))
                + "&sni=" + string(node.get("server_name")) + "&sid=" + string(node.get("short_id"))
                + "&fp=chrome&flow=xtls-rprx-vision&encryption=none#" + URLEncoder.encode(name, "UTF-8").replace("+", "%20");
    }

    private static Object json(JsonReader reader, int depth) throws IOException {
        if (depth > 5) throw invalid();
        switch (reader.peek()) {
            case BEGIN_OBJECT:
                Map<String, Object> object = new LinkedHashMap<>();
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (object.size() >= 16 || object.containsKey(name)) throw invalid();
                    object.put(name, json(reader, depth + 1));
                }
                reader.endObject();
                return object;
            case BEGIN_ARRAY:
                List<Object> array = new ArrayList<>();
                reader.beginArray();
                while (reader.hasNext()) {
                    if (array.size() >= MAX_NODES) throw invalid();
                    array.add(json(reader, depth + 1));
                }
                reader.endArray();
                return array;
            case STRING: return reader.nextString();
            case NUMBER:
                String number = reader.nextString();
                if (!number.matches("0|[1-9][0-9]{0,11}")) throw invalid();
                return Long.parseLong(number);
            case BOOLEAN: return reader.nextBoolean();
            case NULL: reader.nextNull(); return null;
            default: throw invalid();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, Set<String> fields) throws VpnInputException {
        if (!(value instanceof Map) || !((Map<?, ?>) value).keySet().equals(fields)) throw invalid();
        return (Map<String, Object>) value;
    }

    private static Node vless(String text, String id, String expectedName, String country, String tier,
                              Map<String, Set<String>> checks, long checksUntil) throws Exception {
        if (text.length() > 4096 || text.isEmpty()) throw invalid();
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) < 33 || text.charAt(i) > 126) throw invalid();
        URI uri = new URI(text);
        String user = uri.getRawUserInfo();
        if (!"vless".equals(uri.getScheme()) || uri.getRawAuthority() == null
                || uri.getRawAuthority().indexOf('@') != uri.getRawAuthority().lastIndexOf('@')
                || user == null || !user.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
                || uri.getHost() == null || uri.getPort() < 1 || uri.getPort() > 65535
                || (uri.getRawPath() != null && !uri.getRawPath().isEmpty()) || uri.getRawQuery() == null) throw invalid();
        String host = host(uri.getHost());
        Map<String, String> query = new HashMap<>();
        for (String pair : uri.getRawQuery().split("&", -1)) {
            int equals = pair.indexOf('=');
            if (equals <= 0 || equals != pair.lastIndexOf('=')) throw invalid();
            String key = decodeComponent(pair.substring(0, equals));
            if (query.put(key, decodeComponent(pair.substring(equals + 1))) != null) throw invalid();
        }
        if (!query.keySet().equals(URI_KEYS) || !"tcp".equals(query.get("type"))
                || !"reality".equals(query.get("security")) || !"chrome".equals(query.get("fp"))
                || !"xtls-rprx-vision".equals(query.get("flow")) || !"none".equals(query.get("encryption"))) throw invalid();
        String publicKey = query.get("pbk");
        if (!publicKey.matches("[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]")
                || publicKey.equals("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")) throw invalid();
        String sni = query.get("sni");
        if (sni.length() > 253 || !sni.matches(DNS) || sni.matches("[0-9.]+")) throw invalid();
        String sid = query.get("sid");
        if (!sid.matches("(?:[0-9a-f]{2}){1,8}")) throw invalid();
        String name = uri.getRawFragment() == null ? "VLESS " + host : decodeComponent(uri.getRawFragment());
        name = label(name, 80);
        if (expectedName != null && !expectedName.equals(name)) throw invalid();
        if (id == null) {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((host + ":" + uri.getPort() + "/" + sni + "/" + publicKey).getBytes(StandardCharsets.UTF_8));
            StringBuilder suffix = new StringBuilder();
            for (int i = 0; i < 10; i++) suffix.append(String.format(Locale.ROOT, "%02x", hash[i] & 255));
            id = "import-" + suffix;
        }
        return new Node(id, name, country, tier, host, uri.getPort(), user, publicKey, sni, sid, checks, checksUntil);
    }

    static String host(String input) throws VpnInputException {
        String value = input.toLowerCase(Locale.ROOT);
        if (value.startsWith("[") && value.endsWith("]")) value = value.substring(1, value.length() - 1);
        if (value.length() > 253 || value.indexOf('%') >= 0) throw invalid();
        if (value.indexOf(':') >= 0) {
            if (!value.matches("[0-9a-f:.]+")) throw invalid();
            try { InetAddress.getByName(value); } catch (Exception e) { throw invalid(); }
        } else if (value.matches("[0-9.]+")) {
            String[] parts = value.split("\\.", -1);
            if (parts.length != 4) throw invalid();
            for (String part : parts) {
                if (!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part) > 255) throw invalid();
            }
        } else if (!value.matches(DNS)) throw invalid();
        return value;
    }

    static String decodeComponent(String input) throws VpnInputException {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            for (int i = 0; i < input.length(); i++) {
                char c = input.charAt(i);
                if (c == '%') {
                    if (i + 2 >= input.length()) throw invalid();
                    int high = Character.digit(input.charAt(++i), 16), low = Character.digit(input.charAt(++i), 16);
                    if (high < 0 || low < 0) throw invalid();
                    output.write(high * 16 + low);
                } else {
                    if (c > 127) throw invalid();
                    output.write(c);
                }
            }
            return decodeUtf8(output.toByteArray());
        } catch (IOException e) { throw invalid(); }
    }

    private static String decodeUtf8(byte[] input) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(input)).toString();
    }

    private static String string(Object value) throws VpnInputException {
        if (!(value instanceof String)) throw invalid();
        return (String) value;
    }

    private static String label(Object value, int limit) throws VpnInputException {
        String text = string(value);
        if (text.isEmpty() || text.codePointCount(0, text.length()) > limit) throw invalid();
        for (int i = 0; i < text.length();) {
            int point = text.codePointAt(i);
            int type = Character.getType(point);
            if (Character.isISOControl(point) || type == Character.FORMAT || type == Character.SURROGATE
                    || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) throw invalid();
            i += Character.charCount(point);
        }
        return text;
    }

    private static Set<String> keys(String... values) { return new HashSet<>(Arrays.asList(values)); }
    static VpnInputException invalid() { return error(VpnInputException.Code.INVALID_INPUT); }
    static VpnInputException error(VpnInputException.Code code) { return new VpnInputException(code); }
}
