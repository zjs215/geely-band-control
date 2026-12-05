package com.otrong.carcontrol.phone;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/** Owner-confirmed card and vehicle address for single-car monitoring. */
final class GalaxyProximity {
    private static final String CARD = "galaxyProximity.card";
    private static final String SIGNATURE = "galaxyProximity.signature";
    private static final String DEVICE = "galaxyProximity.device";
    private static final String DEVICE_NAME = "galaxyProximity.deviceName";
    private static final String CONFIRMED_ADDRESSES = "galaxyProximity.confirmedAddresses";
    private static final String REVIEWED_RETURN_PEERS = "galaxyProximity.reviewedReturnPeers";
    private static final String UNLOCK = "galaxyProximity.unlock";
    private static final String LOCK = "galaxyProximity.lock";
    private static final String PREFER_NOTIFICATION = "galaxyProximity.preferNotification";
    private static final String WAKE_OFFICIAL = "galaxyProximity.sharedWakeOfficial";
    private static final String LEGACY_WAKE_OFFICIAL = "galaxyProximity.wakeOfficial";
    private static final String POCKET_UNLOCK = "galaxyProximity.pocketUnlock";
    private static final String MONITORING = "galaxyProximity.monitoring";
    private static long nextSession;

    record Binding(int cardId, String cardSignature, String address) {}

    record Signal(boolean connected, int dbm, GalaxyProximityPolicy.Band band) {
        String label() {
            return (connected ? "连接态信号" : "广播信号") + " · " + dbm + " dBm"
                    + (band == null ? "" : " · " + band.label);
        }
    }

    enum ScanState {
        STOPPED("未扫描"), STARTING("扫描启动中"), PAUSED("扫描已暂停"), CONNECTED("连接态测距"),
        RECOVERING("扫描恢复中"), BALANCED("平衡扫描"), FAST("快速扫描");

        final String label;

        ScanState(String label) { this.label = label; }
        boolean scanning() { return this == BALANCED || this == FAST; }
    }

    private final GarageApp app;
    private final SharedPreferences prefs;
    private final Supplier<CarKeyConnections> connections;
    private final CarTransport transport = new BleCarTransport();
    private GalaxyUnlockProfiles unlockProfiles;
    private Binding binding;
    private GalaxyKeyAddresses addresses;
    private GalaxyKeyAddresses reviewedReturnPeers;
    private long nextReturnNoticeCheck;
    private KeyAddressObservation nameObservation;
    private long session;
    private long revision;
    private String status = "";
    private ScanState scanState = ScanState.STOPPED;
    private Signal signal;
    private String matchingProfile = "";
    private Runnable monitoringObserver;
    private String monitoringDetails = "";
    private List<CarProximityEngine.TransitionEntry> recentTransitions = List.of();

    GalaxyProximity(GarageApp app, SharedPreferences prefs) {
        this(app, prefs, () -> readKeyConnections(app));
    }

    GalaxyProximity(GarageApp app, SharedPreferences prefs, Supplier<CarKeyConnections> connections) {
        this.app = app;
        this.prefs = prefs;
        this.connections = connections;
        int cardId = prefs.getInt(CARD, -1);
        String signature = prefs.getString(SIGNATURE, "");
        String address = prefs.getString(DEVICE, "");
        if (cardId >= 0 && !signature.isEmpty() && BluetoothAdapter.checkBluetoothAddress(address)) {
            binding = new Binding(cardId, signature, address);
            addresses = new GalaxyKeyAddresses(address, prefs.getString(CONFIRMED_ADDRESSES, ""));
            // Older histories also contain name-only rotations. A single enrolled address has no such ambiguity.
            reviewedReturnPeers = GalaxyKeyAddresses.reviewedForReturn(address, addresses,
                    prefs.getString(REVIEWED_RETURN_PEERS, null));
        }
    }

    static boolean supported() { return Build.VERSION.SDK_INT >= 31; }

