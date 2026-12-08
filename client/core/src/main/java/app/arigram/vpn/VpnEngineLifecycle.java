package app.arigram.vpn;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Deadlines run independently of both the native worker and Android's main looper. */
public final class VpnEngineLifecycle implements AutoCloseable {
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "arivpn-engine-deadline"); thread.setDaemon(true); return thread;
    });
    private final Runnable terminate;
    private final long startMillis, stopMillis;
    private ScheduledFuture<?> startDeadline;
    private boolean attempted, succeeded, stopping;

    public VpnEngineLifecycle(Runnable terminate, long startMillis, long stopMillis) {
        if (startMillis <= 0 || stopMillis <= 0) throw new IllegalArgumentException("invalid_deadline");
        this.terminate = terminate; this.startMillis = startMillis; this.stopMillis = stopMillis;
    }

    public synchronized void beginStart() {
        if (startDeadline != null) throw new IllegalStateException("already_started");
        startDeadline = deadlines.schedule(terminate, startMillis, TimeUnit.MILLISECONDS);
    }

    public synchronized void nativeAttempted() { attempted = true; }

    public synchronized void nativeSucceeded() {
        succeeded = true;
        if (startDeadline != null) startDeadline.cancel(false);
    }

    public synchronized void beginStop() {
        if (stopping) return;
        stopping = true;
        deadlines.schedule(terminate, stopMillis, TimeUnit.MILLISECONDS);
    }

    public synchronized boolean mayCloseOriginalFd() { return !attempted || succeeded; }

    public void expireAfter(long millis, Runnable requestStop) {
        deadlines.schedule(() -> {
            // Schedule hard teardown before dispatching to a potentially busy Android looper.
            beginStop();
            requestStop.run();
        }, Math.max(0, millis), TimeUnit.MILLISECONDS);
    }

    public void cleanupFinished() { deadlines.schedule(terminate, 100, TimeUnit.MILLISECONDS); }
    @Override public void close() { deadlines.shutdownNow(); }
}
