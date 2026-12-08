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
    boolean accountTunnel;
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

    boolean active() { return state.equals("TUN_RUNNING") || state.equals("HTTPS_VERIFIED"); }
    boolean busy() { return state.equals("CHECKING") || state.equals("STARTING") || state.equals("STOPPING"); }

    void start(VpnSubscription subscription, String id, String probeOrigin, boolean fromAccount, VpnRoutingPolicy routing) {
        start(subscription, id, probeOrigin, fromAccount, routing, false);
    }

    void start(VpnSubscription subscription, String id, String probeOrigin, boolean fromAccount, VpnRoutingPolicy routing, boolean automatic) {
        if (active() || busy()) return;
        try {
            if (subscription.isExpired(System.currentTimeMillis() / 1000)) throw new VpnInputException(VpnInputException.Code.EXPIRED);
            if (routing == null) throw new VpnInputException(VpnInputException.Code.ROUTING_UNAVAILABLE);
            String profile = subscription.selectedDocument(id);
            if (!bound) bind();
            state = "STARTING"; error = ""; accountTunnel = fromAccount; changed.run();
            Intent intent = new Intent(context, RealityVpnService.class).setAction(RealityVpnService.START)
                    .putExtra("profile", profile).putExtra("probe_origin", probeOrigin).putExtra("account_tunnel", fromAccount)
                    .putExtra("routing", routing.encode()).putExtra("automatic", automatic);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent); else context.startService(intent);
        } catch (Exception e) {
            state = "FAILED"; error = e instanceof VpnInputException ? ((VpnInputException) e).code.name() : "ENGINE_UNAVAILABLE";
            changed.run();
        }
    }

    void stop() {
        if (!active() && !state.equals("STARTING") && !state.equals("WAITING_RESTORE")) return;
        state = "STOPPING"; changed.run();
        try { context.startService(new Intent(context, RealityVpnService.class).setAction(RealityVpnService.STOP)); }
        catch (RuntimeException e) { state = "FAILED"; error = "ENGINE_UNAVAILABLE"; changed.run(); }
    }

    private boolean message(Message message) {
        if (message.what != RealityVpnService.UPDATE) return false;
        Bundle data = message.getData();
        state = data.getString("state", "FAILED"); error = data.getString("error", ""); node = data.getString("node", "");
        accountTunnel = data.getBoolean("account_tunnel");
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
