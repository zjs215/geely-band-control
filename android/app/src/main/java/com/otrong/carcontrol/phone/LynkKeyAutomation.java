package com.otrong.carcontrol.phone;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Owns the reviewed vehicle and the explicitly started monitoring session. */
final class LynkKeyAutomation {
    private static final String ADDRESS = "lynkKeyAddress";
    private static final String UNLOCK = "lynkKeyAutoUnlock";
    private static final String LOCK = "lynkKeyAutoLock";
    private static final String WAKE = "lynkKeySharedAllowWake";
    private static final String LEGACY_WAKE = "lynkReviewedKeyAllowWake";
    private static final String POCKET_UNLOCK = "lynkKeyPocketUnlock";
    // Reuse the 0.5.29 top-card review so an upgrade does not require another widget binding.
    private static final String WIDGET_ID = "lynkKeyWidgetId";
    private static final String WIDGET_SIGNATURE = "lynkKeyWidgetSignature";
    private static final String CONFIRMED_ADDRESSES = "lynkKeyConfirmedAddresses";
    private static final String REVIEWED_NAME = "lynkReviewedPeerName";
    private static final String REVIEWED_HISTORY = "lynkOwnerReviewedAddressesV2";
    private static final String MONITORING = "lynkKeyMonitoringEnabled";
    static final String RUN_ID = "lynkKeyRunId";

    record Run(long id, String address, boolean unlock, boolean lock) {
        boolean enabled(ControlDirection direction) {
            return direction == ControlDirection.UNLOCK ? unlock : direction == ControlDirection.LOCK && lock;
        }
    }

    record ReviewedWidget(int id, String signature) {}

    enum CardState {
        READY(""), UNAUTHORIZED("请在首页绑定顶部领克小组件并开启车控授权"),
        LOADING("等待顶部小组件加载车辆信息"), NEEDS_REVIEW("请核对本车与首页顶部小组件");
        final String hint;
        CardState(String hint) { this.hint = hint; }

        static CardState compare(ReviewedWidget top, int savedId, String savedSignature) {
            if (top.id() != savedId) return NEEDS_REVIEW;
            if (top.signature().isEmpty()) return LOADING;
            return GalaxyWidgets.sameAppVersionAndCarImage(savedSignature, top.signature()) ? READY : NEEDS_REVIEW;
        }
    }

    private final GarageApp app;
    private final SharedPreferences prefs;
    private final LynkKeyLink link = new LynkKeyLink();
    private final BleCarTransport transport = new BleCarTransport();
    private GalaxyUnlockProfiles unlockProfiles;
    private Run run;
    private long nextId;
    private String status = "";
    private GalaxyProximity.Signal signal;
    private GalaxyProximity.ScanState scanState = GalaxyProximity.ScanState.STOPPED;
    private Runnable monitorObserver;
    private List<CarProximityEngine.TransitionEntry> connectedTransitions = List.of();
    private List<CarProximityEngine.TransitionEntry> broadcastTransitions = List.of();

    LynkKeyAutomation(GarageApp app, SharedPreferences prefs) {
        this.app = app;
        this.prefs = prefs;
    }

    boolean supported() { return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && GalaxyKeyScan.supported(app); }
    Run run() { return run; }
    String address() { return prefs.getString(ADDRESS, ""); }
    boolean unlock() { return prefs.getBoolean(UNLOCK, false); }
    boolean lock() { return prefs.getBoolean(LOCK, false); }
    String status() { return status; }
    GalaxyProximity.Signal signal() { return signal; }
    GalaxyProximity.ScanState scanState() { return scanState; }
    void setMonitorObserver(Runnable observer) { monitorObserver = observer; }
    void recheckMonitoring() {
        if (run != null && monitorObserver != null) monitorObserver.run();
        app.changed();
    }
    List<CarProximityEngine.TransitionEntry> recentTransitions() {
        var all = new ArrayList<CarProximityEngine.TransitionEntry>();
        appendTransitions(all, connectedTransitions, "连接态");
        appendTransitions(all, broadcastTransitions, "广播测距");
        all.sort(Comparator.comparingLong(CarProximityEngine.TransitionEntry::timeMs));
        return List.copyOf(all.subList(Math.max(0, all.size() - CarProximityEngine.TRANSITION_LIMIT), all.size()));
    }

    private static void appendTransitions(List<CarProximityEngine.TransitionEntry> out,
                                          List<CarProximityEngine.TransitionEntry> entries, String source) {
        for (var entry : entries) out.add(new CarProximityEngine.TransitionEntry(entry.timeMs(),
                entry.fromState(), entry.toState(), source + " · " + entry.detail()));
    }

