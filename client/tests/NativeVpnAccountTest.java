package app.arigram.vpn;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.security.MessageDigest;
import com.google.gson.JsonParser;
import java.security.cert.Certificate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import javax.net.ssl.HttpsURLConnection;

/** Exercises real account transitions with controlled UI, worker and HTTP completions. No Android emulator claims. */
public final class NativeVpnAccountTest {
    private static final String ORIGIN = "https://account.arigram.test";
    private static final String MANIFEST = """
            {"version":1,"title":"AriVPN","expires_at":4000000000,"servers":[{
              "id":"test-node","name":"Test node","country":"DE","tier":"FREE","host":"2001:db8::1",
              "port":443,"server_name":"www.example.com","public_key":"hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo",
              "short_id":"deadbeef","transport":"vless_reality","uuid":"de305d54-75b4-431b-adb2-eb6b9e546014",
              "fingerprint":"chrome","flow":"xtls-rprx-vision"
            }]}
            """;
    private static int scenarios;
    private static void check(boolean value, String name) { if (!value) throw new AssertionError(name); }

    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        public void execute(Runnable task) { tasks.add(task); }
        void one() { if (tasks.isEmpty()) throw new AssertionError("Expected queued worker"); tasks.remove().run(); }
    }

    private static final class Ui implements NativeVpnAccount.Dispatch {
        static final class Timed {
            final Runnable task;
            final long due;
            Timed(Runnable task, long due) { this.task = task; this.due = due; }
        }
        final ArrayDeque<Runnable> posted = new ArrayDeque<>();
        final List<Timed> delayed = new ArrayList<>();
        long now;
        public void post(Runnable task) { posted.add(task); }
        public void postDelayed(Runnable task, long delay) { delayed.add(new Timed(task, now + delay)); }
        public void removeCallbacks(Runnable task) { posted.removeIf(item -> item == task); delayed.removeIf(item -> item.task == task); }
        public long elapsedRealtime() { return now; }
        void advance(long delta) {
            now += delta;
            var iterator = delayed.iterator();
            while (iterator.hasNext()) {
                Timed item = iterator.next();
                if (item.due <= now) { posted.add(item.task); iterator.remove(); }
            }
        }
        void drain() { for (int i = 0; !posted.isEmpty(); i++) { if (i > 100) throw new AssertionError("Unbounded UI loop"); posted.remove().run(); } }
    }

    private static final class Vault implements NativeVpnAccount.Credentials {
        byte[] stored;
        int writes, removals;
        Runnable duringSave;
        boolean saveFails, removalFails;
        public byte[] load() { return stored == null ? null : stored.clone(); }
        public void save(byte[] payload) throws IOException {
            writes++;
            stored = payload.clone();
            Arrays.fill(payload, (byte) 0);
            if (duringSave != null) duringSave.run();
            if (saveFails) throw new IOException();
        }
        public void remove() throws IOException {
            removals++;
            if (removalFails) throw new IOException();
            if (stored != null) Arrays.fill(stored, (byte) 0);
            stored = null;
        }
    }

    private static final class Protocol implements VpnPairingClient.ConnectionFactory {
        int starts, exchanges, cancellations, revocations, subscriptions;
        int exchangeStatus = 200, subscriptionStatus = 200;
        boolean registered, cancelled, failCancel, failRevoke, failSubscription, failExchangeAfterCommit, failStartAfterCommit;
        Runnable duringStart, duringExchange;
        String manifest = MANIFEST;
        String proofDigest, tokenDigest;
        public HttpsURLConnection open(URI uri) throws IOException { return new Connection(uri, this); }
    }

    private static final class Connection extends HttpsURLConnection {
        final Protocol protocol;
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        String body;
        int status;
        Connection(URI uri, Protocol protocol) throws IOException { super(uri.toURL()); this.protocol = protocol; }
        public OutputStream getOutputStream() { return output; }
        public int getResponseCode() throws IOException {
            switch (url.getPath()) {
                case "/v1/vpn/pairings":
                    protocol.starts++;
                    var request = JsonParser.parseString(output.toString(StandardCharsets.UTF_8)).getAsJsonObject();
                    protocol.proofDigest = request.get("proof_digest").getAsString();
                    protocol.tokenDigest = request.get("token_digest").getAsString();
                    protocol.registered = false;
                    protocol.cancelled = false;
                    body = "{\"code\":\"ABCD-0123-EFGH\",\"verification_url\":\"" + ORIGIN + "/#vpn-pairing\",\"expires_in\":300,\"interval\":3}";
                    if (protocol.duringStart != null) protocol.duringStart.run();
                    if (protocol.failStartAfterCommit) throw new IOException();
                    return status = 201;
                case "/v1/vpn/pairings/exchange":
                    protocol.exchanges++;
                    checkProof();
                    if (protocol.cancelled) { body = "{}"; return status = 404; }
                    if (protocol.exchangeStatus == 200) protocol.registered = true;
                    if (protocol.duringExchange != null) protocol.duringExchange.run();
                    if (protocol.failExchangeAfterCommit) throw new IOException();
                    body = "{\"device_id\":\"0123456789abcdef0123456789abcdef\",\"expires_at\":4000000000,\"state\":\"pending\"}";
                    return status = protocol.exchangeStatus;
                case "/v1/vpn/pairings/cancel":
                    protocol.cancellations++;
                    checkProof();
                    if (protocol.failCancel) throw new IOException();
                    protocol.cancelled = true;
                    protocol.registered = false;
                    body = "{\"state\":\"canceled\"}";
                    return status = 202;
                case "/v1/vpn/native/subscription":
                    String authorization = getRequestProperty("Authorization");
                    if (authorization == null || !authorization.startsWith("Bearer ")) throw new AssertionError("Missing native bearer");
                    if (protocol.tokenDigest != null) check(protocol.tokenDigest.equals(digest(authorization.substring(7))), "Recovered token matches original proposed token");
                    if ("DELETE".equals(getRequestMethod())) {
                        protocol.revocations++;
                        if (protocol.failRevoke) throw new IOException();
                        status = protocol.registered ? 202 : 401;
                        protocol.registered = false;
                        body = "{}";
                        return status;
                    }
                    protocol.subscriptions++;
                    if (protocol.failSubscription) throw new IOException();
                    body = protocol.subscriptionStatus == 503 ? "{\"detail\":\"Waiting for confirmed VPN nodes\"}" : protocol.manifest;
                    return status = protocol.registered ? protocol.subscriptionStatus : 401;
                default: throw new AssertionError("Unexpected route");
            }
        }
        private void checkProof() {
            String proof = JsonParser.parseString(output.toString(StandardCharsets.UTF_8)).getAsJsonObject().get("proof").getAsString();
            if (protocol.proofDigest != null) check(protocol.proofDigest.equals(digest(proof)), "Recovered proof matches original pending attempt");
        }
        private String digest(String value) {
            try {
                byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
                StringBuilder hex = new StringBuilder();
                for (byte item : bytes) hex.append(String.format("%02x", item & 255));
                return hex.toString();
            } catch (Exception e) { throw new AssertionError("Fixture digest unavailable"); }
        }
        public InputStream getInputStream() { return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)); }
        public InputStream getErrorStream() { return getInputStream(); }
        public long getContentLengthLong() { return body.length(); }
        public String getCipherSuite() { return "controlled-fixture"; }
        public Certificate[] getLocalCertificates() { return null; }
        public Certificate[] getServerCertificates() { return null; }
        public Principal getPeerPrincipal() { return null; }
        public Principal getLocalPrincipal() { return null; }
        public void connect() { }
        public void disconnect() { }
        public boolean usingProxy() { return false; }
    }

    private static final class Harness {
        final Ui ui = new Ui();
        final Queue worker = new Queue();
        final Vault vault;
        final Vault journal;
        final Protocol protocol;
        final NativeVpnAccount account;
        int stops;
        Harness() { this(new Vault(), new Vault(), new Protocol()); }
        Harness(Vault vault, Vault journal, Protocol protocol) {
            this.vault = vault;
            this.journal = journal;
            this.protocol = protocol;
            account = new NativeVpnAccount(ui, worker, vault, journal, origin -> new VpnPairingClient(origin, protocol), () -> { }, () -> stops++);
            pump();
        }
        Harness restart() {
            vault.duringSave = null;
            journal.duringSave = null;
            protocol.duringStart = null;
            protocol.duringExchange = null;
            return new Harness(vault, journal, protocol);
        }
        void pump() {
            for (int count = 0; !worker.tasks.isEmpty() || !ui.posted.isEmpty(); count++) {
                if (count > 100) throw new AssertionError("Unbounded dispatch loop");
                ui.drain();
                if (!worker.tasks.isEmpty()) worker.one();
            }
        }
        void begin() { account.start(ORIGIN); pump(); check(account.pairing != null && !account.busy, "Pairing code displayed"); }
        void exchange() { ui.advance(3000); pump(); }
        void signIn() { begin(); exchange(); check(account.signedInOrigin() != null && account.canConnect(), "Ready native account"); }
        void clean() {
            check(account.signedInOrigin() == null && account.pairing == null && !account.signingIn(), "Canceled result was not adopted");
            check(vault.stored == null && journal.stored == null && !protocol.registered && !account.canConnect() && !account.busy, "Canceled access and journal were removed");
            int exchanged = protocol.exchanges;
            ui.advance(600_000); pump();
            check(protocol.exchanges == exchanged, "Polling cannot restart after cancellation");
        }
    }

    private static final class ProcessDeath extends Error { }
    private static void expectDeath(Runnable action) {
        try { action.run(); throw new AssertionError("Expected abrupt process death"); }
        catch (ProcessDeath expected) { }
    }

    public static void main(String[] args) throws Exception {
        Harness pending = new Harness();
        pending.begin(); pending.account.cancel(); pending.pump(); pending.clean();
        check(pending.protocol.cancellations == 1 && pending.protocol.revocations == 1, "Proof cancellation and token fallback");
        scenarios++;

        Harness starting = new Harness();
        starting.protocol.duringStart = starting.account::cancel;
        starting.account.start(ORIGIN); starting.pump(); starting.clean();
        check(starting.protocol.exchanges == 0 && starting.protocol.cancellations == 1, "Cancel while waiting for start response");
        scenarios++;

        Harness exchanging = new Harness();
        exchanging.begin(); exchanging.protocol.duringExchange = exchanging.account::cancel;
        exchanging.exchange(); exchanging.clean();
        check(exchanging.vault.writes == 0, "Late exchange must not persist canceled credentials");
        scenarios++;

        Harness queued = new Harness();
        queued.begin(); queued.ui.advance(3000); queued.ui.drain();
        queued.account.cancel(); queued.account.start(ORIGIN);
        check(queued.account.cancelling() && queued.account.busy, "Replacement cannot overtake cancellation cleanup");
        queued.pump(); queued.clean();
        check(queued.protocol.exchanges == 0, "Cancel before queued exchange avoids registering a grant");
        scenarios++;

        Harness saved = new Harness();
        saved.begin(); saved.ui.advance(3000); saved.ui.drain(); saved.worker.one();
        check(saved.vault.stored != null && saved.account.busy, "Simulate durable write before UI delivery");
        saved.account.cancel(); saved.pump(); saved.clean();
        check(saved.vault.removals == 1, "Cancellation removes late protected write");
        scenarios++;

        Harness writing = new Harness();
        writing.begin(); writing.vault.duringSave = writing.account::cancel;
        writing.exchange(); writing.clean();
        check(writing.vault.removals == 1, "Cancel during storage write closes that attempt");
        scenarios++;

        Harness lost = new Harness();
        lost.begin(); lost.protocol.failExchangeAfterCommit = true;
        lost.protocol.duringExchange = lost.account::cancel;
        lost.exchange(); lost.clean();
        check(lost.protocol.cancellations == 1 && lost.vault.writes == 0, "Cancel after unknown exchange outcome");
        scenarios++;

        Harness lostExpired = new Harness();
        lostExpired.begin(); lostExpired.protocol.failExchangeAfterCommit = true;
        lostExpired.exchange();
        check(lostExpired.protocol.registered && lostExpired.account.pairing != null, "Lost reply retains attempt until deadline");
        lostExpired.ui.advance(300_000); lostExpired.pump(); lostExpired.clean();
        check(lostExpired.account.message.contains("Код истёк") && lostExpired.protocol.cancellations == 1,
                "Expired attempt closes grant after lost exchange response");
        scenarios++;

        Harness unavailable = new Harness();
        unavailable.begin(); unavailable.protocol.failCancel = true;
        unavailable.account.cancel(); unavailable.pump();
        check(unavailable.account.cancelling() && unavailable.journal.stored != null && !unavailable.account.busy,
                "Failed remote cleanup keeps protected checkpoint and offers retry");
        check(unavailable.account.message.contains("не подтверждён") && unavailable.account.message.contains("кабинете"), "No false remote cancellation claim");
        check(unavailable.protocol.revocations == 1, "Token revocation attempted after cancel transport failure");
        unavailable.account.start(ORIGIN);
        check(unavailable.protocol.starts == 1, "New login cannot overwrite pending remote cancellation");
        unavailable.protocol.failCancel = false;
        unavailable.account.cancel(); unavailable.pump(); unavailable.clean();
        scenarios++;

        Harness localFailure = new Harness();
        localFailure.begin(); localFailure.vault.saveFails = true;
        localFailure.exchange(); localFailure.clean();
        check(localFailure.account.message.contains("сохранить") && localFailure.protocol.cancellations == 1, "Failed persistence cancels remote grant");
        scenarios++;

        Harness removalFailure = new Harness();
        removalFailure.begin(); removalFailure.vault.duringSave = removalFailure.account::cancel;
        removalFailure.vault.removalFails = true;
        removalFailure.exchange();
        check(removalFailure.account.cancelling() && !removalFailure.protocol.registered && !removalFailure.account.canConnect(), "Storage cleanup failure cannot admit stale access");
        removalFailure.account.start(ORIGIN);
        check(removalFailure.protocol.starts == 1, "Replacement waits for cleanup");
        removalFailure.vault.removalFails = false;
        removalFailure.account.cancel(); removalFailure.pump(); removalFailure.clean();
        scenarios++;

        Harness retry = new Harness();
        retry.begin(); retry.account.cancel(); retry.pump(); retry.clean();
        retry.signIn();
        check(retry.vault.writes == 1 && retry.protocol.cancellations == 1, "New attempt works after old attempt cleanup");
        scenarios++;

        Harness revoked = new Harness();
        revoked.signIn(); revoked.protocol.subscriptionStatus = 401;
        revoked.account.refresh(); revoked.pump();
        check(revoked.stops == 1 && revoked.account.signedInOrigin() == null && revoked.vault.stored == null, "401 stops account tunnel and forgets native token");
        scenarios++;

        Harness offline = new Harness();
        offline.signIn(); var prior = offline.account.catalog; var stored = offline.vault.stored.clone();
        offline.protocol.failSubscription = true;
        offline.account.refresh(); offline.pump();
        check(offline.account.catalog == prior && Arrays.equals(stored, offline.vault.stored) && offline.stops == 0, "Temporary network failure preserves saved identity and catalog");
        check(!offline.account.canConnect(), "Fresh access verification is required to reconnect");
        offline.protocol.failSubscription = false; offline.ui.advance(30_000); offline.pump();
        check(offline.account.canConnect() && offline.vault.writes == 1, "Successful retry recovers without replacing credentials");
        scenarios++;

        Harness nodes = new Harness();
        nodes.signIn(); var priorNodes = nodes.account.catalog;
        nodes.protocol.subscriptionStatus = 503; nodes.account.refresh(); nodes.pump();
        check(!nodes.account.canConnect() && nodes.account.catalog == priorNodes && nodes.vault.stored != null, "Pending ACK blocks new connections without dropping account");
        scenarios++;

        Harness expired = new Harness();
        expired.protocol.manifest = MANIFEST.replace("4000000000", "1");
        expired.begin(); expired.exchange();
        check(!expired.account.canConnect() && expired.account.catalog != null, "Expired manifest never enables new tunnel");
        scenarios++;

        Harness pendingPoll = new Harness();
        pendingPoll.protocol.exchangeStatus = 202; pendingPoll.begin(); pendingPoll.exchange();
        pendingPoll.account.cancel(); pendingPoll.pump(); pendingPoll.clean();
        check(pendingPoll.protocol.exchanges == 1, "Queued wait retry removed on cancel");
        scenarios++;


        Harness beforeSend = new Harness();
        beforeSend.journal.saveFails = true;
        beforeSend.account.start(ORIGIN); beforeSend.pump(); beforeSend.clean();
        check(beforeSend.protocol.starts == 0, "No network mutation before durable recovery checkpoint");
        scenarios++;

        Harness killedBeforeSend = new Harness();
        killedBeforeSend.journal.duringSave = () -> { throw new ProcessDeath(); };
        expectDeath(() -> { killedBeforeSend.account.start(ORIGIN); killedBeforeSend.pump(); });
        check(killedBeforeSend.protocol.starts == 0 && killedBeforeSend.journal.stored != null, "Checkpoint precedes first POST");
        Harness beforeSendRestart = killedBeforeSend.restart(); beforeSendRestart.clean();
        check(beforeSendRestart.protocol.exchanges == 0 && beforeSendRestart.protocol.cancellations == 1, "Restart closes pre-POST checkpoint safely");
        scenarios++;

        Harness killedStart = new Harness();
        killedStart.protocol.duringStart = () -> { throw new ProcessDeath(); };
        expectDeath(() -> { killedStart.account.start(ORIGIN); killedStart.pump(); });
        Harness startRestart = killedStart.restart(); startRestart.clean();
        check(startRestart.protocol.cancellations == 1 && startRestart.protocol.exchanges == 0, "Lost start response recovered by original proof");
        scenarios++;

        Harness lostStart = new Harness();
        lostStart.protocol.failStartAfterCommit = true;
        lostStart.account.start(ORIGIN); lostStart.pump(); lostStart.clean();
        check(lostStart.protocol.starts == 1 && lostStart.protocol.cancellations == 1, "Lost start reply triggers cleanup instead of forgetting proof");
        scenarios++;

        Harness killedExchange = new Harness();
        killedExchange.begin(); killedExchange.protocol.duringExchange = () -> { throw new ProcessDeath(); };
        expectDeath(killedExchange::exchange);
        check(killedExchange.protocol.registered && killedExchange.vault.stored == null, "Process dies after remote commit before local save");
        Harness exchangeRestart = killedExchange.restart(); exchangeRestart.clean();
        check(exchangeRestart.protocol.cancellations == 1 && exchangeRestart.protocol.revocations == 1, "Restart revokes orphaned exchange using durable proof and token");
        scenarios++;

        Harness killedWrite = new Harness();
        killedWrite.begin(); killedWrite.vault.duringSave = () -> { throw new ProcessDeath(); };
        expectDeath(killedWrite::exchange);
        check(killedWrite.vault.stored != null && killedWrite.journal.stored != null, "Token and journal coexist during unfinished commit");
        Harness writeRestart = killedWrite.restart(); writeRestart.clean();
        check(writeRestart.protocol.subscriptions == 0, "Journal dominates saved access; recovery never opens unfinished account");
        scenarios++;

        Harness beforeUi = new Harness();
        beforeUi.begin(); beforeUi.ui.advance(3000); beforeUi.ui.drain(); beforeUi.worker.one();
        check(beforeUi.vault.stored != null && beforeUi.journal.stored != null, "Persisted exchange awaits UI acceptance");
        beforeUi.account.cancel();
        Harness beforeUiRestart = beforeUi.restart(); beforeUiRestart.clean();
        check(beforeUiRestart.protocol.subscriptions == 0, "Cancellation before UI adoption survives immediate process death");
        scenarios++;

        Harness accepted = new Harness(); accepted.signIn();
        check(accepted.journal.stored == null, "Successful login retires recovery journal");
        Harness acceptedRestart = accepted.restart();
        check(acceptedRestart.account.signedInOrigin() != null && acceptedRestart.account.canConnect()
                && acceptedRestart.protocol.cancellations == 0, "Existing saved access remains backward compatible");
        scenarios++;

        Harness offlineRecovery = new Harness();
        offlineRecovery.begin(); offlineRecovery.protocol.failCancel = true; offlineRecovery.protocol.failRevoke = true;
        offlineRecovery.account.cancel(); offlineRecovery.pump();
        Harness offlineRestart = offlineRecovery.restart();
        check(offlineRestart.account.cancelling() && offlineRestart.journal.stored != null && !offlineRestart.account.canConnect(), "Failed cancellation survives restart without restoring access");
        offlineRestart.protocol.failCancel = false; offlineRestart.protocol.failRevoke = false;
        offlineRestart.ui.advance(30_000); offlineRestart.pump(); offlineRestart.clean();
        scenarios++;

        Harness logOut = new Harness(); logOut.signIn();
        logOut.protocol.failRevoke = true; logOut.account.close(true); logOut.pump();
        check(logOut.vault.stored == null && logOut.journal.stored != null && logOut.account.cancelling(), "Logout keeps protected retry token while access is disabled");
        Harness logoutRestart = logOut.restart();
        check(logoutRestart.account.signedInOrigin() == null && logoutRestart.journal.stored != null, "Pending logout cannot sign in again after restart");
        logoutRestart.protocol.failRevoke = false;
        logoutRestart.account.cancel(); logoutRestart.pump(); logoutRestart.clean();
        scenarios++;

        Harness killedLogout = new Harness(); killedLogout.signIn();
        killedLogout.journal.duringSave = () -> { throw new ProcessDeath(); };
        expectDeath(() -> { killedLogout.account.close(true); killedLogout.pump(); });
        check(killedLogout.vault.stored != null && killedLogout.journal.stored != null, "Logout journal precedes deletion of bearer");
        Harness killedLogoutRestart = killedLogout.restart(); killedLogoutRestart.clean();
        check(killedLogoutRestart.protocol.revocations == 1, "Restart completes logout interrupted before first DELETE");
        scenarios++;

        Harness journalRemoval = new Harness();
        journalRemoval.begin(); journalRemoval.journal.removalFails = true;
        journalRemoval.exchange();
        check(journalRemoval.account.cancelling() && !journalRemoval.account.canConnect()
                && journalRemoval.journal.stored != null && journalRemoval.vault.stored == null,
                "Login blocked if journal cannot be retired; server grant revoked");
        journalRemoval.journal.removalFails = false;
        journalRemoval.account.cancel(); journalRemoval.pump(); journalRemoval.clean();
        scenarios++;

        Harness corruptJournal = new Harness(); corruptJournal.signIn();
        corruptJournal.journal.stored = "corrupt".getBytes(StandardCharsets.US_ASCII);
        int beforeRestoreRequests = corruptJournal.protocol.subscriptions;
        Harness corruptRestart = corruptJournal.restart();
        check(corruptRestart.account.unreadable && !corruptRestart.account.canConnect()
                && corruptRestart.protocol.subscriptions == beforeRestoreRequests,
                "Unreadable recovery journal blocks saved access and network requests");
        corruptRestart.account.start(ORIGIN);
        check(!corruptRestart.account.signingIn(), "Corrupt journal cannot be overwritten by a new login");
        scenarios++;

        VpnPairingClient codecClient = new VpnPairingClient(ORIGIN);
        byte[] recoveryBytes = VpnPairingClient.Recovery.pairing(codecClient.prepare()).encode();
        VpnPairingClient.Recovery decoded = VpnPairingClient.Recovery.decode(recoveryBytes);
        check(Arrays.equals(recoveryBytes, decoded.encode()) && decoded.pairing.code == null, "Journal round trip has exact proof/token, no approval code");
        byte[] revokeBytes = VpnPairingClient.Recovery.revoke(decoded.access).encode();
        check(VpnPairingClient.Recovery.decode(revokeBytes).pairing == null, "Journal distinguishes logout from pairing");
        for (byte[] invalid : List.of(new byte[421], "ARIVPN-RECOVERY-2\nrevoke\nhttps://account.arigram.test\ninvalid".getBytes(StandardCharsets.US_ASCII),
                Arrays.copyOf(recoveryBytes, recoveryBytes.length - 1), (new String(recoveryBytes, StandardCharsets.US_ASCII) + "\n").getBytes(StandardCharsets.US_ASCII))) {
            try { VpnPairingClient.Recovery.decode(invalid); throw new AssertionError("Malformed journal accepted"); }
            catch (IOException expected) { }
        }
        scenarios++;

        Harness pendingClose = new Harness(); pendingClose.signIn();
        String pendingCloseIdentity = pendingClose.account.identityBinding();
        pendingClose.account.refresh();
        check(pendingClose.account.busy, "Simulate refresh racing the durable OFF callback");
        pendingClose.account.closeWhenIdle(true, pendingCloseIdentity);
        pendingClose.pump(); pendingClose.ui.advance(100); pendingClose.pump(); pendingClose.clean();
        check(pendingClose.protocol.revocations == 1, "Logout waits for in-flight access refresh instead of disappearing");
        scenarios++;

        Harness newerIdentity = new Harness(); newerIdentity.signIn();
        String oldIdentity = newerIdentity.account.identityBinding();
        newerIdentity.account.close(true); newerIdentity.pump(); newerIdentity.signIn();
        String newIdentity = newerIdentity.account.identityBinding();
        newerIdentity.account.closeWhenIdle(true, oldIdentity); newerIdentity.pump();
        check(!oldIdentity.equals(newIdentity) && newerIdentity.account.canConnect(), "Deferred logout cannot close a newer signed-in account");
        scenarios++;

        System.out.println("AriVPN native account lifecycle: " + scenarios + " scenarios passed on deterministic JVM UI/worker/HTTP fixtures.");
    }
}
