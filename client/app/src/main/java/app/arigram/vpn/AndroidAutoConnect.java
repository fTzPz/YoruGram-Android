package app.arigram.vpn;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.Executor;

/** Experimental Android adapter; public builds keep both manifest opt-outs. */
final class AndroidAutoConnect implements VpnAutoConnect.Tunnel {
    final VpnAutoConnect model;
    private final Context context;
    private final VpnRuntime runtime;
    private boolean startServiceAfterArm;
    Runnable observer;

    AndroidAutoConnect(Context context, VpnRuntime runtime, Executor worker) {
        this.context = context; this.runtime = runtime;
        VpnSubscriptionStore store = VpnSubscriptionStore.autoConnect(context);
        model = new VpnAutoConnect(new VpnAutoConnect.Dispatch() {
            public void post(Runnable action) { runtime.ui.post(action); }
            public void later(Runnable action, long millis) { runtime.ui.postDelayed(action, millis); }
            public void remove(Runnable action) { runtime.ui.removeCallbacks(action); }
            public long seconds() { return System.currentTimeMillis() / 1000; }
            public long elapsedSeconds() { return android.os.SystemClock.elapsedRealtime() / 1000; }
        }, worker, new VpnAutoConnect.Store() {
            public byte[] load() throws Exception { return store.loadPayload(); }
            public void save(byte[] payload) throws Exception { store.savePayload(payload); }
        }, this, runtime::changed);
    }

    void changed() {
        model.wake();
        if (startServiceAfterArm && !model.busy()) {
            startServiceAfterArm = false;
            if (model.enabled() && !model.unreadable && !AutoConnectService.request(context)) {
                model.pause();
                model.message = "Android не разрешил фоновый координатор. Автоподключение приостановлено; проверь настройки VPN.";
            }
        }
        if (observer != null) observer.run();
    }

    void resumeFromUser() {
        // A force-stopped package may not be restarted by Android until opened explicitly.
        // Wait for the protected plan, then request the foreground coordinator from this UI visit.
        startServiceAfterArm = true;
        changed();
    }

    void enable(VpnAutoConnectPlan.Kind kind, String node) throws Exception {
        if (VpnService.prepare(context) != null) throw new IllegalStateException("VPN_PERMISSION_REQUIRED");
        VpnAutoConnectPlan selected = VpnAutoConnectPlan.arm(kind, binding(kind), node);
        startServiceAfterArm = true;
        model.arm(selected);
    }

    private String binding(VpnAutoConnectPlan.Kind kind) {
        if (kind == VpnAutoConnectPlan.Kind.ACCOUNT) return runtime.account.identityBinding();
        String value;
        if (kind == VpnAutoConnectPlan.Kind.WIREGUARD) value = runtime.profile == null ? null : runtime.profile.toWgQuickString();
        else if (runtime.subscriptions.source() != null) value = runtime.subscriptions.source().addressForEncryptedStorage();
        else value = runtime.subscriptions.subscription() == null ? null : runtime.subscriptions.subscription().validatedDocument;
        if (value == null) return null;
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        try { return VpnIntegrity.sha256(new ByteArrayInputStream(bytes)); }
        catch (Exception e) { return null; }
        finally { Arrays.fill(bytes, (byte) 0); }
    }

    @Override public VpnAutoConnect.State state(VpnAutoConnectPlan plan) {
        if (runtime.routingBusy || runtime.wireGuardStorageBusy || runtime.subscriptionBusy()
                || (plan.kind == VpnAutoConnectPlan.Kind.ACCOUNT && runtime.account.busy)) return VpnAutoConnect.State.WAIT;
        if (runtime.routing == null || VpnService.prepare(context) != null || !plan.binding.equals(binding(plan.kind))) return VpnAutoConnect.State.INVALID;
        VpnSubscription subscription = plan.kind == VpnAutoConnectPlan.Kind.ACCOUNT ? runtime.account.catalog : runtime.subscriptions.subscription();
        if (plan.kind != VpnAutoConnectPlan.Kind.WIREGUARD) {
            if (subscription != null && subscription.isExpired(System.currentTimeMillis() / 1000)) return VpnAutoConnect.State.EXPIRED;
            if (subscription != null && subscription.find(plan.node) == null) return VpnAutoConnect.State.INVALID;
            if (plan.kind == VpnAutoConnectPlan.Kind.SUBSCRIPTION && runtime.subscriptions.error() == VpnInputException.Code.SUBSCRIPTION_UNAVAILABLE) return VpnAutoConnect.State.INVALID;
        }
        if (runtime.up) return plan.kind == VpnAutoConnectPlan.Kind.WIREGUARD ? VpnAutoConnect.State.CONNECTED : VpnAutoConnect.State.INVALID;
        if (runtime.reality.active()) return plan.kind != VpnAutoConnectPlan.Kind.WIREGUARD ? VpnAutoConnect.State.CONNECTED : VpnAutoConnect.State.INVALID;
        if (runtime.busy || runtime.reality.busy()) return VpnAutoConnect.State.CONNECTING;
        if (!underlyingNetwork()) return VpnAutoConnect.State.OFFLINE;
        if (plan.kind == VpnAutoConnectPlan.Kind.ACCOUNT && !runtime.account.canConnect()) return VpnAutoConnect.State.NEED_REFRESH;
        if (plan.kind == VpnAutoConnectPlan.Kind.SUBSCRIPTION && !runtime.subscriptions.canUse(System.currentTimeMillis() / 1000)) return VpnAutoConnect.State.NEED_REFRESH;
        return VpnAutoConnect.State.READY;
    }

    @SuppressWarnings("deprecation")
    private boolean underlyingNetwork() {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        if (manager == null) return false;
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
        }
        return false;
    }

    @Override public void refresh(VpnAutoConnectPlan plan) {
        if (plan.kind == VpnAutoConnectPlan.Kind.ACCOUNT) runtime.account.refresh();
        else if (runtime.subscriptions.source() != null) {
            VpnSubscriptionSource source = runtime.subscriptions.source();
            runtime.importSubscription(source::fetch, source);
        }
    }

    @Override public void connect(VpnAutoConnectPlan plan) {
        runtime.clearDeferredStop();
        if (plan.kind == VpnAutoConnectPlan.Kind.WIREGUARD) runtime.connect(true);
        else if (plan.kind == VpnAutoConnectPlan.Kind.ACCOUNT) runtime.reality.start(runtime.account.catalog, plan.node, runtime.account.signedInOrigin(), true, runtime.routing, true);
        else {
            VpnSubscriptionSource source = runtime.subscriptions.source();
            runtime.reality.start(runtime.subscriptions.subscription(), plan.node, source == null ? "" : source.origin, false, runtime.routing, true);
        }
    }
    @Override public void disconnect() { runtime.stopAllDirect(); }
}
