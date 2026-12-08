package app.arigram.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.LinkProperties;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.UserManager;
import java.util.HashSet;
import java.util.Set;
import java.util.HashMap;
import java.util.Map;

/** Gated main-process coordinator for system restarts of either VPN backend. */
public final class AutoConnectService extends Service {
    static final String STOP = "app.arigram.vpn.AUTO_STOP";
    private static final String CHANNEL = "arivpn_auto";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Set<Network> networks = new HashSet<>();
    private final Map<Network, String> links = new HashMap<>();
    private VpnRuntime runtime;
    private ConnectivityManager manager;
    private boolean stopping, stopRequested, smartSession;
    private final Runnable observe = this::update;
    private final Runnable unlock = this::initialize;
    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) { ui.post(() -> { if (networks.add(network) && runtime != null) runtime.auto.model.networkChanged(); }); }
        @Override public void onLost(Network network) { ui.post(() -> { links.remove(network); if (networks.remove(network) && runtime != null) runtime.auto.model.networkChanged(); }); }
        @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
            String value = properties.toString();
            ui.post(() -> {
                String previous = links.put(network, value);
                if (previous != null && !previous.equals(value) && runtime != null) runtime.auto.model.networkChanged();
            });
        }
    };

    static boolean request(Context context) {
        if (!BuildConfig.ARIVPN_EXPERIMENTAL_ALWAYS_ON) return false;
        Intent intent = new Intent(context, AutoConnectService.class);
        try { if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent); else context.startService(intent); return true; }
        catch (RuntimeException ignored) { return false; }
    }

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!BuildConfig.ARIVPN_EXPERIMENTAL_ALWAYS_ON) { stopSelf(); return START_NOT_STICKY; }
        stopRequested |= intent != null && STOP.equals(intent.getAction());
        foreground("Восстанавливаем выбранное подключение…");
        initialize();
        return START_STICKY;
    }

    @SuppressWarnings("deprecation")
    private void initialize() {
        if (stopping) return;
        UserManager users = getSystemService(UserManager.class);
        if (users != null && !users.isUserUnlocked()) {
            foreground("Разблокируй Android для защищённого хранилища");
            ui.removeCallbacks(unlock); ui.postDelayed(unlock, 1000); return;
        }
        if (runtime == null) {
            runtime = VpnRuntime.get(this);
            runtime.auto.observer = observe;
            manager = getSystemService(ConnectivityManager.class);
            if (manager != null) {
                for (Network network : manager.getAllNetworks()) {
                    NetworkCapabilities caps = manager.getNetworkCapabilities(network);
                    if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        networks.add(network);
                        LinkProperties properties = manager.getLinkProperties(network);
                        if (properties != null) links.put(network, properties.toString());
                    }
                }
                manager.registerNetworkCallback(new NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), callback);
            }
        }
        if (stopRequested) {
            stopRequested = false; smartSession = false;
            if (runtime.smart != null) runtime.smart.model.stop();
            runtime.auto.model.stop(null);
        } else if (runtime.smart != null && runtime.smart.model.enabled()) {
            // A system always-on start during a Smart switch must not replay the OFF plan.
            smartSession = true; runtime.auto.model.pause();
        } else runtime.auto.model.resume();
        update();
    }

    private void update() {
        if (runtime == null || stopping) return;
        if (runtime.smart != null && runtime.smart.model.enabled()) {
            smartSession = true;
            foreground(runtime.smart.model.message == null ? "Smart Connect · экспериментальный режим" : runtime.smart.model.message);
            return;
        }
        if (smartSession && !runtime.auto.model.enabled() && !runtime.auto.model.busy()) {
            // Turning Smart OFF stops future attempts; it does not pretend the current TUN stopped.
            stopping = true; stopForeground(true); stopSelf(); return;
        }
        if (!runtime.auto.model.busy() && !runtime.auto.model.enabled()) {
            runtime.stopAllDirect();
            if (!runtime.up && !runtime.busy && !runtime.reality.active() && !runtime.reality.busy() && !runtime.reality.state.equals("WAITING_RESTORE")) {
                stopping = true; stopForeground(true); stopSelf(); return;
            }
        }
        foreground(runtime.auto.model.message == null ? "Автоподключение активно · экспериментальный режим" : runtime.auto.model.message);
    }

    private void foreground(String status) {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "AriVPN автоподключение", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 2, new Intent(this, AutoConnectService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Notification notification = builder.setSmallIcon(R.drawable.ic_arivpn).setContentTitle("AriVPN · автоподключение")
                .setContentText(status).setContentIntent(open).setOngoing(true).addAction(new Notification.Action.Builder(null, "Остановить", stop).build()).build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(1702, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(1702, notification);
    }

    @Override public void onDestroy() {
        ui.removeCallbacks(unlock);
        if (manager != null) try { manager.unregisterNetworkCallback(callback); } catch (RuntimeException ignored) { }
        if (runtime != null) { runtime.auto.observer = null; runtime.auto.model.pause(); }
        super.onDestroy();
    }
}
