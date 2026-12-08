package app.arigram.vpn;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Main-process state for browser-approved access. The bearer never reaches the tunnel service. */
final class NativeVpnAccount {
    interface Dispatch {
        void post(Runnable task);
        void postDelayed(Runnable task, long delay);
        void removeCallbacks(Runnable task);
        long elapsedRealtime();
    }
    interface Credentials {
        byte[] load() throws Exception;
        void save(byte[] payload) throws Exception;
        void remove() throws Exception;
    }
    interface Clients { VpnPairingClient open(String origin) throws IOException; }

    private final Dispatch ui;
    private final Executor worker;
    private final Credentials store;
    private final Clients clients;
    private final Runnable changed, stopTunnel;
    private final Runnable pollTask = this::poll;
    private final Runnable refreshTask = this::refresh;
    private VpnPairingClient client;
    private VpnPairingClient.Access access;
    private Attempt attempt;
    private static final class Attempt {
        volatile boolean cancelled;
        boolean expired;
        VpnPairingClient client;
        VpnPairingClient.Pairing request;
        boolean storageAttempted;
    }
    VpnPairingClient.Pairing pairing;
    private long deadline, nextStart, nextRefresh;
    private String selectedId;
    VpnSubscription catalog;
    boolean busy = true;
    boolean unreadable;
    private boolean ready;
    String message;

    NativeVpnAccount(Context context, Runnable changed, Runnable stopTunnel) {
        this(androidDispatch(), Executors.newSingleThreadExecutor(), androidCredentials(context),
                VpnPairingClient::new, changed, stopTunnel);
    }

    NativeVpnAccount(Dispatch ui, Executor worker, Credentials store, Clients clients,
            Runnable changed, Runnable stopTunnel) {
        this.ui = ui;
        this.worker = worker;
        this.store = store;
        this.clients = clients;
        this.changed = changed;
        this.stopTunnel = stopTunnel;
        worker.execute(this::restore);
    }

    private static Dispatch androidDispatch() {
        Handler handler = new Handler(Looper.getMainLooper());
        return new Dispatch() {
            public void post(Runnable task) { handler.post(task); }
            public void postDelayed(Runnable task, long delay) { handler.postDelayed(task, delay); }
            public void removeCallbacks(Runnable task) { handler.removeCallbacks(task); }
            public long elapsedRealtime() { return SystemClock.elapsedRealtime(); }
        };
    }

    private static Credentials androidCredentials(Context context) {
        VpnSubscriptionStore storage = VpnSubscriptionStore.nativeAccess(context);
        return new Credentials() {
            public byte[] load() throws Exception { return storage.loadPayload(); }
            public void save(byte[] payload) throws Exception { storage.savePayload(payload); }
            public void remove() throws Exception { storage.remove(); }
        };
    }

    private void restore() {
        byte[] payload = null;
        try {
            payload = store.load();
            VpnPairingClient.Access saved = payload == null ? null : VpnPairingClient.Access.decode(payload);
            VpnPairingClient restored = saved == null ? null : clients.open(saved.origin);
            ui.post(() -> {
                client = restored;
                access = saved;
                busy = false;
                changed.run();
                if (saved != null) refresh();
            });
        } catch (Exception e) {
            ui.post(() -> {
                unreadable = true;
                busy = false;
                message = "Не удалось открыть сохранённый вход. Удали запись или отзови устройство в кабинете.";
                changed.run();
            });
        } finally {
            if (payload != null) Arrays.fill(payload, (byte) 0);
        }
    }

    boolean signingIn() { return attempt != null; }
    boolean cancelling() { return attempt != null && attempt.cancelled; }

    String signedInOrigin() { return access == null ? null : access.origin; }
    String accountOrigin() { return client == null ? null : client.origin; }
    VpnSubscription.Node selected() { return catalog == null ? null : catalog.find(selectedId); }
    boolean canConnect() { return !busy && ready && catalog != null && !catalog.isExpired(System.currentTimeMillis() / 1000); }

    void select(String id) {
        if (catalog != null && catalog.find(id) != null) {
            selectedId = id;
            changed.run();
        }
    }

