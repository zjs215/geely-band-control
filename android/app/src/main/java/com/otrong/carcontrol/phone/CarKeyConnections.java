package com.otrong.carcontrol.phone;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

/** A single system snapshot used for enrollment, reconnection and the final dispatch check. */
record CarKeyConnections(State state, List<GalaxyKeyPeer> peers) {
    enum State {
        READY(""),
        PERMISSION_REQUIRED("请授予附近设备权限后重新检测。"),
        BLUETOOTH_OFF("手机蓝牙已关闭。开启后重新检测。"),
        UNAVAILABLE("暂时无法读取 Android 蓝牙连接。请重新检测。"),
        NO_GATT_CONNECTION("Android 暂未报告已连接的蓝牙设备。如果银河已显示钥匙连接，请重新检测。"),
        NO_RECOGNIZED_VEHICLE("Android 有蓝牙连接，但暂未识别到吉利车机。请核对目标车钥匙连接后重新检测。"),
        MULTIPLE_VEHICLES("检测到多台吉利车机，请仅连接目标车钥匙后重新检测。"),
        NO_USABLE_ADDRESS("Android 有蓝牙连接，但未提供可用的设备地址。");

        final String detail;
        State(String detail) { this.detail = detail; }

        String lynkHint() {
            return switch (this) {
                case NO_GATT_CONNECTION -> "等待领克钥匙连接。";
                case NO_RECOGNIZED_VEHICLE -> "已读取蓝牙连接，未找到名称为 Lynk&CoVehicle 加数字的领克钥匙。";
                case MULTIPLE_VEHICLES -> "检测到多台领克车机，等待唯一的本车连接。";
                default -> detail;
            };
        }

        boolean canOpenOfficialApp() {
            return this == NO_GATT_CONNECTION || this == NO_RECOGNIZED_VEHICLE || this == NO_USABLE_ADDRESS;
        }
    }

    record Candidate(State state, GalaxyKeyPeer peer) {}

    CarKeyConnections(State state) { this(state, List.of()); }

    boolean includes(String address) {
        return address != null && peers.stream().anyMatch(peer -> peer.address().equalsIgnoreCase(address));
    }

    Candidate candidate(GalaxyKeyPeer.Names names) {
        if (state != State.READY) return new Candidate(state, null);
        var vehicles = names.candidates(peers);
        return switch (vehicles.size()) {
            case 0 -> new Candidate(State.NO_RECOGNIZED_VEHICLE, null);
            case 1 -> new Candidate(State.READY, vehicles.get(0));
            default -> new Candidate(State.MULTIPLE_VEHICLES, null);
        };
    }

    @SuppressLint("MissingPermission")
    static CarKeyConnections read(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return new CarKeyConnections(State.UNAVAILABLE);
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            return new CarKeyConnections(State.PERMISSION_REQUIRED);
        }
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        if (manager == null) return new CarKeyConnections(State.UNAVAILABLE);
        try {
            BluetoothAdapter adapter = manager.getAdapter();
            if (adapter == null) return new CarKeyConnections(State.UNAVAILABLE);
            if (!adapter.isEnabled()) return new CarKeyConnections(State.BLUETOOTH_OFF);
            List<BluetoothDevice> devices = new ArrayList<>(manager.getConnectedDevices(BluetoothProfile.GATT));
            try {
                devices.addAll(manager.getConnectedDevices(BluetoothProfile.GATT_SERVER));
            } catch (SecurityException denied) {
                if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) throw denied;
                // Keep the readable client list when this ROM restricts just the server profile.
            } catch (IllegalArgumentException | IllegalStateException unsupportedServerProfile) {
                // Some phones only expose GATT client connections.
            }
            if (devices.isEmpty()) return new CarKeyConnections(State.NO_GATT_CONNECTION);
            List<GalaxyKeyPeer> peers = new ArrayList<>();
            for (BluetoothDevice device : devices) {
                if (device != null && BluetoothAdapter.checkBluetoothAddress(device.getAddress())) {
                    peers.add(new GalaxyKeyPeer(device.getAddress(), device.getName(),
                            isGattCompatibleType(device.getType())));
                }
            }
            return peers.isEmpty() ? new CarKeyConnections(State.NO_USABLE_ADDRESS) : new CarKeyConnections(State.READY, peers);
        } catch (SecurityException denied) {
            return new CarKeyConnections(State.PERMISSION_REQUIRED);
        } catch (IllegalArgumentException | IllegalStateException unavailable) {
            return new CarKeyConnections(State.UNAVAILABLE);
        }
    }

    /** Any peer returned by GATT / GATT_SERVER profiles is connectable over LE unless explicitly classic-only. */
    static boolean isGattCompatibleType(int deviceType) {
        return deviceType != BluetoothDevice.DEVICE_TYPE_CLASSIC;
    }
}
