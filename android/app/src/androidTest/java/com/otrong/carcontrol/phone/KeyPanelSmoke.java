package com.otrong.carcontrol.phone;

import android.app.Instrumentation;
import android.bluetooth.le.ScanSettings;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.ServiceConnection;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import com.otrong.carcontrol.appearance.ThemeConfig;
import com.otrong.carcontrol.appearance.ThemeDialogs;
import com.otrong.carcontrol.appearance.ThemeStyles;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Emulator-only display fixtures, plus a receive-only, address-filtered Android scanner check. */
final class KeyPanelSmoke {
    static String exercise(Instrumentation runner) throws Exception {
        Context context = runner.getTargetContext();
        var app = (GarageApp) context.getApplicationContext();
        ThemeConfig originalTheme = app.phoneTheme();
        var systemTheme = new ThemeConfig(ThemeConfig.Scene.SKY, ThemeConfig.Mode.SYSTEM, ThemeConfig.Variant.DAY, 360, 1080);
        runner.runOnMainSync(() -> app.setPhoneTheme(systemTheme));
        MainActivity activity = (MainActivity) runner.startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        runner.waitForIdleSync();
        try {
            FutureTask<Void> render = new FutureTask<>(() -> {
                var prefs = context.getSharedPreferences("home_display", Context.MODE_PRIVATE);
                boolean lynkFold = prefs.getBoolean("lynkKeyInfoCollapsed", false);
                boolean galaxyFold = prefs.getBoolean("galaxyKeyInfoCollapsed", false);
                boolean show = prefs.getBoolean("bluetooth_key", true);
                prefs.edit().putBoolean("lynkKeyInfoCollapsed", false).putBoolean("galaxyKeyInfoCollapsed", false)
                        .putBoolean("bluetooth_key", true).apply();
                try {
                    checkCards(activity, context);
                } finally {
                    prefs.edit().putBoolean("lynkKeyInfoCollapsed", lynkFold).putBoolean("galaxyKeyInfoCollapsed", galaxyFold)
                            .putBoolean("bluetooth_key", show).apply();
                }
                return null;
            });
            runner.runOnMainSync(render);
            render.get();
            var transport = new BleCarTransport();
            AtomicInteger error = new AtomicInteger(-1);
            try {
                runner.runOnMainSync(() -> transport.startScanning(context, "02:00:00:00:10:01",
                        ScanSettings.SCAN_MODE_BALANCED, (advertisement, sample) -> {}, error::set));
                SystemClock.sleep(1200);
                require(error.get() == -1 && transport.scanning(), "Android scan registration failed: " + error.get());
            } finally {
                runner.runOnMainSync(transport::stopScanning);
            }
            require(!transport.scanning(), "scan still registered");
            return "PASS Galaxy/Lynk card states, disclosure, scan/connection labels and Android scan start/stop.";
        } finally {
            runner.runOnMainSync(() -> {
                activity.finish();
                app.setPhoneTheme(originalTheme);
            });
        }
    }

    static String exerciseWake(Instrumentation runner) throws Exception {
        var wake = new LynkOfficialWake(runner.getTargetContext(), new Handler(Looper.getMainLooper()), state -> {});
        try {
            runner.runOnMainSync(wake::request);
            long deadline = SystemClock.elapsedRealtime() + 6_000;
            do {
                FutureTask<LynkOfficialWake.State> snapshot = new FutureTask<>(wake::state);
                runner.runOnMainSync(snapshot);
                var state = snapshot.get();
                if (state == LynkOfficialWake.State.RESPONDED || state == LynkOfficialWake.State.STARTED) {
                    return "PASS installed official Lynk wake service reported " + state + " to the companion app.";
                }
                require(state == LynkOfficialWake.State.REQUESTED, "official wake: " + state);
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < deadline);
            throw new AssertionError("official wake timed out");
        } finally {
            runner.runOnMainSync(wake::cancel);
        }
    }

