package app.arigram.vpn;

import android.content.Context;
import java.util.ArrayList;

/** Experimental session controller; service rechecks lockdown at both sides of every switch. */
final class AndroidSmartConnect implements VpnSmartConnect.Tunnel {
    private final VpnRuntime runtime;
    private final Context context;
    final VpnSmartConnect model;
    AndroidSmartConnect(Context context, VpnRuntime runtime) {
        this.context = context; this.runtime = runtime;
        model = new VpnSmartConnect(AndroidVpnProbe.dispatch(runtime.ui), this, runtime::changed);
    }
    boolean enable() {
        if (!model.arm()) return false;
        if (AutoConnectService.request(context)) return true;
        model.stop();
        model.message = "Android не разрешил фоновый координатор. Smart Connect выключен.";
        runtime.changed(); return false;
    }
    @Override public VpnSmartConnect.Snapshot snapshot() {
        VpnSmartConnect.Snapshot s = new VpnSmartConnect.Snapshot();
        RealityConnection connection = runtime.reality;
        boolean account = connection.accountTunnel;
        VpnSubscription catalog = account ? runtime.account.catalog : runtime.subscriptions.subscription();
        boolean busy = account ? runtime.account.busy : runtime.subscriptionBusy();
        String origin = account ? runtime.account.signedInOrigin()
                : runtime.subscriptions.source() == null ? null : runtime.subscriptions.source().origin;
        s.binding = runtime.auto.binding(account ? VpnAutoConnectPlan.Kind.ACCOUNT : VpnAutoConnectPlan.Kind.SUBSCRIPTION);
        s.valid = BuildConfig.ARIVPN_EXPERIMENTAL_ALWAYS_ON && !runtime.auto.model.enabled() && !runtime.auto.model.busy()
                && !runtime.auto.model.unreadable && runtime.routing != null && !runtime.routingBusy && !runtime.up
                && origin != null && catalog != null && s.binding != null
                && !catalog.isExpired(System.currentTimeMillis() / 1000)
                && (account ? (runtime.account.canConnect() || busy) : runtime.subscriptions.canUse(System.currentTimeMillis() / 1000));
        if (catalog != null) {
            s.nodes = new ArrayList<>();
            for (VpnSubscription.Node node : catalog.nodes) s.nodes.add(node.id);
        }
        s.node = connection.nodeId; s.lockdown = connection.lockdown;
        s.userStop = connection.userStop; s.failures = connection.healthFailures;
        s.latency = connection.latencyMillis; s.checkedAt = connection.checkedAtMillis;
        if (busy || connection.busy() || connection.state.equals("HEALTH_CHECKING") || connection.state.equals("TUN_RUNNING")) s.link = VpnSmartConnect.Link.WAIT;
        else if (connection.state.equals("HTTPS_VERIFIED")) s.link = VpnSmartConnect.Link.HEALTHY;
        else if (connection.state.equals("DEGRADED")) s.link = VpnSmartConnect.Link.DEGRADED;
        else if (connection.state.equals("IDLE")) s.link = VpnSmartConnect.Link.IDLE;
        else s.link = VpnSmartConnect.Link.FAILED;
        return s;
    }
    @Override public void switchUnderLockdown() { runtime.reality.switchUnderLockdown(); }
    @Override public void connectUnderLockdown(String node) {
        VpnSmartConnect.Snapshot current = snapshot();
        if (!current.valid || !current.lockdown || current.userStop || !current.nodes.contains(node)) { model.stop(); return; }
        runtime.clearDeferredStop();
        boolean account = runtime.reality.accountTunnel;
        VpnSubscription catalog = account ? runtime.account.catalog : runtime.subscriptions.subscription();
        String origin = account ? runtime.account.signedInOrigin() : runtime.subscriptions.source().origin;
        runtime.reality.start(catalog, node, origin, account, runtime.routing, false, true);
    }
}
