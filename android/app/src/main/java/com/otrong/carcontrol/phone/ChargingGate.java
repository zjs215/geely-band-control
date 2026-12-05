package com.otrong.carcontrol.phone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;

/** Tracks the sticky battery status only while a Bluetooth key monitor is running. */
final class ChargingGate {
    enum Plug { NONE, AC, USB, WIRELESS, OTHER }

    private Plug plug = Plug.NONE;
    private BroadcastReceiver receiver;

    void start(Context context, Runnable changed) {
        stop(context);
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent intent) {
                if (updatePlug(intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0))) changed.run();
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        Intent initial = Build.VERSION.SDK_INT >= 33
                ? context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                : context.registerReceiver(receiver, filter);
        if (initial != null) updatePlug(initial.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0));
    }

    void stop(Context context) {
        if (receiver != null) context.unregisterReceiver(receiver);
        receiver = null;
        plug = Plug.NONE;
    }

    boolean updatePlug(int flags) {
        Plug next;
        if ((flags & BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0) next = Plug.WIRELESS;
        else if ((flags & BatteryManager.BATTERY_PLUGGED_AC) != 0) next = Plug.AC;
        else if ((flags & BatteryManager.BATTERY_PLUGGED_USB) != 0) next = Plug.USB;
        else next = flags > 0 ? Plug.OTHER : Plug.NONE;
        if (next == plug) return false;
        plug = next;
        return true;
    }

    Plug plug() { return plug; }
    boolean charging() { return plug != Plug.NONE; }
    boolean blocksAutomation(boolean pauseEnabled) { return pauseEnabled && charging(); }
}
