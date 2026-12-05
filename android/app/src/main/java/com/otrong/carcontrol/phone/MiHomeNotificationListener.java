package com.otrong.carcontrol.phone;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

public class MiHomeNotificationListener extends NotificationListenerService {
    private static final long REBIND_DELAY_MS = 1_500L;
    private static final long RECOVERY_TIMEOUT_MS = 2_500L;
    private static final long COMPONENT_TOGGLE_COOLDOWN_MS = 30_000L;

    private static Handler mainHandler;
    private static MiHomeNotificationListener bound;
    private static long lastComponentToggleMs;
    private static Runnable pendingRebind;
    private static Runnable pendingRecovery;
    private boolean readingGalaxyKey;

    private static Handler mainHandler() {
        if (mainHandler == null) mainHandler = new Handler(Looper.getMainLooper());
        return mainHandler;
    }

    private static ComponentName componentName(Context context) {
        return new ComponentName(context, com.garage.bandcontrol.MiHomeNotificationListener.class);
    }

    static boolean hasAccess(Context context) {
        return context.getSystemService(NotificationManager.class)
                .isNotificationListenerAccessGranted(componentName(context));
    }

    static void syncBinding(GarageApp app) {
        MiHomeNotificationListener current = bound;
        if (current != null) {
            cancelPendingRecovery();
            current.syncGalaxyKey();
            return;
        }
        if (app.needsNotificationListener() && hasAccess(app)) {
            requestRebindAndScheduleRecovery(app);
        }
    }

    private static void requestRebindAndScheduleRecovery(Context context) {
        Context appContext = context.getApplicationContext();
        ComponentName component = componentName(appContext);
        requestRebindSafely(component);
        if (pendingRecovery != null) return;
        pendingRecovery = () -> {
            pendingRecovery = null;
            if (bound != null || !hasAccess(appContext)) return;
            long now = SystemClock.elapsedRealtime();
            if (!canToggleComponent(now, lastComponentToggleMs)) return;
            lastComponentToggleMs = now;
            toggleComponentBinding(appContext, component);
            requestRebindSafely(component);
        };
        mainHandler().postDelayed(pendingRecovery, RECOVERY_TIMEOUT_MS);
    }

    static boolean canToggleComponent(long nowElapsedMs, long lastToggleElapsedMs) {
        return lastToggleElapsedMs == 0L || nowElapsedMs - lastToggleElapsedMs >= COMPONENT_TOGGLE_COOLDOWN_MS;
    }

