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
import com.wireguard.config.InetNetwork;
import java.net.InetAddress;
import java.util.HashSet;
import java.util.Set;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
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
    final AndroidAutoConnect auto;
    final AndroidSmartConnect smart;
    private boolean deferredStop;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Context context;
    private final VpnSubscriptionStore store, routingStore, wireGuardStore, pathHealthStore;
    private GoBackend backend;
    Config profile;
    boolean up, busy, checking;
    VpnRoutingPolicy routing;
    boolean routingBusy = true, shieldBusy;
    boolean wireGuardStorageBusy = true, savedWireGuardUnreadable;
    String routingError, shieldReport;
    int freshPeers = -1;
    VpnPathHealth wireGuardHealth;
    String wireGuardProbeOrigin = "";
    boolean pathHealthBusy = true;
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
        routingStore = VpnSubscriptionStore.routing(context);
        wireGuardStore = VpnSubscriptionStore.wireGuard(context);
        pathHealthStore = VpnSubscriptionStore.pathHealth(context);
        worker.execute(() -> {
            byte[] payload = null;
            try {
                payload = pathHealthStore.loadPayload();
                String origin = payload == null ? "" : VpnPairingClient.origin(new String(payload, StandardCharsets.UTF_8));
                ui.post(() -> { wireGuardProbeOrigin = origin; pathHealthBusy = false; changed(); });
            } catch (Exception e) {
                ui.post(() -> { pathHealthBusy = false; wireGuardError = "Адрес HTTPS-проверки недоступен. Укажи его заново; передача данных пока не проверяется."; changed(); });
            } finally { if (payload != null) Arrays.fill(payload, (byte) 0); }
        });
        worker.execute(() -> {
            byte[] payload = null;
            try {
                payload = routingStore.loadPayload();
                VpnRoutingPolicy restored = payload == null ? VpnRoutingPolicy.all()
                        : VpnRoutingPolicy.decode(new String(payload, StandardCharsets.UTF_8));
                ui.post(() -> { routing = restored; routingBusy = false; changed(); });
            } catch (Exception e) {
                ui.post(() -> { routingBusy = false; routingError = "Не удалось прочитать правила приложений. Выбери область VPN заново перед подключением."; changed(); });
            } finally { if (payload != null) Arrays.fill(payload, (byte) 0); }
        });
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
        worker.execute(() -> {
            byte[] payload = null;
            try {
                payload = wireGuardStore.loadPayload();
                Config saved = payload == null ? null : WireGuardProfile.read(new ByteArrayInputStream(payload));
                ui.post(() -> { profile = saved; wireGuardStorageBusy = false; changed(); });
            } catch (Exception e) {
                ui.post(() -> {
                    savedWireGuardUnreadable = true;
                    wireGuardStorageBusy = false;
                    wireGuardError = "Не удалось прочитать сохранённый WireGuard. Удали запись или импортируй профиль заново.";
                    changed();
                });
            } finally { if (payload != null) Arrays.fill(payload, (byte) 0); }
        });
        auto = BuildConfig.ARIVPN_EXPERIMENTAL_ALWAYS_ON ? new AndroidAutoConnect(context, this, worker) : null;
        smart = auto == null ? null : new AndroidSmartConnect(context, this);
    }
    @Override public String getName() { return "AriVPN"; }
    @Override public void onStateChange(State state) {
        ui.post(() -> {
            up = state == State.UP;
            if (!up) freshPeers = -1;
            if (wireGuardHealth != null) wireGuardHealth.stop();
            wireGuardHealth = null;
            if (up && !deferredStop && profile != null && !wireGuardProbeOrigin.isEmpty()) {
                try {
                    Set<InetAddress> addresses = new HashSet<>();
                    for (InetNetwork address : profile.getInterface().getAddresses()) addresses.add(address.getAddress());
                    wireGuardHealth = new VpnPathHealth(AndroidVpnProbe.dispatch(ui),
                            new AndroidVpnProbe(context, wireGuardProbeOrigin, addresses), this::changed);
                    wireGuardHealth.start();
                } catch (Exception e) { wireGuardError = "HTTPS-проверка через WireGuard недоступна."; }
            }
            changed();
        });
    }
    void changed() {
        if (account != null && !account.busy && account.signedInOrigin() == null) stopAccountTunnel();
        if (deferredStop && up && !busy) connect(false);
        if (auto != null) auto.changed();
        if (smart != null) smart.model.observe();
        if (observer != null) observer.run();
    }

    private void stopAccountTunnel() {
        if (reality.accountTunnel) { if (smart != null) smart.model.stop(); reality.stop(); }
        if (auto != null && auto.model.enabled() && !auto.model.busy()
                && auto.model.kind() == VpnAutoConnectPlan.Kind.ACCOUNT) auto.model.stop(null);
    }

    void closeAccount(boolean revoke) {
        if (smart != null) smart.model.stop();
        String identity = account.identityBinding();
        Runnable close = () -> account.closeWhenIdle(revoke, identity);
        if (auto != null && (auto.model.busy() || auto.model.unreadable
                || (auto.model.enabled() && auto.model.kind() == VpnAutoConnectPlan.Kind.ACCOUNT))) auto.model.stop(close);
        else close.run();
    }

    void clearDeferredStop() { deferredStop = false; }
    void stopAllDirect() {
        if (smart != null) smart.model.stop();
        deferredStop = true;
        if (wireGuardHealth != null) wireGuardHealth.stop();
        reality.stop();
        if (up && !busy) connect(false);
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
        if (busy || up || wireGuardStorageBusy || reality.active() || reality.busy()) return;
        busy = true; wireGuardError = null; changed();
        worker.execute(() -> {
            try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IllegalArgumentException();
                Config imported = WireGuardProfile.read(input);
                wireGuardStore.savePayload(imported.toWgQuickString().getBytes(StandardCharsets.UTF_8));
                ui.post(() -> { profile = imported; savedWireGuardUnreadable = false; busy = false; changed(); });
            } catch (Exception e) {
                ui.post(() -> { wireGuardError = "Не удалось прочитать и зашифрованно сохранить профиль WireGuard."; busy = false; changed(); });
            }
        });
    }

    void forgetWireGuard() {
        if (busy || up || wireGuardStorageBusy || reality.active() || reality.busy()) return;
        busy = true;
        wireGuardError = null;
        changed();
        worker.execute(() -> {
            try {
                wireGuardStore.remove();
                ui.post(() -> { profile = null; savedWireGuardUnreadable = false; busy = false; changed(); });
            } catch (Exception e) {
                ui.post(() -> { wireGuardError = "Не удалось удалить сохранённый WireGuard. Повтори попытку."; busy = false; changed(); });
            }
        });
    }

    void connect(boolean connect) {
        if (busy || (connect && (profile == null || wireGuardStorageBusy || pathHealthBusy || routing == null || routingBusy || reality.active() || reality.busy()))) return;
        if (connect) clearDeferredStop();
        else if (wireGuardHealth != null) wireGuardHealth.stop();
        Config selected = profile; VpnRoutingPolicy selectedScope = routing;
        busy = true; wireGuardError = null; changed();
        worker.execute(() -> {
            try {
                if (backend == null) backend = new GoBackend(context);
                if (connect) for (String packageName : selectedScope.packages) context.getPackageManager().getApplicationInfo(packageName, 0);
                Config routed = connect ? WireGuardProfile.route(selected, context.getPackageName(), selectedScope) : null;
                backend.setState(this, connect ? State.UP : State.DOWN, routed);
                ui.post(() -> { busy = false; changed(); });
            } catch (Exception | LinkageError e) {
                ui.post(() -> {
                    wireGuardError = connect ? "Не удалось запустить WireGuard. Проверь профиль, сеть и установку выбранных приложений."
                            : "Не удалось подтвердить остановку. Проверь VPN в настройках Android.";
                    busy = false; changed();
                });
            }
        });
    }

    void setWireGuardProbeOrigin(String input) {
        if (up || busy || pathHealthBusy || reality.active() || reality.busy()) return;
        final String origin;
        try { origin = input.isEmpty() ? "" : VpnPairingClient.origin(input); }
        catch (Exception e) { wireGuardError = "Нужен доверенный HTTPS-адрес кабинета без пути, токена и параметров."; changed(); return; }
        pathHealthBusy = true; wireGuardError = null; changed();
        worker.execute(() -> {
            try {
                if (origin.isEmpty()) pathHealthStore.remove();
                else pathHealthStore.savePayload(origin.getBytes(StandardCharsets.UTF_8));
                ui.post(() -> { wireGuardProbeOrigin = origin; pathHealthBusy = false; changed(); });
            } catch (Exception e) {
                ui.post(() -> { pathHealthBusy = false; wireGuardError = "Не удалось сохранить адрес HTTPS-проверки."; changed(); });
            }
        });
    }

    void setRouting(VpnRoutingPolicy selected) {
        if (routingBusy || busy || up || reality.active() || reality.busy()) return;
        routingBusy = true;
        routingError = null;
        changed();
        worker.execute(() -> {
            try {
                selected.apply(context.getPackageName(), new VpnRoutingPolicy.Routes() {
                    public void include(String name) throws Exception { context.getPackageManager().getApplicationInfo(name, 0); }
                    public void exclude(String name) throws Exception { context.getPackageManager().getApplicationInfo(name, 0); }
                });
                routingStore.savePayload(selected.encode().getBytes(StandardCharsets.UTF_8));
                ui.post(() -> { routing = selected; routingBusy = false; changed(); });
            } catch (Exception e) {
                ui.post(() -> { routingBusy = false; routingError = routing == null
                        ? "Новые правила не сохранены. Проверь список приложений; подключение пока недоступно."
                        : "Новые правила не сохранены. Проверь список приложений; предыдущая область VPN сохранена."; changed(); });
            }
        });
    }

    void inspectSecurity() {
        if (shieldBusy) return;
        shieldBusy = true;
        changed();
        worker.execute(() -> {
            String result = ShieldDiagnostics.inspect(context);
            ui.post(() -> { shieldReport = result; shieldBusy = false; changed(); });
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
