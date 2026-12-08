package app.arigram.vpn;

import java.util.Arrays;
import java.util.concurrent.Executor;

/** Serial desired-state controller. Android adapter is gated pending native acceptance. */
final class VpnAutoConnect {
    interface Dispatch {
        void post(Runnable action);
        void later(Runnable action, long millis);
        void remove(Runnable action);
        long seconds();
        long elapsedSeconds();
    }
    interface Store { byte[] load() throws Exception; void save(byte[] record) throws Exception; }
    enum State { WAIT, INVALID, EXPIRED, NEED_REFRESH, READY, CONNECTING, CONNECTED, OFFLINE }
    interface Tunnel {
        State state(VpnAutoConnectPlan plan);
        void refresh(VpnAutoConnectPlan plan);
        void connect(VpnAutoConnectPlan plan);
        void disconnect();
    }
    private final Dispatch ui;
    private final Executor worker;
    private final Store store;
    private final Tunnel tunnel;
    private final Runnable changed, tick = this::step;
    private VpnAutoConnectPlan plan = VpnAutoConnectPlan.off();
    private long generation, connectingSince = -1;
    private boolean requested, loading = true, writing;
    private Runnable pendingStopContinuation;
    private String pendingStopMessage;
    boolean unreadable;
    String message;

    VpnAutoConnect(Dispatch ui, Executor worker, Store store, Tunnel tunnel, Runnable changed) {
        this.ui = ui; this.worker = worker; this.store = store; this.tunnel = tunnel; this.changed = changed;
        worker.execute(() -> {
            byte[] record = null;
            try {
                record = store.load();
                VpnAutoConnectPlan restored = record == null ? VpnAutoConnectPlan.off() : VpnAutoConnectPlan.decode(record);
                ui.post(() -> { if (generation == 0) plan = restored; loading = false; changed.run(); wake(); });
            } catch (Exception e) {
                ui.post(() -> { loading = false; if (generation == 0) { unreadable = true; message = "Журнал автоподключения недоступен. Автоматический запуск заблокирован."; } changed.run(); });
            } finally { if (record != null) Arrays.fill(record, (byte) 0); }
        });
    }
    boolean enabled() { return plan.enabled(); }
    VpnAutoConnectPlan.Kind kind() { return plan.kind; }
    boolean busy() { return loading || writing; }
    void resume() { requested = true; wake(); }
    void pause() { requested = false; ui.remove(tick); }
    void wake() { ui.remove(tick); if (requested && !loading && !writing && !unreadable) ui.post(tick); }

    void arm(VpnAutoConnectPlan next) {
        if (loading || writing || pendingStopContinuation != null || pendingStopMessage != null || next == null || !next.enabled()) return;
        requested = true;
        write(next, () -> { message = "Автоподключение настроено. Системный lockdown включается отдельно в Android."; wake(); });
    }

    void stop(Runnable afterDurableStop) {
        // All UI and notification STOP commands refer to the same current connection.
        // Coalesce the pending account-close action instead of losing it when a later
        // plain STOP supersedes the write callback. Do not execute it after failed IO.
        if (pendingStopContinuation == null && afterDurableStop != null) pendingStopContinuation = afterDurableStop;
        requested = false;
        ui.remove(tick);
        write(VpnAutoConnectPlan.off(), () -> {
            tunnel.disconnect();
            message = pendingStopMessage == null ? "Автоподключение отключено; сохранённое состояние не восстановит туннель." : pendingStopMessage;
            pendingStopMessage = null;
            Runnable continuation = pendingStopContinuation;
            pendingStopContinuation = null;
            if (continuation != null) continuation.run();
        });
    }

    void networkChanged() {
        if (!requested || busy() || !enabled() || unreadable) return;
        write(plan.beforeAttempt(ui.seconds()), () -> {
            tunnel.disconnect();
            message = "Основная сеть изменилась. Переподключение после паузы.";
            later();
        });
    }

    private void write(VpnAutoConnectPlan next, Runnable applied) {
        long operation = ++generation;
        writing = true;
        changed.run();
        worker.execute(() -> {
            try {
                store.save(next.encode());
                ui.post(() -> {
                    if (generation != operation) return;
                    plan = next; writing = false; unreadable = false;
                    applied.run(); changed.run();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (generation != operation) return;
                    writing = false; requested = false; unreadable = true;
                    message = "Не удалось сохранить состояние автоподключения. Изменение не подтверждено; проверь системные настройки VPN.";
                    changed.run();
                });
            }
        });
    }

    private void later() { ui.remove(tick); if (requested) ui.later(tick, 1000); }

    private void step() {
        if (!requested || busy() || unreadable || !enabled()) return;
        State state = tunnel.state(plan);
        if (state == State.INVALID || state == State.EXPIRED) {
            tunnel.disconnect();
            pendingStopMessage = state == State.EXPIRED ? "Доступ истёк. Автоподключение отключено." : "Источник доступа изменён или отозван. Выбери его заново.";
            stop(null);
            return;
        }
        long now = ui.seconds();
        if (state == State.CONNECTED) {
            connectingSince = -1;
            if (plan.failures > 0) write(plan.success(), this::later); else later();
            return;
        }
        if (state == State.CONNECTING) {
            long elapsed = ui.elapsedSeconds();
            if (connectingSince < 0) connectingSince = elapsed;
            if (elapsed - connectingSince >= 45) {
                connectingSince = -1;
                write(plan.beforeAttempt(now), () -> { tunnel.disconnect(); later(); });
            } else later();
            return;
        }
        connectingSince = -1;
        if (state == State.WAIT || state == State.OFFLINE || !plan.ready(now)) { later(); return; }
        // Checkpoint the retry deadline before issuing any new network/tunnel action.
        write(plan.beforeAttempt(now), () -> {
            if (!requested) return;
            if (state == State.NEED_REFRESH) tunnel.refresh(plan);
            else tunnel.connect(plan);
            later();
        });
    }
}