    private static void toggleComponentBinding(Context context, ComponentName component) {
        PackageManager pm = context.getPackageManager();
        pm.setComponentEnabledSetting(component,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
        pm.setComponentEnabledSetting(component,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
    }

    private static void requestRebindSafely(ComponentName component) {
        try {
            requestRebind(component);
        } catch (RuntimeException ignored) {
        }
    }

    private static void scheduleRebind(Context context) {
        Context appContext = context.getApplicationContext();
        Handler handler = mainHandler();
        if (pendingRebind != null) handler.removeCallbacks(pendingRebind);
        pendingRebind = () -> {
            pendingRebind = null;
            if (bound == null && hasAccess(appContext)) {
                requestRebindAndScheduleRecovery(appContext);
            }
        };
        handler.postDelayed(pendingRebind, REBIND_DELAY_MS);
    }

    private static void cancelPendingRecovery() {
        if (pendingRebind == null && pendingRecovery == null) return;
        Handler handler = mainHandler();
        if (pendingRebind != null) {
            handler.removeCallbacks(pendingRebind);
            pendingRebind = null;
        }
        if (pendingRecovery != null) {
            handler.removeCallbacks(pendingRecovery);
            pendingRecovery = null;
        }
    }

    @Override public void onListenerConnected() {
        bound = this;
        cancelPendingRecovery();
        app().setVoiceListenerConnected(true);
        syncGalaxyKey();
    }

    private void syncGalaxyKey() {
        boolean needed = app().usesGalaxyKeyNotifications();
        if (readingGalaxyKey == needed) return;
        readingGalaxyKey = needed;
        if (needed) refreshGalaxyKeyNotifications();
        else app().galaxyKeyNotifications.clear();
    }

    static void refreshGalaxyKeyNotifications() {
        MiHomeNotificationListener current = bound;
        if (current == null || !current.readingGalaxyKey || !current.app().usesGalaxyKeyNotifications()) return;
        current.refreshKeyNotifications(current.app().galaxyKeyNotifications);
    }

    /** Optional identity evidence from an already enabled listener. Does not dispatch notification actions. */
    static boolean identifiesCurrentKeyPeer(BrandConfig brand, String address) {
        MiHomeNotificationListener listener = bound;
        if (listener == null || !listener.app().voiceListenerConnected() || listener.app().brand != brand) return false;
        var notices = new OfficialKeyNotifications(brand.packageName);
        listener.refreshKeyNotifications(notices);
        return notices.identifies(address, System.currentTimeMillis());
    }

    private void refreshKeyNotifications(OfficialKeyNotifications notices) {
        try {
            StatusBarNotification[] active = getActiveNotifications();
            notices.clear();
            if (active != null) {
                for (StatusBarNotification notice : active) notices.update(this, notice);
            }
        } catch (SecurityException | IllegalStateException unavailable) {
            notices.clear();
        }
    }

    @Override public void onListenerDisconnected() {
        clearBinding();
        if (app().needsNotificationListener() && hasAccess(this)) {
            scheduleRebind(this);
        }
    }

    @Override public void onDestroy() {
        clearBinding();
        super.onDestroy();
    }

    private void clearBinding() {
        if (bound != this) return;
        bound = null;
        readingGalaxyKey = false;
        app().galaxyKeyNotifications.clear();
        app().setVoiceListenerConnected(false);
    }

    @Override public void onNotificationPosted(StatusBarNotification posted) {
        if (bound != this) return;
        GarageApp app = app();
        String source = posted.getPackageName();
        if (BrandConfig.LYNKCO.packageName.equals(source) && app.brand == BrandConfig.LYNKCO) {
            app.lynkKey.verifyCurrentOfficialPeer();
            return;
        }
        if (BrandConfig.GALAXY.packageName.equals(source)) {
            if (readingGalaxyKey && app.usesGalaxyKeyNotifications()) app.galaxyKeyNotifications.update(this, posted);
            return;
        }
        if (!app.listensForVoice(source)) return;
        if (OppoVoiceAdapter.PACKAGE.equals(source) && Build.VERSION.SDK_INT >= 29
                && (!source.equals(posted.getOpPkg()) || !ModuleRegistry.Voice.OPPO.matchesUid(this, posted.getUid()))) return;
        Notification notification = posted.getNotification();
        Bundle extras = notification.extras;
        if (extras == null || (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        boolean handled = app.onVoiceNotification(new VoiceAdapter.Notice(source, posted.getKey(), posted.getPostTime(),
                extras.getCharSequence(Notification.EXTRA_TEXT), extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
                extras.getCharSequence(Notification.EXTRA_TITLE)));
        if (handled && MiHomeVoice.isSource(source) && posted.isClearable()) {
            dismissHandledMiHomeNotification(posted);
        }
    }

    private void dismissHandledMiHomeNotification(StatusBarNotification posted) {
        String key = posted.getKey();
        try {
            StatusBarNotification[] active = getActiveNotifications(new String[]{key});
            // A replacement can reuse the same key while the command is being handled.
            if (active != null && active.length == 1 && active[0].getPostTime() == posted.getPostTime()) {
                cancelNotification(key);
            }
        } catch (SecurityException | IllegalStateException unavailable) {
            Log.w("MiHomeNotification", "Unable to dismiss processed Mi Home notification", unavailable);
        }
    }

    @Override public void onNotificationRemoved(StatusBarNotification removed) {
        if (bound != this) return;
        String source = removed.getPackageName();
        if (readingGalaxyKey && BrandConfig.GALAXY.packageName.equals(source)) {
            app().galaxyKeyNotifications.remove(removed.getKey());
        }
    }

    private GarageApp app() { return (GarageApp) getApplication(); }
}