    Binding binding() { return binding; }
    String savedKeyLabel() {
        String address = binding.address();
        String name = prefs.getString(DEVICE_NAME, "");
        return (name.isEmpty() ? "车机" : name + " ·") + " 尾号 " + address.substring(address.length() - 5);
    }

    boolean running() { return session != 0; }
    long sessionId() { return session; }
    boolean current(long id) { return id != 0 && session == id; }
    long revision() { return revision; }
    String status() { return status; }
    ScanState scanState() { return scanState; }
    Signal signal() { return signal; }
    String monitoringSummary() {
        String text = status;
        if (!matchingProfile.isEmpty()) text += "\n当前匹配方案 · " + matchingProfile;
        if (!monitoringDetails.isEmpty()) text += "\n" + monitoringDetails;
        return text;
    }
    List<CarProximityEngine.TransitionEntry> recentTransitions() { return recentTransitions; }

    void updateTransitions(long id, List<CarProximityEngine.TransitionEntry> transitions) {
        if (current(id)) recentTransitions = transitions;
    }

    GalaxyUnlockProfiles unlockProfiles() {
        if (unlockProfiles == null) {
            unlockProfiles = new GalaxyUnlockProfiles(prefs, prefs.getInt(POCKET_UNLOCK, 0),
                    prefs.getBoolean(PREFER_NOTIFICATION, false));
        }
        return unlockProfiles;
    }

    boolean enabled(ControlDirection direction) {
        return binding != null && switch (direction) {
            case UNLOCK -> prefs.getBoolean(UNLOCK, false);
            case LOCK -> prefs.getBoolean(LOCK, false);
            default -> false;
        };
    }

    boolean hasEnabledAction() { return enabled(ControlDirection.UNLOCK) || enabled(ControlDirection.LOCK); }

    boolean officialWakeEnabled() {
        return GalaxyUnlockProfiles.sharedOfficialWake(prefs, prefs, WAKE_OFFICIAL, LEGACY_WAKE_OFFICIAL);
    }

    void setOfficialWakeEnabled(boolean enabled) {
        if (binding == null || officialWakeEnabled() == enabled) return;
        prefs.edit().putBoolean(WAKE_OFFICIAL, enabled).apply();
        recheckMonitoring();
    }

    boolean canUseOfficialNotifications() {
        return unlockProfiles().canUseOfficialNotifications(
                enabled(ControlDirection.UNLOCK), enabled(ControlDirection.LOCK));
    }

    boolean hasUniqueConnectedVehicle(Binding selected) {
        if (!matchesAuthorizedCard(selected)) return false;
        GalaxyKeyPeer peer = findKeyCandidate().peer();
        return peer != null && selected.address().equals(peer.address()) && !conflictsWithBoundName(peer.name());
    }

    String savedDeviceName() { return prefs.getString(DEVICE_NAME, ""); }

    boolean conflictsWithBoundName(String name) { return name != null && GalaxyKeyPeer.namesConflict(savedDeviceName(), name); }

    boolean hasConflictingVehicle(Binding selected, boolean rangingOnOriginalBond) {
        CarKeyConnections.Candidate live = findKeyCandidate();
        return switch (live.state()) {
            case READY -> conflictsWithBoundName(live.peer().name())
                    || !rangingOnOriginalBond && !selected.address().equals(live.peer().address());
            case MULTIPLE_VEHICLES, PERMISSION_REQUIRED, BLUETOOTH_OFF, UNAVAILABLE -> true;
            default -> false;
        };
    }

    boolean canUpdateAddress(Binding previous, GalaxyKeyPeer peer) {
        return matchesCardSignature(previous) && !conflictsWithBoundName(peer.name());
    }

    boolean isSameNamedNewAddress(Binding previous, GalaxyKeyPeer peer) {
        return previous != null && !previous.address().equals(peer.address()) && peer.matchesFullVehicleName(savedDeviceName());
    }

