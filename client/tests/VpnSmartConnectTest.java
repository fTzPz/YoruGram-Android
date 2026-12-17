package app.arigram.vpn;

import java.util.List;

public final class VpnSmartConnectTest {
    static int checks;
    static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); checks++; }
    static final class Tunnel implements VpnSmartConnect.Tunnel {
        VpnSmartConnect.Snapshot s = new VpnSmartConnect.Snapshot();
        int switches, starts;
        String started;
        Tunnel() { s.binding = "account-one"; s.nodes = List.of("a", "b", "c", "d", "e"); s.node = "a"; s.valid = true; s.lockdown = true; s.link = VpnSmartConnect.Link.HEALTHY; }
        public VpnSmartConnect.Snapshot snapshot() { return s; }
        public void switchUnderLockdown() { switches++; s.link = VpnSmartConnect.Link.WAIT; }
        public void connectUnderLockdown(String node) { starts++; started = node; s.node = node; s.link = VpnSmartConnect.Link.WAIT; }
        void fail() { s.link = VpnSmartConnect.Link.DEGRADED; s.failures = 2; }
    }
    public static void main(String[] args) {
        VpnPathHealthTest.Clock clock = new VpnPathHealthTest.Clock(); Tunnel tunnel = new Tunnel();
        VpnSmartConnect smart = new VpnSmartConnect(clock, tunnel, () -> { });
        tunnel.s.lockdown = false; check(!smart.arm(), "no failover without system lockdown"); tunnel.s.lockdown = true;
        tunnel.s.node = "b"; tunnel.s.latency = 80; tunnel.s.checkedAt = 1; smart.observe();
        tunnel.s.node = "c"; tunnel.s.latency = 30; tunnel.s.checkedAt = 2; smart.observe();
        tunnel.s.node = "a"; check(smart.arm(), "explicit current subscribed tunnel arms");
        tunnel.s.failures = 1; tunnel.s.link = VpnSmartConnect.Link.DEGRADED; clock.advance(100);
        check(tunnel.switches == 0, "single failure does not flap");
        tunnel.fail(); clock.advance(1000); check(tunnel.switches == 1 && tunnel.starts == 0, "stop acknowledged before candidate");
        tunnel.s.link = VpnSmartConnect.Link.IDLE; clock.advance(4_000); check(tunnel.starts == 0, "first backoff enforced");
        clock.advance(1000); check(tunnel.starts == 1 && tunnel.started.equals("c"), "fresh measured HTTPS latency wins");
        tunnel.s.link = VpnSmartConnect.Link.HEALTHY; clock.advance(1000); check(smart.enabled() && smart.attempts == 1, "success retains finite budget consumption");
        tunnel.fail(); clock.advance(1000); tunnel.s.link = VpnSmartConnect.Link.IDLE; clock.advance(10_000);
        check(tunnel.starts == 2 && tunnel.started.equals("b"), "second measured candidate and 10s backoff");
        tunnel.s.link = VpnSmartConnect.Link.FAILED; clock.advance(1000); clock.advance(20_000);
        check(tunnel.starts == 3 && tunnel.started.equals("d"), "unknown candidate never receives invented metric");
        tunnel.s.link = VpnSmartConnect.Link.FAILED; clock.advance(1000);
        check(!smart.enabled() && tunnel.starts == 3, "finite budget across repeated failures");
        check(smart.measuredMillis("e") == -1, "unknown latency explicit");
        clock.advance(VpnSmartConnect.METRIC_AGE_MS); check(smart.measuredMillis("b") == -1, "stale metric expires");
        tunnel.s.node = "b"; tunnel.s.link = VpnSmartConnect.Link.HEALTHY; tunnel.s.latency = 45; tunnel.s.checkedAt = 1;
        smart.observe(); check(smart.measuredMillis("b") == 45, "wall clock rollback does not reject a fresh observed result");
        tunnel.fail(); smart.observe(); check(smart.measuredMillis("b") == -1, "failed check invalidates past successful ranking");
        tunnel.s.binding = "different-account"; smart.observe();
        check(smart.measuredMillis("c") == -1, "metrics do not cross account boundaries");
        for (String reason : List.of("off", "logout", "revoke", "identity", "lockdown", "removed")) {
            Tunnel current = new Tunnel(); VpnSmartConnect model = new VpnSmartConnect(clock, current, () -> { });
            check(model.arm(), "arm cancellation case"); current.fail(); clock.advance(100); current.s.link = VpnSmartConnect.Link.IDLE;
            switch (reason) {
                case "off": model.stop(); break;
                case "logout": current.s.userStop = true; break;
                case "revoke": current.s.valid = false; break;
                case "identity": current.s.binding = "other-account"; break;
                case "lockdown": current.s.lockdown = false; break;
                case "removed": current.s.nodes = List.of("a"); break;
            }
            clock.advance(25_000); check(!model.enabled() && current.starts == 0, reason + " dominates pending retry");
        }
        Tunnel stalled = new Tunnel(); VpnSmartConnect model = new VpnSmartConnect(clock, stalled, () -> { });
        model.arm(); stalled.fail(); clock.advance(16_000);
        check(!model.enabled() && stalled.starts == 0, "no replacement before native stop acknowledgement");
        Tunnel startup = new Tunnel(); model = new VpnSmartConnect(clock, startup, () -> { });
        model.arm(); startup.fail(); clock.advance(100); startup.s.link = VpnSmartConnect.Link.IDLE; clock.advance(51_000);
        check(!model.enabled() && startup.starts == 1, "start timeout does not produce concurrent native starts");
        for (String change : List.of("busy","different","degraded","unbound")) {
            Tunnel t = new Tunnel();
            VpnSmartConnect m = new VpnSmartConnect(clock, t, () -> {});
            if (change.equals("unbound")) {
                t.s.binding = "";
                check(!m.arm(), "reject missing subscription identity");
                continue;
            }
            check(m.arm() && !m.arm(), "cannot reset attempt budget by rearming");
            t.fail(); clock.advance(100); t.s.link = VpnSmartConnect.Link.IDLE; clock.advance(1_000);
            if (change.equals("busy")) {
                t.s.link = VpnSmartConnect.Link.WAIT;
                clock.advance(8_000);
                check(!m.enabled() && t.starts==0, "another startup during backoff aborts retries");
            } else {
                clock.advance(4_000);
                if (change.equals("different")) {
                    t.s.node = "e"; t.s.link = VpnSmartConnect.Link.HEALTHY;
                } else {
                    t.s.link = VpnSmartConnect.Link.DEGRADED; t.s.failures = 1;
                }
                clock.advance(50_000);
                check(!m.enabled() && t.starts==1 && t.switches==1, "no takeover or unbounded wait");
            }
        }
        System.out.println("AriVPN Smart Connect: " + checks + " finite-budget/measurement/access/lockdown race checks passed.");
    }
}
