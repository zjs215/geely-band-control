package com.otrong.carcontrol.phone;

import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restores an owner-enabled Bluetooth key monitor after reboot, app upgrade, unlock, or Bluetooth recovery. */
public final class KeyMonitorRestartReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)
                && intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) != BluetoothAdapter.STATE_ON) {
            return;
        }
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || Intent.ACTION_USER_UNLOCKED.equals(action)
                || BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
            GarageApp app = (GarageApp) context.getApplicationContext();
            app.tryResumeKeyMonitoring();
            MiHomeNotificationListener.recoverIfNeeded(app);
        }
    }
}