    String savedKeyLabel() {
        String active = address();
        return BluetoothAdapter.checkBluetoothAddress(active)
                ? savedName() + " · 地址尾号 " + active.substring(active.length() - 5) : "";
    }

    private GalaxyKeyAddresses reviewedAddresses() {
        return LynkKeyLink.reviewedAddresses(savedName(), prefs.getString(REVIEWED_HISTORY, ""));
    }

    boolean addressReviewed() {
        return BluetoothAdapter.checkBluetoothAddress(address()) && !reviewedAddresses().encode().isEmpty();
    }
    boolean verifiedAddress(String address) { return reviewedAddresses().contains(address); }
    String savedName() { return prefs.getString(REVIEWED_NAME, ""); }

    String reviewedScanAddress(Run selected) {
        var addresses = reviewedAddresses();
        return addresses.contains(selected.address()) ? selected.address() : addresses.mostRecent();
    }

    CarKeyConnections.Candidate candidate(CarKeyConnections snapshot) {
        return snapshot.candidate(GalaxyKeyPeer.Names.LYNK);
    }

    LynkKeyLink.Match checkAddress(CarKeyConnections snapshot, long now) {
        if (!addressReviewed() || !matchesWidget()) {
            link.clear();
            return LynkKeyLink.Match.OFFLINE;
        }
        String active = address();
        var reviewed = reviewedAddresses();
        var match = link.observe(snapshot, new GalaxyKeyPeer(active, savedName(), true), reviewed,
                () -> transport.isConnected(app, active), now);
        var peer = candidate(snapshot).peer();
        if (match == LynkKeyLink.Match.RESTORED && peer != null) {
            boolean previouslyReviewed = reviewed.contains(peer.address());
            if (previouslyReviewed || GalaxyKeyPeer.Names.LYNK.isFullName(savedName())) {
                reviewed = new GalaxyKeyAddresses(peer.address(), reviewed.encode());
            }
            prefs.edit().putString(REVIEWED_HISTORY, reviewed.encode()).putString(ADDRESS, peer.address()).apply();
            link.clear();
            signal = null;
            if (run != null) run = new Run(++nextId, peer.address(), run.unlock(), run.lock());
            status = previouslyReviewed ? "已恢复核对过的车机连接" : "已自动核对并恢复同名车机地址";
            verifyCurrentOfficialPeer();
        }
        return match;
    }

    void verifyCurrentOfficialPeer() {
        String active = address();
        if ((!app.phoneVisible() && run == null) || active.isEmpty() || !addressReviewed() || verifiedAddress(active)
                || !matchesWidget() || !MiHomeNotificationListener.identifiesCurrentKeyPeer(BrandConfig.LYNKCO, active)) return;
        // A connected notice with no device, another address or a conflicting live car cannot vouch for a rotation.
        if (!LynkKeyLink.matchesConnectedPeer(CarKeyConnections.read(app), active, savedName())) return;
        var history = new GalaxyKeyAddresses(active, reviewedAddresses().encode());
        prefs.edit().putString(REVIEWED_HISTORY, history.encode()).apply();
        status = "领克钥匙已核对新的本车地址";
        app.changed();
    }

    void clearObservation() { link.clear(); }

    boolean matchesReviewedName(GalaxyKeyPeer peer) {
        return addressReviewed() && GalaxyKeyPeer.Names.LYNK.fullMatch(savedName(), peer);
    }

    String diagnostic() {
        var snapshot = CarKeyConnections.read(app);
        int count = GalaxyKeyPeer.Names.LYNK.candidates(snapshot.peers()).size();
        long le = snapshot.peers().stream().filter(GalaxyKeyPeer::lowEnergy).map(GalaxyKeyPeer::address).distinct().count();
        long named = snapshot.peers().stream().filter(peer -> peer.lowEnergy() && !peer.name().isEmpty())
                .map(GalaxyKeyPeer::address).distinct().count();
        return "领克钥匙连接: " + candidate(snapshot).state().name() + " | 低功耗连接: " + le
                + " | 可读名称: " + named + " | 名称匹配: " + count
                + " | 绑定地址在线: " + snapshot.includes(address()) + " | 本车地址已核对: " + verifiedAddress(address())
                + " | 已启动监测: " + (run != null) + " | 扫描: " + scanState.label
                + " | 信号: " + (signal == null ? "暂无有效样本" : signal.label()) + "\n";
    }

    boolean matchesBroadcast(Run selected, String address, String observedName) {
        return current(selected) && verifiedAddress(address)
                && LynkKeyLink.matchesAdvertisement(selected.address(), savedName(), address, observedName);
    }