    boolean verifiedReturnPeer(Binding selected, long now) {
        if (selected == null || selected != binding) return false;
        if (reviewedReturnPeers.contains(selected.address())) return true;
        boolean officialPeer = app.galaxyKeyNotifications.identifies(selected.address(), System.currentTimeMillis());
        if (!officialPeer && now >= nextReturnNoticeCheck) {
            nextReturnNoticeCheck = now + KeyAddressObservation.RECHECK_MS;
            officialPeer = MiHomeNotificationListener.identifiesCurrentKeyPeer(BrandConfig.GALAXY, selected.address());
        }
        boolean rotatedSameVehicle = addresses.contains(selected.address())
                && GalaxyKeyPeer.Names.GALAXY.isFullName(savedDeviceName())
                && hasUniqueConnectedVehicle(selected);
        if (officialPeer || rotatedSameVehicle) rememberReturnPeer(selected.address());
        return officialPeer || rotatedSameVehicle;
    }

    private void rememberReturnPeer(String address) {
        reviewedReturnPeers = new GalaxyKeyAddresses(address, reviewedReturnPeers.encode());
        prefs.edit().putString(REVIEWED_RETURN_PEERS, reviewedReturnPeers.encode()).apply();
    }

    /** Records the live peer the owner reviewed together with the authorized vehicle card. */
    String confirmAddress(Binding reviewed, GalaxyKeyPeer reviewedPeer) {
        if (!app.phoneVisible() || !canUpdateAddress(reviewed, reviewedPeer)) return "车辆档案已变化，请重新核对";
        CarKeyConnections snapshot = connections.get();
        CarKeyConnections.Candidate live = snapshot.candidate(GalaxyKeyPeer.Names.GALAXY);
        if (live.peer() == null) return live.state().detail;
        if (!reviewedPeer.equals(live.peer())) return "车机连接已变化，请重新核对";
        if (!reviewed.address().equals(live.peer().address()) && (snapshot.includes(reviewed.address()) || hasConnectedKey(reviewed.address()))) {
            return "原车机仍在线，请只连接要核对的车辆";
        }
        if (reviewed.address().equals(live.peer().address())) {
            rememberReturnPeer(live.peer().address());
            return "当前连接与已绑定的车机地址一致";
        }
        activateAddress(live.peer(), true);
        recheckMonitoring();
        return "已更新同车地址，继续使用原有自动动作和方案";
    }

    record AddressCheck(String detail, GalaxyKeyAcl.GattState boundLink, String candidateForBondCheck,
                        boolean checkingName, boolean waitingForOfficial) {
        AddressCheck(String detail) { this(detail, GalaxyKeyAcl.GattState.UNKNOWN); }
        AddressCheck(String detail, GalaxyKeyAcl.GattState boundLink) { this(detail, boundLink, "", false, false); }
        AddressCheck(String detail, GalaxyKeyAcl.GattState boundLink, String candidateForBondCheck, boolean checkingName) {
            this(detail, boundLink, candidateForBondCheck, checkingName, false);
        }
    }

    void clearAddressObservation() { nameObservation = null; }

    AddressCheck checkConnectedAddress(Binding selected, long now, boolean preferNotification) {
        return checkConnectedAddress(selected, now, preferNotification, "");
    }

