package app.arigram.vpn;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/** The VPN credential is used only to request approval of a newly generated Cloud key. */
final class NativeCloudClient {
    private final VpnPairingClient transport;
    final String origin;
    NativeCloudClient(String origin) throws IOException { this(new VpnPairingClient(origin)); }
    NativeCloudClient(VpnPairingClient transport) { this.transport = transport; origin = transport.origin; }
    VpnPairingClient.Access prepare() { return transport.prepareCloudAccess(); }

    static final class Approval {
        final String code, url;
        final boolean active;
        Approval(String code, String url, boolean active) { this.code = code; this.url = url; this.active = active; }
    }
    Approval start(VpnPairingClient.Access vpn, VpnPairingClient.Access cloud) throws IOException {
        if (!origin.equals(vpn.origin) || !origin.equals(cloud.origin) || vpn.tokenDigest().equals(cloud.tokenDigest())) throw new IOException();
        JsonObject request = new JsonObject(); request.addProperty("token_digest", cloud.tokenDigest());
        VpnPairingClient.Reply reply = transport.cloudRequest("POST", "requests", request, vpn);
        if (reply.status == 200) { parseAccess(reply.body, true); return new Approval(null, null, true); }
        if (reply.status != 201) throw reply.failure();
        Map<String, Object> value = CloudJson.object(reply.body, "state", "code", "verification_url", "expires_in", "interval");
        if (!"awaiting_approval".equals(value.get("state")) || !(value.get("code") instanceof String)
                || !((String) value.get("code")).matches("[0-9A-HJKMNP-TV-Z]{4}(?:-[0-9A-HJKMNP-TV-Z]{4}){2}")
                || !(origin + "/#cloud-native").equals(value.get("verification_url"))) throw new IOException();
        for (String field : List.of("expires_in", "interval"))
            if (!(value.get(field) instanceof Long) || (Long) value.get(field) < 1 || (Long) value.get(field) > 300) throw new IOException();
        return new Approval((String) value.get("code"), origin + "/#cloud-native", false);
    }
    boolean active(VpnPairingClient.Access cloud) throws IOException {
        VpnPairingClient.Reply reply = transport.cloudRequest("GET", "access", null, cloud);
        if (reply.status != 200 && reply.status != 202) throw reply.failure();
        parseAccess(reply.body, reply.status == 200); return reply.status == 200;
    }
    private static void parseAccess(String text, boolean active) throws IOException {
        Map<String, Object> value = CloudJson.object(text, "state", "account_id", "device_name", "platform", "expires_at", "scopes");
        if (!(active ? "active" : "awaiting_approval").equals(value.get("state"))
                || !(value.get("account_id") instanceof Long) || (Long) value.get("account_id") <= 0
                || !(value.get("device_name") instanceof String) || ((String) value.get("device_name")).length() > 160
                || !(value.get("expires_at") instanceof Long) || (Long) value.get("expires_at") <= 0
                || !List.of("android", "windows").contains(value.get("platform"))
                || !List.of("settings:read", "settings:write").equals(value.get("scopes"))) throw new IOException();
    }
    CloudDocument read(VpnPairingClient.Access cloud) throws IOException {
        VpnPairingClient.Reply reply = transport.cloudRequest("GET", "settings", null, cloud);
        if (reply.status != 200) throw reply.failure();
        return CloudDocument.parse(reply.body, List.of());
    }
    CloudDocument save(VpnPairingClient.Access cloud, JsonObject body, List<String> nodes) throws IOException {
        VpnPairingClient.Reply reply = transport.cloudRequest("PUT", "settings", body, cloud);
        if (reply.status != 200) throw reply.failure();
        return CloudDocument.parse(reply.body, nodes);
    }
    void revoke(VpnPairingClient.Access cloud) throws IOException {
        VpnPairingClient.Reply reply = transport.cloudRequest("DELETE", "access", null, cloud);
        if (reply.status != 202) throw reply.failure();
        Map<String, Object> value = CloudJson.object(reply.body, "state");
        if (!"revoked".equals(value.get("state"))) throw new IOException();
    }
}
