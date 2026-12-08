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
    private final Credentials store, journal;
    private final Clients clients;
    private final Runnable changed, stopTunnel;
    private final Runnable pollTask = this::poll;
    private final Runnable refreshTask = this::refresh;
    private final Runnable recoveryTask = this::retryRecovery;
    private VpnPairingClient client;
    private VpnPairingClient.Access access;
    private Attempt attempt;
    private static final class Attempt {
        volatile boolean cancelled;
        boolean expired;
        VpnPairingClient client;
        VpnPairingClient.Pairing request;
        boolean storageAttempted, journalSaved, networkAttempted, storageFailed;
        VpnPairingClient.Recovery recovery;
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
        this(androidDispatch(), Executors.newSingleThreadExecutor(),
                androidCredentials(VpnSubscriptionStore.nativeAccess(context)),
                androidCredentials(VpnSubscriptionStore.nativeRecovery(context)),
                VpnPairingClient::new, changed, stopTunnel);
    }

    NativeVpnAccount(Dispatch ui, Executor worker, Credentials store, Credentials journal, Clients clients,
            Runnable changed, Runnable stopTunnel) {
        this.ui = ui;
        this.worker = worker;
        this.store = store;
        this.journal = journal;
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

    private static Credentials androidCredentials(VpnSubscriptionStore storage) {
        return new Credentials() {
            public byte[] load() throws Exception { return storage.loadPayload(); }
            public void save(byte[] payload) throws Exception { storage.savePayload(payload); }
            public void remove() throws Exception { storage.remove(); }
        };
    }

    private void restore() {
        byte[] payload = null;
        try {
            // A recovery journal always wins over a saved token, including a token written
            // just before the process died. Never reopen an unfinished/canceled exchange.
            payload = journal.load();
            if (payload != null) {
                VpnPairingClient.Recovery recovery = VpnPairingClient.Recovery.decode(payload);
                Attempt pending = new Attempt();
                pending.client = clients.open(recovery.access.origin);
                pending.request = recovery.pairing;
                pending.recovery = recovery;
                pending.cancelled = true;
                pending.journalSaved = true;
                pending.networkAttempted = true;
                pending.storageAttempted = true;
                ui.post(() -> {
                    attempt = pending;
                    client = pending.client;
                    message = "Завершаем отзыв, прерванный закрытием приложения…";
                    cancelRemote(pending);
                });
                return;
            }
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
                message = "Не удалось открыть сохранённый вход или журнал отзыва. Проверь профиль в кабинете перед удалением записи.";
                changed.run();
            });
        } finally {
            if (payload != null) Arrays.fill(payload, (byte) 0);
        }
    }

    boolean signingIn() { return attempt != null; }
    boolean cancelling() { return attempt != null && attempt.cancelled; }

    String signedInOrigin() { return access == null ? null : access.origin; }
    VpnPairingClient.Access cloudRequestAccess() { return attempt == null && !unreadable ? access : null; }
    String identityBinding() {
        if (access == null) return null;
        byte[] value = access.encode();
        try { return VpnIntegrity.sha256(new java.io.ByteArrayInputStream(value)); }
        catch (IOException e) { return null; }
        finally { Arrays.fill(value, (byte) 0); }
    }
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
                pending.request = pending.client.prepare();
                pending.recovery = VpnPairingClient.Recovery.pairing(pending.request);
                // The proof and proposed token must survive death before the first POST.
                try {
                    journal.save(pending.recovery.encode());
                    pending.journalSaved = true;
                } catch (Exception e) {
                    discard(pending, true);
                    return;
                }
                if (pending.cancelled) { discard(pending, false); return; }
                pending.networkAttempted = true;
                pending.request = pending.client.start("AriVPN Android", pending.request);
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
            } catch (IOException e) {
                if (e instanceof VpnPairingClient.Failure && ((VpnPairingClient.Failure) e).status == 429) {
                    int retry = Math.max(((VpnPairingClient.Failure) e).retryAfter, 3);
                    ui.post(() -> nextStart = ui.elapsedRealtime() + retry * 1000L);
                }
                // A failed/lost start reply is not proof that the server did not create it.
                discard(pending, false);
            }
        });
    }

    void cancel() {
        Attempt pending = attempt;
        if (pending == null) return;
        if (pending.cancelled) {
            if (!busy) cancelRemote(pending);
            return;
        }
        pending.cancelled = true;
        ui.removeCallbacks(pollTask);
        pairing = null;
        message = "Отменяем вход и проверяем отзыв на сервере…";
        // If a request is running, its callback performs cleanup on the same serial worker.
        if (!busy) cancelRemote(pending);
        else changed.run();
    }

    private void retryRecovery() {
        if (attempt != null && attempt.cancelled && !busy) cancelRemote(attempt);
    }

    private void cancelRemote(Attempt pending) {
        ui.removeCallbacks(recoveryTask);
        busy = true;
        changed.run();
        worker.execute(() -> discard(pending, false));
    }

    /** Serial worker. Keep the durable journal until both revocation and cleanup are confirmed. */
    private void discard(Attempt pending, boolean storageFailed) {
        pending.cancelled = true;
        pending.storageFailed |= storageFailed;
        if (pending.recovery != null && pending.networkAttempted && !pending.journalSaved) {
            try { journal.save(pending.recovery.encode()); pending.journalSaved = true; }
            catch (Exception e) { pending.storageFailed = true; }
        }
        boolean remoteCancelled = true;
        if (pending.networkAttempted) {
            try {
                if (pending.request != null) pending.client.cancel(pending.request);
                else pending.client.revoke(pending.recovery.access);
            } catch (IOException e) { remoteCancelled = false; }
        }
        boolean localRemoved = !pending.storageAttempted;
        if (pending.storageAttempted && (pending.journalSaved || remoteCancelled)) {
            try { store.remove(); localRemoved = true; }
            catch (Exception e) { localRemoved = false; }
        }
        boolean journalRemoved = false;
        if (remoteCancelled && localRemoved) {
            try { journal.remove(); journalRemoved = true; }
            catch (Exception e) { pending.journalSaved = true; }
        }
        boolean complete = remoteCancelled && localRemoved && journalRemoved;
        boolean confirmed = remoteCancelled;
        ui.post(() -> {
            if (attempt != pending) return;
            pairing = null;
            if (pending.client != null) client = pending.client;
            if (!complete) {
                finish(!confirmed
                        ? "Серверный отзыв не подтверждён. Повторим автоматически; можно повторить вручную или проверить профиль в кабинете."
                        : "Серверный отзыв подтверждён, но очистка записи не завершена. Повторим автоматически; новый вход пока закрыт.");
                ui.postDelayed(recoveryTask, 30_000);
                return;
            }
            attempt = null;
            unreadable = false;
            if (pending.storageFailed) finish("Не удалось сохранить вход. Незавершённая привязка закрыта.");
            else if (pending.expired) finish("Код истёк. Серверная привязка закрыта. Запроси новый код входа.");
            else if (pending.recovery != null && pending.request == null) finish("Отзыв обработан. Сервер завершит доступ после подтверждения узла или истечения аренды.");
            else finish(pending.networkAttempted ? "Вход отменён. Серверная привязка закрыта." : "Вход отменён.");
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
                        pending.cancelled = true;
                        pending.expired = true;
                        cancelRemote(pending);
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
                    // This UI transition commits the login. Cancellation can no longer target
                    // this attempt; logout stays disabled until journal deletion is durable.
                    access = registered;
                    message = "Завершаем защищённое сохранение входа…";
                    changed.run();
                    worker.execute(() -> {
                        try {
                            journal.remove();
                            ui.post(() -> { busy = false; refresh(); });
                        } catch (Exception e) {
                            ui.post(() -> {
                                access = null;
                                pending.cancelled = true;
                                attempt = pending;
                                message = "Не удалось завершить сохранение. Закрываем привязку…";
                                cancelRemote(pending);
                            });
                        }
                    });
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

    void closeWhenIdle(boolean revoke, String expectedIdentity) {
        if (!java.util.Objects.equals(expectedIdentity, identityBinding())) return;
        // A scheduled access refresh may start while the auto-connect OFF record is
        // being committed. Keep that logout request, but never close a newer account.
        if (busy) { ui.postDelayed(() -> closeWhenIdle(revoke, expectedIdentity), 100); return; }
        close(revoke);
    }

    void close(boolean revoke) {
        if (busy || attempt != null || (access == null && !unreadable)) return;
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
        if (revoke && current != null) {
            Attempt pending = new Attempt();
            pending.cancelled = true;
            pending.client = verified;
            pending.storageAttempted = true;
            pending.networkAttempted = true;
            pending.recovery = VpnPairingClient.Recovery.revoke(current);
            attempt = pending;
            // discard writes the journal before erasing the access token or contacting the server.
            worker.execute(() -> discard(pending, false));
            return;
        }
        worker.execute(() -> {
            boolean localRemoved;
            try { store.remove(); journal.remove(); localRemoved = true; }
            catch (Exception e) { localRemoved = false; }
            boolean removed = localRemoved;
            ui.post(() -> {
                unreadable = !removed;
                if (!removed) finish("Не удалось очистить сохранённый вход. Повтори очистку. Проверь устройство в кабинете.");
                else if (current != null) finish("Доступ отозван или истёк. Войди снова.");
                else finish("Локальная запись удалена. Если серверный отзыв не был подтверждён, проверь профиль в кабинете.");
            });
        });
    }

    private void finish(String updated) {
        busy = false;
        message = updated;
        changed.run();
    }
}