    /** Run with the emulator still, the proximity value below 3 cm, and the screen asleep. */
    static String exercisePocketDetector(Instrumentation runner) throws Exception {
        var context = runner.getTargetContext();
        var power = context.getSystemService(PowerManager.class);
        require(power != null && !power.isInteractive(), "emulator screen must be asleep");
        require(PocketDetector.supported(context), "emulator has no proximity or movement sensor");
        var changed = new AtomicInteger();
        var detector = new PocketDetector(context, new Handler(Looper.getMainLooper()),
                () -> false, changed::incrementAndGet, () -> {});
        long start = SystemClock.elapsedRealtime();
        try {
            runner.runOnMainSync(() -> detector.observe(true, start, start, false));
            long deadline = start + 3_000;
            while (changed.get() == 0 && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(30);
            require(changed.get() > 0, "missing Android proximity callback");
            FutureTask<String> covered = new FutureTask<>(() -> detector.status(SystemClock.elapsedRealtime()));
            runner.runOnMainSync(covered);
            require("检测到遮挡，等待手机移动".equals(covered.get()), "stationary cover did not require movement");

            runner.runOnMainSync(() -> detector.update(true, start + 60_001));
            FutureTask<Long> released = new FutureTask<>(detector::coveredSince);
            runner.runOnMainSync(released);
            require(released.get() < 0, "idle sensor listener still provides evidence");
            return "PASS screen-off proximity callback, stationary cover rejection and idle listener release.";
        } finally {
            runner.runOnMainSync(detector::reset);
        }
    }

    /** Uses the installed app for service resolution and a local callback fixture for deterministic lifecycle checks. */
    static void checkWakeCallbacks(Context target) {
        class BindingFixture extends ContextWrapper {
            ServiceConnection bound;
            ComponentName name;
            int releases;
            BindingFixture(Context base) { super(base); }
            @Override public Context getApplicationContext() { return this; }
            @Override public boolean bindService(Intent intent, ServiceConnection conn, int flags) {
                name = intent.getComponent();
                require(name != null && BrandConfig.LYNKCO.packageName.equals(name.getPackageName()), "wake target");
                require(bound == null && flags == Context.BIND_AUTO_CREATE, "unexpected bind");
                bound = conn;
                return true;
            }
            @Override public void unbindService(ServiceConnection conn) {
                require(conn == bound, "released another binding");
                releases++;
                bound = null;
            }
        }
        var fixture = new BindingFixture(target);
        var wake = new LynkOfficialWake(fixture, new Handler(Looper.getMainLooper()), state -> {});
        try {
            wake.request();
            require(wake.state() == LynkOfficialWake.State.REQUESTED, "wake request");
            var first = fixture.bound;
            wake.request();
            require(first == fixture.bound, "duplicate wake");
            first.onServiceConnected(fixture.name, new Binder());
            require(wake.state() == LynkOfficialWake.State.RESPONDED, "official service callback");
            wake.cancel();
            require(fixture.releases == 1, "wake not released");
            wake.request();
            first.onBindingDied(fixture.name);
            require(wake.state() == LynkOfficialWake.State.REQUESTED, "stale wake callback");
            fixture.bound.onNullBinding(fixture.name);
            require(wake.state() == LynkOfficialWake.State.STARTED, "service created without a binder");
            fixture.bound.onServiceDisconnected(fixture.name);
            require(wake.state() == LynkOfficialWake.State.DISCONNECTED && fixture.releases == 2, "wake disconnect");
        } finally {
            wake.cancel();
        }
    }

    private static void checkCards(MainActivity activity, Context context) throws Exception {
        var galaxy = new GalaxyProximity((GarageApp) context.getApplicationContext(),
                context.getSharedPreferences("key_panel_display_fixture", Context.MODE_PRIVATE));
        String identity = "Lynk&CoVehicle007 · 地址尾号 10:01";
        var unbound = new MainActivity.KeyCardContent(MainActivity.KeyStep.KEY, "", "", GalaxyProximity.ScanState.STOPPED,
                null, false, false, false);
        var waiting = show(activity, null, unbound);
        require(find(waiting, "绑定蓝牙钥匙") != null && find(waiting, "靠近自动解锁") == null, "unbound actions");
        var ready = new MainActivity.KeyCardContent(MainActivity.KeyStep.READY, identity, "", GalaxyProximity.ScanState.STOPPED,
                null, false, true, true);
        var panel = show(activity, null, ready);
        require(find(panel, "未监测") != null && find(panel, "启用监测").isEnabled(), "ready state");
        require(find(panel, identity) != null && find(panel, "自动车锁方案") != null, "key details");
        checkPlanEntry(panel, "Lynk");
        require(find(panel, "收起蓝牙钥匙信息").performClick(), "collapse");
        require(find(panel, identity) == null && find(panel, "启用监测") != null, "collapsed content");
        require(find(panel, "展开蓝牙钥匙信息").performClick() && find(panel, identity) != null, "expand");
        save(panel, context, "key-ready-fixture.png");
        var lockOnly = new MainActivity.KeyCardContent(MainActivity.KeyStep.READY, identity, "", GalaxyProximity.ScanState.STOPPED,
                null, false, false, true);
        require(find(show(activity, null, lockOnly), "允许唤醒官方钥匙") == null, "lock-only wake switch");
        String status = "靠近解锁 · 已确认远场，等待稳定靠近\n离开上锁 · 等待确认近场\n解锁方案 · 默认方案 · -70 dBm"
                + "\n官方唤醒 · 领克钥匙服务已响应\n蓝牙链路 · 等待已核对的本车连接";
        var radio = new MainActivity.KeyCardContent(MainActivity.KeyStep.MONITORING, identity, status,
                GalaxyProximity.ScanState.BALANCED, new GalaxyProximity.Signal(false, -88, GalaxyProximityPolicy.Band.FAR),
                false, true, true);
        panel = show(activity, null, radio);
        require(find(panel, "监测中 · 平衡扫描") != null && find(panel, "广播信号 · -88 dBm · 远场") != null, "broadcast status");
        require(find(panel, "停止监测") != null && find(panel, status) != null, "progress and profile");
        save(panel, context, "key-monitoring-fixture.png");
        TextView progress = find(panel, status, TextView.class);
        ScrollView viewport = (ScrollView) progress.getParent().getParent();
        require(viewport.canScrollVertically(1), "additional monitoring details must be reachable");
        viewport.scrollTo(0, progress.getHeight());
        require(viewport.getScrollY() > 0, "could not scroll to the link status");
        var connected = new MainActivity.KeyCardContent(MainActivity.KeyStep.MONITORING, identity, status,
                GalaxyProximity.ScanState.CONNECTED, new GalaxyProximity.Signal(true, -62, GalaxyProximityPolicy.Band.NEAR),
                false, true, true);
        require(find(show(activity, null, connected), "连接态信号 · -62 dBm · 近场") != null, "connection sample");
        panel = show(activity, galaxy, radio);
        require(find(panel, "广播信号 · -88 dBm · 远场") != null
                && find(panel, "离开自动上锁") != null, "Galaxy regression");
        checkPlanEntry(panel, "Galaxy");
        checkPlanDialog(activity, context, true);
        checkPlanDialog(activity, context, false);
        checkPocketMigration(context);
        checkSharedWakeMigration(context);
    }

    private static void checkPlanEntry(View panel, String brand) {
        var title = find(panel, "自动车锁方案", TextView.class);
        var subtitle = find(panel, "地点、时段和控锁设置", TextView.class);
        require(leftAligned(title), brand + " plan entry title");
        require(leftAligned(subtitle), brand + " plan entry subtitle");
        require(find(panel, "口袋补偿", Switch.class) == null && find(panel, "允许唤醒官方钥匙", Switch.class) == null,
                brand + " plan controls belong in the plan settings");
    }

    private static void checkPlanDialog(MainActivity activity, Context context, boolean galaxy) {
        var prefs = context.getSharedPreferences("key_plan_display_fixture_" + galaxy, Context.MODE_PRIVATE);
        prefs.edit().clear().apply();
        var profiles = new GalaxyUnlockProfiles(prefs);
        profiles.setDefaults(new GalaxyUnlockProfiles.Actions(true, -75, true, -85, false));
        var place = new GalaxyUnlockProfiles.Profile("pocket-on", "试验地点",
                new GalaxyUnlockProfiles.Point(31, 120, 20),
                new GalaxyUnlockProfiles.Actions(true, -75, true, -85, true, galaxy), List.of(), "附近小区", true);
        profiles.save(place);
        var sharedWake = new AtomicBoolean();
        var plans = new GalaxyUnlockProfileDialogs(activity, new ThemeDialogs(activity, new ThemeStyles()), profiles,
                () -> {}, galaxy, () -> {}, () -> {}, sharedWake::get, sharedWake::set);
        var list = plans.show();
        try {
            var root = list.getWindow().getDecorView();
            require(leftAligned(find(root, "自动车锁方案", TextView.class)), "plan dialog heading");
            require(leftAligned(find(root, "未匹配地点或时段时使用", TextView.class)), "plan dialog caption");
            require(find(root, "口袋补偿", Switch.class) == null, "pocket switch belongs to an individual plan");
            var wake = find(root, "允许唤醒官方钥匙", Switch.class);
            require(wake != null && wake.isEnabled() && !wake.isChecked(), "shared wake is available on the list");
            require(leftAligned(find(root, "允许唤醒官方钥匙", TextView.class)), "shared wake label alignment");
            var wakeCard = (View) wake.getParent().getParent();
            var content = (LinearLayout) wakeCard.getParent();
            require(content.getParent() instanceof ScrollView && content.getChildAt(content.getChildCount() - 1) == wakeCard,
                    "shared wake is the last item in the plan list");
            wake.performClick();
            require(sharedWake.get(), "shared wake saves immediately");
            require(find(root, "核对车机") != null && find(root, galaxy ? "通知授权" : "打开领克 App") != null,
                    "shared vehicle actions are available from the plan list");
        } finally {
            list.dismiss();
        }
        var placeEditor = plans.editProfile(place);
        try {
            var root = placeEditor.getWindow().getDecorView();
            require(leftAligned(find(root, "编辑自动车锁方案", TextView.class)), "place editor heading");
            var toggle = find(root, "口袋补偿", Switch.class);
            require(leftAligned(find(root, "口袋补偿", TextView.class)), "pocket switch label alignment");
            require(toggle != null && toggle.isChecked(), "place plan shows its saved pocket switch");
            require(find(root, "允许唤醒官方钥匙", Switch.class) == null, "place plan shares the list wake switch");
            var route = find(root, "优先官方通知", Switch.class);
            require(galaxy ? route != null && route.isChecked() : route == null, "notification route is Galaxy-only");
        } finally {
            placeEditor.dismiss();
        }
        var defaults = plans.editDefault();
        try {
            var root = defaults.getWindow().getDecorView();
            require(leftAligned(find(root, "默认方案", TextView.class)), "default editor heading");
            var toggle = find(root, "口袋补偿", Switch.class);
            require(toggle != null && !toggle.isChecked(), "default switch is independent of the place plan");
            require(find(root, "允许唤醒官方钥匙", Switch.class) == null, "default plan shares the list wake switch");
            var route = find(root, "优先官方通知", Switch.class);
            require(galaxy ? route != null && !route.isChecked() : route == null, "default delivery is independent");
            require(toggle.isEnabled() == PocketDetector.supported(context), "pocket sensor availability");
            if (toggle.isEnabled()) {
                toggle.performClick();
                require(toggle.isChecked() && !profiles.defaults().pocketUnlock(), "edits apply only after save");
                toggle.performClick();
                require(!toggle.isChecked(), "plan pocket switch turns off");
            }
        } finally {
            defaults.dismiss();
        }
        var reopened = plans.show();
        try {
            var wake = find(reopened.getWindow().getDecorView(), "允许唤醒官方钥匙", Switch.class);
            require(wake != null && wake.isChecked(), "list still reads the shared setting after editing plans");
        } finally {
            reopened.dismiss();
        }
    }

    private static void checkPocketMigration(Context context) {
        for (int legacyMode : new int[]{1, 2}) {
            var prefs = context.getSharedPreferences("key_plan_migration_" + legacyMode, Context.MODE_PRIVATE);
            prefs.edit().clear().putString("galaxyUnlock.placeProfiles", """
                    [{"id":"home","name":"家里","lat":31,"lon":120,"accuracy":20,"dbm":-72}]
                    """).apply();
            var migrated = new GalaxyUnlockProfiles(prefs, legacyMode, true);
            boolean enabled = legacyMode == 2;
            require(migrated.defaults().pocketUnlock() == enabled, "migrated default pocket switch");
            require(migrated.defaults().preferNotification(), "migrated default route");
            var place = migrated.profiles().get(0);
            require(place.actions().preferNotification(), "migrated place route");
            require(place.actions().pocketUnlock() == enabled && place.actions().unlockDbm() == -72,
                    "migrated place switch and saved distance");
            migrated.setDefaults(new GalaxyUnlockProfiles.Actions(true, -75, false, -85, false));
            var reloaded = new GalaxyUnlockProfiles(prefs, legacyMode, true);
            require(!reloaded.defaults().pocketUnlock(), "migration preserves later default edits");
            require(reloaded.profiles().get(0).actions().pocketUnlock() == enabled,
                    "default edits do not change the place switch");
            require(!reloaded.defaults().preferNotification() && reloaded.profiles().get(0).actions().preferNotification(),
                    "editing the default delivery route leaves the place route independent");
            reloaded.clearPocketUnlock();
            var reset = new GalaxyUnlockProfiles(prefs, legacyMode, true);
            require(!reset.profiles().get(0).actions().pocketUnlock()
                    && reset.profiles().get(0).actions().unlockDbm() == -72
                    && reset.profiles().get(0).actions().preferNotification(),
                    "reset clears the opt-in while preserving the original plan");
        }
    }

    private static void checkSharedWakeMigration(Context context) {
        var galaxy = context.getSharedPreferences("galaxy_shared_wake_fixture", Context.MODE_PRIVATE);
        var lynk = context.getSharedPreferences("lynk_shared_wake_fixture", Context.MODE_PRIVATE);
        var lynkPlans = context.getSharedPreferences("lynk_wake_plans_fixture", Context.MODE_PRIVATE);
        String shared = "sharedWake";
        String legacy = "legacyWake";
        String previousDefault = "galaxyUnlock.defaultOfficialWake";
        galaxy.edit().clear().putBoolean(legacy, true).putBoolean(previousDefault, false).apply();
        lynk.edit().clear().putBoolean(legacy, false).apply();
        lynkPlans.edit().clear().putBoolean(previousDefault, true).apply();
        require(!GalaxyUnlockProfiles.sharedOfficialWake(galaxy, galaxy, shared, legacy),
                "same-store migration respects an explicitly disabled default");
        require(GalaxyUnlockProfiles.sharedOfficialWake(lynk, lynkPlans, shared, legacy),
                "split-store migration reads the previous default");
        lynk.edit().putBoolean(shared, false).apply();
        require(!GalaxyUnlockProfiles.sharedOfficialWake(lynk, lynkPlans, shared, legacy),
                "editing the shared switch overrides the previous plan");
        galaxy.edit().clear().putBoolean(legacy, true).apply();
        require(GalaxyUnlockProfiles.sharedOfficialWake(galaxy, galaxy, shared, legacy),
                "legacy brand switch is restored for pre-0.5.45 upgrades");
    }

    private static boolean leftAligned(TextView view) {
        return view != null && (Gravity.getAbsoluteGravity(view.getGravity(), view.getLayoutDirection())
                & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.LEFT;
    }

    private static LinearLayout show(MainActivity activity, GalaxyProximity galaxy, MainActivity.KeyCardContent content) {
        LinearLayout panel = activity.buildKeyPanelViews(galaxy, () -> content);
        ScrollView root = new ScrollView(activity);
        root.addView(panel);
        activity.setContentView(root);
        return panel;
    }

    private static View find(View view, String label) {
        return find(view, label, View.class);
    }

    private static <T extends View> T find(View view, String label, Class<T> type) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (type.isInstance(view) && (label.contentEquals(view.getContentDescription() == null ? "" : view.getContentDescription())
                || view instanceof TextView text && label.contentEquals(text.getText()))) return type.cast(view);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                T match = find(group.getChildAt(i), label, type);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static void save(View view, Context context, String filename) throws Exception {
        int width = Math.round(360 * context.getResources().getDisplayMetrics().density);
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        view.layout(0, 0, width, view.getMeasuredHeight());
        Bitmap bitmap = Bitmap.createBitmap(width, view.getHeight(), Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bitmap));
        try (FileOutputStream stream = new FileOutputStream(new File(context.getCacheDir(), filename))) {
            require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream), "capture");
        } finally {
            bitmap.recycle();
        }
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
