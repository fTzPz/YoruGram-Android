package app.arigram.vpn;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.security.cert.Certificate;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import javax.net.ssl.HttpsURLConnection;

/** Real model/controller/HTTP transport with explicit worker and UI completion ordering. */
public final class NativeCloudTest {
    static final String ORIGIN = "https://account.arigram.test";
    static final String BINDING = "a".repeat(64), OTHER = "b".repeat(64);
    static int checks;
    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); checks++; }
    static class Queue implements Executor {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        public void execute(Runnable task) { tasks.add(task); }
        void drain() { for (int i = 0; !tasks.isEmpty(); i++) { if (i > 100) throw new AssertionError("loop"); tasks.remove().run(); } }
    }
    static class Vault implements NativeCloudState.Storage {
        byte[] value; boolean failSave, failRemove;
        Runnable duringSave;
        public byte[] load() { return value == null ? null : value.clone(); }
        public void save(byte[] data) throws IOException { value = data.clone(); if (duringSave != null) duringSave.run(); if (failSave) throw new IOException(); }
        public void remove() throws IOException { if (failRemove) throw new IOException(); value = null; }
    }
    static String document(long revision, boolean enabled, String theme) {
        return "{\"schema_version\":1,\"revision\":" + revision + ",\"enabled\":" + enabled
                + ",\"preferences\":{\"theme\":\"" + theme + "\",\"accent\":\"teal\",\"text_size\":\"larger\",\"compact\":true,\"reduce_motion\":true,\"favorite_node_ids\":[\"test-node\"]},\"updated_at\":1800000000,\"available_node_ids\":[\"test-node\"]}";
    }
    static class Protocol implements VpnPairingClient.ConnectionFactory {
        final Vault vault;
        String vpn, cloudDigest, cloudToken;
        boolean active, cancelled, failStart, failRead, failSave, failCancel, expired, conflict;
        int starts, reads, saves, cancels;
        String document = document(0, false, "dark");
        Protocol(Vault vault) { this.vault = vault; }
        public HttpsURLConnection open(URI uri) throws IOException { return new Connection(uri, this); }
    }
    static class Connection extends HttpsURLConnection {
        final Protocol p; final ByteArrayOutputStream output = new ByteArrayOutputStream(); String response = "{}";
        Connection(URI uri, Protocol p) throws IOException { super(uri.toURL()); this.p = p; }
        public OutputStream getOutputStream() { return output; }
        String bearer() { return getRequestProperty("Authorization").substring(7); }
        public int getResponseCode() throws IOException {
            check(!getInstanceFollowRedirects() && !getUseCaches(), "No redirects or caches");
            String path = url.getPath();
            if (path.endsWith("/requests")) {
                check(p.vault.value != null, "Cloud journal precedes request");
                check(bearer().equals(p.vpn), "Only the approval request uses VPN bearer");
                JsonObject body = JsonParser.parseString(output.toString(StandardCharsets.UTF_8)).getAsJsonObject();
                check(body.size() == 1, "No scope or account injection");
                String key = body.get("token_digest").getAsString();
                if (p.cloudDigest != null) check(p.cloudDigest.equals(key), "Retry keeps the original proposed key");
                p.cloudDigest = key; p.starts++;
                if (p.failStart) throw new IOException();
                if (p.cancelled) return 409;
                if (p.active) { response = status(true); return 200; }
                response = "{\"state\":\"awaiting_approval\",\"code\":\"ABCD-0123-EFGH\",\"verification_url\":\"" + ORIGIN + "/#cloud-native\",\"expires_in\":300,\"interval\":3}";
                return 201;
            }
            check(!bearer().equals(p.vpn), "Settings never reuse VPN bearer");
            p.cloudToken = bearer();
            if (path.endsWith("/access")) {
                if (getRequestMethod().equals("DELETE")) {
                    p.cancels++; if (p.failCancel) throw new IOException();
                    p.cancelled = true; p.active = false; response = "{\"state\":\"revoked\"}"; return 202;
                }
                if (p.expired || p.cancelled) return 401;
                response = status(p.active); return p.active ? 200 : 202;
            }
            check(path.equals("/v1/cloud/native/settings"), "Fixed settings route");
            if (p.expired || p.cancelled || !p.active) return 401;
            if (getRequestMethod().equals("GET")) { p.reads++; if (p.failRead) throw new IOException(); response = p.document; return 200; }
            p.saves++;
            JsonObject input = JsonParser.parseString(output.toString(StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject current = JsonParser.parseString(p.document).getAsJsonObject();
            if (p.conflict) { p.document = document(2, false, "light"); return 409; }
            check(input.get("consent").getAsBoolean(), "Explicit sync consent");
            if (!current.get("preferences").equals(input.get("preferences")) || !current.get("enabled").getAsBoolean()) {
                check(current.get("revision").getAsLong() == input.get("revision").getAsLong(), "Revision enforced");
                current.addProperty("revision", current.get("revision").getAsLong() + 1);
                current.addProperty("enabled", true); current.add("preferences", input.get("preferences"));
                p.document = current.toString();
            }
            if (p.failSave) throw new IOException();
            JsonObject savedResponse = JsonParser.parseString(p.document).getAsJsonObject();
            savedResponse.remove("available_node_ids"); // Real PUT contract has no GET-only catalog metadata.
            response = savedResponse.toString(); return 200;
        }
        String status(boolean active) { return "{\"state\":\"" + (active ? "active" : "awaiting_approval")
                + "\",\"account_id\":101,\"device_name\":\"Test\",\"platform\":\"android\",\"expires_at\":4000000000,\"scopes\":[\"settings:read\",\"settings:write\"]}"; }
        public InputStream getInputStream() { return new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8)); }
        public InputStream getErrorStream() { return getInputStream(); }
        public String getCipherSuite() { return "TLS_TEST"; }
        public Certificate[] getLocalCertificates() { return null; }
        public Certificate[] getServerCertificates() { return null; }
        public Principal getPeerPrincipal() { return null; }
        public Principal getLocalPrincipal() { return null; }
        public void disconnect() { }
        public boolean usingProxy() { return false; }
        public void connect() { }
    }
    static class Fixture {
        Queue ui = new Queue(), worker = new Queue(); Vault vault = new Vault(); Protocol p = new Protocol(vault);
        NativeCloudState state; VpnPairingClient.Access vpn;
        Fixture() throws Exception {
            vpn = new VpnPairingClient(ORIGIN).prepareCloudAccess();
            p.vpn = new String(vpn.encode(), StandardCharsets.US_ASCII).split("\n")[1]; restart();
        }
        void restart() { state = new NativeCloudState(ui, worker, vault, origin -> new NativeCloudClient(new VpnPairingClient(origin, p))); drain(); state.bind(vpn, BINDING, true); drain(); }
        void drain() { for (int i = 0; !ui.tasks.isEmpty() || !worker.tasks.isEmpty(); i++) { if (i > 100) throw new AssertionError("loop"); worker.drain(); ui.drain(); } }
        void grant() { state.start(); drain(); p.active = true; state.refresh(); drain(); }
    }

    public static void main(String[] args) throws Exception {
        CloudDocument original = CloudDocument.parse(document(1, true, "dark"), List.of());
        JsonObject large = JsonParser.parseString(document(1, true, "dark")).getAsJsonObject();
        com.google.gson.JsonArray available = new com.google.gson.JsonArray();
        for (int i = 0; i < 1000; i++) available.add("node-" + i);
        large.add("available_node_ids", available);
        check(CloudDocument.parse(large.toString(), List.of()).available.size() == 1000, "Catalog limit differs from favorite count");
        large.addProperty("revision", CloudDocument.MAX_REVISION);
        check(CloudDocument.parse(large.toString(), List.of()).revision == CloudDocument.MAX_REVISION, "Full safe revision range");
        CloudDocument.Editor editor = new CloudDocument.Editor(); editor.receive(original);
        editor.edit("amoled", List.of(), true); editor.receive(CloudDocument.parse(document(2, false, "light"), List.of()));
        check(editor.conflict && editor.dirty && editor.draft.theme.equals("amoled"), "Conflict preserves draft and original revision");
        check(!editor.consent && editor.revision == 1, "Remote pause invalidates consent without rebasing");
        check(editor.draft.accent.equals("teal") && editor.draft.compact && editor.draft.reduceMotion && editor.draft.textSize.equals("larger"), "Unsupported native fields preserved");
        for (String invalid : List.of(document(1, true, "dark").replace("\"theme\":\"dark\"", "\"theme\":\"dark\",\"uuid\":\"secret\""),
                document(1, true, "dark").replace("\"revision\":1", "\"revision\":1,\"revision\":2"),
                document(1, true, "dark").replace("\"revision\":1", "\"revision\":1.0"))) {
            try { CloudDocument.parse(invalid, List.of()); throw new AssertionError("Invalid preferences accepted"); } catch (IOException expected) { checks++; }
        }
        {
            Fixture f = new Fixture(); f.vault.failSave = true; f.state.start(); f.drain();
            check(f.p.starts == 0 && f.state.hasRecord(), "Failed durable write blocks all network registration");
        }
        {
            Fixture f = new Fixture(); f.p.failStart = true; f.state.start(); f.drain();
            check(f.state.pending() && f.vault.value != null, "Lost start response leaves cancellable journal");
            f.p.failStart = false; f.state.requestApproval(); f.drain(); check(f.p.starts == 2, "Same request retried");
            f.restart(); check(f.p.cancels == 1 && f.vault.value == null && !f.state.hasRecord(), "Restart cancels pending journal even after server registration");
        }
        {
            Fixture f = new Fixture(); f.grant(); check(!f.state.editor.consent, "Native grant does not imply sync consent");
            f.state.editor.edit("amoled", List.of("test-node"), true); f.p.failSave = true; f.state.save(); f.drain();
            check(f.state.editor.dirty && f.vault.value != null, "Lost successful save retains durable draft");
            f.p.failSave = false; f.state.save(); f.drain();
            check(f.state.editor.revision == 1 && f.state.theme().equals("amoled") && f.state.favorite("test-node"), "Retry idempotent and only confirmed settings applied");
            f.state.editor.edit("light", List.of(), true); f.p.conflict = true; f.state.save(); f.drain();
            check(f.state.editor.conflict && !f.state.editor.consent && f.state.editor.draft.theme.equals("light"), "409 fetch preserves draft and clears paused consent");
            f.restart(); check(f.state.editor.dirty && f.state.editor.conflict && !f.state.editor.consent, "Draft/revision survive process death with fresh consent required");
            f.state.acceptRemote(); f.drain(); f.restart(); check(!f.state.editor.dirty, "Discarded draft cannot resurrect on restart");
        }
        {
            Fixture f = new Fixture(); f.grant(); f.p.failCancel = true;
            f.state.bind(f.vpn, OTHER, true); f.drain();
            check(f.state.revoking() && !f.state.canStart() && f.state.theme().equals("system"), "Account switch resets applied prefs and blocks reuse");
            f.p.failCancel = false; f.restart(); check(f.vault.value == null && !f.state.hasRecord(), "Interrupted revoke resumes from durable journal");
        }
        {
            Fixture f = new Fixture(); f.state.start(); f.state.bind(f.vpn, OTHER, true); f.drain();
            check(f.p.cancelled && !f.state.hasRecord() && f.state.code == null, "Account switch ignores late approval response and revokes original key");
            check(f.p.starts == 0, "Queued approval POST is suppressed after account switch");
        }
        for (boolean switchAccount : new boolean[]{false, true}) {
            Fixture f = new Fixture(); f.grant();
            f.state.editor.edit("amoled", List.of("test-node"), true); f.state.save();
            if (switchAccount) f.state.bind(f.vpn, OTHER, true); else f.state.revoke();
            f.drain();
            check(f.p.saves == 0 && !f.p.document.contains("amoled") && f.p.cancelled,
                    "Queued PUT cannot mutate Cloud after revoke/account-switch intent");
        }
        {
            Fixture f = new Fixture(); f.grant();
            f.state.editor.edit("amoled", List.of("test-node"), true);
            f.vault.duringSave = () -> { f.vault.duringSave = null; f.state.revoke(); };
            f.state.save(); f.drain();
            check(f.p.saves == 0 && f.p.cancelled, "Cancel during durable save is rechecked before network PUT");
        }
        {
            Fixture f = new Fixture(); f.grant(); int reads = f.p.reads;
            f.vault.duringSave = () -> { f.vault.duringSave = null; f.state.revoke(); };
            f.state.refresh(); f.drain();
            check(f.p.reads == reads && f.p.cancelled, "Cancel after grant check suppresses queued settings GET");
        }
        {
            Fixture f = new Fixture(); f.grant();
            f.state.addListener(() -> f.state.bind(f.vpn, BINDING, true));
            f.state.editor.edit("amoled", List.of(), true);
            f.state.save();
            // The logout confirmation cancels Cloud immediately. VPN's own
            // close can remain deferred while a tunnel stop/refresh finishes.
            f.state.revoke();
            check(f.state.revoking(), "Logout intent closes Cloud before deferred VPN shutdown");
            f.state.bind(f.vpn, BINDING, true);
            f.drain();
            check(f.p.saves == 0 && f.p.cancelled && f.state.theme().equals("system"),
                    "Old VPN identity during deferred logout cannot revive queued Cloud PUT");
            f.state.bind(null, null, true);
            check(!f.state.linked() && !f.state.hasRecord(), "Eventual VPN close leaves Cloud closed");
        }
        {
            Fixture f = new Fixture(); f.grant(); f.p.failRead = true;
            f.state.addListener(() -> f.state.bind(f.vpn, BINDING, true)); f.state.refresh(); f.drain();
            check(!f.state.busy && f.p.reads == 2, "Network failure cannot create an automatic retry loop");
            f.p.failRead = false; f.p.expired = true; f.state.refresh(); f.drain();
            check(f.state.revoking() && f.state.theme().equals("system"), "Expired grant disables sync and clears applied account settings");
            f.state.revoke(); f.drain(); check(f.vault.value == null, "Expired credential can be cleaned idempotently");
        }
        System.out.println("Native Cloud Android: " + checks + " checks passed (strict safe document, separate bearer, durable recovery, consent, draft, conflict, identity and expiry).");
    }
}
