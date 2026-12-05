package com.otrong.carcontrol.phone;

import android.bluetooth.le.ScanResult;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/** Passes the Android scan result to the official app's MiuiService. */
final class MiuiKeyService {
    private MiuiKeyService() {}

    static GalaxyKeyWakePolicy.Result start(Context context, ComponentName component, String action, ScanResult scanResult) {
        Intent intent = new Intent(action).setComponent(component)
                .putExtra("setCarId", "")
                .putExtra("ScanResult", scanResult);
        try {
            return context.startService(intent) != null
                    ? GalaxyKeyWakePolicy.Result.STARTED : GalaxyKeyWakePolicy.Result.UNAVAILABLE;
        } catch (SecurityException | IllegalStateException | IllegalArgumentException denied) {
            return GalaxyKeyWakePolicy.Result.BLOCKED;
        }
    }
}
