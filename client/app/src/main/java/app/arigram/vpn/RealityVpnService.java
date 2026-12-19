package app.arigram.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.InetAddress;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import libXray.DialerController;
import libXray.LibXray;

/** Own process: WireGuard and libXray must never load their Go runtimes together. */
public final class RealityVpnService extends VpnService {
    static final String START = "app.arigram.vpn.START", STOP = "app.arigram.vpn.STOP", SWITCH = "app.arigram.vpn.SWITCH";
    static final int WATCH = 1, UPDATE = 2;
    private static final String CHANNEL = "arivpn_tunnel";
    private static final int NOTIFICATION = 1701;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private final VpnEngineLifecycle lifecycle = new VpnEngineLifecycle(() -> Process.killProcess(Process.myPid()), 30_000, 5_000);
    private final Messenger control = new Messenger(new Handler(Looper.getMainLooper(), this::message));
    private Messenger observer;
    private ParcelFileDescriptor tun;
    private VpnPathHealth health;
    private String state = "IDLE", error = "", nodeName = "", nodeId = "";
    private boolean userStop;
    private long requestId;
    private boolean nativeAttempted;
    private boolean accountTunnel, automatic;
    // Strong references for the complete native lifetime. Registration happens once per process.
    private final DialerController dialer = fd -> protectSocket(fd);
    private final DialerController listener = fd -> protectSocket(fd);

    private boolean protectSocket(long fd) {
        if (stopping.get() || fd < 0 || fd > Integer.MAX_VALUE) return false;
        try { return protect((int) fd); } catch (RuntimeException e) { return false; }
    }

    @Override public IBinder onBind(Intent intent) {
        return SERVICE_INTERFACE.equals(intent.getAction()) ? super.onBind(intent) : control.getBinder();
    }

    private boolean message(Message message) {
        if (message.what == WATCH) { observer = message.replyTo; publish(state, error); return true; }
        return false;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (BuildConfig.ARIVPN_EXPERIMENTAL_ALWAYS_ON && (intent == null
                || (!START.equals(intent.getAction()) && !STOP.equals(intent.getAction()) && !SWITCH.equals(intent.getAction())))) {
            automatic = true;
            if (!started.get() && !stopping.get()) {
                foreground("Восстанавливаем выбранный профиль…");
                publish("WAITING_RESTORE", "");
            }
            if (!AutoConnectService.request(this)) stop("ENGINE_UNAVAILABLE", false);
            return START_NOT_STICKY;
        }
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        long incomingRequest = intent.getLongExtra("request_id", 0);
        if ((STOP.equals(intent.getAction()) || SWITCH.equals(intent.getAction())) && started.get()
                && incomingRequest != 0 && incomingRequest != requestId) return START_NOT_STICKY;
        if (STOP.equals(intent.getAction())) { userStop = true; stop("", true); return START_NOT_STICKY; }
        if (SWITCH.equals(intent.getAction())) {
            if (lockdown()) stop("", true); else publish(state, "LOCKDOWN_REQUIRED");
            return START_NOT_STICKY;
        }
        if (!START.equals(intent.getAction()) || stopping.get() || !started.compareAndSet(false, true)) return START_NOT_STICKY;
        requestId = incomingRequest;
        lifecycle.beginStart();
        foreground("Запускаем защищённый туннель…");
        if (intent.getBooleanExtra("require_lockdown", false) && !lockdown()) {
            stop("LOCKDOWN_REQUIRED", false); return START_NOT_STICKY;
        }
        String profile = intent.getStringExtra("profile");
        String origin = intent.getStringExtra("probe_origin");
        String routing = intent.getStringExtra("routing");
        accountTunnel = intent.getBooleanExtra("account_tunnel", false);
        automatic = BuildConfig.ARIVPN_EXPERIMENTAL_ALWAYS_ON && intent.getBooleanExtra("automatic", false);
        intent.removeExtra("profile");
        publish("STARTING", "");
        int mtu = intent.getIntExtra("mtu", TunnelOptions.DEFAULT_MTU);
        String resolver = intent.getStringExtra("resolver");
        String zones = intent.getStringExtra("zones");
        worker.execute(() -> start(profile, origin, routing, mtu, resolver, zones));
        return START_NOT_STICKY;
    }

