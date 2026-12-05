package com.otrong.carcontrol.phone;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Default BLE + ACL implementation of {@link CarTransport} filtered to a single bound address. */
final class BleCarTransport implements CarTransport {
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private ScanCallback scanCallback;
    private BroadcastReceiver aclReceiver;
    private boolean aclConnected;
    private final VehicleBeaconVerifier scanTimestamps = new VehicleBeaconVerifier();

    @Override public boolean supported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
    }

    @SuppressLint("MissingPermission")
    @Override public List<Peer> connectedPeers(Context context) {
        List<Peer> result = new ArrayList<>();
        if (!supported() || GalaxyKeyScan.missingPermissions(context).length != 0) return result;
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        if (manager == null) return result;
        try {
            for (BluetoothDevice device : manager.getConnectedDevices(BluetoothProfile.GATT)) {
                if (device.getBondState() != BluetoothDevice.BOND_BONDED) continue;
                String address = device.getAddress();
                if (!BluetoothAdapter.checkBluetoothAddress(address)) continue;
                String name = device.getName();
                String label = name == null || name.trim().isEmpty() ? "未命名的已配对设备" : name;
                result.add(new Peer(address, label + " · 尾号 " + address.substring(address.length() - 5)));
            }
        } catch (SecurityException | IllegalStateException unavailable) {
            result.clear();
        }
        return result;
    }

    @SuppressLint("MissingPermission")
    @Override public boolean isConnected(Context context, String address) {
        if (!BluetoothAdapter.checkBluetoothAddress(address)) return false;
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        if (manager == null) return false;
        try {
            BluetoothAdapter current = manager.getAdapter();
            if (current == null || !current.isEnabled()) return false;
            BluetoothDevice device = current.getRemoteDevice(address);
            return profileConnected(manager, device, BluetoothProfile.GATT)
                    || profileConnected(manager, device, BluetoothProfile.GATT_SERVER);
        } catch (SecurityException | IllegalArgumentException | IllegalStateException unavailable) {
            return false;
        }
    }

    @SuppressLint("MissingPermission")
    private static boolean profileConnected(BluetoothManager manager, BluetoothDevice device, int profile) {
        try {
            if (manager.getConnectionState(device, profile) == BluetoothProfile.STATE_CONNECTED) return true;
        } catch (SecurityException | IllegalArgumentException | IllegalStateException unavailable) {
            // Some phones expose only the connected device list for this profile.
        }
        try {
            return manager.getConnectedDevices(profile).contains(device);
        } catch (SecurityException | IllegalArgumentException | IllegalStateException unavailable) {
            return false;
        }
    }

    @SuppressLint("MissingPermission")
    @Override public void start(Context context, String address, Listener listener) {
        stop(context);
        if (GalaxyKeyScan.missingPermissions(context).length != 0) {
            listener.onError("缺少附近设备权限");
            return;
        }
        try {
            observeConnection(context, address, connected -> listener.onAclStateChanged(address, connected));
            startScanning(context, address, ScanSettings.SCAN_MODE_LOW_LATENCY, (ad, sample) -> {
                listener.onAdvertisement(ad, sample);
                listener.onSample(sample);
            }, code -> listener.onError("蓝牙扫描失败（系统错误 " + code + "）"));
        } catch (SecurityException | IllegalStateException | IllegalArgumentException unavailable) {
            stop(context);
            listener.onError("蓝牙扫描不可用，请核对权限和蓝牙状态");
        }
    }

    void startScanning(Context context, String address, int mode, BiConsumer<ScanResult, Sample> samples, IntConsumer error) {
        startScanning(context, address, "", mode, samples, error);
    }

    /** Filtered scans let Android deliver results with the display off. */
    @SuppressLint("MissingPermission")
    void startScanning(Context context, String address, String reconnectName, int mode,
                       BiConsumer<ScanResult, Sample> samples, IntConsumer error) {
        stopScanning();
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        adapter = manager == null ? null : manager.getAdapter();
        scanner = adapter == null ? null : adapter.getBluetoothLeScanner();
        if (scanner == null) throw new IllegalStateException("Bluetooth scanner unavailable");
        scanCallback = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult result) {
                if (scanCallback != this || result == null || result.getDevice() == null) return;
                String seen;
                try {
                    seen = result.getDevice().getAddress();
                } catch (SecurityException denied) {
                    stopScanning();
                    error.accept(0);
                    return;
                }
                if (!address.equals(seen)
                        && !KeyReconnectDiscovery.matchesName(reconnectName, advertisedName(result))) return;
                long timestamp = result.getTimestampNanos();
                long at = timestamp / 1_000_000;
                long now = SystemClock.elapsedRealtime();
                if (at > now || !scanTimestamps.newTimestamp(seen, timestamp)) return;
                samples.accept(result, new Sample(seen, result.getRssi(), at, now, "ble_scan"));
            }

            @Override public void onBatchScanResults(List<ScanResult> results) {
                if (results != null) for (var result : results) onScanResult(0, result);
            }

            @Override public void onScanFailed(int code) {
                if (scanCallback != this) return;
                stopScanning();
                error.accept(code);
            }
        };
        var settings = new ScanSettings.Builder().setScanMode(mode).setReportDelay(0).build();
        try {
            scanner.startScan(scanFilters(address, reconnectName), settings, scanCallback);
        } catch (RuntimeException failed) {
            stopScanning();
            throw failed;
        }
    }

    static List<ScanFilter> scanFilters(String address, String reconnectName) {
        var bound = new ScanFilter.Builder().setDeviceAddress(address).build();
        return reconnectName.isEmpty() ? List.of(bound)
                : List.of(bound, new ScanFilter.Builder().setDeviceName(reconnectName).build());
    }

    static String advertisedName(ScanResult result) {
        return result.getScanRecord() == null ? null : result.getScanRecord().getDeviceName();
    }

    static VehicleBeaconVerifier.Verdict verifyGalaxyBeacon(VehicleBeaconVerifier verifier, ScanResult result,
                                                            String address, String boundName, boolean bound) {
        var record = result.getScanRecord();
        return verifier.verifyGalaxy(address, result.getTimestampNanos(), boundName, advertisedName(result), bound,
                record == null ? null : record.getManufacturerSpecificData(VehicleBeaconVerifier.GEELY),
                record == null ? null : record.getManufacturerSpecificData(VehicleBeaconVerifier.COMPAT),
                record == null ? null : record.getManufacturerSpecificData(VehicleBeaconVerifier.LEGACY));
    }

    boolean scanning() { return scanCallback != null; }

    void observeConnection(Context context, String address, Consumer<Boolean> onConnection) {
        aclConnected = isConnected(context, address);
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        aclReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent intent) {
                if (aclReceiver != this || intent == null) return;
                BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (device == null || !address.equals(device.getAddress())) return;
                String action = intent.getAction();
                if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                    aclConnected = true;
                    onConnection.accept(true);
                } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
                    aclConnected = false;
                    onConnection.accept(false);
                }
            }
        };
        context.registerReceiver(aclReceiver, filter);
    }

    boolean aclConnected() { return aclConnected; }

    @SuppressLint("MissingPermission")
    @Override public void stop(Context context) {
        if (aclReceiver != null) {
            try {
                context.unregisterReceiver(aclReceiver);
            } catch (IllegalArgumentException ignored) {
                // Already unregistered.
            }
            aclReceiver = null;
        }
        stopScanning();
        aclConnected = false;
        scanTimestamps.clear();
    }

    @SuppressLint("MissingPermission")
    void stopScanning() {
        ScanCallback old = scanCallback;
        scanCallback = null;
        if (scanner != null && old != null) {
            try {
                scanner.stopScan(old);
            } catch (SecurityException | IllegalStateException unavailable) {
                // Revocation and Bluetooth shutdown also end the scan in the system.
            }
        }
        scanner = null;
        adapter = null;
    }
}
