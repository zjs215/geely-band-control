package com.mario.lynkband;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.mario.lynkband.transport.PairedDevice;
import com.mario.lynkband.vela.VelaAuthKeys;
import com.xiaomi.xms.wearable.Wearable;
import com.xiaomi.xms.wearable.auth.Permission;
import com.xiaomi.xms.wearable.node.Node;
import com.xiaomi.xms.wearable.tasks.Task;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class FitnessDevicesActivity extends Activity {
    static final String ADDRESS = "selectedFitnessBluetoothAddress";
    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout content;
    private int generation;
    private Node selected;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        content.setPadding(pad, pad, pad, pad);
        scroll.setFitsSystemWindows(true);
        scroll.addView(content);
        setContentView(scroll);
        sync();
    }

    private void page(String title) {
        generation++;
        main.removeCallbacksAndMessages(null);
        content.removeAllViews();
        label(title, 22);
    }

    private void label(String text, int size) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setPadding(0, 6, 0, 12);
        content.addView(view);
    }

    private void button(String title, View.OnClickListener action) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setOnClickListener(action);
        content.addView(button);
    }

    private void sync() {
        selected = null;
        page("运动健康设备");
        label("正在读取当前连接的穿戴设备…", 16);
        query(() -> Wearable.getNodeApi(this).getConnectedNodes(), this::showNodes,
                "无法读取设备。请确认运动健康已连接手表，再重新同步。", 12_000);
    }

    void showNodes(Iterable<Node> nodes) {
        page("运动健康设备");
        Set<String> seen = new HashSet<>();
        if (nodes != null) {
            for (Node node : nodes) {
                if (node == null || node.id == null || node.id.isEmpty() || !seen.add(node.id)) continue;
                String suffix = node.id.substring(Math.max(0, node.id.length() - 4));
                button(deviceName(node) + " · " + suffix, v -> inspect(node));
            }
        }
        label(seen.isEmpty() ? "运动健康当前没有返回设备。请先连接手表，再重新同步。" :
                "列表来自运动健康，仅包含当前连接的设备。", 15);
        button("重新同步", v -> sync());
        button("关闭", v -> finish());
    }

    private static String deviceName(Node node) {
        return node.name == null || node.name.trim().isEmpty() ? "穿戴设备" : node.name;
    }

    private void inspect(Node node) {
        selected = node;
        page(deviceName(node));
        label("正在检查运动健康通信权限…", 16);
        query(() -> Wearable.getAuthApi(this).checkPermission(node.id, Permission.DEVICE_MANAGER), granted -> {
            if (!Boolean.TRUE.equals(granted)) {
                page(deviceName(node));
                label("运动健康尚未授予此设备的通信权限。", 16);
                button("请求通信授权", v -> authorize(node));
                installOptions(node);
                return;
            }
            page(deviceName(node));
            label("通信已授权，正在读取手表端安装状态…", 16);
            query(() -> Wearable.getNodeApi(this).isWearAppInstalled(node.id),
                    installed -> showInstallStatus(node, installed), "通信已授权，暂时无法读取安装状态。", 12_000);
        }, "暂时无法读取此设备的通信权限。", 12_000);
    }

    void showInstallStatus(Node node, Boolean installed) {
        selected = node;
        page(deviceName(node));
        label("通信已授权", 16);
        label(installed == null ? "手表端安装状态未知。" :
                installed ? "手表已安装小领通。" : "手表尚未安装小领通。", 16);
        installOptions(node);
    }

    private void authorize(Node node) {
        page(deviceName(node));
        label("请在运动健康的系统提示中确认此设备的通信授权。", 16);
        query(() -> Wearable.getAuthApi(this).requestPermission(node.id, Permission.DEVICE_MANAGER),
                result -> inspect(node), "通信授权尚未完成。", 90_000);
    }

    private void installOptions(Node node) {
        String address = VelaAuthKeys.normalizeAddress(node.id);
        boolean matched = bondedDevice(this, address) != null;
        if (matched) {
            label(VelaAuthKeys.has(this, address) ? "本机已保存这台表的安装密钥，可以直接选包。" :
                    "首次蓝牙安装需要这台表的 AuthKey。运动健康通信授权仅用于通信。", 15);
        } else {
            label("尚未匹配到唯一的已配对蓝牙地址，选包后请手动选择目标手表。", 15);
        }
        button("选择 RPK", v -> {
            Intent target = new Intent();
            if (matched) target.putExtra(ADDRESS, address);
            setResult(RESULT_OK, target);
            finish();
        });
        button("返回设备列表", v -> sync());
    }

    @SuppressLint("MissingPermission")
    static BluetoothDevice bondedDevice(Context context, String address) {
        if (address == null || !PairedDevice.allowed(context)) return null;
        try {
            BluetoothAdapter adapter = PairedDevice.adapter(context);
            if (adapter != null && adapter.isEnabled()) {
                for (BluetoothDevice device : adapter.getBondedDevices()) {
                    if (address.equalsIgnoreCase(device.getAddress())) return device;
                }
            }
        } catch (SecurityException unavailable) {
            // Permission may have changed while the SDK prompt was open.
        }
        return null;
    }

    private <T> void query(Supplier<Task<T>> request, Consumer<T> success, String failure, long timeoutMs) {
        int ticket = generation;
        Runnable failed = () -> {
            if (ticket != generation || isFinishing() || isDestroyed()) return;
            page(selected == null ? "运动健康设备" : deviceName(selected));
            label(failure, 16);
            if (selected == null) {
                button("重新同步", v -> sync());
                button("关闭", v -> finish());
            } else {
                button("重新检查", v -> inspect(selected));
                installOptions(selected);
            }
        };
        main.postDelayed(failed, timeoutMs);
        try {
            request.get().addOnSuccessListener(value -> main.post(() -> {
                if (ticket == generation && !isFinishing() && !isDestroyed()) success.accept(value);
            })).addOnFailureListener(error -> main.post(failed));
        } catch (RuntimeException unavailable) {
            failed.run();
        }
    }

    @Override public void onBackPressed() {
        if (selected != null) sync();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        generation++;
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
