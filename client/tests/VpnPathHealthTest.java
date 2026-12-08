package app.arigram.vpn;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class VpnPathHealthTest {
    static int checks;
    static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); checks++; }
    static final class Clock implements VpnPathHealth.Dispatch {
        static final class Job { final Runnable action; final long at; Job(Runnable a, long at) { action = a; this.at = at; } }
        long now;
        final List<Job> jobs = new ArrayList<>();
        public void post(Runnable action) { later(action, 0); }
        public void later(Runnable action, long millis) { jobs.add(new Job(action, now + millis)); }
        public void remove(Runnable action) { jobs.removeIf(job -> job.action == action); }
        public long elapsedMillis() { return now; }
        public long wallMillis() { return 1_800_000_000_000L + now; }
        void advance(long millis) {
            long end = now + millis; int limit = 10_000;
            while (true) {
                Job next = jobs.stream().filter(job -> job.at <= end).min(Comparator.comparingLong(job -> job.at)).orElse(null);
                if (next == null) break;
                if (--limit == 0) throw new AssertionError("unbounded scheduler");
                jobs.remove(next); now = next.at; next.action.run();
            }
            now = end;
        }
    }
    static final class Probe implements VpnPathHealth.Probe {
        final List<VpnPathHealth.Result> callbacks = new ArrayList<>();
        int cancelled;
        public VpnPathHealth.Cancel start(VpnPathHealth.Result result) { callbacks.add(result); return () -> cancelled++; }
    }
    public static void main(String[] args) {
        Clock clock = new Clock(); Probe probe = new Probe();
        VpnPathHealth health = new VpnPathHealth(clock, probe, () -> { });
        health.start(); clock.advance(1999); check(probe.callbacks.isEmpty(), "wait for VPN Network");
        clock.advance(1); check(health.state == VpnPathHealth.State.CHECKING, "begin actual probe");
        clock.advance(245); probe.callbacks.get(0).finish(true); clock.advance(0);
        check(health.state == VpnPathHealth.State.VERIFIED && health.latencyMillis == 245, "measured elapsed latency");
        clock.advance(29_999); check(probe.callbacks.size() == 1, "no overlapping/early probe");
        clock.advance(1); check(health.state == VpnPathHealth.State.CHECKING && health.latencyMillis == -1, "new probe clears ready");
        probe.callbacks.get(1).finish(false); clock.advance(0);
        check(health.state == VpnPathHealth.State.DEGRADED && health.failures == 1, "failure clears verified");
        clock.advance(30_000 + 12_000); check(health.state == VpnPathHealth.State.DEGRADED && health.failures == 2, "absolute deadline");
        int cancelled = probe.cancelled; probe.callbacks.get(2).finish(true); clock.advance(0);
        check(health.state == VpnPathHealth.State.DEGRADED && probe.cancelled == cancelled, "late timeout callback ignored");
        clock.advance(30_000); health.stop(); probe.callbacks.get(3).finish(true); clock.advance(100_000);
        check(health.state == VpnPathHealth.State.STOPPED && probe.callbacks.size() == 4 && clock.jobs.isEmpty(), "OFF dominates outstanding/queued probes");
        health.start(); clock.advance(2_000); VpnPathHealth.Result old = probe.callbacks.get(4);
        health.start(); clock.advance(2_000); old.finish(true); clock.advance(0);
        check(health.state == VpnPathHealth.State.CHECKING, "previous session result rejected");
        probe.callbacks.get(5).finish(true); clock.advance(0);
        check(health.state == VpnPathHealth.State.VERIFIED && health.failures == 0, "fresh result can recover verification");
        health.stop();
        VpnPathHealth[] self = new VpnPathHealth[1];
        self[0] = new VpnPathHealth(clock, probe, () -> { if (self[0].state == VpnPathHealth.State.CHECKING) self[0].stop(); });
        self[0].start(); clock.advance(2_000);
        check(probe.callbacks.size() == 6 && clock.jobs.isEmpty(), "reentrant STOP before starting IO");
        VpnPathHealth rejected = new VpnPathHealth(clock, callback -> { throw new java.util.concurrent.RejectedExecutionException(); }, () -> { });
        rejected.start(); clock.advance(2_000);
        check(rejected.state == VpnPathHealth.State.DEGRADED && rejected.latencyMillis < 0, "bounded executor rejection is unverified");
        rejected.stop();
        System.out.println("AriVPN path health: " + checks + " deterministic scheduling/deadline/OFF checks passed.");
    }
}
