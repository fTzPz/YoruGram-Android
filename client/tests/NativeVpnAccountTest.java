package app.arigram.vpn;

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
        int exchanges, cancellations, revocations, subscriptions;
        int exchangeStatus = 200, subscriptionStatus = 200;
        boolean registered, cancelled, failCancel, failRevoke, failSubscription, failExchangeAfterCommit;
        Runnable duringStart, duringExchange;
        String manifest = MANIFEST;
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
                    protocol.registered = false;
                    protocol.cancelled = false;
                    body = "{\"code\":\"ABCD-0123-EFGH\",\"verification_url\":\"" + ORIGIN + "/#vpn-pairing\",\"expires_in\":300,\"interval\":3}";
                    if (protocol.duringStart != null) protocol.duringStart.run();
                    return status = 201;
                case "/v1/vpn/pairings/exchange":
                    protocol.exchanges++;
                    if (protocol.cancelled) { body = "{}"; return status = 404; }
                    if (protocol.exchangeStatus == 200) protocol.registered = true;
                    if (protocol.duringExchange != null) protocol.duringExchange.run();
                    if (protocol.failExchangeAfterCommit) throw new IOException();
                    body = "{\"device_id\":\"0123456789abcdef0123456789abcdef\",\"expires_at\":4000000000,\"state\":\"pending\"}";
                    return status = protocol.exchangeStatus;
                case "/v1/vpn/pairings/cancel":
                    protocol.cancellations++;
                    if (protocol.failCancel) throw new IOException();
                    protocol.cancelled = true;
                    protocol.registered = false;
                    body = "{\"state\":\"canceled\"}";
                    return status = 202;
                case "/v1/vpn/native/subscription":
                    if (getRequestProperty("Authorization") == null) throw new AssertionError("Missing native bearer");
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
        final Vault vault = new Vault();
        final Protocol protocol = new Protocol();
        final NativeVpnAccount account;
        int stops;
        Harness() { this(null); }
        Harness(byte[] saved) {
            vault.stored = saved;
            account = new NativeVpnAccount(ui, worker, vault, origin -> new VpnPairingClient(origin, protocol), () -> { }, () -> stops++);
            pump();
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
            check(vault.stored == null && !protocol.registered && !account.canConnect() && !account.busy, "Canceled access was removed");
            int exchanged = protocol.exchanges;
            ui.advance(600_000); pump();
            check(protocol.exchanges == exchanged, "Polling cannot restart after cancellation");
        }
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
        unavailable.account.cancel(); unavailable.pump(); unavailable.clean();
        check(unavailable.account.message.contains("не подтверждён") && unavailable.account.message.contains("кабинете"), "No false remote cancellation claim");
        check(unavailable.protocol.revocations == 1, "Token revocation attempted after cancel transport failure");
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
        check(removalFailure.account.unreadable && !removalFailure.protocol.registered && !removalFailure.account.canConnect(), "Storage cleanup failure cannot admit stale access");
        removalFailure.account.start(ORIGIN);
        check(!removalFailure.account.signingIn(), "Replacement waits for explicit cleanup");
        removalFailure.vault.removalFails = false;
        removalFailure.account.close(false); removalFailure.pump(); removalFailure.clean();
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

        System.out.println("AriVPN native account lifecycle: " + scenarios + " scenarios passed on deterministic JVM UI/worker/HTTP fixtures.");
    }
}
