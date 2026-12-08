package app.arigram.vpn;

/** Serial, bounded data-path checks. A running interface is never a successful check. */
final class VpnPathHealth {
    static final long INTERVAL_MS = 30_000, DEADLINE_MS = 12_000;
    enum State { STOPPED, WAITING, CHECKING, VERIFIED, DEGRADED }
    interface Dispatch {
        void post(Runnable action);
        void later(Runnable action, long millis);
        void remove(Runnable action);
        long elapsedMillis();
        long wallMillis();
    }
    interface Cancel { void cancel(); }
    interface Result { void finish(boolean success); }
    interface Probe { Cancel start(Result result) throws Exception; }
    private final Dispatch ui;
    private final Probe probe;
    private final Runnable changed, tick = this::check;
    private Runnable deadline;
    private Cancel operation;
    private long generation, started;
    private boolean running, pending;
    State state = State.STOPPED;
    long latencyMillis = -1, checkedAtMillis;
    int failures;

    VpnPathHealth(Dispatch ui, Probe probe, Runnable changed) {
        this.ui = ui; this.probe = probe; this.changed = changed;
    }
    void start() {
        stop(); running = true; state = State.WAITING; long request = generation; changed.run();
        if (running && generation == request) ui.later(tick, 2_000);
    }
    void stop() {
        running = false; pending = false; generation++;
        ui.remove(tick);
        if (deadline != null) ui.remove(deadline);
        deadline = null;
        cancel(); state = State.STOPPED; latencyMillis = -1; checkedAtMillis = 0; failures = 0;
    }
    private void cancel() {
        Cancel active = operation; operation = null;
        if (active != null) active.cancel();
    }
    private void check() {
        if (!running || pending) return;
        pending = true; long request = ++generation; started = ui.elapsedMillis();
        state = State.CHECKING; latencyMillis = -1; changed.run();
        if (!running || !pending || generation != request) return;
        deadline = () -> complete(request, false);
        ui.later(deadline, DEADLINE_MS);
        try {
            Cancel active = probe.start(success -> ui.post(() -> complete(request, success)));
            if (running && pending && generation == request) operation = active;
            else if (active != null) active.cancel();
        } catch (Exception e) { complete(request, false); }
    }
    private void complete(long request, boolean success) {
        if (!running || !pending || request != generation) return;
        pending = false;
        if (deadline != null) ui.remove(deadline);
        deadline = null; cancel();
        long elapsed = Math.max(0, ui.elapsedMillis() - started);
        success = success && elapsed < DEADLINE_MS;
        state = success ? State.VERIFIED : State.DEGRADED;
        latencyMillis = success ? elapsed : -1;
        checkedAtMillis = ui.wallMillis();
        failures = success ? 0 : Math.min(1_000, failures + 1);
        changed.run();
        if (running && generation == request) ui.later(tick, INTERVAL_MS);
    }
}