    /** A foreground review or an eligible monitoring tick can check actual system connections. */
    AddressCheck checkConnectedAddress(Binding selected, long now, boolean preferNotification,
                                       String advertisedNamedAddress) {
        KeyAddressObservation previousName = nameObservation;
        clearAddressObservation();
        if (!matchesAuthorizedCard(selected)) return new AddressCheck("车辆授权已变化，请重新核对绑定");
        CarKeyConnections snapshot = connections.get();
        if (snapshot.state() != CarKeyConnections.State.READY
                && snapshot.state() != CarKeyConnections.State.NO_GATT_CONNECTION) {
            return new AddressCheck(snapshot.state().detail);
        }
        CarKeyConnections.Candidate live = snapshot.candidate(GalaxyKeyPeer.Names.GALAXY);
        if (live.state() == CarKeyConnections.State.MULTIPLE_VEHICLES) {
            return new AddressCheck("检测到多个车机连接，等待唯一的本车连接");
        }
        GalaxyKeyPeer peer = live.peer();
        boolean selectedInSnapshot = snapshot.includes(selected.address());
        if (selectedInSnapshot || peer == null && hasConnectedKey(selected.address())) {
            if (peer != null && (!selected.address().equalsIgnoreCase(peer.address()) || conflictsWithBoundName(peer.name()))) {
                return new AddressCheck("连接信息与档案不符，请核对车辆");
            }
            return new AddressCheck("绑定地址在线", GalaxyKeyAcl.GattState.PRESENT);
        }
        peer = resolveConnectedAdvertisedPeer(snapshot, peer, selected.address(), savedDeviceName(),
                advertisedNamedAddress, this::hasConnectedKey);
        if (peer == null) {
            String waitDetail = snapshot.state() == CarKeyConnections.State.NO_GATT_CONNECTION
                    ? "等待绑定车机重新连接" : "等待绑定车机连接";
            return new AddressCheck(waitDetail, GalaxyKeyAcl.GattState.ABSENT, "", false, true);
        }
        if (conflictsWithBoundName(peer.name())) {
            return new AddressCheck("检测到不同车机，等待已绑定车辆", GalaxyKeyAcl.GattState.ABSENT);
        }
        boolean officialConfirmsAddress = app.voiceListenerConnected()
                && app.galaxyKeyNotifications.identifies(peer.address(), System.currentTimeMillis());
        boolean matchesVehicleBeacon = peer.address().equalsIgnoreCase(advertisedNamedAddress);
        boolean knownAddress = addresses.canRestore(peer, savedDeviceName(), officialConfirmsAddress);
        boolean sameName = peer.matchesFullVehicleName(savedDeviceName());
        if (!officialConfirmsAddress && !matchesVehicleBeacon) {
            return new AddressCheck("等待核对新地址的本车广播，或在「自动车锁方案」中核对车机",
                    GalaxyKeyAcl.GattState.ABSENT);
        }
        if (!knownAddress && !sameName) {
            if (hasSystemBond(selected.address())) {
                return new AddressCheck("发现唯一吉利车机，正在核对原配对连接", GalaxyKeyAcl.GattState.ABSENT, peer.address(), false);
            }
            return new AddressCheck("发现新连接「" + peer.label() + "」，请在「自动车锁方案」中核对车机", GalaxyKeyAcl.GattState.ABSENT);
        }
        if (!matchesCardSignature(selected)) return new AddressCheck("车辆卡片已变化，请重新核对绑定");
        if (hasConnectedKey(selected.address())) return new AddressCheck("原车机仍在线，等待唯一的本车连接");
        if (!knownAddress && !hasStableNamedConnection(previousName, peer.address(), now)) {
            return new AddressCheck("正在复核同名车机的连接", GalaxyKeyAcl.GattState.ABSENT, "", true);
        }
        activateAddress(peer, officialConfirmsAddress);
        return new AddressCheck(knownAddress ? "已切换到核实的同车地址" : "已按同名车机更新地址", GalaxyKeyAcl.GattState.PRESENT);
    }

    static GalaxyKeyPeer resolveConnectedAdvertisedPeer(CarKeyConnections snapshot, GalaxyKeyPeer recognized,
                                                      String selectedAddress, String savedName,
                                                      String advertisedNamedAddress,
                                                      java.util.function.Predicate<String> hasConnectedKey) {
        if (!GalaxyKeyAddresses.isValidAddress(advertisedNamedAddress)
                || selectedAddress.equalsIgnoreCase(advertisedNamedAddress)) {
            return recognized;
        }
        if (!GalaxyKeyPeer.Names.GALAXY.isFullName(savedName)) return recognized;
        if (recognized != null) {
            if (!recognized.address().equalsIgnoreCase(advertisedNamedAddress)
                    || recognized.matchesFullVehicleName(savedName)
                    || GalaxyKeyPeer.namesConflict(savedName, recognized.name())) {
                return recognized;
            }
            return new GalaxyKeyPeer(recognized.address(), savedName, true);
        }
        if (!snapshot.includes(advertisedNamedAddress) && !hasConnectedKey.test(advertisedNamedAddress)) return null;
        return new GalaxyKeyPeer(advertisedNamedAddress, savedName, true);
    }