    boolean connectedForControl(Run selected) {
        return current(selected) && matchesWidget() && LynkKeyLink.canControl(CarKeyConnections.read(app),
                selected.address(), savedName(), reviewedAddresses());
    }

    boolean readyForDisconnectLock(Run selected) {
        if (!current(selected) || !matchesWidget() || !verifiedAddress(selected.address())) return false;
        var candidate = candidate(CarKeyConnections.read(app));
        return candidate.state() == CarKeyConnections.State.NO_GATT_CONNECTION
                || candidate.state() == CarKeyConnections.State.READY && candidate.peer() == null;
    }

    boolean officialWakeEnabled() {
        return GalaxyUnlockProfiles.sharedOfficialWake(prefs, planPreferences(), WAKE, LEGACY_WAKE);
    }

    void setOfficialWakeEnabled(boolean enabled) {
        if (app.brand != BrandConfig.LYNKCO || !addressReviewed() || officialWakeEnabled() == enabled) return;
        prefs.edit().putBoolean(WAKE, enabled).apply();
        recheckMonitoring();
    }

    private SharedPreferences planPreferences() {
        return app.getSharedPreferences("lynkUnlockProfiles", Context.MODE_PRIVATE);
    }

    GalaxyUnlockProfiles unlockProfiles() {
        if (unlockProfiles == null) {
            unlockProfiles = new GalaxyUnlockProfiles(planPreferences(), prefs.getInt(POCKET_UNLOCK, 0));
        }
        return unlockProfiles;
    }

    ReviewedWidget topCard() {
        if (app.brand != BrandConfig.LYNKCO || !app.isArmed()) return null;
        var card = app.widgets.primary();
        String signature = app.widgets.keyCardSignature(app.widgets.providerIdentity());
        return card == null || signature.isEmpty() ? null : new ReviewedWidget(card.id, signature);
    }

    CardState cardState() {
        if (app.brand != BrandConfig.LYNKCO || app.widgets == null) return CardState.UNAUTHORIZED;
        var card = app.widgets.primary();
        if (card == null) {
            int savedId = prefs.getInt(WIDGET_ID, -1);
            return app.hasDeferredControlAuthorization() && savedId >= 0 && app.widgets.hasPersistedCard(savedId)
                    ? CardState.LOADING : CardState.UNAUTHORIZED;
        }
        if (!app.isArmed()) return CardState.UNAUTHORIZED;
        var top = new ReviewedWidget(card.id, app.widgets.keyCardSignature(app.widgets.providerIdentity()));
        return CardState.compare(top, prefs.getInt(WIDGET_ID, -1), prefs.getString(WIDGET_SIGNATURE, ""));
    }

    boolean matchesWidget() { return cardState() == CardState.READY; }

    void clearMonitoringIntent() {
        prefs.edit().remove(MONITORING).apply();
    }

    void revokeWidget() {
        link.clear();
        prefs.edit().remove(WIDGET_ID).remove(WIDGET_SIGNATURE).remove(MONITORING)
                .putBoolean(WAKE, false).remove(POCKET_UNLOCK).apply();
        unlockProfiles().clearPocketUnlock();
        stop("顶部小组件或授权已变化，请重新核对本车");
    }

    boolean bind(String previous, GalaxyKeyPeer peer, ReviewedWidget reviewed, boolean keepSettings, Run reviewedRun) {
        if (app.brand != BrandConfig.LYNKCO || run != reviewedRun || !app.phoneVisible() || reviewed == null
                || !previous.equals(address()) || !Objects.equals(reviewed, topCard())) return false;
        var snapshot = CarKeyConnections.read(app);
        if (!peer.equals(candidate(snapshot).peer())) return false;
        if (keepSettings && (!matchesWidget() || !matchesReviewedName(peer) || !previous.equals(peer.address())
                && (snapshot.includes(previous) || transport.isConnected(app, previous)))) return false;
        if (run != null) stop("重新绑定车机，监测已暂停");
        var history = new GalaxyKeyAddresses(peer.address(), keepSettings ? reviewedAddresses().encode() : "");
        var editor = prefs.edit().putString(ADDRESS, peer.address()).putString(REVIEWED_NAME, peer.name())
                .putString(REVIEWED_HISTORY, history.encode()).remove(CONFIRMED_ADDRESSES)
                .putInt(WIDGET_ID, reviewed.id()).putString(WIDGET_SIGNATURE, reviewed.signature());
        if (!keepSettings) editor.remove(UNLOCK).remove(LOCK).putBoolean(WAKE, false).remove(POCKET_UNLOCK);
        editor.apply();
        if (!keepSettings) unlockProfiles().clearPocketUnlock();
        link.clear();
        status = "已核对本车和顶部小组件";
        app.changed();
        return true;
    }

