package com.otrong.carcontrol.phone;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;

import java.util.LinkedHashSet;
import java.util.Set;

/** Relies on Android's protected LE encryption event for an already paired peer. */
final class KeyPeerEncryption {
    private static final int MAX_TRACKED_PEERS = 16;
    private final Set<String> encrypted = new LinkedHashSet<>();
    private BroadcastReceiver receiver;

    @SuppressLint("MissingPermission")
    void start(Context context, Handler main) {
        stop(context);
        if (Build.VERSION.SDK_INT < 36) return;
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_ENCRYPTION_CHANGE);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        BroadcastReceiver listener = new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent intent) {
                if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) {
                    if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                            != BluetoothAdapter.STATE_ON) encrypted.clear();
                    return;
                }
                BluetoothDevice peer = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
                if (peer == null) return;
                int transport = intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, BluetoothDevice.TRANSPORT_AUTO);
                if (transport == BluetoothDevice.TRANSPORT_BREDR) return;
                String address = peer.getAddress();
                boolean verified = transport == BluetoothDevice.TRANSPORT_LE
                        && BluetoothDevice.ACTION_ENCRYPTION_CHANGE.equals(intent.getAction())
                        && intent.getIntExtra(BluetoothDevice.EXTRA_ENCRYPTION_STATUS, -1) == 0
                        && intent.getBooleanExtra(BluetoothDevice.EXTRA_ENCRYPTION_ENABLED, false)
                        && intent.getIntExtra(BluetoothDevice.EXTRA_ENCRYPTION_ALGORITHM, -1)
                        == BluetoothDevice.ENCRYPTION_ALGORITHM_AES;
                try {
                    if (verified && peer.getBondState() == BluetoothDevice.BOND_BONDED) {
                        encrypted.add(address);
                        if (encrypted.size() > MAX_TRACKED_PEERS) encrypted.remove(encrypted.iterator().next());
                    } else encrypted.remove(address);
                } catch (SecurityException unavailable) {
                    encrypted.remove(address);
                }
            }
        };
        try {
            context.registerReceiver(listener, filter, android.Manifest.permission.BLUETOOTH_PRIVILEGED,
                    main, Context.RECEIVER_EXPORTED);
            receiver = listener;
        } catch (SecurityException | IllegalArgumentException unavailable) {
            // Same-address returns still use their existing verification.
        }
    }

    boolean verified(String address) { return encrypted.contains(address); }

    void stop(Context context) {
        if (receiver != null) context.unregisterReceiver(receiver);
        receiver = null;
        encrypted.clear();
    }
}
