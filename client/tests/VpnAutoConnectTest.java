package app.arigram.vpn;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;

public final class VpnAutoConnectTest {
    private static int checks;
    private static void check(boolean value, String name) { if (!value) throw new AssertionError(name); checks++; }
    private static final String BINDING = "a".repeat(64);
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        public void execute(Runnable action) { tasks.add(action); }
        void one() { tasks.remove().run(); }
    }
    private static final class Ui implements VpnAutoConnect.Dispatch {
        record Delayed(Runnable action, long when) { }
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        final List<Delayed> later = new ArrayList<>();
        long now = 10000, elapsed = 10000;
        public void post(Runnable action) { tasks.add(action); }
        public void later(Runnable action, long millis) { later.add(new Delayed(action, now + Math.max(1, millis / 1000))); }
        public void remove(Runnable action) { tasks.removeIf(item -> item == action); later.removeIf(item -> item.action() == action); }
        public long seconds() { return now; }
        public long elapsedSeconds() { return elapsed; }
        void advance(long seconds) {
            now += seconds; elapsed += seconds;
            var iterator = later.iterator();
            while (iterator.hasNext()) { Delayed item = iterator.next(); if (item.when() <= now) { tasks.add(item.action()); iterator.remove(); } }
        }
    }
    private static final class Vault implements VpnAutoConnect.Store {
        byte[] record;
        boolean failed;
        int writes;
        public byte[] load() { return record == null ? null : record.clone(); }
        public void save(byte[] value) throws Exception {
            if (failed) throw new IOException();
            record = value.clone(); Arrays.fill(value, (byte) 0); writes++;
        }
    }
    private static final class Harness implements VpnAutoConnect.Tunnel {
        final Ui ui = new Ui();
        final Queue worker = new Queue();
        final Vault vault;
        final VpnAutoConnect model;
        VpnAutoConnect.State state = VpnAutoConnect.State.READY;
        int connects, refreshes, stops;
        boolean immediateFailure;
        Harness() { this(new Vault()); }
        Harness(Vault vault) { this(vault, true); }
        Harness(Vault vault, boolean restoreNow) { this.vault = vault; model = new VpnAutoConnect(ui, worker, vault, this, () -> { }); if (restoreNow) pump(); }
        public VpnAutoConnect.State state(VpnAutoConnectPlan plan) { return state; }
        public void refresh(VpnAutoConnectPlan plan) { checkedCheckpoint(); refreshes++; state = VpnAutoConnect.State.WAIT; }
        public void connect(VpnAutoConnectPlan plan) { checkedCheckpoint(); connects++; state = immediateFailure ? VpnAutoConnect.State.READY : VpnAutoConnect.State.CONNECTING; }
        public void disconnect() { stops++; state = VpnAutoConnect.State.READY; }
        private void checkedCheckpoint() {
            try { VpnAutoConnectPlan plan = VpnAutoConnectPlan.decode(vault.record); if (!plan.enabled() || plan.retryAt <= ui.now) throw new AssertionError("Network mutation without durable retry checkpoint"); }
            catch (IOException e) { throw new AssertionError(e); }
        }
        void pump() {
            for (int i = 0; !ui.tasks.isEmpty() || !worker.tasks.isEmpty(); i++) {
                if (i > 100) throw new AssertionError("Dispatch loop");
                while (!ui.tasks.isEmpty()) ui.tasks.remove().run();
                if (!worker.tasks.isEmpty()) worker.one();
            }
        }
        void arm() throws Exception { model.arm(VpnAutoConnectPlan.arm(VpnAutoConnectPlan.Kind.ACCOUNT, BINDING, "de-one")); pump(); }
        void advance(long seconds) { ui.advance(seconds); pump(); }
    }
    public static void main(String[] args) throws Exception {
        VpnAutoConnectPlan off = VpnAutoConnectPlan.off();
        check(!VpnAutoConnectPlan.decode(off.encode()).enabled(), "Explicit durable OFF round trip");
        for (VpnAutoConnectPlan.Kind kind : List.of(VpnAutoConnectPlan.Kind.ACCOUNT, VpnAutoConnectPlan.Kind.SUBSCRIPTION, VpnAutoConnectPlan.Kind.WIREGUARD)) {
            VpnAutoConnectPlan plan = VpnAutoConnectPlan.arm(kind, BINDING, kind == VpnAutoConnectPlan.Kind.WIREGUARD ? "" : "de-one");
            check(Arrays.equals(plan.encode(), VpnAutoConnectPlan.decode(plan.encode()).encode()), "Protocol and source binding round trip");
        }
        for (byte[] invalid : List.of(new byte[201], "ARIVPN-AUTO-1\nOFF\nx\n\n0\n0".getBytes(), "ARIVPN-AUTO-1\nWIREGUARD\ninvalid\n\n0\n0".getBytes(),
                "ARIVPN-AUTO-1\nACCOUNT\n".concat(BINDING).concat("\nde-one\n8\n10000").getBytes())) {
            try { VpnAutoConnectPlan.decode(invalid); throw new AssertionError("Invalid plan accepted"); } catch (IOException expected) { checks++; }
        }
        Harness defaults = new Harness(); defaults.model.resume(); defaults.pump();
        check(defaults.connects == 0 && !defaults.model.enabled(), "Boot without explicit desired plan cannot connect");
        Harness setup = new Harness(); setup.arm();
        check(setup.connects == 1 && setup.vault.writes == 2, "Arming and first attempt are durable before connection");
        setup.state = VpnAutoConnect.State.CONNECTED; setup.model.wake(); setup.pump();
        check(VpnAutoConnectPlan.decode(setup.vault.record).failures == 0, "Successful native start resets retry budget");
        Harness restarted = new Harness(setup.vault);
        check(restarted.connects == 0 && restarted.model.enabled(), "Restore alone never connects without coordinator resume");
        restarted.model.resume(); restarted.pump();
        check(restarted.connects == 1, "System coordinator can restore exact configured source");
        restarted.model.stop(null); restarted.pump();
        check(!VpnAutoConnectPlan.decode(restarted.vault.record).enabled() && restarted.stops == 1, "Stop checkpoints OFF before native stop");
        Harness afterStop = new Harness(restarted.vault); afterStop.model.resume(); afterStop.pump();
        check(afterStop.connects == 0, "A stopped plan stays off after process death");
        Harness late = new Harness();
        late.model.arm(VpnAutoConnectPlan.arm(VpnAutoConnectPlan.Kind.WIREGUARD, BINDING, ""));
        late.worker.one(); // Persist arm, withhold UI callback.
        late.model.stop(null); late.pump();
        check(late.connects == 0 && !VpnAutoConnectPlan.decode(late.vault.record).enabled(), "Stop supersedes late arming callback");
        Harness pending = new Harness();
        pending.model.arm(VpnAutoConnectPlan.arm(VpnAutoConnectPlan.Kind.WIREGUARD, BINDING, ""));
        pending.model.pause(); pending.pump();
        check(pending.connects == 0 && pending.model.enabled(), "Coordinator destruction suppresses queued actions without losing persisted intent");
        Harness offline = new Harness(); offline.state = VpnAutoConnect.State.OFFLINE; offline.arm(); offline.advance(500);
        check(offline.connects == 0 && offline.vault.writes == 1, "Offline waiting does not flood network or storage");
        offline.state = VpnAutoConnect.State.READY; offline.model.wake(); offline.pump();
        check(offline.connects == 1, "Network recovery resumes a requested plan");
        Harness retry = new Harness(); retry.immediateFailure = true; retry.arm();
        for (long delay : new long[]{5, 10, 20, 40, 80, 160, 300, 300}) {
            VpnAutoConnectPlan plan = VpnAutoConnectPlan.decode(retry.vault.record);
            check(plan.retryAt - retry.ui.now == delay, "Bounded persisted exponential retry");
            int before = retry.connects; retry.advance(delay - 1);
            check(retry.connects == before, "Cannot retry before persisted deadline");
            retry.advance(1);
        }
        Harness backoffRestart = new Harness(retry.vault); backoffRestart.ui.now = retry.ui.now;
        backoffRestart.model.resume(); backoffRestart.pump();
        check(backoffRestart.connects == 0, "Process restart cannot erase retry backoff");
        Harness refresh = new Harness(); refresh.state = VpnAutoConnect.State.NEED_REFRESH; refresh.arm();
        check(refresh.refreshes == 1 && refresh.connects == 0, "Managed sources refresh before a tunnel is allowed");
        refresh.state = VpnAutoConnect.State.READY; refresh.advance(5);
        check(refresh.connects == 1, "Fresh approved source can connect after checkpointed refresh");
        Harness expiry = new Harness(); expiry.arm(); expiry.state = VpnAutoConnect.State.EXPIRED; expiry.model.wake(); expiry.pump();
        check(!expiry.model.enabled() && expiry.stops > 0 && expiry.model.message.contains("истёк"), "Expiry disables desired state and tunnel");
        Harness changed = new Harness(); changed.arm(); changed.state = VpnAutoConnect.State.INVALID; changed.model.wake(); changed.pump();
        check(!changed.model.enabled() && changed.connects == 1, "Changed account/profile binding cannot be reused");
        Harness failed = new Harness(); failed.vault.failed = true; failed.arm();
        check(failed.connects == 0 && failed.model.unreadable, "Failed checkpoint cannot trigger a tunnel");
        failed.model.resume(); failed.pump(); check(failed.connects == 0, "Resume cannot bypass failed persistence");
        Vault corrupt = new Vault(); corrupt.record = new byte[]{1, 2, 3};
        Harness malformed = new Harness(corrupt); malformed.model.resume(); malformed.pump();
        check(malformed.model.unreadable && malformed.connects == 0, "Unreadable desired state fails closed");
        malformed.model.stop(null); malformed.pump();
        check(!malformed.model.unreadable && !malformed.model.enabled(), "Explicit durable OFF repairs an unreadable record");
        Harness timeout = new Harness(); timeout.arm(); timeout.advance(1); timeout.advance(45);
        check(timeout.stops == 1 && VpnAutoConnectPlan.decode(timeout.vault.record).failures >= 2, "Native startup deadline closes stalled attempt with backoff");
        Harness clockChange = new Harness(); clockChange.arm(); clockChange.advance(1);
        clockChange.ui.now -= 3600;
        clockChange.ui.later.clear(); clockChange.model.wake(); clockChange.pump();
        clockChange.advance(45);
        check(clockChange.stops == 1, "Changing wall clock cannot extend the monotonic native startup deadline");
        Harness migration = new Harness(); migration.arm(); migration.state = VpnAutoConnect.State.CONNECTED; migration.model.wake(); migration.pump();
        migration.model.networkChanged(); migration.pump();
        check(migration.stops == 1 && migration.connects == 1, "Network change persists backoff before disconnect");
        migration.advance(5); check(migration.connects == 2, "Network change reconnects only after bounded pause");
        Harness logout = new Harness(); logout.arm(); final boolean[] closed = {false};
        logout.model.stop(() -> {
            try { check(!VpnAutoConnectPlan.decode(logout.vault.record).enabled(), "Logout continuation runs only after OFF persistence"); }
            catch (IOException e) { throw new AssertionError(e); }
            closed[0] = true;
        });
        logout.pump(); check(closed[0], "Logout continuation executed");
        Harness repeatedStop = new Harness(); repeatedStop.arm(); final int[] repeatedCloses = {0};
        repeatedStop.model.stop(() -> repeatedCloses[0]++);
        repeatedStop.model.stop(null); repeatedStop.pump();
        check(repeatedCloses[0] == 1 && !repeatedStop.model.enabled(), "Plain notification STOP cannot drop pending logout continuation");
        Harness duplicateLogout = new Harness(); duplicateLogout.arm(); final int[] duplicateCloses = {0};
        duplicateLogout.model.stop(() -> duplicateCloses[0]++);
        duplicateLogout.model.stop(() -> duplicateCloses[0]++); duplicateLogout.pump();
        check(duplicateCloses[0] == 1, "Repeated account logout actions coalesce until durable OFF");
        Harness failedLogout = new Harness(); failedLogout.arm(); final int[] failedCloses = {0};
        failedLogout.vault.failed = true;
        failedLogout.model.stop(() -> failedCloses[0]++); failedLogout.model.stop(null); failedLogout.pump();
        check(failedCloses[0] == 0, "Failed OFF persistence cannot acknowledge logout continuation");
        failedLogout.vault.failed = false; failedLogout.model.stop(null); failedLogout.pump();
        check(failedCloses[0] == 1, "Successful explicit OFF retry retains pending logout exactly once");
        Vault unknown = new Vault(); unknown.record = VpnAutoConnectPlan.arm(VpnAutoConnectPlan.Kind.ACCOUNT, BINDING, "de-one").encode();
        Harness earlyLogout = new Harness(unknown, false); final int[] earlyCloses = {0};
        earlyLogout.model.stop(() -> earlyCloses[0]++); earlyLogout.pump();
        check(earlyCloses[0] == 1 && earlyLogout.connects == 0 && !VpnAutoConnectPlan.decode(unknown.record).enabled(),
                "Logout during initial protected-state load commits OFF before its continuation");
        System.out.println("AriVPN gated auto-connect: " + checks + " deterministic JVM checks passed; Android boot, FGS and lockdown remain unverified.");
    }
}
