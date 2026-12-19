package app.arigram.vpn;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;

/** UI-process IPC only: this class must not reference or load LibXray. */
final class RealityConnection implements ServiceConnection {
    private final Context context;
    private final Runnable changed;
    private boolean bound;
    private final VpnControlEpoch epoch = new VpnControlEpoch();
    boolean accountTunnel, lockdown, userStop;
    long latencyMillis = -1, checkedAtMillis;
    int healthFailures;
    String nodeId = "";
    String state = "CHECKING", error = "", node = "";
    private final Messenger observer = new Messenger(new Handler(Looper.getMainLooper(), this::message));

    RealityConnection(Context context, Runnable changed) {
        this.context = context; this.changed = changed;
        bind();
    }

    private void bind() {
        try { bound = context.bindService(new Intent(context, RealityVpnService.class).setAction("control"), this, Context.BIND_AUTO_CREATE); }
        catch (RuntimeException e) { bound = false; }
        if (!bound) { state = "FAILED"; error = "ENGINE_UNAVAILABLE"; }
    }

    boolean active() { return state.equals("TUN_RUNNING") || state.equals("HTTPS_VERIFIED")
            || state.equals("DEGRADED") || state.equals("HEALTH_CHECKING"); }
    boolean busy() { return state.equals("CHECKING") || state.equals("STARTING") || state.equals("STOPPING"); }

    void start(VpnSubscription subscription, String id, String probeOrigin, boolean fromAccount, VpnRoutingPolicy routing) {
        start(subscription, id, probeOrigin, fromAccount, routing, false);
    }

    void start(VpnSubscription subscription, String id, String probeOrigin, boolean fromAccount, VpnRoutingPolicy routing, boolean automatic) {
        start(subscription, id, probeOrigin, fromAccount, routing, automatic, false);
    }

    void start(VpnSubscription subscription, String id, String probeOrigin, boolean fromAccount, VpnRoutingPolicy routing, boolean automatic, boolean requireLockdown) {
        if (active() || busy()) return;
        try {
            if (subscription.isExpired(System.currentTimeMillis() / 1000)) throw new VpnInputException(VpnInputException.Code.EXPIRED);
            if (routing == null) throw new VpnInputException(VpnInputException.Code.ROUTING_UNAVAILABLE);
            String profile = subscription.selectedDocument(id);
            android.content.SharedPreferences prefs = context.getSharedPreferences("tunnel", 0);
            TunnelOptions options = TunnelOptions.parse(prefs.getInt("mtu", TunnelOptions.DEFAULT_MTU),
                    prefs.getString("resolver", ""), prefs.getString("zones", ""));
            epoch.start(Math.max(1, android.os.SystemClock.elapsedRealtimeNanos()));
            if (!bound) bind();
            state = "STARTING"; error = ""; accountTunnel = fromAccount; userStop = false;
            latencyMillis = -1; checkedAtMillis = 0; healthFailures = 0; nodeId = id; changed.run();
            Intent intent = new Intent(context, RealityVpnService.class).setAction(RealityVpnService.START)
                    .putExtra("request_id", epoch.request()).putExtra("profile", profile).putExtra("probe_origin", probeOrigin).putExtra("account_tunnel", fromAccount)
                    .putExtra("mtu", options.mtu).putExtra("resolver", options.resolver)
                    .putExtra("zones", String.join(",", options.zones))
                    .putExtra("routing", routing.encode()).putExtra("automatic", automatic).putExtra("require_lockdown", requireLockdown);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent); else context.startService(intent);
        } catch (Exception e) {
            state = "FAILED"; error = e instanceof VpnInputException ? ((VpnInputException) e).code.name() : "ENGINE_UNAVAILABLE";
            changed.run();
        }
    }

    void stop() {
        userStop = true; epoch.stop();
        if (!active() && !state.equals("STARTING") && !state.equals("WAITING_RESTORE")) return;
        state = "STOPPING"; changed.run();
        try { context.startService(new Intent(context, RealityVpnService.class).setAction(RealityVpnService.STOP).putExtra("request_id", epoch.request())); }
        catch (RuntimeException e) { state = "FAILED"; error = "ENGINE_UNAVAILABLE"; changed.run(); }
    }

    void switchUnderLockdown() {
        if (!active() || !lockdown || !BuildConfig.ARIVPN_EXPERIMENTAL_ALWAYS_ON) return;
        try { context.startService(new Intent(context, RealityVpnService.class).setAction(RealityVpnService.SWITCH).putExtra("request_id", epoch.request())); }
        catch (RuntimeException e) { error = "ENGINE_UNAVAILABLE"; changed.run(); }
    }

    private boolean message(Message message) {
        if (message.what != RealityVpnService.UPDATE) return false;
        Bundle data = message.getData();
        long incomingRequest = data.getLong("request_id", 0);
        String incoming = data.getString("state", "FAILED");
        if (!epoch.accept(incomingRequest, incoming, data.getBoolean("user_stop"))) return true;
        state = data.getString("state", "FAILED"); error = data.getString("error", ""); node = data.getString("node", "");
        accountTunnel = data.getBoolean("account_tunnel"); lockdown = data.getBoolean("lockdown");
        userStop = userStop || data.getBoolean("user_stop"); nodeId = data.getString("node_id", "");
        latencyMillis = data.getLong("latency_ms", -1); checkedAtMillis = data.getLong("checked_at_ms", 0);
        healthFailures = data.getInt("health_failures", 0);
        changed.run(); return true;
    }

    @Override public void onServiceConnected(ComponentName name, IBinder service) {
        try {
            Messenger control = new Messenger(service);
            Message request = Message.obtain(null, RealityVpnService.WATCH); request.replyTo = observer; control.send(request);
        } catch (Exception e) { state = "FAILED"; error = "ENGINE_UNAVAILABLE"; changed.run(); }
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        // Drop the auto-create binding so an intentional teardown is not restarted.
        if (bound) try { context.unbindService(this); } catch (RuntimeException ignored) { }
        bound = false;
        if (state.equals("STOPPING") || state.equals("IDLE") || state.equals("CHECKING")) state = "IDLE";
        else { state = "FAILED"; if (error.isEmpty()) error = "ENGINE_UNAVAILABLE"; }
        changed.run();
    }
}
