package app.arigram.vpn;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import com.wireguard.android.backend.GoBackend;
import com.wireguard.android.backend.Statistics;
import com.wireguard.android.backend.Tunnel;
import com.wireguard.config.Config;
import com.wireguard.config.Peer;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Publishes validated profiles on the main thread and serializes storage on the worker. */
final class VpnRuntime implements Tunnel {
    private static VpnRuntime instance;
    static synchronized VpnRuntime get(Context context) {
        if (instance == null) instance = new VpnRuntime(context.getApplicationContext());
        return instance;
    }

    final VpnSubscriptionState subscriptions = new VpnSubscriptionState();
    final Handler ui = new Handler(Looper.getMainLooper());
    final RealityConnection reality;
    final NativeVpnAccount account;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Context context;
    private final VpnSubscriptionStore store;
    private GoBackend backend;
    Config profile;
    boolean up, busy, appOnly, checking;
    int freshPeers = -1;
    String wireGuardError;
    String subscriptionStorageError;
    boolean savedSubscriptionUnreadable;
    private boolean storageBusy = true;
    Runnable observer;

    private VpnRuntime(Context context) {
        this.context = context;
        reality = new RealityConnection(context, this::changed);
        account = new NativeVpnAccount(context, this::changed, this::stopAccountTunnel);
        store = new VpnSubscriptionStore(context);
        worker.execute(() -> {
            try {
                SavedVpnSubscription saved = store.load();
                ui.post(() -> {
                    if (saved != null) subscriptions.restore(saved);
                    storageBusy = false;
                    changed();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    savedSubscriptionUnreadable = true;
                    storageBusy = false;
                    subscriptionStorageError = "Не удалось открыть сохранённую подписку. Удали её или импортируй заново.";
                    changed();
                });
            }
        });
    }
    @Override public String getName() { return "AriVPN"; }
    @Override public void onStateChange(State state) {
        ui.post(() -> { up = state == State.UP; if (!up) freshPeers = -1; changed(); });
    }
    void changed() {
        if (account != null && !account.busy && account.signedInOrigin() == null) stopAccountTunnel();
        if (observer != null) observer.run();
    }

    private void stopAccountTunnel() {
        if (reality.accountTunnel) reality.stop();
    }
    boolean subscriptionBusy() { return storageBusy || subscriptions.busy(); }

    interface Load { VpnSubscription get() throws Exception; }
    void importSubscription(Load load, VpnSubscriptionSource source) {
        if (subscriptionBusy() || up || busy || reality.active() || reality.busy()) return;
        subscriptionStorageError = null;
        String selection = subscriptions.selectedId();
        long request = subscriptions.begin(); changed();
        worker.execute(() -> {
            VpnSubscription parsed;
            try {
                parsed = load.get();
            } catch (Exception e) {
                VpnInputException.Code code = e instanceof VpnInputException
                        ? ((VpnInputException) e).code : VpnInputException.Code.INVALID_INPUT;
                ui.post(() -> { subscriptions.fail(request, code); changed(); });
                return;
            }
            long now = System.currentTimeMillis() / 1000;
            String selectedId = parsed.find(selection) == null ? parsed.nodes.get(0).id : selection;
            try {
                store.save(new SavedVpnSubscription(parsed, source, selectedId, now));
                ui.post(() -> {
                    savedSubscriptionUnreadable = false;
                    subscriptions.apply(request, parsed, source, now);
                    changed();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    subscriptions.fail(request, null);
                    subscriptionStorageError = "Не удалось зашифровать и сохранить подписку. Повтори попытку.";
                    changed();
                });
            }
        });
    }

    void selectSubscription(String id) {
        VpnSubscription current = subscriptions.subscription();
        if (subscriptionBusy() || current == null || current.find(id) == null || id.equals(subscriptions.selectedId())) return;
        VpnSubscriptionSource source = subscriptions.source();
        long updatedAt = subscriptions.updatedAt();
        updateStorage(() -> store.save(new SavedVpnSubscription(current, source, id, updatedAt)),
                () -> subscriptions.select(id), "Не удалось сохранить выбранный сервер. Повтори попытку.");
    }

    void forgetSubscription() {
        if (subscriptionBusy()) return;
        updateStorage(store::remove, () -> {
            subscriptions.forget();
            savedSubscriptionUnreadable = false;
        }, "Не удалось удалить подписку. Повтори попытку.");
    }

    interface StoreChange { void perform() throws Exception; }
    private void updateStorage(StoreChange task, Runnable committed, String error) {
        storageBusy = true;
        subscriptionStorageError = null;
        changed();
        worker.execute(() -> {
            try {
                task.perform();
                ui.post(() -> {
                    storageBusy = false;
                    committed.run();
                    changed();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    storageBusy = false;
                    subscriptionStorageError = error;
                    changed();
                });
            }
        });
    }

    void importSubscriptionFile(Uri uri) {
        importSubscription(() -> {
            try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                if (input == null) throw VpnSubscription.invalid();
                return VpnSubscription.read(input);
            }
        }, null);
    }

    void importWireGuard(Uri uri) {
        if (busy || up) return;
        busy = true; wireGuardError = null; changed();
        worker.execute(() -> {
            try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IllegalArgumentException();
                Config imported = WireGuardProfile.read(input);
                ui.post(() -> { profile = imported; busy = false; changed(); });
            } catch (Exception e) {
                ui.post(() -> { wireGuardError = "Не удалось прочитать профиль WireGuard."; busy = false; changed(); });
            }
        });
    }

    void connect(boolean connect) {
        if (busy || (connect && (profile == null || reality.active() || reality.busy()))) return;
        Config selected = profile; boolean selectedScope = appOnly;
        busy = true; wireGuardError = null; changed();
        worker.execute(() -> {
            try {
                if (backend == null) backend = new GoBackend(context);
                Config routed = connect ? WireGuardProfile.route(selected, context.getPackageName(), selectedScope) : null;
                backend.setState(this, connect ? State.UP : State.DOWN, routed);
                ui.post(() -> { busy = false; changed(); });
            } catch (Exception | LinkageError e) {
                ui.post(() -> {
                    wireGuardError = connect ? "Не удалось запустить WireGuard. Проверь профиль и сеть."
                            : "Не удалось подтвердить остановку. Проверь VPN в настройках Android.";
                    busy = false; changed();
                });
            }
        });
    }

    void refreshStats() {
        if (!up || busy || checking || backend == null || profile == null) return;
        checking = true;
        Config selected = profile;
        worker.execute(() -> {
            int count = -1;
            try {
                Statistics stats = backend.getStatistics(this);
                count = 0; long now = System.currentTimeMillis();
                for (Peer peer : selected.getPeers()) {
                    Statistics.PeerStats peerStats = stats.peer(peer.getPublicKey());
                    if (peerStats != null) {
                        long handshake = peerStats.latestHandshakeEpochMillis();
                        if (handshake > 0 && handshake <= now && now - handshake <= 180_000) count++;
                    }
                }
            } catch (Exception | LinkageError ignored) { }
            int result = count;
            ui.post(() -> { checking = false; if (up && profile == selected && freshPeers != result) { freshPeers = result; changed(); } });
        });
    }
}
