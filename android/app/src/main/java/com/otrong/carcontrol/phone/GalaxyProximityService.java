package com.otrong.carcontrol.phone;

import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import com.otrong.carcontrol.phone.GalaxyKeyAcl.GattState;
import com.otrong.carcontrol.phone.GalaxyProximity.ScanState;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.StringJoiner;

/** Keeps user-started distance monitoring active while the phone is locked. */
public final class GalaxyProximityService extends Service {
    static final String SESSION = "session";
    private static final String STOP = "com.otrong.carcontrol.phone.STOP_GALAXY_PROXIMITY";
    private static final String WINDOW_CHANGED = "com.otrong.carcontrol.phone.GALAXY_UNLOCK_WINDOW";
    private static final String CHANNEL = "galaxy_proximity";
    private static final int NOTICE_ID = 5;
    private static final long TICK_MS = GalaxyKeyPowerSavePolicy.ACTIVE_TICK_INTERVAL_MS;
    private static final long IDLE_TICK_MS = GalaxyKeyPowerSavePolicy.IDLE_TICK_INTERVAL_MS;
    private static final long FAST_SCAN_IDLE_MS = 45_000;
    private static final long PINNED_SCAN_MODE_MS = 30_000;
    private static final long NOTICE_FALLBACK_MS = 30_000;
    private static final long RANGE_WAKE_MS = 20_000L;
    private static final long WAKE_RENEW_MS = 8_000L;
    private static final long DISCONNECT_LOCK_GRACE_MS = 12_000L;
    private static final long DISCONNECT_NEAR_MAX_AGE_MS = 20_000L;
    private static final GalaxyProximityPolicy.Tuning TUNING = GalaxyProximityPolicy.Tuning.VEHICLE_TUNED;
    private static final DateTimeFormatter RESTORE_TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter RESTORE_DATE_TIME = DateTimeFormatter.ofPattern("M月d日 HH:mm");
    private static final String SCANNING_NOTICE = "正在监测已绑定的蓝牙钥匙";
    private static final GalaxyKeyScanHealthPolicy.StartBudget SCAN_START_BUDGET =
            new GalaxyKeyScanHealthPolicy.StartBudget();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::evaluate;
    private final CarProximityEngine engine = new CarProximityEngine(TUNING);
    private final ChargingGate charging = new ChargingGate();
    private final KeyPeerEncryption peerEncryption = new KeyPeerEncryption();
    private boolean chargingPaused;
    private long chargingSuppressions;
    private final GalaxyUnlockPreScan preScan = new GalaxyUnlockPreScan();
    private final KeyReconnectDiscovery reconnectDiscovery = new KeyReconnectDiscovery();
    private final VehicleBeaconVerifier vehicleBeacons = new VehicleBeaconVerifier();
    private final GalaxyKeyWakePolicy.Backoff wakeBackoff = new GalaxyKeyWakePolicy.Backoff();
    private final BroadcastReceiver keyLinkReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { onKeyLinkChanged(intent); }
    };
    private final BroadcastReceiver windowReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
                windowRevision = -1;
                preScan.clear();
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                onScreenStateChanged(true);
            } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                onScreenStateChanged(false);
            } else if (intent.getData() != null
                    && BrandConfig.GALAXY.packageName.equals(intent.getData().getSchemeSpecificPart())) {
                wakeBackoff.reset();
                lastWakeAttemptAtMs = 0L;
                lastVehicleScanResult = null;
                GalaxyKeyBridge.unbindKeepAlive(GalaxyProximityService.this);
            }
            requestEvaluation();
        }
    };
    private GarageApp app;
    private GalaxyProximity proximity;
    private PocketDetector pocket;
    private long pocketManualSequence;
    private GalaxyProximity.Binding selected;
    private long session;
    private long lastEvaluatedAt;
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private ScanCallback callback;
    private String scanReconnectName = "";
    private boolean bondFromAdvertisement;
    private boolean fastScan;
    private boolean scanModePinned;
    private long scanModePinnedUntilMs;
    private long fastScanUntil;
    private GalaxyConnectedRssi connectedRssi;
    private GalaxyKeyAcl keyAcl;
    private boolean keyLinkRegistered;
    private boolean windowReceiverRegistered;
    private PendingIntent windowAlarm;
    private Instant nextWindowChange;
    private Instant nextWindowWake;
    private long windowRevision = -1;
    private String notificationText = SCANNING_NOTICE;
    private enum SampleSource { BROADCAST, CONNECTION }
    private SampleSource sampleSource;
    private GalaxyUnlockLocation location;
    private boolean locationForeground;
    private boolean triedLocationForeground;
    private long nextWaitingLinkCheckAt;
    private long nextNoticeRefreshAt;
    private String waitingLink = "等待绑定车机连接";
    private boolean screenOn = true;
    private long screenOffSinceMs;
    private long scanStartedAtMs;
    private long lastScanCallbackAtMs;
    private long lastAcceptedBroadcastAtMs;
    private long lastConnectedSampleAtMs;
    private long lastScanRestartAtMs;
    private int consecutiveStaleRestarts;
    private long scanRetryAtMs;
    private int scanErrorCode;
    private GalaxyKeyScanHealthPolicy.Action scanRecovery = GalaxyKeyScanHealthPolicy.Action.NONE;
    private long lastVehicleActivityAtMs;
    private long lastWakeAttemptAtMs;
    private long wakeForegroundRevision = -1L;
    private long lastWakeFailureNoteAt = -1L;
    private ScanResult lastVehicleScanResult;
    private long connectedNearSinceMs;
    private record PendingDisconnectLock(long deadlineElapsedMs, long disconnectedWallMs,
                                         long manualDispatchSeq, GalaxyUnlockProfiles.Choice plan) {}
    private final KeyLockRefreshCoordinator refreshCoordinator = new KeyLockRefreshCoordinator();
    private PendingDisconnectLock pendingDisconnectLock;
    private boolean disconnectRefreshInFlight;
    private boolean disconnectRefreshFailed;
    private PowerManager.WakeLock rangingWake;
    private long nextWakeRenewAtMs;
    private GalaxyKeyLockDeliveryPolicy.PendingRetry pendingLockRetry;
    private GalaxyUnlockProfiles.Choice pendingLockRetryPlan;
    private long lastUnlockDispatchedWallMs;
    private long lastWidgetLockReadAtMs;
    private long lastWidgetLockRevision = -1L;
    private ControlDirection cachedWidgetDirection;
    private long cachedWidgetObservedWallMs;
    private long lastSignatureRevision = -1L;
    private String lastSignatureProviderIdentity;
    private GalaxyProximity.SignatureState cachedSignatureState = GalaxyProximity.SignatureState.LOADING;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        app = (GarageApp) getApplication();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            stopSelf();
            return START_NOT_STICKY;
        }
        GalaxyProximity loaded = app.loadedCarKey();
        if (loaded == null) loaded = app.openCarKey();
        if (intent == null) {
            if (loaded == null || loaded.restoreStickySession() == 0L) {
                stopSelf(startId);
                return START_NOT_STICKY;
            }
        }
        long requested = intent == null ? loaded.sessionId() : intent.getLongExtra(SESSION, 0);
        if (intent != null && STOP.equals(intent.getAction())) {
            if (loaded != null && loaded.current(requested)) loaded.stop();
            else if (session == 0) stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        if (loaded == null || !loaded.current(requested)) {
            if (session == 0) stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        if (intent != null && WINDOW_CHANGED.equals(intent.getAction())) {
            if (session == requested) requestEvaluation();
            return START_STICKY;
        }
        if (session == requested) return START_STICKY;
        stopScan();
        proximity = loaded;
        session = requested;
        PowerManager power = getSystemService(PowerManager.class);
        if (power != null && rangingWake == null) {
            rangingWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketCar:GalaxyKeyRanging");
            rangingWake.setReferenceCounted(false);
        }
        pocket = new PocketDetector(this, main, charging::charging, this::requestEvaluation,
                () -> app.note("口袋补偿传感器降级", "1.5 秒内未收到接近传感器数据，继续普通测距", false));
        pocketManualSequence = app.actions.nonProximityDispatchSeq();
        nextNoticeRefreshAt = 0;
        location = new GalaxyUnlockLocation(this);
        selectRangingTarget(proximity.binding(), false);
        locationForeground = false;
        triedLocationForeground = false;
        notificationText = SCANNING_NOTICE;
        try {
            startForeground(NOTICE_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } catch (SecurityException | IllegalStateException unavailable) {
            stopWithReason("系统未能启动前台蓝牙监测");
            return START_NOT_STICKY;
        }
        if (!proximity.matchesAuthorizedCard(selected) || !proximity.hasEnabledAction()) {
            stopWithReason("车辆授权或自动动作设置已关闭", true);
            return START_NOT_STICKY;
        } else {
            registerKeyLinkReceiver();
            registerWindowReceiver();
            charging.start(this, this::evaluate);
            peerEncryption.start(this, main);
            proximity.setMonitoringObserver(this::requestEvaluation);
            evaluate();
        }
        return START_STICKY;
    }

    private void selectRangingTarget(GalaxyProximity.Binding target, boolean verifiedAddressChange) {
        stopRanging();
        engine.cancelPocketDeparture();
        boolean sameCard = selected != null && selected.cardId() == target.cardId()
                && selected.cardSignature().equals(target.cardSignature());
        if (selected != null && !sameCard) engine.reset();
        lastVehicleScanResult = null;
        lastVehicleActivityAtMs = 0L;
        lastUnlockDispatchedWallMs = 0L;
        lastWidgetLockReadAtMs = 0L;
        lastWidgetLockRevision = -1L;
        cachedWidgetDirection = null;
        cachedWidgetObservedWallMs = 0L;
        lastSignatureRevision = -1L;
        lastSignatureProviderIdentity = null;
        cachedSignatureState = GalaxyProximity.SignatureState.LOADING;
        GalaxyKeyBridge.unbindKeepAlive(this);
        long now = SystemClock.elapsedRealtime();
        if (verifiedAddressChange && sameCard && !selected.address().equals(target.address())
                && peerEncryption.verified(target.address())) {
            var visit = engine.returnForAddressChange(selected.address(), target.address(), true);
            engine.resetRangingForAddressChange(proximity.revision(), now);
            engine.restoreDisconnectedVisit(visit);
        } else {
            engine.resetRanging(now);
        }
        selected = target;
        keyAcl = new GalaxyKeyAcl(target.address());
        clearDisconnectLockGrace();
        connectedRssi = new GalaxyConnectedRssi(this, main, target.address(), (rssi, at) -> {
            if (selected != target || proximity.binding() != target || !proximity.current(session)) return;
            if (keyAcl.disconnected() && connectedRssi.recoveredOriginalBond()) {
                keyAcl.observe(target.address(), true, at);
            }
            if (allowsConnectedRssi()) recordSample(SampleSource.CONNECTION, rssi, at);
        }, this::requestEvaluation);
        waitingLink = "等待绑定车机连接";
    }

    private void registerKeyLinkReceiver() {
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        try {
            // This permission applies to the sender. Only the system Bluetooth service supplies link evidence.
            String senderPermission = android.Manifest.permission.BLUETOOTH_PRIVILEGED;
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(keyLinkReceiver, filter, senderPermission, main, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(keyLinkReceiver, filter, senderPermission, main);
            }
            keyLinkRegistered = true;
            if (Build.VERSION.SDK_INT >= 36) {
                registerReceiver(keyLinkReceiver, new IntentFilter(BluetoothDevice.ACTION_ENCRYPTION_CHANGE),
                        senderPermission, main, Context.RECEIVER_EXPORTED);
            }
        } catch (SecurityException | IllegalArgumentException unavailable) {
            // The system GATT profile remains an independent source.
        }
    }

    private void registerWindowReceiver() {
        PowerManager power = getSystemService(PowerManager.class);
        screenOn = power == null || power.isInteractive();
        screenOffSinceMs = screenOn ? 0L : SystemClock.elapsedRealtime();
        IntentFilter filter = new IntentFilter(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(windowReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(windowReceiver, filter);
        windowReceiverRegistered = true;
        var packageFilter = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packageFilter.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(windowReceiver, packageFilter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(windowReceiver, packageFilter);
        windowAlarm = PendingIntent.getService(this, NOTICE_ID,
                new Intent(this, GalaxyProximityService.class).setAction(WINDOW_CHANGED).putExtra(SESSION, session),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private GalaxyProximity.SignatureState signatureState() {
        if (app.widgets == null) return GalaxyProximity.SignatureState.CHANGED;
        long currentRevision = app.widgets.primaryRevision();
        String providerIdentity = app.widgets.providerIdentity();
        if (currentRevision != lastSignatureRevision
                || !Objects.equals(providerIdentity, lastSignatureProviderIdentity)
                || cachedSignatureState == GalaxyProximity.SignatureState.LOADING) {
            lastSignatureRevision = currentRevision;
            lastSignatureProviderIdentity = providerIdentity;
            cachedSignatureState = proximity.cardSignatureState(selected, providerIdentity);
        }
        return cachedSignatureState;
    }

    private boolean hasWakeAuthorization(LocalDateTime localNow) {
        if (proximity == null
                || charging.blocksAutomation(app.pauseKeyWhileCharging())
                || !proximity.current(session)
                || selected != proximity.binding()
                || !canMonitorUnlock(localNow)
                || !proximity.officialWakeEnabled()
                || !proximity.matchesAuthorizedCard(selected)) {
            return false;
        }
        GalaxyUnlockProfiles.Choice liveChoice = proximity.unlockProfiles()
                .choose(location != null ? location.current() : null, localNow);
        return liveChoice != null && liveChoice.activeAt(localNow);
    }

    private boolean canWakeOfficialKey(LocalDateTime localNow) {
        if (app.phoneForegroundRevision() != wakeForegroundRevision) {
            wakeForegroundRevision = app.phoneForegroundRevision();
            wakeBackoff.reset();
        }
        return callback != null && wakeBackoff.ready(SystemClock.elapsedRealtime())
                && !engine.unlockPathChosenThisApproach() && hasWakeAuthorization(localNow);
    }

    private void wakeOfficialKey(ScanResult result, long now) {
        if (!wakeBackoff.ready(now) || !proximity.matchesCardSignature(selected)) return;
        lastWakeAttemptAtMs = now;
        boolean available = GalaxyKeyBridge.officialAppAvailable(this, BrandConfig.GALAXY.packageName);
        if (!wakeBackoff.canAttempt(available, now)) {
            wakeBackoff.record(now, GalaxyKeyWakePolicy.Result.UNAVAILABLE);
            noteWakeFailure(now, "官方 App 未安装、未启用或被系统暂停");
            return;
        }
        var attempt = GalaxyKeyBridge.wakeOfficialService(this, result);
        wakeBackoff.record(now, attempt.result());
        if (attempt.started()) {
            app.note("已唤醒吉利银河钥匙", "继续保持本车测距，等待靠近解锁或官方自动解锁", false);
        } else {
            noteWakeFailure(now, attempt.result() == GalaxyKeyWakePolicy.Result.BLOCKED
                    ? "系统未允许启动官方钥匙服务" : "官方 App 未提供可用的唤醒入口");
        }
    }

    private void noteWakeFailure(long now, String reason) {
        if (lastWakeFailureNoteAt >= 0L && now - lastWakeFailureNoteAt < GalaxyKeyWakePolicy.FAILURE_COOLDOWN_MS) return;
        lastWakeFailureNoteAt = now;
        app.note("银河钥匙唤醒暂缓", reason, false);
    }

    private void onScreenStateChanged(boolean interactive) {
        long now = SystemClock.elapsedRealtime();
        screenOn = interactive;
        if (!interactive) {
            if (screenOffSinceMs == 0L) screenOffSinceMs = now;
            return;
        }
        screenOffSinceMs = 0L;
        consecutiveStaleRestarts = 0;
        if (pocket != null) pocket.reset();
        engine.updatePocketCover(-1L);
        if (proximity == null || !proximity.current(session)) return;
        MiHomeNotificationListener.recoverIfNeeded(app);
        evaluateScanHealth(true, now);
        if (canWakeOfficialKey(LocalDateTime.now())
                && GalaxyKeyWakePolicy.shouldWakeOnScreenOn(
                        callback != null,
                        hasLiveKeyLink(),
                        keyAcl != null && !keyAcl.disconnected() && keyAcl.recentlyConnected(now),
                        lastVehicleActivityAtMs, lastWakeAttemptAtMs, now)
                && lastVehicleScanResult != null) {
            wakeOfficialKey(lastVehicleScanResult, now);
        }
    }

    private void requestEvaluation() {
        main.removeCallbacks(tick);
        main.post(tick);
    }

    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    private void onKeyLinkChanged(Intent intent) {
        if (proximity == null || !proximity.current(session) || keyAcl == null || selected != proximity.binding()) return;
        if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) {
            int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            if (state == BluetoothAdapter.STATE_OFF) pocket.reset();
            if (state == BluetoothAdapter.STATE_ON) {
                consecutiveStaleRestarts = 0;
                MiHomeNotificationListener.recoverIfNeeded(app);
            }
            if (state == BluetoothAdapter.STATE_ON || state == BluetoothAdapter.STATE_OFF) requestEvaluation();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT,
                BluetoothDevice.TRANSPORT_AUTO) == BluetoothDevice.TRANSPORT_BREDR) return;
        BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        if (device == null) return;
        if (Build.VERSION.SDK_INT >= 36 && BluetoothDevice.ACTION_ENCRYPTION_CHANGE.equals(intent.getAction())) {
            if (callback == null || !selected.address().equals(device.getAddress())
                    || intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, -1) != BluetoothDevice.TRANSPORT_LE) return;
            boolean success = intent.getIntExtra(BluetoothDevice.EXTRA_ENCRYPTION_STATUS, -1) == 0;
            boolean enabled = intent.getBooleanExtra(BluetoothDevice.EXTRA_ENCRYPTION_ENABLED, false);
            boolean encrypted = success && enabled
                    && intent.getIntExtra(BluetoothDevice.EXTRA_ENCRYPTION_ALGORITHM, -1) == BluetoothDevice.ENCRYPTION_ALGORITHM_AES;
            connectedRssi.encryptionChanged(encrypted);
            if (!encrypted) {
                pocket.reset();
                long now = SystemClock.elapsedRealtime();
                if (success && intent.hasExtra(BluetoothDevice.EXTRA_ENCRYPTION_ENABLED) && !enabled) engine.resetRangingWindow(now);
                else engine.resetRanging(now);
                preScan.clear();
                sampleSource = null;
                lastConnectedSampleAtMs = 0L;
            }
            requestEvaluation();
            return;
        }
        boolean connected = BluetoothDevice.ACTION_ACL_CONNECTED.equals(intent.getAction());
        if (!connected && !BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(intent.getAction())) return;
        try {
            long now = SystemClock.elapsedRealtime();
            if (!keyAcl.observe(device.getAddress(), connected, now)) return;
            if (connected) {
                consecutiveStaleRestarts = 0;
                clearDisconnectLockGrace();
            } else {
                maybeArmDisconnectLockGrace(now);
            }
            engine.setAclConnected(connected, now);
            if (!connected) {
                pocket.reset();
                connectedRssi.stop();
                reconnectDiscovery.clear();
                refreshCoordinator.resetAll();
                engine.resetRangingAfterDisconnect(now);
                preScan.clear();
                sampleSource = null;
                lastConnectedSampleAtMs = 0L;
            }
            nextWaitingLinkCheckAt = 0;
            if (callback != null) requestEvaluation();
        } catch (SecurityException revoked) {
            // The normal monitoring tick handles revoked Bluetooth permission.
        }
    }

    private Notification notification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "银河自动车锁监测", NotificationManager.IMPORTANCE_LOW));
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent stop = PendingIntent.getService(this, NOTICE_ID,
                new Intent(this, GalaxyProximityService.class).setAction(STOP).putExtra(SESSION, session), flags);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_garage)
                .setContentTitle("银河蓝牙钥匙监测").setContentText(notificationText)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setOngoing(true)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_garage), "停止监测", stop).build())
                .build();
    }

    private boolean scanNeedsStart(boolean fast, String reconnectName) {
        return callback == null || fast != fastScan || !scanReconnectName.equals(reconnectName)
                || scanRecovery != GalaxyKeyScanHealthPolicy.Action.NONE;
    }

    private long nextScanStartAt(long now) {
        return Math.max(scanRetryAtMs, SCAN_START_BUDGET.nextStartAt(now));
    }

    @SuppressLint("MissingPermission")
    private void startScanMode(boolean fast, String reconnectName, long now) {
        boolean previousFast = fastScan;
        boolean switching = callback != null && fast != previousFast
                && scanRecovery == GalaxyKeyScanHealthPolicy.Action.NONE;
        stopActiveScan();
        if (scanRecovery != GalaxyKeyScanHealthPolicy.Action.NONE) {
            lastScanRestartAtMs = now;
            consecutiveStaleRestarts++;
            if (scanRecovery == GalaxyKeyScanHealthPolicy.Action.HARD_RESET) {
                scanner = null;
                adapter = null;
            }
            scanRecovery = GalaxyKeyScanHealthPolicy.Action.NONE;
        }
        try {
            if (scanner == null) {
                if (adapter == null) {
                    BluetoothManager manager = getSystemService(BluetoothManager.class);
                    adapter = manager == null ? null : manager.getAdapter();
                }
                scanner = adapter == null ? null : adapter.getBluetoothLeScanner();
            }
            if (scanner == null) {
                scheduleScanRecovery(ScanCallback.SCAN_FAILED_INTERNAL_ERROR, switching, previousFast);
                return;
            }
            ScanCallback attempt = new ScanCallback() {
                @Override public void onScanResult(int type, ScanResult result) {
                    if (callback != this || !proximity.current(session)) return;
                    record(result);
                }

                @Override public void onScanFailed(int errorCode) {
                    if (callback != this || !proximity.current(session)) return;
                    scheduleScanRecovery(errorCode, switching, previousFast);
                    requestEvaluation();
                }
            };
            int mode = fast ? ScanSettings.SCAN_MODE_LOW_LATENCY : ScanSettings.SCAN_MODE_BALANCED;
            ScanSettings settings = new ScanSettings.Builder().setScanMode(mode).build();
            long startedAt = SystemClock.elapsedRealtime();
            boolean firstStart = scanStartedAtMs == 0L;
            callback = attempt;
            fastScan = fast;
            scanReconnectName = reconnectName;
            scanStartedAtMs = startedAt;
            scanRetryAtMs = 0L;
            scanErrorCode = 0;
            SCAN_START_BUDGET.started(startedAt);
            scanner.startScan(BleCarTransport.scanFilters(selected.address(), reconnectName), settings, attempt);
            if (firstStart && callback == attempt) {
                app.note("银河自动车锁监测已启动", "等待已绑定钥匙的蓝牙样本", false);
            }
        } catch (SecurityException unavailable) {
            if (GalaxyKeyScan.missingPermissions(this).length != 0) {
                stopWithReason("附近设备权限已撤销");
            } else if (adapter == null || !adapter.isEnabled()) {
                pauseForBluetoothOff(ZonedDateTime.now());
            } else {
                scheduleScanRecovery(ScanCallback.SCAN_FAILED_INTERNAL_ERROR, switching, previousFast);
            }
        } catch (IllegalStateException | IllegalArgumentException unavailable) {
            scheduleScanRecovery(ScanCallback.SCAN_FAILED_INTERNAL_ERROR, switching, previousFast);
        }
    }

    private void scheduleScanRecovery(int errorCode, boolean switching, boolean previousFast) {
        stopActiveScan();
        if (switching) {
            scanModePinned = true;
            scanModePinnedUntilMs = SystemClock.elapsedRealtime() + PINNED_SCAN_MODE_MS;
            fastScan = previousFast;
        } else {
            scanModePinned = false;
            scanModePinnedUntilMs = 0L;
        }
        if (GalaxyKeyScanHealthPolicy.requiresHardReset(errorCode)) {
            scanner = null;
            adapter = null;
        }
        scanErrorCode = errorCode;
        scanRetryAtMs = SystemClock.elapsedRealtime() + GalaxyKeyScanHealthPolicy.retryDelayMs(errorCode);
    }

    private void evaluateScanHealth(boolean forceInteractive, long now) {
        boolean connectionRanging = connectedRssi != null && connectedRssi.connected();
        if (connectionRanging) {
            scanRecovery = GalaxyKeyScanHealthPolicy.Action.NONE;
            return;
        }
        GalaxyKeyScanHealthPolicy.Action action = GalaxyKeyScanHealthPolicy.evaluate(
                callback != null, false,
                screenOn, forceInteractive, now,
                scanStartedAtMs, lastScanCallbackAtMs, lastScanRestartAtMs,
                consecutiveStaleRestarts);
        if (scanRecovery == GalaxyKeyScanHealthPolicy.Action.NONE || action == GalaxyKeyScanHealthPolicy.Action.HARD_RESET) {
            scanRecovery = action;
        }
    }

    @SuppressLint("MissingPermission")
    private void stopActiveScan() {
        ScanCallback old = callback;
        callback = null;
        if (scanner == null || old == null) return;
        try {
            scanner.stopScan(old);
        } catch (SecurityException | IllegalStateException unavailable) {
            // Permission revocation and Bluetooth shutdown also retire the system scan.
        }
    }

    @SuppressLint("MissingPermission")
    private void record(ScanResult result) {
        try {
            if (result == null || result.getDevice() == null || charging.blocksAutomation(app.pauseKeyWhileCharging())) return;
            String address = result.getDevice().getAddress();
            long now = SystemClock.elapsedRealtime();
            long sampledAtMs = result.getTimestampNanos() / 1_000_000L;
            if (sampledAtMs <= 0L || sampledAtMs > now
                    || (now - sampledAtMs) > TUNING.sampleAgeMs() || result.getRssi() <= -127 || result.getRssi() >= 0) {
                return;
            }
            boolean bound = selected.address().equals(address);
            var verdict = BleCarTransport.verifyGalaxyBeacon(vehicleBeacons, result, address, proximity.savedDeviceName(), bound);
            if (verdict == VehicleBeaconVerifier.Verdict.CACHED) return;
            lastScanCallbackAtMs = now;
            consecutiveStaleRestarts = 0;
            scanRecovery = GalaxyKeyScanHealthPolicy.Action.NONE;
            if (verdict != VehicleBeaconVerifier.Verdict.MATCHED) return;
            if (!bound) {
                recordReconnectAdvertisement(result, address, sampledAtMs, now);
                return;
            }
            if (result.getScanRecord() != null && proximity.conflictsWithBoundName(result.getScanRecord().getDeviceName())) {
                engine.resetRanging(SystemClock.elapsedRealtime());
                pocket.reset();
                preScan.clear();
                sampleSource = null;
                return;
            }
            engine.observeOwnBroadcast(sampledAtMs);
            Instant wallNow = Instant.now();
            var sample = new CarTransport.Sample(selected.address(), result.getRssi(), sampledAtMs, now,
                    SampleSource.BROADCAST.name());
            if (preScan.samplePrecedesWindow(wallNow, sample)) {
                syncSettings();
                if (engine.acceptsSample(sample)) preScan.record(wallNow, sample);
                return;
            }
            long previousActivity = lastVehicleActivityAtMs;
            lastVehicleActivityAtMs = now;
            lastVehicleScanResult = result;
            if (canWakeOfficialKey(LocalDateTime.now())
                    && GalaxyKeyWakePolicy.shouldWakeOnBeacon(
                            hasLiveKeyLink(),
                            keyAcl != null && !keyAcl.disconnected() && keyAcl.recentlyConnected(now),
                            result.getRssi(), previousActivity, lastWakeAttemptAtMs, now)) {
                wakeOfficialKey(result, now);
            }
            recordSample(SampleSource.BROADCAST, result.getRssi(), sampledAtMs);
        } catch (SecurityException revoked) {
            stopWithReason("附近设备权限已撤销");
        }
    }

    private void recordReconnectAdvertisement(ScanResult result, String address, long at, long now) {
        if (!KeyReconnectDiscovery.matchesName(scanReconnectName, BleCarTransport.advertisedName(result))
                || keyAcl.recentlyConnected(now) || signatureState() != GalaxyProximity.SignatureState.MATCHED
                || (!canWakeOfficialKey(LocalDateTime.now())
                        && !GalaxyKeyPeer.Names.GALAXY.isFullName(proximity.savedDeviceName()))) {
            return;
        }
        String previousCandidate = reconnectDiscovery.candidate(now);
        if (reconnectDiscovery.observe(address, result.getRssi(), at, now) && !address.equals(previousCandidate)) {
            nextWaitingLinkCheckAt = 0;
            requestEvaluation();
        }
    }

    private void recordSample(SampleSource source, int rssi, long at) {
        if (charging.blocksAutomation(app.pauseKeyWhileCharging())
                || selected != proximity.binding() || (source == SampleSource.BROADCAST && callback == null)) return;
        boolean lock = proximity.enabled(ControlDirection.LOCK);
        boolean unlock = canMonitorUnlock(LocalDateTime.now());
        if (!lock && !unlock) {
            evaluate();
            return;
        }
        syncSettings();
        long now = SystemClock.elapsedRealtime();
        var sample = new CarTransport.Sample(selected.address(), rssi, at, now, source.name());
        Instant wallNow = Instant.now();
        if (!engine.acceptsSample(sample) || preScan.samplePrecedesWindow(wallNow, sample)) return;
        if (source == SampleSource.BROADCAST) {
            lastAcceptedBroadcastAtMs = at;
            // After sleep the first beacon can arrive before the next connection-list poll.
            if (engine.wakeMayBeAbandoned(at) && hasLiveKeyLink()) {
                engine.observeBoundLink(GattState.PRESENT, at);
            }
        } else {
            lastConnectedSampleAtMs = at;
            engine.observeBoundLink(GattState.PRESENT, at);
        }
        if (source == SampleSource.BROADCAST && sampleSource == SampleSource.CONNECTION && sampleFresh(now)
                && connectedRssi.connected() && allowsConnectedRssi()) return;
        boolean firstSample = !sampleFresh(now);
        if (sampleSource != source) {
            cancelLockRetry();
            if (sampleFresh(now)) {
                engine.changeSampleSource();
            } else {
                resetDistanceEvidence();
            }
            sampleSource = source;
        }
        if (firstSample) updateLocation(now, true);
        if (firstSample) {
            cancelLockRetry();
        }
        var preScanProfile = unlock ? preScan.takeFarEvidence(wallNow, now, this::chooseUnlockProfile) : null;
        if (preScanProfile != null) engine.armUnlockFromConfirmedFar(preScanProfile);
        var lockChoice = chooseLockProfile(LocalDateTime.now());
        engine.selectLockProfile(lockChoice);
        var liveUnlock = unlock ? chooseUnlockProfile() : null;
        if (!engine.recordSample(sample, lockChoice != null, unlock, source == SampleSource.CONNECTION, () -> liveUnlock)) return;
        if (source == SampleSource.BROADCAST) {
            engine.recordLateConnectionBroadcast(engine, sample, liveUnlock);
        } else if (hasLiveKeyLink()) {
            engine.offerLateConnectionUnlock(sample, liveUnlock, this::verifiedReturnPeer);
        }
        var pocketChoice = currentPocketChoice();
        engine.selectPocketPlan(pocketChoice);
        boolean watch = shouldWatchPocket(pocketChoice, now);
        boolean verified = watch && source == SampleSource.CONNECTION && hasLiveKeyLink();
        pocket.observe(watch && (source == SampleSource.BROADCAST || verified), at, now, rssi > engine.farDbm());
        if (verified) engine.recordPocketApproach(pocket.coveredSince(), now);
        else engine.clearPocketApproach();
        if (source == SampleSource.BROADCAST) fastScanUntil = now + FAST_SCAN_IDLE_MS;
        if (rssi > engine.farDbm()) clearDisconnectLockGrace();
        if (pendingLockRetry != null && (!sampleFresh(now)
                || !engine.inDepartureFarRun()
                || rssi > engine.farDbm()
                || engine.activePolicy(ControlDirection.LOCK).signalBand() != GalaxyProximityPolicy.Band.FAR)) {
            cancelLockRetry();
        }
        GalaxyProximityPolicy.Proposal proposal = engine.nextProposal(now);
        if (firstSample || proposal != null && (proposal != engine.observed() || now - lastEvaluatedAt >= TICK_MS)) evaluate();
    }

    private boolean sampleFresh(long now) {
        return engine.sampleFresh(now);
    }

    private void syncSettings() {
        if (!app.quickRelockEnabled()) engine.cancelQuickRelock();
        long sequence = app.actions.nonProximityDispatchSeq();
        if (pocketManualSequence != sequence) {
            pocketManualSequence = sequence;
            clearDisconnectLockGrace();
            engine.stopWaitingForOfficialLock();
            engine.suppressPocketVisit(SystemClock.elapsedRealtime());
        }
        if (engine.revision() != proximity.revision()) {
            engine.syncSettings(proximity.revision(), SystemClock.elapsedRealtime());
            preScan.clear();
            sampleSource = null;
            cancelLockRetry();
            nextWaitingLinkCheckAt = 0;
        }
        long revision = proximity.unlockProfiles().selectionRevision();
        if (engine.unlockSelectionRevision() != revision) preScan.clear();
        engine.syncUnlockSelection(revision);
    }

    private void resetDistanceEvidence() {
        engine.resetDistanceEvidence();
        sampleSource = null;
        cancelLockRetry();
    }

    private void updateLocation(long now) {
        updateLocation(now, sampleFresh(now));
    }

    private void updateLocation(long now, boolean freshSample) {
        updateLocation(now, freshSample, false);
    }

    private void updateLocation(long now, boolean freshSample, boolean preparingWindow) {
        var profiles = proximity.unlockProfiles();
        boolean unlockPlaces = proximity.enabled(ControlDirection.UNLOCK) && profiles.hasEnabledPlaces(ControlDirection.UNLOCK);
        boolean lockPlaces = proximity.enabled(ControlDirection.LOCK) && profiles.hasEnabledPlaces(ControlDirection.LOCK);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !(unlockPlaces || lockPlaces)
                || !GalaxyUnlockLocation.allowed(this)) {
            location.stop();
            triedLocationForeground = false;
            return;
        }
        if (!locationForeground) {
            if (!app.phoneVisible()) {
                triedLocationForeground = false;
                return;
            }
            if (triedLocationForeground) return;
            triedLocationForeground = true;
            try {
                startForeground(NOTICE_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                        | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
                locationForeground = true;
            } catch (SecurityException | IllegalStateException unavailable) {
                return;
            }
        }
        var time = LocalDateTime.now();
        if (!(unlockPlaces && (preparingWindow || profiles.hasActivePlaces(time, ControlDirection.UNLOCK))
                || lockPlaces && profiles.hasActivePlaces(time, ControlDirection.LOCK))) {
            location.stop();
        } else if (freshSample || keyAcl.recentlyConnected(now)) {
            location.startIfAvailable();
        }
    }

    private GalaxyUnlockProfiles.Choice chooseUnlockProfile() {
        return chooseUnlockProfile(LocalDateTime.now());
    }

    private GalaxyUnlockProfiles.Choice chooseUnlockProfile(LocalDateTime now) {
        return proximity.enabled(ControlDirection.UNLOCK) ? proximity.unlockProfiles().choose(location.current(), now) : null;
    }

    private GalaxyUnlockProfiles.Choice chooseLockProfile(LocalDateTime now) {
        if (!proximity.enabled(ControlDirection.LOCK)) return null;
        var profiles = proximity.unlockProfiles();
        var point = location.current();
        var unlock = proximity.enabled(ControlDirection.UNLOCK) ? profiles.choose(point, now) : null;
        var activeUnlock = unlock == null ? null : engine.effectiveUnlockProfile();
        return profiles.chooseLock(point, now, unlock, activeUnlock);
    }

    private boolean canDispatchLock() {
        var choice = engine.lockProfile();
        return choice != null && choice.equals(chooseLockProfile(LocalDateTime.now()));
    }

    private boolean canMonitorUnlock(LocalDateTime now) {
        return proximity.enabled(ControlDirection.UNLOCK) && proximity.unlockProfiles().canUnlockAt(now);
    }

    private boolean canDispatchUnlock(GalaxyUnlockProfiles.Choice choice, LocalDateTime now) {
        GalaxyUnlockProfiles.Choice current = chooseUnlockProfile(now);
        if (choice == null || current == null) return false;
        if (choice.equals(current)) return true;
        return choice.fallback() && !current.fallback() && current.activeAt(now)
                && engine.smoothedRssi(ControlDirection.UNLOCK) >= current.dbm()
                && engine.activePolicy(ControlDirection.UNLOCK).medianRssi() >= current.dbm();
    }

    private boolean shouldWatchPocket(GalaxyUnlockProfiles.Choice choice, long now) {
        return choice != null && pendingLockRetry == null && engine.pocketMonitoring(now)
                && signatureState() != GalaxyProximity.SignatureState.CHANGED;
    }

    private GalaxyUnlockProfiles.Choice currentPocketChoice() {
        if (!canMonitorUnlock(LocalDateTime.now())) return null;
        var choice = chooseUnlockProfile();
        return choice != null && choice.pocketUnlock() ? choice : null;
    }

    private boolean pocketUnlockRangeValid() {
        return app.actions.nonProximityDispatchSeq() == pocketManualSequence && pendingLockRetry == null
                && sampleSource == SampleSource.CONNECTION && hasLiveKeyLink()
                && engine.matchesPocketApproach(currentPocketChoice(), pocket.coveredSince());
    }

    private void updateWindowAlarm(ZonedDateTime now, boolean timedScanning, boolean unlock) {
        Instant current = now.toInstant();
        if (timedScanning) {
            GalaxyUnlockProfiles profiles = proximity.unlockProfiles();
            if (windowRevision != profiles.selectionRevision()
                    || nextWindowChange != null && !nextWindowChange.isAfter(current)) {
                windowRevision = profiles.selectionRevision();
                nextWindowChange = profiles.nextWindowChange(now);
            }
        } else {
            windowRevision = -1;
            nextWindowChange = null;
        }
        Instant wake = nextWindowChange;
        if (!unlock && wake != null && current.isBefore(GalaxyUnlockPreScan.scanStart(wake))) {
            wake = GalaxyUnlockPreScan.scanStart(wake);
        }
        if (Objects.equals(wake, nextWindowWake)) return;
        nextWindowWake = wake;
        AlarmManager alarms = getSystemService(AlarmManager.class);
        if (wake == null) alarms.cancel(windowAlarm);
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, wake.toEpochMilli(), windowAlarm);
    }

    private void scheduleEvaluation(ZonedDateTime now, long delay) {
        if (nextWindowWake != null) {
            long untilChange = Duration.between(now.toInstant(), nextWindowWake).toMillis();
            delay = Math.min(delay, Math.max(1, untilChange));
        }
        if (delay < Long.MAX_VALUE) main.postDelayed(tick, delay);
    }

    private void scanBeforeWindow(ZonedDateTime now) {
        pocket.reset();
        engine.clearPocketApproach();
        clearNamedReconnect();
        if (preScan.start(nextWindowChange)) {
            connectedRssi.stop();
            engine.resetRanging(lastEvaluatedAt);
            sampleSource = null;
            cancelLockRetry();
            fastScanUntil = 0L;
            scanModePinned = false;
            lastVehicleScanResult = null;
            lastVehicleActivityAtMs = 0L;
            GalaxyKeyBridge.unbindKeepAlive(this);
            location.stop();
        }
        long elapsed = SystemClock.elapsedRealtime();
        if (scanNeedsStart(false, "") && nextScanStartAt(elapsed) <= elapsed) {
            startScanMode(false, "", elapsed);
        }
        if (preScan.hasFreshFarSignal(elapsed)) updateLocation(elapsed, true, true);
        String status = callback == null ? "正在准备时段扫描" : "解锁时段即将开始 · 正在提前扫描";
        updateScanNotice(status);
        showStatus(status);
        long delay = scanNeedsStart(false, "") ? Math.max(1L, nextScanStartAt(elapsed) - elapsed) : IDLE_TICK_MS;
        scheduleEvaluation(now, Math.min(IDLE_TICK_MS, delay));
    }

    private void pauseRanging(ZonedDateTime now) {
        proximity.clearAddressObservation();
        stopRanging();
        engine.resetRanging(lastEvaluatedAt);
        lastVehicleScanResult = null;
        lastVehicleActivityAtMs = 0L;
        GalaxyKeyBridge.unbindKeepAlive(this);
        updateLocation(lastEvaluatedAt, false);
        String status = "暂无启用的解锁时段";
        if (nextWindowChange != null) {
            ZonedDateTime resume = nextWindowChange.atZone(now.getZone());
            DateTimeFormatter format = resume.toLocalDate().equals(now.toLocalDate()) ? RESTORE_TIME : RESTORE_DATE_TIME;
            status = "等待 " + resume.format(format) + " 解锁时段";
        }
        updateScanNotice("蓝牙扫描已暂停 · " + status);
        String profile = BluetoothKeyDisplay.planMatchStatus(ControlDirection.UNLOCK, proximity.enabled(ControlDirection.UNLOCK),
                proximity.unlockProfiles(), engine.upcoming(), location, this, now.toLocalDateTime());
        proximity.showStatus(session, status, "", ScanState.PAUSED, profile, null);
        scheduleEvaluation(now, Long.MAX_VALUE);
    }

    private void pauseForBluetoothOff(ZonedDateTime now) {
        proximity.clearAddressObservation();
        stopRanging();
        engine.resetRanging(lastEvaluatedAt);
        lastVehicleScanResult = null;
        lastVehicleActivityAtMs = 0L;
        GalaxyKeyBridge.unbindKeepAlive(this);
        updateLocation(lastEvaluatedAt, false);
        updateScanNotice("手机蓝牙已关闭 · 开启后自动恢复");
        String profile = BluetoothKeyDisplay.planMatchStatus(ControlDirection.UNLOCK, proximity.enabled(ControlDirection.UNLOCK),
                proximity.unlockProfiles(), engine.upcoming(), location, this, now.toLocalDateTime());
        proximity.showStatus(session, "手机蓝牙已关闭 · 开启后自动恢复", "", ScanState.PAUSED, profile, null);
        scheduleEvaluation(now, Long.MAX_VALUE);
    }

    private void updateScanNotice(String text) {
        if (notificationText.equals(text)) return;
        notificationText = text;
        getSystemService(NotificationManager.class).notify(NOTICE_ID, notification());
    }

    @SuppressLint("MissingPermission")
    private void evaluate() {
        main.removeCallbacks(tick);
        lastEvaluatedAt = SystemClock.elapsedRealtime();
        if (!proximity.current(session) || !proximity.matchesAuthorizedCard(proximity.binding()) || !proximity.hasEnabledAction()) {
            stopWithReason("车辆授权或自动动作设置已关闭", true);
            return;
        }
        if (GalaxyKeyScan.missingPermissions(this).length != 0) {
            stopWithReason("附近设备权限已撤销");
            return;
        }
        ZonedDateTime now = ZonedDateTime.now();
        if (charging.blocksAutomation(app.pauseKeyWhileCharging())) {
            pauseForCharging();
            return;
        }
        chargingPaused = false;
        try {
            if (adapter == null) {
                BluetoothManager manager = getSystemService(BluetoothManager.class);
                adapter = manager == null ? null : manager.getAdapter();
            }
            if (adapter == null || !adapter.isEnabled()) {
                pauseForBluetoothOff(now);
                return;
            }
        } catch (SecurityException revoked) {
            stopWithReason("附近设备权限已撤销");
            return;
        }
        syncSettings();
        boolean lock = proximity.enabled(ControlDirection.LOCK);
        boolean unlock = canMonitorUnlock(now.toLocalDateTime());
        updateWindowAlarm(now, !lock && proximity.enabled(ControlDirection.UNLOCK), unlock);
        boolean preparingWindow = !unlock && GalaxyUnlockPreScan.active(now.toInstant(), nextWindowChange);
        if (!lock && !unlock && !preparingWindow) {
            pauseRanging(now);
            return;
        }
        if (selected != proximity.binding()) selectRangingTarget(proximity.binding(), false);
        GalaxyProximity.SignatureState cardState = signatureState();
        if (cardState == GalaxyProximity.SignatureState.CHANGED) {
            stopWithReason("车辆图或官方 App 版本已变化，请重新核对绑定", true);
            return;
        }
        if (preparingWindow) {
            scanBeforeWindow(now);
            return;
        }
        boolean nameRecoveryAllowed = cardState == GalaxyProximity.SignatureState.MATCHED
                && hasWakeAuthorization(now.toLocalDateTime());
        boolean fullNameDiscovery = cardState == GalaxyProximity.SignatureState.MATCHED
                && GalaxyKeyPeer.Names.GALAXY.isFullName(proximity.savedDeviceName());
        if (!nameRecoveryAllowed) {
            if (!fullNameDiscovery) reconnectDiscovery.clear();
            GalaxyKeyBridge.unbindKeepAlive(this);
            lastVehicleScanResult = null;
        }
        if ((!sampleFresh(lastEvaluatedAt) || keyAcl.disconnected()) && lastEvaluatedAt >= nextWaitingLinkCheckAt) {
            checkConnectedKey(unlock, nameRecoveryAllowed, nameRecoveryAllowed || fullNameDiscovery);
        }
        if (engine.resetAfterSignalLoss(lastEvaluatedAt, this::hasLiveKeyLink)) {
            clearDisconnectLockGrace();
            cancelLockRetry();
            refreshCoordinator.resetAll();
            sampleSource = null;
            lastUnlockDispatchedWallMs = 0L;
            cachedWidgetDirection = null;
            cachedWidgetObservedWallMs = 0L;
            lastWidgetLockReadAtMs = 0L;
            lastVehicleScanResult = null;
            pocket.reset();
        }
        boolean awayIdle = GalaxyKeyPowerSavePolicy.isAwayIdle(
                screenOn, connectedRssi.connected(), engine.observed() != null || pendingDisconnectLock != null,
                lastVehicleActivityAtMs, screenOffSinceMs, lastEvaluatedAt);
        evaluateScanHealth(false, lastEvaluatedAt);
        if (awayIdle || scanRecovery != GalaxyKeyScanHealthPolicy.Action.NONE
                || (scanModePinned && lastEvaluatedAt >= scanModePinnedUntilMs)) {
            scanModePinned = false;
            scanModePinnedUntilMs = 0L;
        }
        boolean desiredFast = scanModePinned ? fastScan : !awayIdle && lastEvaluatedAt < fastScanUntil;
        String reconnectName = (nameRecoveryAllowed || fullNameDiscovery) && !keyAcl.recentlyConnected(lastEvaluatedAt)
                && !connectedRssi.connected() ? proximity.savedDeviceName() : "";
        long scanNow = SystemClock.elapsedRealtime();
        if (scanNeedsStart(desiredFast, reconnectName) && nextScanStartAt(scanNow) <= scanNow) {
            startScanMode(desiredFast, reconnectName, scanNow);
        }
        if (!proximity.current(session)) return;
        if (adapter == null) {
            String recovering = scanErrorCode == 0 ? "等待扫描启动预算" : "蓝牙扫描恢复中（错误 " + scanErrorCode + "）";
            showStatus(recovering);
            updateScanNotice(recovering);
            scanNow = SystemClock.elapsedRealtime();
            scheduleEvaluation(now, Math.max(1L, nextScanStartAt(scanNow) - scanNow));
            return;
        }
        updateScanNotice(lock && !unlock ? "仅监测离开上锁" : SCANNING_NOTICE);
        if (hasNotificationRoute(now.toLocalDateTime()) && app.voiceListenerConnected()
                && lastEvaluatedAt >= nextNoticeRefreshAt && !app.galaxyKeyNotifications.ready()
                && (sampleFresh(lastEvaluatedAt) || keyAcl.recentlyConnected(lastEvaluatedAt))) {
            nextNoticeRefreshAt = lastEvaluatedAt + NOTICE_FALLBACK_MS;
            MiHomeNotificationListener.refreshGalaxyKeyNotifications();
        }
        boolean maySampleConnection = allowsConnectedRssi();
        if (sampleSource == SampleSource.CONNECTION && !maySampleConnection) {
            resetDistanceEvidence();
            lastConnectedSampleAtMs = 0L;
        }
        boolean inCarNear = (lock && engine.activePolicy(ControlDirection.LOCK).signalBand() == GalaxyProximityPolicy.Band.NEAR)
                || (unlock && engine.activePolicy(ControlDirection.UNLOCK).signalBand() == GalaxyProximityPolicy.Band.NEAR);
        if (connectedRssi.connected() && inCarNear) {
            if (connectedNearSinceMs == 0L) connectedNearSinceMs = lastEvaluatedAt;
        } else {
            connectedNearSinceMs = 0L;
        }
        boolean sustainedNearInCar = connectedNearSinceMs > 0L
                && lastEvaluatedAt - connectedNearSinceMs >= GalaxyKeyPowerSavePolicy.DRIVING_NEAR_DWELL_MS;
        connectedRssi.setPollIntervalMs(GalaxyKeyPowerSavePolicy.connectedRssiIntervalMs(sustainedNearInCar));
        boolean mayCheckBond = (connectedRssi.hasRotationCandidate() || connectedRssi.checkingOriginalBond())
                && (bondFromAdvertisement || !notificationRequiredForRanging() || app.galaxyKeyNotifications.ready());
        boolean wasMeasuring = connectedRssi.measuring();
        connectedRssi.update(adapter, lastEvaluatedAt, maySampleConnection || mayCheckBond,
                () -> !keyAcl.disconnected() && (keyAcl.recentlyConnected(lastEvaluatedAt) || proximity.hasConnectedKey(selected.address())));
        if (bondFromAdvertisement && !wasMeasuring && connectedRssi.checkingOriginalBond()) {
            app.note("银河钥匙断线恢复", "发现同名广播，尝试恢复原配对连接", false);
        }
        updateLocation(lastEvaluatedAt);
        if (proximity.enabled(ControlDirection.UNLOCK)) engine.selectUnlockProfile(this::chooseUnlockProfile);
        engine.selectLockProfile(chooseLockProfile(now.toLocalDateTime()));
        var pocketChoice = currentPocketChoice();
        engine.selectPocketPlan(pocketChoice);
        boolean watch = shouldWatchPocket(pocketChoice, lastEvaluatedAt);
        pocket.update(watch, lastEvaluatedAt);
        if (watch) engine.updatePocketCover(pocket.coveredSince());
        else engine.clearPocketApproach();
        long nowWall = System.currentTimeMillis();
        boolean needRelockCheck = unlock && engine.unlockedThisVisit()
                && engine.activePolicy(ControlDirection.UNLOCK).visit() == GalaxyProximityPolicy.Visit.NEAR
                && lastUnlockDispatchedWallMs > 0L;
        boolean needPocketDepartureCheck = engine.pocketUnlockDispatchWall() > 0L;
        if (pendingLockRetry != null || needRelockCheck || needPocketDepartureCheck) {
            GalaxyKeyLockDeliveryPolicy.LockEvidence lockEvidence = readLockEvidence(nowWall, lastEvaluatedAt,
                    cardState == GalaxyProximity.SignatureState.MATCHED);
            if (needPocketDepartureCheck) engine.updatePocketDepartureEvidence(lockEvidence, nowWall);
            if (pendingLockRetry != null) {
                evaluatePendingLockRetry(pendingLockRetry, lockEvidence, cardState);
                if (!proximity.current(session)) return;
            }
            if (needRelockCheck && lockEvidence.known() && lockEvidence.locked()) {
                engine.tryRelockRecovery(true, lockEvidence.observedWallMs(), lastUnlockDispatchedWallMs,
                        nowWall, lastEvaluatedAt, app.quickRelockEnabled());
            }
        }
        GalaxyProximityPolicy.Proposal proposal = engine.nextProposal(lastEvaluatedAt);
        GalaxyProximityPolicy.Proposal previous = engine.observed();
        String cancelled = engine.observeProposal(proposal, lastEvaluatedAt);
        if (previous != null && !cancelled.isEmpty()) {
            app.note(actionLabel(previous.direction()) + "未发出", cancelled, true);
        }
        if (proposal == null) {
            if (engine.observed() == null) refreshCoordinator.clearProposalOnly();
            maybePreRefreshUnlockCard(unlock, cardState, lastEvaluatedAt);
            evaluatePendingDisconnectLock(lastEvaluatedAt, lock, cardState);
            if (!proximity.current(session)) return;
            if (pendingDisconnectLock != null) {
                showStatus("离开自动上锁 · 正在复核断开前车锁");
            } else {
                showStatus(BluetoothKeyDisplay.distanceStatus(engine, lastEvaluatedAt, lock, unlock));
            }
        } else if (cardState == GalaxyProximity.SignatureState.LOADING) {
            waitFor(proposal.direction(), proposal.reconnectedReturn() ? "已确认靠近，等待官方锁态" : "等待官方卡片同步车况");
            engine.markWaitingForLockReadback();
        } else if (!proximity.enabled(proposal.direction())
                || !GalaxyCapabilityPack.INSTANCE.supportsProximity(CarAction.LOCK, proposal.direction())) {
            engine.recordUnlockEnd(proposal, "解锁动作已关闭或当前车控入口不可用");
            engine.consumeProposal(proposal);
        } else {
            evaluateProposal(proposal);
        }
        if (proximity.current(session)) {
            boolean activeRanging = sampleFresh(lastEvaluatedAt) || connectedRssi.measuring()
                    || keyAcl.recentlyConnected(lastEvaluatedAt) || pendingDisconnectLock != null;
            updateWakeLock(activeRanging && !awayIdle, proposal != null || pendingDisconnectLock != null,
                    lastEvaluatedAt);
            long delay = pendingDisconnectLock != null ? Math.min(TICK_MS, 500L)
                    : GalaxyKeyPowerSavePolicy.tickIntervalMs(activeRanging, awayIdle);
            if (!sampleFresh(lastEvaluatedAt) && nextWaitingLinkCheckAt > lastEvaluatedAt) {
                delay = Math.min(delay, Math.max(1L, nextWaitingLinkCheckAt - lastEvaluatedAt));
            }
            if (scanNeedsStart(desiredFast, reconnectName)) {
                scanNow = SystemClock.elapsedRealtime();
                delay = Math.min(delay, Math.max(1L, nextScanStartAt(scanNow) - scanNow));
            }
            scheduleEvaluation(now, delay);
        }
    }

    private void checkConnectedKey(boolean unlock, boolean bondProbeAllowed, boolean nameDiscoveryAllowed) {
        String discoveredNamed = nameDiscoveryAllowed ? reconnectDiscovery.candidate(lastEvaluatedAt) : "";
        GalaxyProximity.AddressCheck check = proximity.checkConnectedAddress(selected, lastEvaluatedAt,
                hasNotificationRoute(LocalDateTime.now()), discoveredNamed);
        if (selected != proximity.binding()) {
            selectRangingTarget(proximity.binding(), unlock);
            syncSettings();
        }
        waitingLink = check.detail();
        nextWaitingLinkCheckAt = lastEvaluatedAt + (check.checkingName() ? KeyAddressObservation.RECHECK_MS : 5_000L);
        if (!connectedRssi.checkingOriginalBond()) {
            engine.observeBoundLink(keyAcl.observeGatt(check.boundLink(), lastEvaluatedAt), lastEvaluatedAt);
        } else if (bondFromAdvertisement) {
            // A GATT connection to the original address still needs the system's encryption confirmation.
            return;
        } else if (check.candidateForBondCheck().isEmpty() && check.boundLink() != GattState.PRESENT) {
            connectedRssi.stop();
        }
        String candidate = check.candidateForBondCheck();
        bondFromAdvertisement = false;
        if ((bondProbeAllowed || nameDiscoveryAllowed) && check.boundLink() == GattState.ABSENT) {
            String named = reconnectDiscovery.candidate(lastEvaluatedAt);
            if (!named.isEmpty() && bondProbeAllowed
                    && (candidate.isEmpty() || candidate.equals(named))
                    && proximity.hasSystemBond(selected.address())) {
                candidate = named;
                bondFromAdvertisement = true;
                waitingLink = "发现同名广播，正在核对原配对连接";
            } else if (!named.isEmpty() && candidate.isEmpty() && check.waitingForOfficial()) {
                waitingLink = "发现同名广播，等待官方钥匙连接";
            }
        }
        connectedRssi.observeRotationCandidate(candidate, !candidate.isEmpty() && candidate.equals(discoveredNamed));
    }

    private void clearNamedReconnect() {
        reconnectDiscovery.clear();
        if (bondFromAdvertisement) {
            bondFromAdvertisement = false;
            connectedRssi.stop();
            connectedRssi.observeRotationCandidate("", false);
            nextWaitingLinkCheckAt = 0;
        }
    }

    private void evaluateProposal(GalaxyProximityPolicy.Proposal proposal) {
        if (hasNotificationRoute(LocalDateTime.now())) MiHomeNotificationListener.recoverIfNeeded(app);
        ControlDirection direction = proposal.direction();
        GalaxyProximityPolicy policy = engine.activePolicy(direction);
        if (direction == ControlDirection.UNLOCK && engine.blocksUnlockProposal(proposal)) {
            refreshCoordinator.resetAll();
            engine.consumeProposal(proposal);
            if (engine.officialWakeChosen()) {
                app.note("靠近自动解锁已交给官方钥匙", "本轮已唤醒官方钥匙，请等待官方自动解锁或核对实车", false);
                showStatus("本轮已唤醒官方钥匙，等待实车或下次远离");
            } else {
                showStatus("本轮已派发解锁，等待确认离开");
            }
            return;
        }
        if (direction == ControlDirection.LOCK ? !canDispatchLock()
                : proposal.pocketUnlock() ? !pocketUnlockRangeValid()
                : !canDispatchUnlock(policy.sensitivity(), LocalDateTime.now())) {
            refreshCoordinator.resetAll();
            engine.recordUnlockEnd(proposal, "当前地点、时段或距离方案已变化");
            engine.consumeProposal(proposal);
            app.note(actionLabel(direction) + "未点按", "当前地点、时段或距离方案已变化", false);
            return;
        }
        if (!hasLiveKeyLink()) {
            waitFor(direction, "等待系统复核已绑定车机的蓝牙连接");
            return;
        }
        boolean allowStale = !proposal.quickRelock() && refreshCoordinator.canFallbackAfterRefresh(proposal, lastEvaluatedAt);
        if (refreshCoordinator.shouldWaitWhileRefreshing(proposal, lastEvaluatedAt)) {
            waitFor(direction, "正在主动刷新官方卡片车况");
            engine.markWaitingForLockReadback();
            return;
        }
        var choice = direction == ControlDirection.LOCK ? engine.lockProfile()
                : proposal.pocketUnlock() ? currentPocketChoice() : policy.sensitivity();
        boolean preferNotification = choice != null && choice.preferNotification()
                && !proposal.approachFallback() && !proposal.pocketResume();
        ActionRouter.ProximityLockCheck check = app.actions.checkGalaxyProximityLock(
                selected, direction, preferNotification, allowStale);
        long wall = System.currentTimeMillis();
        if (check.needsRefresh() && refreshCoordinator.rejectedExpiredFallback(
                proposal, lastEvaluatedAt, wall, app.widgets.cachedLockObservedAt(wall))) {
            engine.recordExpiredLockState();
        }
        boolean needsLockReading = false;
        boolean strictReadbackMissing = false;
        if (proposal.quickRelock()) {
            var evidence = readLockEvidence(wall, lastEvaluatedAt, true);
            if (evidence.conflict() || evidence.known() && !evidence.locked()) {
                refreshCoordinator.resetAll();
                engine.consumeProposal(proposal);
                app.note("短离车快速回解已取消", "官方锁态已变化", false);
                return;
            }
            needsLockReading = !hasFreshRelockEvidence(evidence, wall);
        }
        if (proposal.pocketUnlock() || proposal.pocketResume() || proposal.lateConnection()) {
            var evidence = readLockEvidence(wall, lastEvaluatedAt, true);
            long minimum = proposal.minimumLockObservedAt(wall, lastEvaluatedAt);
            boolean conflict = evidence.conflict();
            boolean unlocked = evidence.known() && !evidence.locked()
                    && (allowStale || evidence.observedWallMs() >= minimum);
            if (conflict || unlocked) {
                String reason = conflict ? "官方车锁状态有冲突" : "官方车况显示车辆已解锁";
                refreshCoordinator.resetAll();
                engine.recordUnlockEnd(proposal, reason);
                engine.consumeProposal(proposal);
                app.note(proposal.lateConnection() ? "补解锁已取消" : "口袋靠近解锁已取消", reason, false);
                return;
            }
            strictReadbackMissing = !evidence.known() || evidence.observedWallMs() < minimum;
            needsLockReading = !allowStale && strictReadbackMissing;
        }
        if (check.needsRefresh() || needsLockReading) {
            if (direction == ControlDirection.UNLOCK && allowStale) {
                waitFor(direction, refreshCoordinator.inFlight() ? "正在主动刷新官方卡片车况" : check.reason());
                engine.markWaitingForLockReadback();
                return;
            }
            triggerProposalRefresh(proposal);
            waitFor(direction, proposal.reconnectedReturn() ? "已确认靠近，等待官方锁态" : "等待官方卡片同步有效车况");
            engine.markWaitingForLockReadback();
            return;
        }
        boolean usedStaleUnlockFallback = direction == ControlDirection.UNLOCK && allowStale
                && ((check.notice() == null && check.widget() != null
                        && app.widgets.freshLockObservedAt(app.widgets.primary(), System.currentTimeMillis()) <= 0L)
                || strictReadbackMissing);
        long preDispatchWallMs = System.currentTimeMillis();
        int departureDbm = proposal.pocketDeparture() ? engine.pocketDepartureDbm() : Integer.MAX_VALUE;
        ActionRouter.DispatchResult result = !check.ready()
                ? new ActionRouter.DispatchResult("blocked", check.reason())
                : app.actions.executeGalaxyProximityLock(selected, direction, preferNotification, this::hasLiveKeyLink,
                        () -> !charging.blocksAutomation(app.pauseKeyWhileCharging())
                                && supplementalDispatchEvidence(proposal, allowStale) && engine.isProposalValid(direction, proximity.revision(),
                                SystemClock.elapsedRealtime(), proposal, LocalDateTime.now())
                         && (direction == ControlDirection.LOCK ? canDispatchLock() : engine.unlockSelectionRevision()
                                == proximity.unlockProfiles().selectionRevision()
                                 && (proposal.pocketUnlock() || canDispatchUnlock(policy.sensitivity(), LocalDateTime.now()))),
                        allowStale);
        refreshCoordinator.resetAll();
        long postDispatchElapsedMs = SystemClock.elapsedRealtime();
        boolean delivered = "dispatched".equals(result.state());
        if (delivered && usedStaleUnlockFallback) {
            engine.recordStaleUnlockFallback(proposal);
            app.note("刷新超时已降级解锁", "官方卡片刷新较慢，已按刷新前「已锁」状态点按解锁", false);
        }
        if (delivered && proposal.pocketUnlock()) {
            engine.markPocketUnlocked(proposal, postDispatchElapsedMs, preDispatchWallMs, false);
            pocket.reset();
        } else {
            engine.consumeProposal(proposal);
        }
        long noticePostedAt = app.actions.consumeLastNotificationLockPostedAt();
        if (direction == ControlDirection.LOCK && (delivered || "satisfied".equals(result.state()))) {
            engine.suppressPocketVisit(postDispatchElapsedMs);
        }
        if (delivered) {
            if (direction == ControlDirection.UNLOCK) {
                lastUnlockDispatchedWallMs = System.currentTimeMillis();
                if (!proposal.pocketUnlock()) engine.markUnlocked();
                cancelLockRetry();
            } else if (direction == ControlDirection.LOCK && noticePostedAt >= 0L) {
                long nowWall = System.currentTimeMillis();
                boolean stale = GalaxyKeyLockDeliveryPolicy.isStaleNotification(noticePostedAt, nowWall);
                GalaxyKeyLockDeliveryPolicy.LockEvidence evidence = readLockEvidence(nowWall, postDispatchElapsedMs, true);
                boolean lockedAfter = evidence.known() && evidence.locked() && evidence.observedWallMs() > preDispatchWallMs;
                if (!evidence.conflict() && GalaxyKeyLockDeliveryPolicy.shouldScheduleRetry(direction, true, stale,
                        proximity.enabled(ControlDirection.LOCK), lockedAfter)) {
                    pendingLockRetry = new GalaxyKeyLockDeliveryPolicy.PendingRetry(
                            postDispatchElapsedMs, preDispatchWallMs, app.actions.nonProximityDispatchSeq(), departureDbm);
                    pendingLockRetryPlan = choice;
                    engine.beginDepartureFarRun();
                }
            }
        } else if (direction == ControlDirection.UNLOCK) {
            engine.recordUnlockEnd(proposal, result.note());
            cancelLockRetry();
        }
        finishDispatchOutcome(proposal.quickRelock() ? "短离车快速回解"
                : proposal.lateConnection() ? "到车补解锁" : actionLabel(direction), result);
    }

    private void maybePreRefreshUnlockCard(boolean unlock, GalaxyProximity.SignatureState cardState, long nowElapsedMs) {
        var choice = chooseUnlockProfile();
        boolean approaching = engine.shouldPreRefreshForUnlock(nowElapsedMs);
        if (!GalaxyKeyLockDeliveryPolicy.canStartPreRefresh(
                unlock, engine.unlockPathChosenThisApproach(),
                cardState == GalaxyProximity.SignatureState.MATCHED,
                app.actions.controlPause() == ActionRouter.ControlPause.NONE,
                approaching, refreshCoordinator.inFlight(),
                refreshCoordinator.lastPreRefreshStartedAtMs(), nowElapsedMs)) {
            return;
        }
        ActionRouter.ProximityLockCheck check = app.actions.checkGalaxyProximityLock(
                selected, ControlDirection.UNLOCK, prefersNotification(choice), false);
        if (!check.needsRefresh()) return;
        long token = refreshCoordinator.startPreRefresh(nowElapsedMs);
        app.actions.refresh((state, note) -> {
            refreshCoordinator.complete(token, "refreshed".equals(state));
            lastWidgetLockReadAtMs = 0L;
            if (proximity != null && proximity.current(session)) requestEvaluation();
        });
    }

    private void triggerProposalRefresh(GalaxyProximityPolicy.Proposal proposal) {
        long token = refreshCoordinator.startOrAdoptProposalRefresh(proposal, lastEvaluatedAt);
        if (token == 0L) return;
        app.actions.refresh((state, note) -> {
            refreshCoordinator.complete(token, "refreshed".equals(state));
            lastWidgetLockReadAtMs = 0L;
            if (proximity != null && proximity.current(session)) requestEvaluation();
        });
    }

    private void maybeArmDisconnectLockGrace(long now) {
        if (proximity == null || !proximity.enabled(ControlDirection.LOCK) || !app.isArmed()) return;
        var card = app.widgets == null ? null : app.widgets.primary();
        if (card != null && app.widgets.freshLockObservedAt(card, System.currentTimeMillis()) > 0L
                && app.widgets.read().motion().contains("行驶")) {
            return;
        }
        var lockPlan = chooseLockProfile(LocalDateTime.now());
        if (lockPlan == null) return;
        var lockPolicy = engine.activePolicy(ControlDirection.LOCK);
        boolean pendingLock = engine.observed() != null && engine.observed().direction() == ControlDirection.LOCK;
        boolean recentNear = lockPolicy.lastNearAt() >= 0L && now - lockPolicy.lastNearAt() <= DISCONNECT_NEAR_MAX_AGE_MS;
        int smoothed = lockPolicy.smoothedRssi();
        boolean leavingSignal = lockPolicy.signalBand() == GalaxyProximityPolicy.Band.FAR
                || smoothed != Integer.MIN_VALUE && smoothed <= engine.farDbm() + 6;
        if (!pendingLock && !(recentNear && leavingSignal)) return;
        pendingDisconnectLock = new PendingDisconnectLock(now + DISCONNECT_LOCK_GRACE_MS,
                System.currentTimeMillis(), app.actions.nonProximityDispatchSeq(), lockPlan);
        disconnectRefreshInFlight = false;
        disconnectRefreshFailed = false;
        app.note("蓝牙断开前正在远离", "保留短暂离车补锁窗口（若未上锁将自动补锁）", false);
    }

    private void clearDisconnectLockGrace() {
        pendingDisconnectLock = null;
        disconnectRefreshInFlight = false;
        disconnectRefreshFailed = false;
    }

    private void evaluatePendingDisconnectLock(long now, boolean lockEnabled, GalaxyProximity.SignatureState cardState) {
        PendingDisconnectLock grace = pendingDisconnectLock;
        if (grace == null) return;
        if (!lockEnabled || now > grace.deadlineElapsedMs() || !keyAcl.disconnected()
                || app.actions.nonProximityDispatchSeq() != grace.manualDispatchSeq()
                || cardState == GalaxyProximity.SignatureState.CHANGED
                || proximity.hasConflictingVehicle(selected, false)
                || !Objects.equals(chooseLockProfile(LocalDateTime.now()), grace.plan())) {
            clearDisconnectLockGrace();
            return;
        }
        var card = app.widgets == null ? null : app.widgets.primary();
        if (card != null && app.widgets.freshLockObservedAt(card, System.currentTimeMillis()) > 0L
                && app.widgets.read().motion().contains("行驶")) {
            clearDisconnectLockGrace();
            return;
        }
        if (cardState != GalaxyProximity.SignatureState.MATCHED
                || app.actions.controlPause() != ActionRouter.ControlPause.NONE
                || disconnectRefreshInFlight) {
            return;
        }
        boolean preferNotification = grace.plan().preferNotification();
        ActionRouter.ProximityLockCheck check = app.actions.checkGalaxyProximityLock(
                selected, ControlDirection.LOCK, preferNotification);
        if (check.needsRefresh()) {
            if (!disconnectRefreshFailed) {
                disconnectRefreshInFlight = true;
                app.actions.refresh((state, note) -> {
                    disconnectRefreshInFlight = false;
                    disconnectRefreshFailed = !"refreshed".equals(state);
                    lastWidgetLockReadAtMs = 0L;
                    if (proximity != null && proximity.current(session)) requestEvaluation();
                });
            }
            return;
        }
        if (!check.ready()) {
            clearDisconnectLockGrace();
            finishDispatchOutcome("离车断连自动上锁", new ActionRouter.DispatchResult("blocked", check.reason()));
            return;
        }
        ActionRouter.DispatchResult result = app.actions.executeGalaxyProximityLock(
                selected, ControlDirection.LOCK, preferNotification,
                () -> proximity != null && proximity.running() && proximity.matchesAuthorizedCard(selected)
                        && !proximity.hasConflictingVehicle(selected, false),
                () -> !charging.blocksAutomation(app.pauseKeyWhileCharging())
                        && pendingDisconnectLock == grace && keyAcl.disconnected()
                        && SystemClock.elapsedRealtime() <= grace.deadlineElapsedMs());
        if ("waiting".equals(result.state())) return;
        clearDisconnectLockGrace();
        app.actions.consumeLastNotificationLockPostedAt();
        if ("dispatched".equals(result.state()) || "satisfied".equals(result.state())) {
            engine.suppressPocketVisit(SystemClock.elapsedRealtime());
        }
        finishDispatchOutcome("离车断连自动上锁", result);
    }

    private void updateWakeLock(boolean activeRanging, boolean waiting, long now) {
        if (rangingWake == null) return;
        if (activeRanging || waiting) {
            if (!rangingWake.isHeld() || now >= nextWakeRenewAtMs) {
                rangingWake.acquire(RANGE_WAKE_MS);
                nextWakeRenewAtMs = now + WAKE_RENEW_MS;
            }
        } else {
            releaseWakeLock();
        }
    }

    private void releaseWakeLock() {
        nextWakeRenewAtMs = 0L;
        if (rangingWake != null && rangingWake.isHeld()) rangingWake.release();
    }

    private boolean supplementalDispatchEvidence(GalaxyProximityPolicy.Proposal proposal, boolean allowStale) {
        if (!proposal.pocketUnlock() && !proposal.pocketResume() && !proposal.pocketDeparture()
                && !proposal.lateConnection() && !proposal.quickRelock()) return true;
        long now = SystemClock.elapsedRealtime();
        long wall = System.currentTimeMillis();
        if (app.actions.nonProximityDispatchSeq() != pocketManualSequence
                || signatureState() != GalaxyProximity.SignatureState.MATCHED) return false;
        var card = app.widgets.primary();
        if (card != null && app.widgets.freshLockObservedAt(card, wall) > 0L
                && app.widgets.read().motion().contains("行驶")) return false;
        var evidence = readLockEvidence(wall, now, true);
        if (proposal.quickRelock()) return app.quickRelockEnabled() && hasFreshRelockEvidence(evidence, wall);
        if (proposal.pocketDeparture()) {
            return GalaxyKeyLockDeliveryPolicy.confirmsUnlockedAfter(evidence, engine.pocketUnlockDispatchWall(), wall);
        }
        if (proposal.reconnectedReturn() && !verifiedReturnPeer()) return false;
        if (evidence.conflict() || (evidence.known() && !evidence.locked())) return false;
        if (allowStale && proposal.direction() == ControlDirection.UNLOCK) {
            var cached = app.widgets.checkGalaxyPhoneLock(wall, ControlDirection.UNLOCK);
            boolean recentlyLocked = evidence.known() && evidence.locked()
                    && KeyLockRefreshCoordinator.canFallbackToStaleState(ControlDirection.UNLOCK, wall, evidence.observedWallMs())
                    || cached.target() != null && cached.target().direction() == ControlDirection.UNLOCK;
            if (!recentlyLocked) return false;
            return (proposal.lateConnection() || proposal.pocketResume())
                    ? sampleSource == SampleSource.CONNECTION
                    : pocketUnlockRangeValid();
        }
        boolean confirmedLocked = evidence.known() && evidence.locked();
        if (proposal.lateConnection() || proposal.pocketResume()) {
            return sampleSource == SampleSource.CONNECTION && confirmedLocked
                    && evidence.observedWallMs() >= proposal.minimumLockObservedAt(wall, now);
        }
        return pocketUnlockRangeValid() && confirmedLocked;
    }

    private boolean hasFreshRelockEvidence(GalaxyKeyLockDeliveryPolicy.LockEvidence evidence, long wall) {
        return GalaxyKeyLockDeliveryPolicy.hasFreshConfirmedLock(evidence.known() && evidence.locked() && !evidence.conflict(),
                evidence.observedWallMs(), lastUnlockDispatchedWallMs, wall);
    }

    private boolean verifiedReturnPeer() {
        return connectedRssi.recoveredOriginalBond() || proximity.verifiedReturnPeer(selected, SystemClock.elapsedRealtime());
    }

    private void finishDispatchOutcome(String title, ActionRouter.DispatchResult result) {
        String note = switch (result.state()) {
            case "dispatched" -> result.note();
            case "blocked" -> "未点按 · " + result.note();
            default -> result.note();
        };
        app.note(title, note, "blocked".equals(result.state()) || "unknown".equals(result.state()));
        showStatus(note);
        if ("unknown".equals(result.state())) stopWithReason("点按结果未知，请核对实车后重新开始监测", true);
    }

    private GalaxyKeyLockDeliveryPolicy.LockEvidence readLockEvidence(long nowWallMs, long nowElapsedMs,
                                                                      boolean cardMatched) {
        if (cardMatched && app.widgets != null) {
            long currentRevision = app.widgets.primaryRevision();
            if (currentRevision != lastWidgetLockRevision || lastWidgetLockReadAtMs <= 0L
                    || nowElapsedMs - lastWidgetLockReadAtMs >= 5_000L) {
                lastWidgetLockReadAtMs = nowElapsedMs;
                lastWidgetLockRevision = currentRevision;
                GalaxyWidgets.PhoneLockCheck check = app.widgets.checkGalaxyPhoneLock(nowWallMs);
                if (check.target() != null && check.observedAtWallMs() > 0L) {
                    cachedWidgetDirection = check.target().direction();
                    cachedWidgetObservedWallMs = check.observedAtWallMs();
                } else {
                    cachedWidgetDirection = null;
                    cachedWidgetObservedWallMs = 0L;
                }
            }
        } else {
            lastWidgetLockReadAtMs = 0L;
        }
        boolean widgetValid = cardMatched && cachedWidgetDirection != null
                && cachedWidgetObservedWallMs > 0L
                && nowWallMs >= cachedWidgetObservedWallMs
                && (nowWallMs - cachedWidgetObservedWallMs) <= GalaxyKeyLockDeliveryPolicy.MAX_CONFIRMED_LOCK_AGE_MS;
        GalaxyKeyLockDeliveryPolicy.LockEvidence widgetEvidence = widgetValid
                ? new GalaxyKeyLockDeliveryPolicy.LockEvidence(
                        true, cachedWidgetDirection == ControlDirection.UNLOCK, cachedWidgetObservedWallMs)
                : GalaxyKeyLockDeliveryPolicy.LockEvidence.UNKNOWN;

        Boolean noticeLock = app.galaxyKeyNotifications.identifies(selected.address(), nowWallMs)
                ? app.galaxyKeyNotifications.explicitLockState() : null;
        long noticePostedAt = noticeLock != null ? app.galaxyKeyNotifications.postedAt() : 0L;
        GalaxyKeyLockDeliveryPolicy.LockEvidence noticeEvidence = noticeLock != null && noticePostedAt > 0L
                ? new GalaxyKeyLockDeliveryPolicy.LockEvidence(true, noticeLock, noticePostedAt)
                : GalaxyKeyLockDeliveryPolicy.LockEvidence.UNKNOWN;

        return GalaxyKeyLockDeliveryPolicy.resolveLockEvidence(noticeEvidence, widgetEvidence);
    }

    private void evaluatePendingLockRetry(GalaxyKeyLockDeliveryPolicy.PendingRetry retry,
                                           GalaxyKeyLockDeliveryPolicy.LockEvidence evidence,
                                          GalaxyProximity.SignatureState cardState) {
        long now = SystemClock.elapsedRealtime();
        long elapsed = now - retry.sentAtMs;
        if (elapsed > GalaxyKeyLockDeliveryPolicy.MAX_RETRY_WINDOW_MS || evidence.conflict()) {
            cancelLockRetry();
            return;
        }
        boolean lockedAfterLock = evidence.known() && evidence.locked() && evidence.observedWallMs() > retry.sentWallMs;
        boolean inFarBand = engine.activePolicy(ControlDirection.LOCK).signalBand() == GalaxyProximityPolicy.Band.FAR;
        boolean inSameDepartureRun = engine.inDepartureFarRun();
        boolean manualIntervened = app.actions.nonProximityDispatchSeq() != retry.manualDispatchSeq;
        boolean fresh = sampleFresh(now);
        int rawRssi = engine.lastRssi();
        int farDbm = Math.min(engine.farDbm(), retry.departureLimitDbm);
        if (GalaxyKeyLockDeliveryPolicy.shouldCancelRetry(
                fresh, rawRssi, farDbm, inFarBand, lockedAfterLock, manualIntervened) || !inSameDepartureRun) {
            cancelLockRetry();
            return;
        }
        if (engine.smoothedRssi(ControlDirection.LOCK) > retry.departureLimitDbm) {
            cancelLockRetry();
            return;
        }
        boolean enabled = canDispatchLock() && Objects.equals(engine.lockProfile(), pendingLockRetryPlan);
        boolean connected = hasLiveKeyLink();
        if (!enabled || !connected) {
            cancelLockRetry();
            return;
        }
        if (cardState != GalaxyProximity.SignatureState.MATCHED
                || app.actions.controlPause() != ActionRouter.ControlPause.NONE) return;
        boolean unlockedAfterLock = GalaxyKeyLockDeliveryPolicy.confirmsUnlockedAfter(
                evidence, retry.sentWallMs, System.currentTimeMillis());
        if (GalaxyKeyLockDeliveryPolicy.canRetryNow(
                false, enabled, connected, fresh, rawRssi, engine.smoothedRssi(ControlDirection.LOCK),
                farDbm, inFarBand, inSameDepartureRun, unlockedAfterLock, manualIntervened, elapsed)) {
            ActionRouter.DispatchResult result = app.actions.retryGalaxyProximityLock(selected, pendingLockRetryPlan.preferNotification(), () -> {
                if (charging.blocksAutomation(app.pauseKeyWhileCharging())
                        || !proximity.current(session) || !hasLiveKeyLink() || !canDispatchLock()
                        || !Objects.equals(engine.lockProfile(), pendingLockRetryPlan)) return false;
                long dispatchAt = SystemClock.elapsedRealtime();
                return dispatchAt - retry.sentAtMs <= GalaxyKeyLockDeliveryPolicy.MAX_RETRY_WINDOW_MS
                        && sampleFresh(dispatchAt) && engine.inDepartureFarRun();
            });
            if ("waiting".equals(result.state())) {
                lastWidgetLockReadAtMs = 0L;
                return;
            }
            cancelLockRetry();
            app.actions.consumeLastNotificationLockPostedAt();
            finishDispatchOutcome("离开自动上锁复核", result);
        }
    }

    private void cancelLockRetry() {
        pendingLockRetry = null;
        pendingLockRetryPlan = null;
        engine.clearDepartureFarRun();
    }

    private void waitFor(ControlDirection direction, String reason) {
        engine.setWaitingReason(reason);
        showStatus(actionLabel(direction) + " · " + reason);
    }

    private static boolean prefersNotification(GalaxyUnlockProfiles.Choice choice) {
        return choice != null && choice.preferNotification();
    }

    private boolean hasNotificationRoute(LocalDateTime now) {
        return prefersNotification(chooseUnlockProfile(now)) || prefersNotification(chooseLockProfile(now));
    }

    private boolean notificationRequiredForRanging() {
        LocalDateTime now = LocalDateTime.now();
        var unlock = chooseUnlockProfile(now);
        var lock = chooseLockProfile(now);
        return (unlock != null || lock != null)
                && (unlock == null || unlock.preferNotification()) && (lock == null || lock.preferNotification());
    }

    private boolean allowsConnectedRssi() {
        return keyAcl.allowsConnectedRssi(false, false);
    }

    private boolean hasLiveKeyLink() {
        if (keyAcl.disconnected() || selected != proximity.binding()) return false;
        boolean recovered = sampleSource == SampleSource.CONNECTION && sampleFresh(SystemClock.elapsedRealtime())
                && connectedRssi.recoveredOriginalBond();
        if (connectedRssi.checkingOriginalBond() && !recovered) return false;
        if (proximity.hasConflictingVehicle(selected, recovered)) return false;
        return proximity.hasConnectedKey(selected.address())
                || sampleSource == SampleSource.CONNECTION && connectedRssi.connected()
                && allowsConnectedRssi() && sampleFresh(SystemClock.elapsedRealtime());
    }

    private String waitingForSamples() {
        boolean failedProbe = connectedRssi.hasRotationCandidate() && connectedRssi.triedOriginalBond() && !connectedRssi.measuring();
        String details = "蓝牙链路 · " + (failedProbe ? "原配对连接未恢复，请在「自动车锁方案」中核对车机" : waitingLink);
        if (!hasNotificationRoute(LocalDateTime.now())) return details;
        String notice = app.voiceListenerConnected() ? app.galaxyKeyNotifications.status()
                : MiHomeNotificationListener.hasAccess(this) ? "口袋车控通知监听未连接" : "请开启口袋车控通知使用权";
        return details + "\n官方通知 · " + notice;
    }

    private void showStatus(String status) {
        long now = SystemClock.elapsedRealtime();
        LocalDateTime localTime = LocalDateTime.now();
        boolean fresh = sampleFresh(now);
        boolean connectedSample = sampleSource == SampleSource.CONNECTION;
        StringJoiner details = new StringJoiner("\n");
        if (!fresh) details.add(waitingForSamples());
        if (!fresh && callback != null) {
            if (lastScanCallbackAtMs == 0L || lastScanCallbackAtMs < scanStartedAtMs
                    || now - lastScanCallbackAtMs >= GalaxyKeyScanHealthPolicy.STALE_CALLBACK_MS) {
                details.add("扫描暂无回调");
            } else if (!recentSignal(lastAcceptedBroadcastAtMs, now)) {
                details.add("扫描有回调，等待本车有效样本");
            }
        }
        if (connectedRssi.measuring() && !recentSignal(lastConnectedSampleAtMs, now)) {
            details.add(connectedRssi.connected() ? "车机已连接，等待测距样本" : "连接态测距 · " + connectedRssi.status());
        }
        String profile = BluetoothKeyDisplay.planMatchStatus(ControlDirection.UNLOCK, proximity.enabled(ControlDirection.UNLOCK),
                proximity.unlockProfiles(), engine.upcoming(), location, this, localTime);
        if (proximity.enabled(ControlDirection.LOCK)) details.add("上锁方案 · "
                + BluetoothKeyDisplay.planMatchStatus(ControlDirection.LOCK, true, proximity.unlockProfiles(),
                engine.lockProfile(), location, this, localTime));
        if (location.locating() && !"正在定位".equals(profile)) details.add("正在定位");
        if (currentPocketChoice() != null) {
            details.add("口袋靠近解锁 · " + pocket.status(now));
        }
        GalaxyUnlockProfiles.Choice effective = engine.effectiveUnlockProfile();
        if (effective != null && !effective.equals(engine.upcoming())) details.add("本轮使用 · " + BluetoothKeyDisplay.profileLabel(effective));
        var signal = BluetoothKeyDisplay.signal(engine, now, connectedSample, canMonitorUnlock(localTime),
                engine.lockProfile() != null);
        proximity.updateTransitions(session, engine.recentTransitions());
        ScanState state = callback != null ? (fastScan ? ScanState.FAST : ScanState.BALANCED)
                : scanErrorCode != 0 || scanStartedAtMs != 0L ? ScanState.RECOVERING : ScanState.STARTING;
        proximity.showStatus(session, status, details.toString(), state, profile, signal);
    }

    private static boolean recentSignal(long at, long now) {
        return at > 0L && now >= at && now - at <= TUNING.sampleAgeMs();
    }

    private static String actionLabel(ControlDirection direction) {
        return direction == ControlDirection.UNLOCK ? "靠近自动解锁" : "离开自动上锁";
    }

    private void stopWithReason(String reason) {
        stopWithReason(reason, false);
    }

    private void stopWithReason(String reason, boolean clearIntent) {
        stopScan();
        if (proximity != null && proximity.current(session)) {
            if (clearIntent) proximity.stopBySafety(session, reason);
            else proximity.ended(session, reason);
            app.note("银河自动车锁监测已停止", reason, true);
        }
        stopSelf();
    }

    private void stopScan() {
        wakeBackoff.reset();
        vehicleBeacons.clear();
        charging.stop(this);
        peerEncryption.stop(this);
        chargingPaused = false;
        chargingSuppressions = 0L;
        main.removeCallbacks(tick);
        if (proximity != null) proximity.setMonitoringObserver(null);
        if (windowReceiverRegistered) {
            unregisterReceiver(windowReceiver);
            windowReceiverRegistered = false;
        }
        if (windowAlarm != null) {
            getSystemService(AlarmManager.class).cancel(windowAlarm);
            windowAlarm.cancel();
            windowAlarm = null;
        }
        nextWindowChange = null;
        nextWindowWake = null;
        windowRevision = -1;
        if (keyLinkRegistered) {
            unregisterReceiver(keyLinkReceiver);
            keyLinkRegistered = false;
        }
        stopRanging();
        GalaxyKeyBridge.unbindKeepAlive(this);
        lastVehicleScanResult = null;
        if (proximity != null) proximity.updateTransitions(session, engine.recentTransitions());
        engine.reset();
        adapter = null;
    }

    private void pauseForCharging() {
        if (chargingPaused) return;
        chargingPaused = true;
        stopRanging();
        engine.suspendAutomation(lastEvaluatedAt);
        lastVehicleScanResult = null;
        lastVehicleActivityAtMs = 0L;
        GalaxyKeyBridge.unbindKeepAlive(this);
        if (windowAlarm != null) getSystemService(AlarmManager.class).cancel(windowAlarm);
        nextWindowWake = null;
        windowRevision = -1L;
        engine.recordChargingSuppression(charging.plug(), ++chargingSuppressions);
        String status = "充电中 · 自动解闭锁已暂停";
        updateScanNotice(status);
        proximity.updateTransitions(session, engine.recentTransitions());
        proximity.showStatus(session, status, "", ScanState.PAUSED, "", null);
    }

    private void stopRanging() {
        if (pocket != null) pocket.reset();
        engine.clearPocketApproach();
        preScan.clear();
        clearNamedReconnect();
        if (connectedRssi != null) {
            connectedRssi.observeRotationCandidate("", false);
            connectedRssi.stop();
        }
        if (location != null) location.stop();
        stopActiveScan();
        scanReconnectName = "";
        sampleSource = null;
        fastScan = false;
        scanModePinned = false;
        fastScanUntil = 0L;
        scanStartedAtMs = 0L;
        lastScanCallbackAtMs = 0L;
        lastAcceptedBroadcastAtMs = 0L;
        lastConnectedSampleAtMs = 0L;
        lastScanRestartAtMs = 0L;
        consecutiveStaleRestarts = 0;
        scanRetryAtMs = 0L;
        scanErrorCode = 0;
        scanRecovery = GalaxyKeyScanHealthPolicy.Action.NONE;
        connectedNearSinceMs = 0L;
        cancelLockRetry();
        refreshCoordinator.resetAll();
        clearDisconnectLockGrace();
        releaseWakeLock();
        nextWaitingLinkCheckAt = 0;
        scanner = null;
    }

    @Override public void onDestroy() {
        stopScan();
        if (proximity != null) proximity.ended(session, "监测已停止");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
