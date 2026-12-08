package app.arigram.vpn;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.SystemClock;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;

/** Never falls back to default/physical networking when the requested VPN Network is absent. */
final class AndroidVpnProbe implements VpnPathHealth.Probe {
    private static ThreadPoolExecutor executor(String name) {
        return new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS, new SynchronousQueue<>(), action -> {
            Thread thread = new Thread(action, name); thread.setDaemon(true); return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    }
    // At most one DNS/TLS operation and one cancellation per process, even if a platform call stalls.
    private static final ThreadPoolExecutor IO = executor("arivpn-path-health");
    private static final ThreadPoolExecutor CANCEL = executor("arivpn-path-cancel");
    private final ConnectivityManager networks;
    private final URL url;
    private final Set<InetAddress> addresses;

    AndroidVpnProbe(Context context, String origin, Set<InetAddress> addresses) throws Exception {
        networks = context.getSystemService(ConnectivityManager.class);
        url = VpnHttpsProbe.url(origin);
        this.addresses = new HashSet<>(addresses);
        if (addresses.isEmpty()) throw new IllegalArgumentException();
    }
    static VpnPathHealth.Dispatch dispatch(Handler handler) {
        return new VpnPathHealth.Dispatch() {
            public void post(Runnable action) { handler.post(action); }
            public void later(Runnable action, long millis) { handler.postDelayed(action, millis); }
            public void remove(Runnable action) { handler.removeCallbacks(action); }
            public long elapsedMillis() { return SystemClock.elapsedRealtime(); }
            public long wallMillis() { return System.currentTimeMillis(); }
        };
    }
    private Network ownNetwork() {
        if (networks == null) return null;
        for (Network network : networks.getAllNetworks()) {
            NetworkCapabilities caps = networks.getNetworkCapabilities(network);
            LinkProperties links = networks.getLinkProperties(network);
            if (caps == null || links == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
            Set<InetAddress> found = new HashSet<>();
            for (LinkAddress address : links.getLinkAddresses()) found.add(address.getAddress());
            if (found.containsAll(addresses)) return network;
        }
        return null;
    }
    @Override public VpnPathHealth.Cancel start(VpnPathHealth.Result result) {
        AtomicBoolean cancelled = new AtomicBoolean();
        HttpsURLConnection[] active = new HttpsURLConnection[1];
        Future<?> future = IO.submit(() -> {
            HttpsURLConnection connection = null;
            boolean success = false;
            try {
                Network network = ownNetwork();
                if (network == null || cancelled.get()) return;
                connection = (HttpsURLConnection) network.openConnection(url, Proxy.NO_PROXY);
                synchronized (active) { if (cancelled.get()) return; active[0] = connection; }
                success = VpnHttpsProbe.exchange(connection);
            } catch (Exception ignored) {
                // Only a completed authenticated TLS exchange can report success.
            } finally {
                synchronized (active) { active[0] = null; }
                if (connection != null) connection.disconnect();
                if (!cancelled.get()) result.finish(success);
            }
        });
        return () -> {
            cancelled.set(true); future.cancel(true);
            HttpsURLConnection connection;
            synchronized (active) { connection = active[0]; }
            if (connection != null) try { CANCEL.execute(connection::disconnect); } catch (RuntimeException ignored) { }
        };
    }
}
