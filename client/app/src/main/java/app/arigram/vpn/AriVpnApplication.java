package app.arigram.vpn;

import android.app.Application;
import com.wireguard.android.backend.GoBackend;

public final class AriVpnApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        // Registering this callback does not load the Go native library. Each process has
        // its own static callback, but only GoBackend's main-process service invokes it.
        if (BuildConfig.ARIVPN_EXPERIMENTAL_ALWAYS_ON) GoBackend.setAlwaysOnCallback(() -> AutoConnectService.request(this));
    }
}