    void setEnabled(ControlDirection direction, boolean enabled) {
        if (app.brand != BrandConfig.LYNKCO || !addressReviewed()) return;
        String preference = switch (direction) {
            case UNLOCK -> UNLOCK;
            case LOCK -> LOCK;
            default -> null;
        };
        if (preference == null || prefs.getBoolean(preference, false) == enabled) return;
        prefs.edit().putBoolean(preference, enabled).apply();
        if (run == null) app.changed();
        else if (!unlock() && !lock()) stop();
        else beginRun(true);
    }

    String start() {
        if (!supported() || !app.phoneVisible() || app.brand != BrandConfig.LYNKCO) return "请在领克蓝牙钥匙页开启监测";
        if (!addressReviewed()) return "请先完成本车识别";
        if (!unlock() && !lock()) return "请先开启至少一项自动动作";
        CardState card = cardState();
        if (card != CardState.READY) return card.hint;
        if (GalaxyKeyScan.missingPermissions(app).length != 0) {
            return "请授予附近设备权限后启动监测";
        }
        if (run != null) return "";
        return beginRun(true);
    }

    boolean wantsMonitoring() {
        if (!supported() || !addressReviewed() || (!unlock() && !lock())
                || !prefs.getBoolean(MONITORING, false)
                || GalaxyKeyScan.missingPermissions(app).length != 0) {
            return false;
        }
        CardState card = cardState();
        return card == CardState.READY || card == CardState.LOADING;
    }

    boolean resumeMonitoring() {
        if (run != null || !wantsMonitoring()) return false;
        return beginRun(false).isEmpty();
    }

    Run restoreStickyRun() {
        if (run != null) return run;
        if (!wantsMonitoring()) return null;
        link.clear();
        scanState = GalaxyProximity.ScanState.STARTING;
        signal = null;
        connectedTransitions = List.of();
        broadcastTransitions = List.of();
        Run selected = new Run(++nextId, address(), unlock(), lock());
        run = selected;
        status = "正在恢复息屏监测";
        app.updateWidgetListening();
        app.changed();
        return selected;
    }

    private String beginRun(boolean clearIntentOnError) {
        boolean replacing = run != null;
        link.clear();
        scanState = GalaxyProximity.ScanState.STARTING;
        signal = null;
        connectedTransitions = List.of();
        broadcastTransitions = List.of();
        Run selected = new Run(++nextId, address(), unlock(), lock());
        run = selected;
        prefs.edit().putBoolean(MONITORING, true).apply();
        status = clearIntentOnError ? "正在启动息屏监测" : "正在自动恢复监测";
        try {
            app.startForegroundService(new Intent(app, LynkKeyService.class).putExtra(RUN_ID, selected.id()));
            app.updateWidgetListening();
            app.changed();
            return "";
        } catch (IllegalStateException | SecurityException unavailable) {
            if (clearIntentOnError) clearMonitoringIntent();
            finished(selected, clearIntentOnError ? "系统未能启动领克钥匙监测" : "等待系统允许恢复领克监测");
            if (replacing) app.stopService(new Intent(app, LynkKeyService.class));
            return status;
        }
    }

    void stop() {
        clearMonitoringIntent();
        stop("监测已暂停");
    }

    private void stop(String reason) {
        if (run == null) return;
        finished(run, reason);
        app.stopService(new Intent(app, LynkKeyService.class));
    }

    boolean current(Run selected) { return selected != null && selected == run && app.brand == BrandConfig.LYNKCO; }

    void report(Run selected, String message, GalaxyProximity.ScanState scan, GalaxyProximity.Signal reading,
                List<CarProximityEngine.TransitionEntry> control, List<CarProximityEngine.TransitionEntry> broadcast) {
        if (!current(selected)) return;
        connectedTransitions = control;
        broadcastTransitions = broadcast;
        if (status.equals(message) && Objects.equals(signal, reading) && scanState == scan) return;
        scanState = scan;
        status = message;
        signal = reading;
        if (app.phoneVisible()) app.changed();
    }

    void finished(Run selected, String message) {
        if (selected == null || run != selected) return;
        run = null;
        signal = null;
        scanState = GalaxyProximity.ScanState.STOPPED;
        link.clear();
        status = message;
        app.updateWidgetListening();
        app.changed();
    }
}