    private boolean hasStableNamedConnection(KeyAddressObservation previous, String address, long now) {
        nameObservation = KeyAddressObservation.sample(previous, address, now);
        return nameObservation.stable(now);
    }

    @SuppressLint("MissingPermission")
    boolean hasSystemBond(String address) {
        // Android 16 exposes a protected, peer-specific encryption change event for verifying the original bond.
        if (Build.VERSION.SDK_INT < 36) return false;
        BluetoothManager manager = app.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) return false;
        try {
            return adapter.getRemoteDevice(address).getBondState() == BluetoothDevice.BOND_BONDED;
        } catch (SecurityException | IllegalStateException | IllegalArgumentException unavailable) {
            return false;
        }
    }

    private void activateAddress(GalaxyKeyPeer peer, boolean independentlyReviewed) {
        clearAddressObservation();
        nextReturnNoticeCheck = 0L;
        signal = null;
        addresses = new GalaxyKeyAddresses(peer.address(), addresses.encode());
        boolean sameVehicleVerified = independentlyReviewed
                || peer.matchesFullVehicleName(savedDeviceName()) && !conflictsWithBoundName(peer.name())
                && matchesCardSignature(binding);
        if (sameVehicleVerified) reviewedReturnPeers = new GalaxyKeyAddresses(peer.address(), reviewedReturnPeers.encode());
        binding = new Binding(binding.cardId(), binding.cardSignature(), peer.address());
        SharedPreferences.Editor edit = prefs.edit().putString(DEVICE, peer.address())
                .putString(CONFIRMED_ADDRESSES, addresses.encode()).putString(REVIEWED_RETURN_PEERS, reviewedReturnPeers.encode());
        if (peer.hasVehicleSuffix() || savedDeviceName().isEmpty()) edit.putString(DEVICE_NAME, peer.name());
        edit.apply();
        revision++;
        app.note("银河车机地址已更新", "已切换同车地址，重新开始测距", false);
    }

    void setEnabled(ControlDirection direction, boolean value) {
        if (binding == null || (direction != ControlDirection.LOCK && direction != ControlDirection.UNLOCK)
                || enabled(direction) == value) return;
        prefs.edit().putBoolean(direction == ControlDirection.LOCK ? LOCK : UNLOCK, value).apply();
        revision++;
        if (!hasEnabledAction()) stop();
        else recheckMonitoring();
        app.changed();
    }

    void setMonitoringObserver(Runnable observer) { monitoringObserver = observer; }

    void recheckMonitoring() {
        if (running() && monitoringObserver != null) monitoringObserver.run();
    }

    void onOtherLockAction() { revision++; }

    String bind(GalaxyKeyPeer reviewedPeer, int reviewedCardId, String reviewedSignature) {
        if (!app.phoneVisible() || app.brand != BrandConfig.GALAXY || !app.isArmed()) {
            return "请在手机确认目标车辆并开启允许车控";
        }
        GalaxyWidgets.Card card = app.widgets.primary();
        String signature = app.widgets.galaxyKeyCardSignature();
        if (card == null || signature.isEmpty()) return "请刷新能显示车辆图的银河官方卡片";
        if (card.id != reviewedCardId || !signature.equals(reviewedSignature)) return "车辆卡片已变化，请重新核对绑定";
        CarKeyConnections.Candidate candidate = findKeyCandidate();
        if (candidate.peer() == null) return candidate.state().detail;
        String address = candidate.peer().address();
        if (!reviewedPeer.equals(candidate.peer())) return "车机连接已变化，请重新核对绑定";
        stop();
        clearAddressObservation();
        binding = new Binding(card.id, signature, address);
        nextReturnNoticeCheck = 0L;
        addresses = new GalaxyKeyAddresses(address, "");
        reviewedReturnPeers = addresses;
        status = "";
        prefs.edit().putInt(CARD, card.id).putString(SIGNATURE, signature).putString(DEVICE, address)
                .putString(DEVICE_NAME, candidate.peer().name()).putString(CONFIRMED_ADDRESSES, addresses.encode())
                .putString(REVIEWED_RETURN_PEERS, reviewedReturnPeers.encode())
                .putBoolean(UNLOCK, false).putBoolean(LOCK, false).putBoolean(WAKE_OFFICIAL, false)
                .remove(POCKET_UNLOCK).apply();
        unlockProfiles().clearPocketUnlock();
        revision++;
        app.note("银河钥匙档案已保存", "已关联官方卡片与用户核对的车机蓝牙地址", false);
        return "钥匙档案已保存，选择要启用的自动动作";
    }

    boolean matchesAuthorizedCard(Binding selected) {
        if (selected == null || !selected.equals(binding) || app.brand != BrandConfig.GALAXY || !app.isArmed()
                || app.widgets == null) return false;
        GalaxyWidgets.Card card = app.widgets.primary();
        return card != null && card.id == selected.cardId();
    }

    enum SignatureState { MATCHED, LOADING, CHANGED }

    boolean matchesCardSignature(Binding selected) {
        return cardSignatureState(selected) == SignatureState.MATCHED;
    }

    SignatureState cardSignatureState(Binding selected) {
        return cardSignatureState(selected, app.widgets == null ? null : app.widgets.providerIdentity());
    }

    SignatureState cardSignatureState(Binding selected, String providerIdentity) {
        if (!matchesAuthorizedCard(selected)) return SignatureState.CHANGED;
        String saved = selected.cardSignature();
        if (providerIdentity == null) return SignatureState.CHANGED;
        String[] savedParts = saved.split(":");
        String[] idParts = providerIdentity.split(":");
        if (!saved.startsWith(providerIdentity + ":")
                && (savedParts.length < 2 || idParts.length < 1 || !savedParts[0].equals(idParts[0]))) {
            return SignatureState.CHANGED;
        }
        String live = app.widgets.galaxyKeyCardSignature(providerIdentity);
        if (live.isEmpty()) return SignatureState.LOADING;
        return GalaxyWidgets.sameAppVersionAndCarImage(saved, live) ? SignatureState.MATCHED : SignatureState.CHANGED;
    }

    boolean wantsMonitoring() {
        return supported() && binding != null && prefs.getBoolean(MONITORING, false)
                && hasEnabledAction() && matchesAuthorizedCard(binding)
                && GalaxyKeyScan.missingPermissions(app).length == 0;
    }

    String start(Activity activity) {
        if (!supported()) return "后台蓝牙钥匙监测需要 Android 12 或更新版本";
        if (running()) return "监测已启动";
        if (!hasEnabledAction()) return "请先开启需要的自动动作";
        if (!matchesCardSignature(binding)) return "请核对当前银河卡片、允许车控与车辆绑定";
        if (GalaxyKeyScan.missingPermissions(activity).length != 0) return "请先授予附近设备权限";
        session = ++nextSession;
        prefs.edit().putBoolean(MONITORING, true).apply();
        try {
            activity.startForegroundService(new Intent(activity, GalaxyProximityService.class)
                    .putExtra(GalaxyProximityService.SESSION, session));
            status = "正在启动监测";
            scanState = ScanState.STARTING;
            app.galaxyProximityChanged();
            return status;
        } catch (RuntimeException unavailable) {
            prefs.edit().putBoolean(MONITORING, false).apply();
            ended(session, "系统未能启动银河蓝牙监测");
            return status;
        }
    }

    boolean resumeMonitoring() {
        if (running() || !wantsMonitoring()) return false;
        if (cardSignatureState(binding) == SignatureState.CHANGED) return false;
        session = ++nextSession;
        try {
            app.startForegroundService(new Intent(app, GalaxyProximityService.class)
                    .putExtra(GalaxyProximityService.SESSION, session));
            status = "正在自动恢复监测";
            scanState = ScanState.STARTING;
            app.galaxyProximityChanged();
            return true;
        } catch (RuntimeException unavailable) {
            ended(session, "等待系统允许恢复银河蓝牙监测");
            return false;
        }
    }

    long restoreStickySession() {
        if (running()) return session;
        if (!wantsMonitoring() || cardSignatureState(binding) == SignatureState.CHANGED) return 0L;
        session = ++nextSession;
        status = "正在恢复监测";
        scanState = ScanState.STARTING;
        app.galaxyProximityChanged();
        return session;
    }

    void stopBySafety(long id, String reason) {
        if (current(id)) prefs.edit().putBoolean(MONITORING, false).apply();
        ended(id, reason);
    }

    void stop() {
        prefs.edit().putBoolean(MONITORING, false).apply();
        if (!running()) return;
        ended(session, "监测已暂停");
        app.stopService(new Intent(app, GalaxyProximityService.class));
    }

    void revoke() {
        stop();
        clearAddressObservation();
        if (binding == null) {
            revokeSavedBinding(prefs, unlockProfiles);
            return;
        }
        binding = null;
        addresses = null;
        reviewedReturnPeers = null;
        revision++;
        revokeSavedBinding(prefs, unlockProfiles);
    }

    static void revokeSavedBinding(SharedPreferences prefs) {
        revokeSavedBinding(prefs, null);
    }

    private static void revokeSavedBinding(SharedPreferences prefs, GalaxyUnlockProfiles profiles) {
        if (!prefs.contains(CARD) && !prefs.contains(MONITORING)) return;
        prefs.edit().remove(CARD).remove(SIGNATURE).remove(DEVICE).remove(DEVICE_NAME).remove(CONFIRMED_ADDRESSES).remove(REVIEWED_RETURN_PEERS)
                .remove(UNLOCK).remove(LOCK).remove(WAKE_OFFICIAL).remove(LEGACY_WAKE_OFFICIAL)
                .remove(GalaxyUnlockProfiles.LEGACY_DEFAULT_WAKE).remove(POCKET_UNLOCK).remove(MONITORING).apply();
        (profiles == null ? new GalaxyUnlockProfiles(prefs) : profiles).clearPocketUnlock();
    }

    void ended(long id, String reason) {
        if (!current(id)) return;
        session = 0;
        status = reason;
        scanState = ScanState.STOPPED;
        signal = null;
        clearAddressObservation();
        matchingProfile = "";
        monitoringDetails = "";
        app.galaxyProximityChanged();
    }

    void showStatus(long id, String value, String details, ScanState scan, String profile, Signal sample) {
        Signal visibleSignal = scan.scanning() ? sample : null;
        if (current(id) && (!status.equals(value) || !monitoringDetails.equals(details)
                || scanState != scan || !matchingProfile.equals(profile) || !Objects.equals(signal, visibleSignal))) {
            status = value;
            monitoringDetails = details;
            scanState = scan;
            signal = visibleSignal;
            matchingProfile = profile;
            app.changed();
        }
    }

    CarKeyConnections.Candidate findKeyCandidate() {
        return connections.get().candidate(GalaxyKeyPeer.Names.GALAXY);
    }

    private static CarKeyConnections readKeyConnections(GarageApp app) {
        if (supported() && GalaxyKeyScan.missingPermissions(app).length != 0) {
            return new CarKeyConnections(CarKeyConnections.State.PERMISSION_REQUIRED);
        }
        return CarKeyConnections.read(app);
    }

    boolean hasConnectedKey(String address) {
        return transport.isConnected(app, address);
    }
}
