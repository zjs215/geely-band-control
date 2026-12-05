package com.otrong.carcontrol.phone;

import android.bluetooth.le.ScanResult;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.IBinder;

/**
 * Minimal bridge to exported Geely/Galaxy digital-key components.
 * Passes freshly scanned vehicle ScanResult to MiuiService to wake the official BLE key link.
 */
final class GalaxyKeyBridge {
    record WakeAttempt(boolean started, GalaxyKeyWakePolicy.Result result) {}
    private static final String DK_BG_SERVICE_CLASS = "com.geely.digitalkey.service.DigitalKeyBgService";
    private static final String MIUI_SERVICE_CLASS = "com.geely.digitalkey.service.MiuiService";
    private static final String ACTION_DK_START = "com.geely.digitalkey.service.ACTION_START";
    private static final String ACTION_MIUI_GALAXY = "com.geely.digitalkey.service.MiuiService.GALAXY";
    private static final String ACTION_MIUI_CONSUMER = "com.geely.digitalkey.service.MiuiService.GEELY";

    private static boolean bindRegistered;
    private static boolean connected;
    private static Context boundContext;
    private static final ServiceConnection KEEP_ALIVE = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            synchronized (GalaxyKeyBridge.class) { connected = true; }
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            // System keeps the binding alive after onServiceDisconnected; keep bindRegistered so unbindKeepAlive releases it.
            synchronized (GalaxyKeyBridge.class) { connected = false; }
        }

        @Override public void onBindingDied(ComponentName name) {
            unbindKeepAlive(boundContext);
        }
    };

    private GalaxyKeyBridge() {}

    private static synchronized GalaxyKeyWakePolicy.Result bindKeepAlive(Context context) {
        if (bindRegistered) return GalaxyKeyWakePolicy.Result.STARTED;
        Context appContext = context.getApplicationContext();
        String pkg = BrandConfig.GALAXY.packageName;
        try {
            Intent intent = new Intent(ACTION_DK_START);
            intent.setComponent(new ComponentName(pkg, DK_BG_SERVICE_CLASS));
            if (appContext.getPackageManager().resolveService(intent, 0) == null) {
                return GalaxyKeyWakePolicy.Result.UNAVAILABLE;
            }
            bindRegistered = appContext.bindService(intent, KEEP_ALIVE, Context.BIND_AUTO_CREATE);
            if (bindRegistered) boundContext = appContext;
        } catch (SecurityException | IllegalStateException | IllegalArgumentException ignored) {
            bindRegistered = false;
            connected = false;
            boundContext = null;
        }
        return bindRegistered ? GalaxyKeyWakePolicy.Result.STARTED : GalaxyKeyWakePolicy.Result.BLOCKED;
    }

    static synchronized void unbindKeepAlive(Context context) {
        Context target = boundContext != null ? boundContext : (context == null ? null : context.getApplicationContext());
        boolean wasRegistered = bindRegistered;
        bindRegistered = false;
        connected = false;
        boundContext = null;
        if (target == null || !wasRegistered) return;
        try {
            target.unbindService(KEEP_ALIVE);
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            // Already unbound by the system.
        }
    }

    static boolean officialAppAvailable(Context context, String packageName) {
        try {
            var info = context.getPackageManager().getApplicationInfo(packageName, 0);
            return info.enabled && (info.flags & ApplicationInfo.FLAG_SUSPENDED) == 0;
        } catch (PackageManager.NameNotFoundException | SecurityException unavailable) {
            return false;
        }
    }

    static WakeAttempt wakeOfficialService(Context context, ScanResult scanResult) {
        var binding = bindKeepAlive(context);
        ComponentName service = new ComponentName(BrandConfig.GALAXY.packageName, MIUI_SERVICE_CLASS);
        var result = MiuiKeyService.start(context, service, ACTION_MIUI_GALAXY, scanResult);
        if (result != GalaxyKeyWakePolicy.Result.STARTED) {
            result = MiuiKeyService.start(context, service, ACTION_MIUI_CONSUMER, scanResult);
        }
        return new WakeAttempt(result == GalaxyKeyWakePolicy.Result.STARTED,
                result == GalaxyKeyWakePolicy.Result.STARTED ? binding : result);
    }
}
