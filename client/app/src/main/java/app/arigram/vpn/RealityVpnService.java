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
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;
import libXray.DialerController;
import libXray.LibXray;

/** Own process: WireGuard and libXray must never load their Go runtimes together. */
public final class RealityVpnService extends VpnService {
    static final String START = "app.arigram.vpn.START", STOP = "app.arigram.vpn.STOP";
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
    private volatile HttpsURLConnection check;
    private String state = "IDLE", error = "", nodeName = "";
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
                || (!START.equals(intent.getAction()) && !STOP.equals(intent.getAction())))) {
            automatic = true;
            if (!started.get() && !stopping.get()) {
                foreground("Восстанавливаем выбранный профиль…");
                publish("WAITING_RESTORE", "");
            }
            if (!AutoConnectService.request(this)) stop("ENGINE_UNAVAILABLE", false);
            return START_NOT_STICKY;
        }
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        if (STOP.equals(intent.getAction())) { stop("", true); return START_NOT_STICKY; }
        if (!START.equals(intent.getAction()) || !started.compareAndSet(false, true)) return START_NOT_STICKY;
        lifecycle.beginStart();
        foreground("Запускаем защищённый туннель…");
        String profile = intent.getStringExtra("profile");
        String origin = intent.getStringExtra("probe_origin");
        String routing = intent.getStringExtra("routing");
        accountTunnel = intent.getBooleanExtra("account_tunnel", false);
        automatic = BuildConfig.ARIVPN_EXPERIMENTAL_ALWAYS_ON && intent.getBooleanExtra("automatic", false);
        intent.removeExtra("profile");
        publish("STARTING", "");
        worker.execute(() -> start(profile, origin, routing));
        return START_NOT_STICKY;
    }

    private void start(String profile, String origin, String routing) {
        try {
            VpnSubscription subscription = VpnSubscription.parse(profile);
            if (subscription.nodes.size() != 1 || subscription.isExpired(System.currentTimeMillis() / 1000)) {
                throw new VpnInputException(VpnInputException.Code.EXPIRED);
            }
            VpnSubscription.Node node = subscription.nodes.get(0);
            nodeName = node.name;
            String bootstrap = underlyingDns();
            if (stopping.get()) return;
            if (!VpnXrayConfig.CORE_VERSION.equals(invoke("xrayVersion", new JsonObject()).get("version").getAsString())) {
                throw new VpnInputException(VpnInputException.Code.ENGINE_UNAVAILABLE);
            }
            LibXray.registerDialerController(dialer);
            LibXray.registerListenerController(listener);
            LibXray.setDNS(dialer, bootstrap);
            if (stopping.get()) return;
            Builder builder = new Builder().setSession("AriVPN · " + node.name).setMtu(1500)
                    .addAddress("10.73.0.1", 30).addAddress("fd66:6172:6900::1", 126)
                    .addRoute("0.0.0.0", 0).addRoute("::", 0).addDnsServer("10.73.0.2");
            try {
                VpnRoutingPolicy.decode(routing).apply(getPackageName(), new VpnRoutingPolicy.Routes() {
                    public void include(String name) throws Exception { builder.addAllowedApplication(name); }
                    public void exclude(String name) throws Exception { builder.addDisallowedApplication(name); }
                });
            } catch (Exception e) { throw new VpnInputException(VpnInputException.Code.ROUTING_UNAVAILABLE); }
            tun = builder.establish();
            if (tun == null || tun.getFd() < 0) throw new VpnInputException(VpnInputException.Code.ENGINE_UNAVAILABLE);
            String config = VpnXrayConfig.protectedTun(subscription, node.id, tun.getFd(), System.currentTimeMillis() / 1000);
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
            // This process is included in the VPN routes. Only core uplink/DNS sockets are protected.
            // A raw VLESS import has no approved operator origin, so it remains unverified.
            if (origin != null && !origin.isEmpty() && !stopping.get()) probe(origin);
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

    private void probe(String origin) {
        HttpsURLConnection connection = null;
        try {
            // Re-validate the origin without ever sending the subscription token.
            connection = (HttpsURLConnection) new URL(VpnPairingClient.origin(origin) + "/health").openConnection();
            check = connection;
            connection.setInstanceFollowRedirects(false); connection.setUseCaches(false);
            connection.setConnectTimeout(8000); connection.setReadTimeout(8000);
            connection.setRequestProperty("Accept-Encoding", "identity");
            int status = connection.getResponseCode();
            if (status == 200 || status == 204) ui.post(() -> {
                if (!stopping.get()) { publish("HTTPS_VERIFIED", ""); foreground("HTTPS через VPN проверен"); }
            });
        } catch (Exception ignored) {
            // The tunnel remains explicit: no successful probe is invented from core state.
        } finally {
            check = null;
            if (connection != null) connection.disconnect();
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
        HttpsURLConnection active = check;
        if (active != null) new Thread(active::disconnect, "arivpn-probe-cancel").start();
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
        data.putString("node", nodeName); data.putBoolean("account_tunnel", accountTunnel); message.setData(data);
        try { observer.send(message); } catch (Exception ignored) { observer = null; }
    }

    private void foreground(String status) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(new NotificationChannel(CHANNEL, "AriVPN", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent stopIntent = automatic ? new Intent(this, AutoConnectService.class).setAction(AutoConnectService.STOP)
                : new Intent(this, RealityVpnService.class).setAction(STOP);
        PendingIntent stop = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Notification notification = builder.setSmallIcon(R.drawable.ic_arivpn).setContentTitle("AriVPN")
                .setContentText(status).setOngoing(true).setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Отключить", stop).build()).build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTIFICATION, notification);
    }

    @Override public void onRevoke() { stop("", true); }
    @Override public void onDestroy() {
        if (started.get() && !stopping.get()) stop("", true);
        super.onDestroy();
    }
}