    private void start(String profile, String origin, String routing, int mtu, String resolver, String zones) {
        try {
            TunnelOptions options = TunnelOptions.parse(mtu, resolver, zones);
            VpnSubscription subscription = VpnSubscription.parse(profile);
            if (subscription.nodes.size() != 1 || subscription.isExpired(System.currentTimeMillis() / 1000)) {
                throw new VpnInputException(VpnInputException.Code.EXPIRED);
            }
            VpnSubscription.Node node = subscription.nodes.get(0);
            nodeName = node.name; nodeId = node.id;
            String bootstrap = underlyingDns();
            if (stopping.get()) return;
            if (!VpnXrayConfig.CORE_VERSION.equals(invoke("xrayVersion", new JsonObject()).get("version").getAsString())) {
                throw new VpnInputException(VpnInputException.Code.ENGINE_UNAVAILABLE);
            }
            LibXray.registerDialerController(dialer);
            LibXray.registerListenerController(listener);
            LibXray.setDNS(dialer, bootstrap);
            if (stopping.get()) return;
            Builder builder = new Builder().setSession("AriVPN · " + node.name).setMtu(options.mtu)
                    .addAddress("10.73.0.1", 30).addAddress("fd66:6172:6900::1", 126)
                    .addRoute("0.0.0.0", 0).addRoute("::", 0).addDnsServer("10.73.0.2")
                    .addDnsServer("fd66:6172:6900::2");
            try {
                VpnRoutingPolicy.decode(routing).apply(getPackageName(), new VpnRoutingPolicy.Routes() {
                    public void include(String name) throws Exception { builder.addAllowedApplication(name); }
                    public void exclude(String name) throws Exception { builder.addDisallowedApplication(name); }
                });
            } catch (Exception e) { throw new VpnInputException(VpnInputException.Code.ROUTING_UNAVAILABLE); }
            tun = builder.establish();
            if (tun == null || tun.getFd() < 0) throw new VpnInputException(VpnInputException.Code.ENGINE_UNAVAILABLE);
            String config = VpnXrayConfig.protectedTun(subscription, node.id, tun.getFd(), System.currentTimeMillis() / 1000, options);
            JsonObject payload = new JsonObject(); payload.addProperty("xrayJson", config);
            nativeAttempted = true;
            lifecycle.nativeAttempted();
            invoke("runXray", payload);
            if (!invoke("getXrayState", new JsonObject()).get("running").getAsBoolean()) throw new IllegalStateException();
            lifecycle.nativeSucceeded();
            if (stopping.get()) return;
            ui.post(() -> { if (!stopping.get()) { publish("TUN_RUNNING", ""); foreground("VPN-интерфейс работает · связь ещё не проверена"); } });
            if (subscription.expiresAt > 0) {
                long delay = Math.max(0, subscription.expiresAt * 1000 - System.currentTimeMillis());
                lifecycle.expireAfter(delay, () -> ui.post(() -> stop("EXPIRED", true)));
            }
            // No operator origin means no implicit public probe or default-network fallback.
            if (origin != null && !origin.isEmpty() && !stopping.get()) {
                AndroidVpnProbe probe = new AndroidVpnProbe(this, origin, Set.of(InetAddress.getByName("10.73.0.1"),
                        InetAddress.getByName("fd66:6172:6900::1")));
                ui.post(() -> {
                    if (stopping.get()) return;
                    health = new VpnPathHealth(AndroidVpnProbe.dispatch(ui), probe, this::healthChanged);
                    health.start();
                });
            }
        } catch (Exception | LinkageError e) {
            String code = e instanceof VpnInputException ? ((VpnInputException) e).code.name() : "ENGINE_UNAVAILABLE";
            ui.post(() -> stop(code, false));
        }
    }

    private String underlyingDns() throws Exception {
        ConnectivityManager manager = getSystemService(ConnectivityManager.class);
        if (manager != null && manager.getActiveNetwork() != null) {
            Network network = manager.getActiveNetwork();
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            LinkProperties links = manager.getLinkProperties(network);
            if (capabilities != null && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && links != null) {
                for (InetAddress address : links.getDnsServers()) {
                    String host = address.getHostAddress();
                    if (host != null && host.indexOf('%') < 0) return (host.indexOf(':') >= 0 ? "[" + host + "]" : host) + ":53";
                }
            }
        }
        throw new VpnInputException(VpnInputException.Code.FETCH_FAILED);
    }