    void start(String origin) {
        if (busy || attempt != null || access != null || unreadable) return;
        long start = ui.elapsedRealtime();
        if (start < nextStart) return;
        Attempt pending = new Attempt();
        attempt = pending;
        busy = true;
        message = "Запрашиваем код входа…";
        changed.run();
        worker.execute(() -> {
            if (pending.cancelled) { discard(pending, false); return; }
            try {
                pending.client = clients.open(origin);
                pending.request = pending.client.start("AriVPN Android");
                ui.post(() -> {
                    if (attempt != pending) return;
                    client = pending.client;
                    if (pending.cancelled) { cancelRemote(pending); return; }
                    pairing = pending.request;
                    deadline = start + pairing.expiresIn * 1000L;
                    busy = false;
                    message = "Подтверди код в кабинете в течение пяти минут.";
                    changed.run();
                    pollAfter(pairing.interval);
                });
            } catch (VpnPairingClient.Failure e) {
                ui.post(() -> {
                    if (attempt != pending) return;
                    attempt = null;
                    if (pending.cancelled) finish("Вход отменён.");
                    else if (e.status == 429) {
                        nextStart = ui.elapsedRealtime() + Math.max(e.retryAfter, 3) * 1000L;
                        finish("Слишком много попыток. Повтори вход после паузы.");
                    } else finish("Сервер не выдал код входа. Проверь доступность кабинета.");
                });
            } catch (IOException e) {
                ui.post(() -> {
                    if (attempt != pending) return;
                    attempt = null;
                    finish(pending.cancelled ? "Вход отменён." : "Не удалось получить код. Проверь адрес и подключение.");
                });
            }
        });
    }

    void cancel() {
        Attempt pending = attempt;
        if (pending == null || pending.cancelled) return;
        pending.cancelled = true;
        ui.removeCallbacks(pollTask);
        pairing = null;
        message = "Отменяем вход и проверяем отзыв на сервере…";
        // If a request is running, its callback performs cleanup on the same serial worker.
        // Do not admit a replacement attempt until a possible protected write is removed.
        if (!busy) cancelRemote(pending);
        else changed.run();
    }

    private void cancelRemote(Attempt pending) {
        busy = true;
        changed.run();
        worker.execute(() -> discard(pending, false));
    }

    /** Serial worker only. Cancellation by proof also closes a grant whose exchange reply was lost. */
    private void discard(Attempt pending, boolean storageFailed) {
        boolean localRemoved = true;
        if (pending.storageAttempted) {
            try { store.remove(); } catch (Exception e) { localRemoved = false; }
        }
        boolean remoteCancelled = true;
        if (pending.request != null) {
            try { pending.client.cancel(pending.request); }
            catch (IOException e) { remoteCancelled = false; }
        }
        boolean removed = localRemoved, confirmed = remoteCancelled;
        ui.post(() -> {
            if (attempt != pending) return;
            attempt = null;
            pairing = null;
            unreadable = !removed;
            if (!removed) finish("Не удалось удалить запись незавершённого входа. Повтори очистку и проверь профиль в кабинете.");
            else if (!confirmed) finish(storageFailed
                    ? "Не удалось сохранить вход. Проверь и отзови профиль в кабинете."
                    : "Вход отменён на устройстве. Серверный отзыв не подтверждён: проверь и отзови профиль в кабинете.");
            else if (storageFailed) finish("Не удалось сохранить вход. Серверная привязка отменена.");
            else if (pending.expired) finish("Код истёк. Серверная привязка закрыта. Запроси новый код входа.");
            else finish(pending.request == null ? "Вход отменён." : "Вход отменён. Серверная привязка закрыта.");
        });
    }

    private void pollAfter(int seconds) {
        long remaining = deadline - ui.elapsedRealtime();
        ui.postDelayed(pollTask, Math.max(0, Math.min(remaining, seconds * 1000L)));
    }

    private void poll() {
        Attempt pending = attempt;
        if (busy || pending == null || pending.cancelled || pairing == null) return;
        if (ui.elapsedRealtime() >= deadline) {
            pending.cancelled = true;
            pending.expired = true;
            pairing = null;
            message = "Код истёк. Проверяем закрытие незавершённой привязки…";
            cancelRemote(pending);
            return;
        }
        busy = true;
        worker.execute(() -> {
            if (pending.cancelled) { discard(pending, false); return; }
            VpnPairingClient.Access registered;
            try {
                registered = pending.client.exchange(pending.request);
            } catch (VpnPairingClient.Failure e) {
                ui.post(() -> {
                    if (attempt != pending) return;
                    if (pending.cancelled) { cancelRemote(pending); return; }
                    if (e.status == 404) {
                        pairing = null;
                        attempt = null;
                        finish("Код истёк, отозван или уже использован. Запроси новый код.");
                    } else {
                        if (e.status == 202) finish("Ждём подтверждения в кабинете.");
                        else if (e.status == 409) finish("Достигнут лимит профилей. Отзови старый профиль в кабинете.");
                        else finish("Вход временно недоступен. Повторяем проверку.");
                        int delay = e.status == 202 ? pending.request.interval : Math.max(10, pending.request.interval);
                        pollAfter(Math.max(delay, e.retryAfter));
                    }
                });
                return;
            } catch (IOException e) {
                ui.post(() -> {
                    if (attempt != pending) return;
                    if (pending.cancelled) { cancelRemote(pending); return; }
                    finish("Нет связи с кабинетом. Повторяем проверку.");
                    pollAfter(Math.max(10, pending.request.interval));
                });
                return;
            }
            if (pending.cancelled) { discard(pending, false); return; }
            try {
                pending.storageAttempted = true;
                store.save(registered.encode());
                ui.post(() -> {
                    if (attempt != pending) return;
                    if (pending.cancelled) { cancelRemote(pending); return; }
                    pairing = null;
                    attempt = null;
                    access = registered;
                    busy = false;
                    refresh();
                });
            } catch (Exception e) {
                discard(pending, true);
            }
        });
    }

    void refresh() {
        if (busy || access == null) return;
        long remaining = nextRefresh - ui.elapsedRealtime();
        if (remaining > 0) {
            ui.removeCallbacks(refreshTask);
            ui.postDelayed(refreshTask, remaining);
            return;
        }
        ui.removeCallbacks(refreshTask);
        VpnPairingClient.Access current = access;
        VpnPairingClient verified = client;
        busy = true;
        if (catalog == null) message = "Проверяем доступ и серверы…";
        changed.run();
        worker.execute(() -> {
            try {
                VpnSubscription result = verified.subscription(current);
                ui.post(() -> {
                    catalog = result;
                    if (result.find(selectedId) == null) selectedId = result.nodes.get(0).id;
                    ready = true;
                    finish("Доступ подтверждён сервером.");
                    ui.postDelayed(refreshTask, 60_000);
                });
            } catch (VpnPairingClient.Failure e) {
                ui.post(() -> {
                    if (e.status == 401) {
                        busy = false;
                        close(false);
                    } else {
                        ready = false;
                        refreshAfter(Math.max(15, e.retryAfter));
                        finish(e.status == 503 ? "Ждём подтверждения готовности узлов." : "Не удалось проверить доступ.");
                    }
                });
            } catch (IOException e) {
                ui.post(() -> {
                    ready = false;
                    refreshAfter(30);
                    finish("Нет связи с сервером подписки.");
                });
            }
        });
    }

    private void refreshAfter(int seconds) {
        long delay = seconds * 1000L;
        nextRefresh = ui.elapsedRealtime() + delay;
        ui.postDelayed(refreshTask, delay);
    }

    void close(boolean revoke) {
        if (busy || (access == null && !unreadable)) return;
        ui.removeCallbacks(refreshTask);
        nextRefresh = 0;
        VpnPairingClient verified = client;
        VpnPairingClient.Access current = access;
        busy = true;
        ready = false;
        catalog = null;
        selectedId = null;
        access = null;
        stopTunnel.run();
        message = "Закрываем доступ на этом устройстве…";
        changed.run();
        worker.execute(() -> {
            boolean localRemoved;
            try { store.remove(); localRemoved = true; }
            catch (Exception e) { localRemoved = false; }
            boolean requested = revoke && current != null;
            boolean revocationConfirmed;
            try {
                if (requested) verified.revoke(current);
                revocationConfirmed = true;
            } catch (IOException e) { revocationConfirmed = false; }
            boolean removed = localRemoved;
            boolean confirmed = revocationConfirmed;
            ui.post(() -> {
                unreadable = !removed;
                if (!removed) finish("Не удалось очистить сохранённый вход. Повтори очистку. Проверь устройство в кабинете.");
                else if (!confirmed) finish("Локальный вход удалён. Отзови этот профиль в кабинете.");
                else if (requested) finish("Запрос на отзыв обработан. Сервер завершит доступ после подтверждения узла или истечения аренды.");
                else if (current != null) finish("Доступ отозван или истёк. Войди снова.");
                else finish("Запись входа удалена.");
            });
        });
    }

    private void finish(String updated) {
        busy = false;
        message = updated;
        changed.run();
    }
}