    private boolean lockdown() {
        return BuildConfig.ARIVPN_EXPERIMENTAL_ALWAYS_ON && Build.VERSION.SDK_INT >= 29 && isLockdownEnabled();
    }

    private void healthChanged() {
        if (stopping.get() || health == null) return;
        if (health.state == VpnPathHealth.State.VERIFIED) {
            publish("HTTPS_VERIFIED", ""); foreground("HTTPS через VPN проверен · " + health.latencyMillis + " мс");
        } else if (health.state == VpnPathHealth.State.DEGRADED) {
            publish("DEGRADED", ""); foreground("HTTPS через VPN не подтверждён · интерфейс сохранён");
        } else {
            publish("HEALTH_CHECKING", ""); foreground("Проверяем HTTPS через VPN…");
        }
    }

    private JsonObject invoke(String method, JsonObject payload) throws Exception {
        JsonObject request = new JsonObject(); request.addProperty("apiVersion", 3);
        request.addProperty("method", method); request.add("payload", payload);
        String raw = LibXray.invoke(request.toString());
        if (raw == null || raw.length() > 16384) throw new IllegalStateException();
        JsonObject response = JsonParser.parseString(raw).getAsJsonObject();
        if (!response.has("success") || !response.get("success").getAsBoolean()) throw new IllegalStateException();
        return response.getAsJsonObject("data");
    }

    private void stop(String reason, boolean normal) {
        if (!stopping.compareAndSet(false, true)) return;
        lifecycle.beginStop();
        publish(reason.isEmpty() ? "STOPPING" : "FAILED", reason);
        if (health != null) health.stop();
        worker.execute(() -> {
            boolean stopped = false;
            try { if (nativeAttempted) invoke("stopXray", new JsonObject()); stopped = true; } catch (Exception | LinkageError ignored) { }
            try { LibXray.resetDNS(); } catch (Exception | LinkageError ignored) { }
            // On native startup failure Core may have closed a borrowed original FD itself.
            // Do not double-close a potentially reused descriptor; process exit closes all handles.
            if (stopped && lifecycle.mayCloseOriginalFd() && tun != null) try { tun.close(); } catch (Exception ignored) { }
            ui.post(() -> {
                publish(reason.isEmpty() ? "STOPPING" : "FAILED", reason);
                stopForeground(true); stopSelf();
                // Fresh process per connection also avoids accumulating native protect callbacks.
            });
            lifecycle.cleanupFinished();
        });
    }

    private void publish(String value, String reason) {
        state = value; error = reason;
        if (observer == null) return;
        Message message = Message.obtain(null, UPDATE);
        Bundle data = new Bundle(); data.putString("state", state); data.putString("error", error);
        data.putString("node", nodeName); data.putString("node_id", nodeId);
        data.putBoolean("account_tunnel", accountTunnel); data.putBoolean("lockdown", lockdown());
        data.putBoolean("user_stop", userStop); data.putLong("request_id", requestId);
        data.putLong("latency_ms", health == null ? -1 : health.latencyMillis);
        data.putLong("checked_at_ms", health == null ? 0 : health.checkedAtMillis);
        data.putInt("health_failures", health == null ? 0 : health.failures);
        message.setData(data);
        try { observer.send(message); } catch (Exception ignored) { observer = null; }
    }

    private void foreground(String status) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(new NotificationChannel(CHANNEL, "AriVPN", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent stopIntent = BuildConfig.ARIVPN_EXPERIMENTAL_ALWAYS_ON ? new Intent(this, AutoConnectService.class).setAction(AutoConnectService.STOP)
                : new Intent(this, RealityVpnService.class).setAction(STOP);
        PendingIntent stop = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Notification notification = builder.setSmallIcon(R.drawable.ic_arivpn).setContentTitle(nodeName == null || nodeName.isEmpty() ? "AriVPN" : "AriVPN · " + nodeName)
                .setContentText(status).setOngoing(true).setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Отключить", stop).build()).build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTIFICATION, notification);
    }

    @Override public void onRevoke() { userStop = true; stop("", true); }
    @Override public void onDestroy() {
        if (started.get() && !stopping.get()) stop("", true);
        super.onDestroy();
    }
}
