package com.otrong.carcontrol.phone;

import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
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

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.Objects;

/** Observes the enrolled BLE device and uses the reviewed top widget for automatic actions. */
public final class LynkKeyService extends Service {
    private static final String CHANNEL = "lynk_key_monitor";
    private static final String WINDOW = "com.otrong.carcontrol.phone.LYNK_KEY_WINDOW";
    private static final String STOP = "com.otrong.carcontrol.phone.LYNK_KEY_STOP";
    private static final int NOTICE_ID = 6108;
    private static final long RANGE_WAKE_MS = 20_000L;
    private static final long WAKE_RENEW_MS = 8_000L;
    private static final long DISCONNECT_LOCK_GRACE_MS = 12_000L;
    private static final long DISCONNECT_NEAR_MAX_AGE_MS = 20_000L;
    private static final String CONNECTION = "connection";
    private static final GalaxyProximityPolicy.Tuning TUNING = GalaxyProximityPolicy.Tuning.VEHICLE_RESILIENT;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final BleCarTransport transport = new BleCarTransport();
    private final ChargingGate charging = new ChargingGate();
    private final KeyPeerEncryption peerEncryption = new KeyPeerEncryption();
    private boolean chargingPaused;
    private long chargingSuppressions;
    private final Runnable tick = this::tick;
    private final GalaxyKeyScanHealthPolicy.StartBudget scanBudget = new GalaxyKeyScanHealthPolicy.StartBudget();
    private final KeyRangingWindow window = new KeyRangingWindow();
    private PendingIntent windowAlarm;
    private Instant scheduledWake;
    private LynkKeyBroadcast broadcast;
    private LynkOfficialWake officialWake;
    private final LynkWakeVisit wakeVisit = new LynkWakeVisit();
    private final KeyReconnectDiscovery reconnectDiscovery = new KeyReconnectDiscovery();
    private CarProximityEngine broadcastDistance;
    private long broadcastDistanceSampleAt = -1L;
    private long lastBroadcastUi = -1;
    private boolean screenOn = true;
    private boolean observingBtState;
    private final BroadcastReceiver btStateChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) return;
            int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            if (state == BluetoothAdapter.STATE_ON) {
                if (broadcast != null) broadcast.resetStaleRestarts();
                MiHomeNotificationListener.recoverIfNeeded(app);
            }
            if (state == BluetoothAdapter.STATE_ON || state == BluetoothAdapter.STATE_OFF) scheduleNow();
        }
    };
    private boolean observingClock;
    private final BroadcastReceiver clockChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(action)) {
                screenOn = true;
                MiHomeNotificationListener.recoverIfNeeded(app);
                pocket.reset();
                engine.updatePocketCover(-1L);
                if (broadcast != null) broadcast.resetStaleRestarts();
            } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                screenOn = false;
            } else {
                window.invalidate();
            }
            scheduleNow();
        }
    };
    private record PendingDisconnectLock(long deadlineElapsedMs, long manualDispatchSeq,
                                         GalaxyUnlockProfiles.Choice plan) {}
    private GarageApp app;
    private LynkKeyAutomation.Run run;
    private PocketDetector pocket;
    private GalaxyConnectedRssi connectedRssi;
    private CarProximityEngine engine;
    private GalaxyUnlockProfiles profiles;
    private GalaxyUnlockLocation location;
    private boolean locationForeground;
    private boolean triedLocationForeground;
    private PowerManager.WakeLock rangingWake;
    private long nextWakeRenewAt;
    private final KeyLockRefreshCoordinator refreshCoordinator = new KeyLockRefreshCoordinator();
    private PendingDisconnectLock pendingDisconnectLock;
    private boolean disconnectRefreshInFlight;
    private boolean disconnectRefreshFailed;
    private String lastAction = "";
    private boolean sameVehicle;
    private String waitingReason = "";
    private boolean wakeAllowed;
    private boolean manualOverride;
    private long manualDispatchSeq;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        app = (GarageApp) getApplication();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        var selected = app.lynkKey.run();
        if (intent == null) {
            selected = app.lynkKey.restoreStickyRun();
            if (selected == null) {
                stopSelf(startId);
                return START_NOT_STICKY;
            }
            if (startMonitoring(selected)) tick();
            return START_STICKY;
        }
        long request = intent.getLongExtra(LynkKeyAutomation.RUN_ID, -1);
        if (STOP.equals(intent.getAction())) {
            if (selected != null && request == selected.id() && app.lynkKey.current(selected)) {
                app.lynkKey.stop();
            } else if (run == null) {
                stopSelf(startId);
            }
            return START_NOT_STICKY;
        }
        if (selected == null || request != selected.id() || !app.lynkKey.current(selected)) {
            if (run == null) stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (run == selected) {
            if (WINDOW.equals(intent.getAction())) scheduleNow();
            return START_STICKY;
        }
        if (startMonitoring(selected)) tick();
        return START_STICKY;
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.S)
    private boolean startMonitoring(LynkKeyAutomation.Run selected) {
        boolean preserveManualOverride = run != null && run.address().equals(selected.address())
                && (manualOverride || manualDispatchSeq != app.actions.nonProximityDispatchSeq());
        endRanging();
        run = selected;
        try {
            startForeground(NOTICE_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } catch (SecurityException | IllegalStateException unavailable) {
            stop("系统未能启动领克钥匙监测");
            return false;
        }
        engine = new CarProximityEngine(TUNING);
        pocket = new PocketDetector(this, main, charging::charging, this::scheduleNow,
                () -> app.note("口袋补偿传感器降级", "1.5 秒内未收到接近传感器数据，继续普通测距", false));
        broadcastDistance = new CarProximityEngine(TUNING);
        long now = SystemClock.elapsedRealtime();
        engine.syncSettings(run.id(), now);
        broadcastDistance.syncSettings(run.id(), now);
        broadcast = new LynkKeyBroadcast(this, transport, scanBudget, app.lynkKey, selected, this::scheduleNow);
        broadcastDistanceSampleAt = -1L;
        lastBroadcastUi = -1;
        officialWake = new LynkOfficialWake(this, main, state -> {
            if (state == LynkOfficialWake.State.IDLE || !app.lynkKey.current(selected)) return;
            boolean problem = switch (state) {
                case UNAVAILABLE, BLOCKED, TIMEOUT, DISCONNECTED -> true;
                default -> false;
            };
            app.appendEvent("领克官方钥匙唤醒", state.label, problem);
            publishStatus(SystemClock.elapsedRealtime());
        });
        wakeAllowed = false;
        wakeVisit.reset();
        window.invalidate();
        windowAlarm = PendingIntent.getService(this, NOTICE_ID, new Intent(this, LynkKeyService.class)
                .setAction(WINDOW).putExtra(LynkKeyAutomation.RUN_ID, selected.id()),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        profiles = app.lynkKey.unlockProfiles();
        location = new GalaxyUnlockLocation(this);
        sameVehicle = false;
        manualOverride = preserveManualOverride;
        manualDispatchSeq = app.actions.nonProximityDispatchSeq();
        lastAction = "";
        connectedRssi = new GalaxyConnectedRssi(this, main, selected.address(), (rssi, at) -> {
            if (app.lynkKey.current(selected) && run == selected) record(rssi, at);
        }, this::scheduleNow);
        PowerManager power = getSystemService(PowerManager.class);
        if (power != null) {
            screenOn = power.isInteractive();
            rangingWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketCar:LynkKeyRanging");
            rangingWake.setReferenceCounted(false);
        }
        try {
            var clockFilter = new IntentFilter(Intent.ACTION_TIME_CHANGED);
            clockFilter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            clockFilter.addAction(Intent.ACTION_SCREEN_ON);
            clockFilter.addAction(Intent.ACTION_SCREEN_OFF);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(clockChanged, clockFilter, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(clockChanged, clockFilter);
            observingClock = true;
            var btFilter = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
            String senderPermission = android.Manifest.permission.BLUETOOTH_PRIVILEGED;
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(btStateChanged, btFilter, senderPermission, main, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(btStateChanged, btFilter, senderPermission, main);
            }
            observingBtState = true;
            charging.start(this, this::tick);
            peerEncryption.start(this, main);
            app.lynkKey.setMonitorObserver(this::scheduleNow);
            transport.observeConnection(this, run.address(), connected -> {
                if (!app.lynkKey.current(selected) || chargingPaused) return;
                if (!connected) loseConnection(SystemClock.elapsedRealtime());
                scheduleNow();
            });
        } catch (SecurityException | IllegalStateException unavailable) {
            stop("请检查附近设备权限后重新启动监测");
            return false;
        }
        return app.lynkKey.current(run);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private Notification notification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "领克钥匙息屏监测", NotificationManager.IMPORTANCE_LOW));
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent stop = PendingIntent.getService(this, NOTICE_ID, new Intent(this, LynkKeyService.class)
                .setAction(STOP).putExtra(LynkKeyAutomation.RUN_ID, run.id()), flags);
        PendingIntent open = PendingIntent.getActivity(this, NOTICE_ID, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_garage)
                .setContentTitle("领克钥匙息屏监测").setContentText("监测已核对的本车，通过首页顶部小组件控锁")
                .setContentIntent(open).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_garage), "停止监测", stop).build())
                .build();
    }

    private void scheduleNow() {
        if (officialWake != null && location != null) syncWakeAvailability(chooseUnlockProfile(LocalDateTime.now()));
        main.removeCallbacks(tick);
        main.post(tick);
    }

    private void tick() {
        if (!app.lynkKey.current(run)) return;
        if (GalaxyKeyScan.missingPermissions(this).length != 0) {
            stop("附近设备权限已关闭，监测已停止");
            return;
        }
        var card = app.lynkKey.cardState();
        if (card == LynkKeyAutomation.CardState.NEEDS_REVIEW || card == LynkKeyAutomation.CardState.UNAUTHORIZED) {
            app.lynkKey.revokeWidget();
            return;
        }
        if (charging.blocksAutomation(app.pauseKeyWhileCharging())) {
            pauseForCharging();
            return;
        }
        chargingPaused = false;
        ZonedDateTime time = ZonedDateTime.now();
        window.update(time, run.unlock(), run.lock(), profiles);
        if (!Objects.equals(scheduledWake, window.wake())) {
            scheduledWake = window.wake();
            var alarms = getSystemService(AlarmManager.class);
            if (scheduledWake == null) alarms.cancel(windowAlarm);
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, scheduledWake.toEpochMilli(), windowAlarm);
        }
        advance();
        main.removeCallbacks(tick);
        if (!app.lynkKey.current(run)) return;
        long delay = sameVehicle || pendingDisconnectLock != null ? 500L : GalaxyKeyPowerSavePolicy.IDLE_TICK_INTERVAL_MS;
        main.postDelayed(tick, window.nextDelay(time.toInstant(), delay));
    }

    private void record(int rssi, long at) {
        if (charging.blocksAutomation(app.pauseKeyWhileCharging()) || !app.lynkKey.current(run) || !sameVehicle
                || !run.lock() && !profiles.canUnlockAt(LocalDateTime.now())) return;
        var card = app.lynkKey.cardState();
        if (card != LynkKeyAutomation.CardState.READY && !awaitingSameCardRefresh(card)) return;
        long now = SystemClock.elapsedRealtime();
        engine.syncUnlockSelection(profiles.selectionRevision());
        var time = LocalDateTime.now();
        var choice = chooseUnlockProfile(time);
        engine.selectPocketPlan(choice);
        if (choice == null && engine.upcoming() != null) engine.selectUnlockProfile(() -> null);
        var lockChoice = chooseLockProfile(engine, time, choice);
        engine.selectLockProfile(lockChoice);
        var sample = new CarTransport.Sample(run.address(), rssi, at, now, CONNECTION);
        if (engine.recordSample(sample, lockChoice != null, choice != null, true, () -> choice)) {
            if (rssi > engine.farDbm()) clearDisconnectLockGrace();
            if (window.phase() == KeyRangingWindow.Phase.ACTIVE && !manualOverride
                    && manualDispatchSeq == app.actions.nonProximityDispatchSeq()
                    && app.lynkKey.connectedForControl(run)) {
                engine.offerLateConnectionUnlock(sample, choice, () -> app.lynkKey.verifiedAddress(run.address()));
            }
            boolean watch = shouldWatchPocket(choice, now) && app.lynkKey.verifiedAddress(run.address());
            if (watch) engine.observePocketFar(broadcastDistance, choice, now);
            pocket.observe(watch, at, now, rssi > engine.farDbm());
            if (watch) engine.recordPocketApproach(pocket.coveredSince(), now);
            else engine.clearPocketApproach();
            if (broadcast.state() != GalaxyProximity.ScanState.CONNECTED) {
                broadcast.pause(GalaxyProximity.ScanState.CONNECTED);
                broadcastDistance.resetRanging(now);
            }
            evaluate(now);
        }
    }

    private void recordBroadcast(CarTransport.Sample sample) {
        long now = SystemClock.elapsedRealtime();
        if (charging.blocksAutomation(app.pauseKeyWhileCharging()) || !app.lynkKey.current(run)
                || !app.lynkKey.matchesWidget() || sameVehicle && engine.sampleFresh(now)) return;
        ZonedDateTime time = ZonedDateTime.now();
        window.update(time, run.unlock(), run.lock(), profiles);
        if (window.phase() == KeyRangingWindow.Phase.PAUSED) return;
        var choice = chooseUnlockProfile(time.toLocalDateTime());
        broadcastDistance.syncUnlockSelection(profiles.selectionRevision());
        if (choice == null && broadcastDistance.upcoming() != null) broadcastDistance.selectUnlockProfile(() -> null);
        var lockChoice = chooseLockProfile(broadcastDistance, time.toLocalDateTime(), choice);
        broadcastDistance.selectLockProfile(lockChoice);
        // Keep passive observations separate from the engine that proposes vehicle actions.
        if (!broadcastDistance.recordSample(sample, lockChoice != null, choice != null, () -> choice)) return;
        if (run.address().equals(sample.address())) engine.observeOwnBroadcast(sample.atElapsedMs());
        broadcastDistanceSampleAt = sample.atElapsedMs();
        broadcast.accepted(sample.atElapsedMs());
        engine.syncUnlockSelection(profiles.selectionRevision());
        if (window.phase() == KeyRangingWindow.Phase.ACTIVE && run.address().equals(sample.address())
                && app.lynkKey.verifiedAddress(run.address()) && !manualOverride
                && manualDispatchSeq == app.actions.nonProximityDispatchSeq()) {
            engine.recordLateConnectionBroadcast(broadcastDistance, sample, choice);
        }
        engine.selectPocketPlan(choice);
        pocket.observe(shouldWatchPocket(choice, now), sample.atElapsedMs(), now, sample.rssi() > engine.farDbm());
        maybeWake(sample, now, time, choice, false);
        if (lastBroadcastUi < 0 || now - lastBroadcastUi >= GalaxyKeyPowerSavePolicy.NORMAL_CONNECTED_RSSI_INTERVAL_MS) {
            lastBroadcastUi = now;
            publishStatus(now);
        }
    }

    private boolean syncWakeAvailability(GalaxyUnlockProfiles.Choice choice) {
        boolean next = !charging.blocksAutomation(app.pauseKeyWhileCharging())
                && window.phase() == KeyRangingWindow.Phase.ACTIVE && choice != null
                && app.lynkKey.officialWakeEnabled()
                && !manualOverride && manualDispatchSeq == app.actions.nonProximityDispatchSeq();
        if (next != wakeAllowed) {
            wakeAllowed = next;
            officialWake.cancel();
            wakeVisit.reset();
            reconnectDiscovery.clear();
        }
        return next;
    }

    private void recordReconnectBroadcast(CarTransport.Sample sample) {
        if (!app.lynkKey.current(run) || !app.lynkKey.matchesWidget() || sameVehicle) return;
        var time = ZonedDateTime.now();
        window.update(time, run.unlock(), run.lock(), profiles);
        var choice = chooseUnlockProfile(time.toLocalDateTime());
        if (!syncWakeAvailability(choice)) return;
        long now = SystemClock.elapsedRealtime();
        if (reconnectDiscovery.observe(sample.address(), sample.rssi(), sample.atElapsedMs(), now)) {
            maybeWake(sample, now, time, choice, true);
        }
    }

    private void maybeWake(CarTransport.Sample sample, long now, ZonedDateTime time,
                           GalaxyUnlockProfiles.Choice choice, boolean discoveredByName) {
        boolean allowWake = syncWakeAvailability(choice)
                && choice.activeAt(time.minus(now - sample.atElapsedMs(), java.time.temporal.ChronoUnit.MILLIS).toLocalDateTime());
        if (wakeVisit.observe(allowWake, sameVehicle || transport.aclConnected(), sample.rssi(), sample.atElapsedMs(), now)
                && !boundPeerConnected() && !vehicleDriving()) {
            if (discoveredByName) app.appendEvent("领克钥匙断线恢复", "发现同名广播，尝试唤醒官方钥匙", false);
            officialWake.request();
        }
    }

    @SuppressLint("MissingPermission")
    private void updateLocation() {
        boolean unlockPlaces = run.unlock() && profiles.hasEnabledPlaces(ControlDirection.UNLOCK);
        boolean lockPlaces = run.lock() && profiles.hasEnabledPlaces(ControlDirection.LOCK);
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
        boolean activePlaces = unlockPlaces && profiles.hasActivePlaces(time, ControlDirection.UNLOCK)
                || lockPlaces && profiles.hasActivePlaces(time, ControlDirection.LOCK);
        if ((sameVehicle || broadcastDistance.sampleFresh(SystemClock.elapsedRealtime())) && activePlaces) {
            location.startIfAvailable();
        } else location.stop();
    }

    @SuppressLint("MissingPermission")
    private void advance() {
        long now = SystemClock.elapsedRealtime();
        boolean active = window.phase() == KeyRangingWindow.Phase.ACTIVE;
        boolean allowWake = syncWakeAvailability(chooseUnlockProfile(LocalDateTime.now()));
        var card = app.lynkKey.cardState();
        if (active && awaitingSameCardRefresh(card)) {
            if (!boundPeerConnected()) loseConnection(now);
            else if (connectedRssi.connected()) updateConnectedRssi(now, true);
            evaluate(now);
            return;
        }
        if (card != LynkKeyAutomation.CardState.READY || window.phase() == KeyRangingWindow.Phase.PAUSED) {
            pocket.reset();
            engine.clearPocketApproach();
            engine.cancelReconnectVisit();
            app.lynkKey.clearObservation();
            officialWake.cancel();
            wakeVisit.reset();
            reconnectDiscovery.clear();
            if (sameVehicle || connectedRssi.measuring()) loseConnection(now);
            broadcast.pause(GalaxyProximity.ScanState.PAUSED);
            broadcastDistance.resetRanging(now);
            location.stop();
            publishStatus(now);
            return;
        }
        if (!active) {
            pocket.reset();
            engine.clearPocketApproach();
            engine.cancelReconnectVisit();
            if (sameVehicle || connectedRssi.measuring()) loseConnection(now);
            reconnectDiscovery.clear();
            if (app.lynkKey.verifiedAddress(run.address())) {
                broadcast.update(now, true, false, this::recordBroadcast, this::recordReconnectBroadcast);
            } else broadcast.pause(GalaxyProximity.ScanState.PAUSED);
            location.stop();
            publishStatus(now);
            return;
        }
        var snapshot = CarKeyConnections.read(this);
        var match = app.lynkKey.checkAddress(snapshot, now);
        waitingReason = match == LynkKeyLink.Match.CHECKING_NAME ? "正在复核同名车机的连接"
                : app.lynkKey.candidate(snapshot).state().lynkHint();
        if (match == LynkKeyLink.Match.RESTORED) {
            var next = app.lynkKey.run();
            var visit = run.unlock() && next.unlock() && !manualOverride && manualDispatchSeq == app.actions.nonProximityDispatchSeq()
                    ? engine.returnForAddressChange(run.address(), next.address(), peerEncryption.verified(next.address())) : null;
            if (startMonitoring(next)) {
                engine.syncUnlockSelection(profiles.selectionRevision());
                engine.restoreDisconnectedVisit(visit);
                main.post(tick);
            }
            return;
        }
        boolean verified = match == LynkKeyLink.Match.BOUND;
        if (sameVehicle && !verified) loseConnection(now);
        if (!sameVehicle && verified) {
            clearDisconnectLockGrace();
            broadcast.resetStaleRestarts();
            app.lynkKey.verifyCurrentOfficialPeer();
            var liveUnlock = chooseUnlockProfile(LocalDateTime.now());
            if (!manualOverride && manualDispatchSeq == app.actions.nonProximityDispatchSeq()
                    && liveUnlock != null && window.phase() == KeyRangingWindow.Phase.ACTIVE
                    && engine.activePolicy(ControlDirection.UNLOCK).visit() == GalaxyProximityPolicy.Visit.WAITING
                    && !engine.unlockPathChosenThisApproach()
                    && broadcastDistanceSampleAt >= 0 && now - broadcastDistanceSampleAt <= TUNING.gapRetainMs()
                    && broadcastDistance.activePolicy(ControlDirection.UNLOCK).visit() == GalaxyProximityPolicy.Visit.AWAY
                    && liveUnlock.equals(broadcastDistance.activePolicy(ControlDirection.UNLOCK).sensitivity())) {
                engine.armUnlockFromConfirmedFar(liveUnlock);
            }
            keepAwakeForRanging(now);
        }
        sameVehicle = verified;
        boolean discoverByName = !verified && (allowWake || GalaxyKeyPeer.Names.LYNK.isFullName(app.lynkKey.savedName()));
        if (!discoverByName) reconnectDiscovery.clear();
        if (verified && engine.sampleFresh(now)) broadcast.pause(GalaxyProximity.ScanState.CONNECTED);
        else if (snapshot.state() == CarKeyConnections.State.BLUETOOTH_OFF) broadcast.pause(GalaxyProximity.ScanState.PAUSED);
        else if (discoverByName || app.lynkKey.verifiedAddress(run.address())) {
            broadcast.update(now, false, discoverByName, this::recordBroadcast, this::recordReconnectBroadcast);
            broadcast.checkHealth(now, sameVehicle && connectedRssi.connected(), screenOn, false);
        } else broadcast.pause(GalaxyProximity.ScanState.PAUSED);
        engine.observeBoundLink(verified ? GalaxyKeyAcl.GattState.PRESENT : GalaxyKeyAcl.GattState.ABSENT, now);
        if (engine.resetAfterSignalLoss(now, this::boundPeerConnected)) {
            broadcastDistance.suspendAutomation(now);
            broadcastDistanceSampleAt = -1L;
            refreshCoordinator.resetAll();
            clearDisconnectLockGrace();
            wakeVisit.reset();
            pocket.reset();
        }
        updateLocation();
        engine.syncUnlockSelection(profiles.selectionRevision());
        updateConnectedRssi(now, verified);
        evaluate(now);
    }

    @SuppressLint("MissingPermission")
    private void updateConnectedRssi(long now, boolean verified) {
        BluetoothManager bluetooth = getSystemService(BluetoothManager.class);
        connectedRssi.update(bluetooth == null ? null : bluetooth.getAdapter(), now, verified,
                this::boundPeerConnected);
    }

    private boolean boundPeerConnected() {
        return transport.isConnected(this, run.address());
    }

    private boolean awaitingSameCardRefresh(LynkKeyAutomation.CardState card) {
        return sameVehicle && card == LynkKeyAutomation.CardState.LOADING && app.widgets.showingPrimaryRefresh();
    }

    private void loseConnection(long now) {
        if (sameVehicle) maybeArmDisconnectLockGrace(now);
        sameVehicle = false;
        pocket.reset();
        wakeVisit.reset();
        reconnectDiscovery.clear();
        refreshCoordinator.resetAll();
        engine.setAclConnected(false, now);
        engine.resetRangingAfterDisconnect(now);
        connectedRssi.stop();
        if (pendingDisconnectLock == null) releaseWake();
    }

    private void evaluate(long now) {
        var time = LocalDateTime.now();
        var choice = chooseUnlockProfile(time);
        engine.selectPocketPlan(choice);
        engine.selectLockProfile(chooseLockProfile(engine, time, choice));
        if (manualDispatchSeq != app.actions.nonProximityDispatchSeq()) {
            manualDispatchSeq = app.actions.nonProximityDispatchSeq();
            manualOverride = true;
            clearDisconnectLockGrace();
            refreshCoordinator.resetAll();
            var inProgress = engine.observed();
            if (inProgress != null) engine.recordUnlockEnd(inProgress, "其他车控操作已中断本轮解锁");
            engine.consumeProposal(ControlDirection.UNLOCK);
            engine.consumeProposal(ControlDirection.LOCK);
            engine.suppressPocketVisit(now);
            pocket.reset();
        }
        var displayPolicy = engine.activePolicy(run.lock() ? ControlDirection.LOCK : ControlDirection.UNLOCK);
        if (manualOverride && displayPolicy.visit() == GalaxyProximityPolicy.Visit.AWAY) manualOverride = false;
        boolean watch = shouldWatchPocket(choice, now);
        pocket.update(watch, now);
        if (watch) engine.updatePocketCover(pocket.coveredSince());
        else engine.clearPocketApproach();
        if (engine.pocketUnlockDispatchWall() > 0L) {
            long wall = System.currentTimeMillis();
            engine.updatePocketDepartureEvidence(pocketLockEvidence(wall), wall);
        }
        var proposal = engine.nextProposal(now);
        var previous = engine.observed();
        String ended = engine.observeProposal(proposal, now);
        if (previous != null && !ended.isEmpty()) {
            reportAction(actionLabel(previous), new ActionRouter.DispatchResult("blocked", ended));
        }
        if (proposal != null) {
            evaluateProposal(proposal, now);
        } else {
            refreshCoordinator.clearProposalOnly();
            maybePreRefreshUnlockCard(now, time, app.lynkKey.cardState());
            evaluatePendingDisconnectLock(now);
            if (!app.lynkKey.current(run)) return;
        }
        if ((sameVehicle && (connectedRssi.measuring() || engine.sampleFresh(now) || engine.observed() != null))
                || pendingDisconnectLock != null) {
            keepAwakeForRanging(now);
        } else {
            releaseWake();
        }
        publishStatus(now);
    }

    private void publishStatus(long now) {
        boolean connectedSample = sameVehicle && engine.sampleFresh(now);
        boolean fresh = connectedSample || broadcastDistance.sampleFresh(now);
        CarProximityEngine display = connectedSample ? engine : broadcastDistance;
        LocalDateTime time = LocalDateTime.now();
        boolean unlockInWindow = run.unlock() && profiles.canUnlockAt(time);
        var signal = fresh ? BluetoothKeyDisplay.signal(display, now, connectedSample, unlockInWindow,
                display.lockProfile() != null) : null;
        var choice = chooseUnlockProfile(time);
        String status;
        if (window.phase() == KeyRangingWindow.Phase.PAUSED) {
            status = window.wake() == null ? "暂无启用的解锁时段" : "等待下一解锁时段";
        } else if (window.phase() == KeyRangingWindow.Phase.PREPARING) {
            status = "解锁时段即将开始 · 正在提前扫描";
        } else if (awaitingSameCardRefresh(app.lynkKey.cardState())) {
            var pending = engine.observed();
            status = pending != null && pending.reconnectedReturn() ? "已确认靠近，等待官方锁态" : "等待领克小组件回传车况";
        } else if (sameVehicle && !app.lynkKey.verifiedAddress(run.address())) {
            status = "同名车机已恢复测距，请在「自动车锁方案 → 核对车机」核对新的地址";
        } else if (fresh) {
            status = BluetoothKeyDisplay.distanceStatus(display, now, run.lock(), unlockInWindow);
        } else if (sameVehicle) {
            status = "已核对本车，等待连接态距离信号";
        } else {
            status = app.lynkKey.cardState() == LynkKeyAutomation.CardState.LOADING
                    ? "等待顶部小组件加载车辆信息" : (waitingReason.isEmpty() ? "息屏监测中，等待本车钥匙连接" : waitingReason);
        }
        String profile = BluetoothKeyDisplay.planMatchStatus(ControlDirection.UNLOCK, run.unlock(), profiles,
                choice, location, this, time);
        StringBuilder details = new StringBuilder(status).append("\n解锁方案 · ").append(profile);
        if (run.lock()) details.append("\n上锁方案 · ").append(BluetoothKeyDisplay.planMatchStatus(ControlDirection.LOCK,
                true, profiles, chooseLockProfile(display, time, choice), location, this, time));
        if (wakeAllowed && officialWake.state() != LynkOfficialWake.State.IDLE) {
            details.append("\n官方唤醒 · ").append(officialWake.state().label);
        }
        if (sameVehicle || fresh) details.append("\n蓝牙链路 · ")
                .append(sameVehicle ? "已检测到本车蓝牙连接" : "等待已核对的本车连接");
        if (!broadcast.error().isEmpty()) details.append('\n').append(broadcast.error());
        var effective = display.effectiveUnlockProfile();
        if (run.unlock() && effective != null && !effective.equals(choice)) {
            details.append("\n本轮使用 · ").append(BluetoothKeyDisplay.profileLabel(effective));
        }
        if (!lastAction.isEmpty()) details.append('\n').append(lastAction);
        if (choice != null && choice.pocketUnlock()) {
            details.append("\n口袋靠近解锁 · ").append(pocket.status(now));
        }
        app.lynkKey.report(run, details.toString(), broadcast.state(), signal,
                engine.recentTransitions(), broadcastDistance.recentTransitions());
    }

    private void evaluateProposal(GalaxyProximityPolicy.Proposal proposal, long now) {
        MiHomeNotificationListener.recoverIfNeeded(app);
        var card = app.lynkKey.cardState();
        if (awaitingSameCardRefresh(card)) {
            engine.setWaitingReason(proposal.reconnectedReturn() ? "已确认靠近，等待官方锁态" : "等待领克小组件同步车况");
            engine.markWaitingForLockReadback();
            return;
        }
        if (card != LynkKeyAutomation.CardState.READY) return;
        ControlDirection direction = proposal.direction();
        if (manualOverride || (direction == ControlDirection.LOCK ? !lockChoiceStillMatches()
                : engine.blocksUnlockProposal(proposal) || !unlockChoiceStillMatches(proposal.pocketUnlock()))) {
            refreshCoordinator.resetAll();
            if (!engine.blocksUnlockProposal(proposal)) {
                engine.recordUnlockEnd(proposal, manualOverride ? "其他车控操作已中断本轮解锁" : "当前解锁方案已变化");
            }
            engine.consumeProposal(proposal);
            return;
        }
        if (!sameVehicle || !app.lynkKey.verifiedAddress(run.address())) return;
        String action = actionLabel(proposal);
        if (vehicleDriving()) {
            refreshCoordinator.resetAll();
            String reason = "车辆显示行驶中，已跳过";
            engine.recordUnlockEnd(proposal, reason);
            engine.consumeProposal(proposal);
            reportAction(action, new ActionRouter.DispatchResult("blocked", reason));
            return;
        }
        boolean allowStale = refreshCoordinator.canFallbackAfterRefresh(proposal, now);
        if (refreshCoordinator.shouldWaitWhileRefreshing(proposal, now)) {
            engine.setWaitingReason("正在主动刷新领克卡片车况");
            engine.markWaitingForLockReadback();
            return;
        }
        var requestedRun = run;
        var requestedEngine = engine;
        long selectionRevision = profiles.selectionRevision();
        long dispatchSequence = app.actions.nonProximityDispatchSeq();
        long rangingRevision = engine.rangingRevision();
        long chargingSequence = chargingSuppressions;
        int departureDbm = proposal.pocketDeparture() ? engine.pocketDepartureDbm() : Integer.MIN_VALUE;
        long dispatchWall = System.currentTimeMillis();
        boolean staleUnlockFallback = direction == ControlDirection.UNLOCK && allowStale
                && app.widgets instanceof LynkWidgets lynkWidgets
                && needsStaleUnlockFallback(lynkWidgets, proposal, dispatchWall, now);
        var result = app.actions.executeLynkAutoLock(requestedRun, direction,
                proposal.approachFallback() || proposal.pocketUnlock() || proposal.pocketResume() || proposal.lateConnection(),
                proposal.minimumLockObservedAt(dispatchWall, SystemClock.elapsedRealtime()),
                () -> eligible(proposal) && hasPocketDepartureEvidence(proposal)
                        && engine.isProposalValid(direction, run.id(), SystemClock.elapsedRealtime(),
                        proposal, LocalDateTime.now()),
                () -> app.lynkKey.current(requestedRun) && run == requestedRun && engine == requestedEngine
                        && selectionRevision == profiles.selectionRevision()
                        && chargingSequence == chargingSuppressions
                        && dispatchSequence == app.actions.nonProximityDispatchSeq() && eligible(proposal)
                        && canConfirmProposal(proposal, rangingRevision, departureDbm, allowStale),
                allowStale);
        if ("waiting".equals(result.state())) {
            engine.setWaitingReason(result.note());
            return;
        }
        if ("readback".equals(result.state())) {
            if (app.widgets instanceof LynkWidgets widgets && refreshCoordinator.rejectedExpiredFallback(
                    proposal, now, dispatchWall, widgets.cachedLockObservedAt(dispatchWall))) {
                engine.recordExpiredLockState();
            }
            if (direction == ControlDirection.UNLOCK && allowStale) {
                engine.setWaitingReason(refreshCoordinator.inFlight() ? "正在主动刷新领克卡片车况" : result.note());
                engine.markWaitingForLockReadback();
                return;
            }
            triggerProposalRefresh(requestedRun, proposal, now);
            engine.setWaitingReason(proposal.reconnectedReturn() ? "已确认靠近，等待官方锁态" : result.note());
            engine.markWaitingForLockReadback();
            return;
        }
        refreshCoordinator.resetAll();
        boolean delivered = "dispatched".equals(result.state());
        if (delivered && staleUnlockFallback) {
            engine.recordStaleUnlockFallback(proposal);
            app.appendEvent("刷新超时已降级解锁", "领克卡片刷新较慢，已按刷新前「已锁」状态点按解锁", false);
        }
        if (!delivered) engine.recordUnlockEnd(proposal, result.note());
        if (delivered && proposal.pocketUnlock()) {
            engine.markPocketUnlocked(proposal, SystemClock.elapsedRealtime(), dispatchWall, true);
        } else {
            engine.consumeProposal(proposal);
            if (delivered && direction == ControlDirection.UNLOCK) engine.markUnlocked();
        }
        if (direction == ControlDirection.LOCK && (delivered || "satisfied".equals(result.state()))) {
            engine.suppressPocketVisit(SystemClock.elapsedRealtime());
        }
        reportAction(action, result);
        if ((proposal.pocketUnlock() || proposal.pocketResume() || proposal.pocketDeparture() || proposal.lateConnection())
                && "unknown".equals(result.state())) {
            app.lynkKey.clearMonitoringIntent();
            stop("自动控锁结果未知，请核对实车后重新开始监测");
        }
    }

    private void maybePreRefreshUnlockCard(long now, LocalDateTime time, LynkKeyAutomation.CardState card) {
        if (!sameVehicle || !app.lynkKey.verifiedAddress(run.address()) || manualOverride
                || manualDispatchSeq != app.actions.nonProximityDispatchSeq()) {
            return;
        }
        boolean unlockActive = run.unlock() && profiles.canUnlockAt(time) && window.phase() == KeyRangingWindow.Phase.ACTIVE;
        boolean signatureReady = card == LynkKeyAutomation.CardState.READY && app.widgets instanceof LynkWidgets;
        boolean controlReady = app.actions.controlPause() == ActionRouter.ControlPause.NONE && !vehicleDriving();
        if (!GalaxyKeyLockDeliveryPolicy.canStartPreRefresh(
                unlockActive, engine.unlockPathChosenThisApproach(),
                signatureReady, controlReady, engine.shouldPreRefreshForUnlock(now),
                refreshCoordinator.inFlight(), refreshCoordinator.lastPreRefreshStartedAtMs(), now)) {
            return;
        }
        if (!((LynkWidgets) app.widgets).checkAutomaticLock(System.currentTimeMillis()).needsRefresh()) return;
        var requestedRun = run;
        long token = refreshCoordinator.startPreRefresh(now);
        app.actions.refresh((state, note) -> {
            refreshCoordinator.complete(token, "refreshed".equals(state));
            if (app.lynkKey.current(requestedRun) && run == requestedRun) scheduleNow();
        });
    }

    private static boolean needsStaleUnlockFallback(LynkWidgets widgets, GalaxyProximityPolicy.Proposal proposal,
                                                  long wall, long elapsed) {
        var strict = widgets.checkAutomaticLock(wall);
        if (strict.needsRefresh()) return true;
        return proposal.lateConnection() && strict.observedAt() < proposal.minimumLockObservedAt(wall, elapsed);
    }

    private void triggerProposalRefresh(LynkKeyAutomation.Run expectedRun, GalaxyProximityPolicy.Proposal proposal,
                                        long now) {
        long token = refreshCoordinator.startOrAdoptProposalRefresh(proposal, now);
        if (token == 0L) return;
        app.actions.refresh((state, note) -> {
            refreshCoordinator.complete(token, "refreshed".equals(state));
            if (app.lynkKey.current(expectedRun) && run == expectedRun) scheduleNow();
        });
    }

    private void maybeArmDisconnectLockGrace(long now) {
        if (!run.lock() || manualOverride || !app.lynkKey.matchesWidget() || !app.lynkKey.verifiedAddress(run.address())
                || vehicleDriving()) {
            return;
        }
        var lockPolicy = engine.activePolicy(ControlDirection.LOCK);
        boolean pendingLock = engine.observed() != null && engine.observed().direction() == ControlDirection.LOCK;
        boolean recentNear = lockPolicy.lastNearAt() >= 0L && now - lockPolicy.lastNearAt() <= DISCONNECT_NEAR_MAX_AGE_MS;
        int smoothed = lockPolicy.smoothedRssi();
        boolean leavingSignal = lockPolicy.signalBand() == GalaxyProximityPolicy.Band.FAR
                || smoothed != Integer.MIN_VALUE && smoothed <= engine.farDbm() + 6;
        var time = LocalDateTime.now();
        var lockPlan = chooseLockProfile(engine, time, chooseUnlockProfile(time));
        if (lockPlan == null || (!pendingLock && !(recentNear && leavingSignal))) return;
        pendingDisconnectLock = new PendingDisconnectLock(now + DISCONNECT_LOCK_GRACE_MS,
                app.actions.nonProximityDispatchSeq(), lockPlan);
        disconnectRefreshInFlight = false;
        disconnectRefreshFailed = false;
        app.appendEvent("离开上锁 · 断连补锁", "保留短暂离车补锁窗口（若未上锁将自动补锁）", false);
    }

    private void clearDisconnectLockGrace() {
        pendingDisconnectLock = null;
        disconnectRefreshInFlight = false;
        disconnectRefreshFailed = false;
    }

    private void evaluatePendingDisconnectLock(long now) {
        PendingDisconnectLock grace = pendingDisconnectLock;
        if (grace == null) return;
        var time = LocalDateTime.now();
        var currentLock = chooseLockProfile(engine, time, chooseUnlockProfile(time));
        if (!run.lock() || manualOverride || sameVehicle || now > grace.deadlineElapsedMs()
                || app.actions.nonProximityDispatchSeq() != grace.manualDispatchSeq()
                || app.lynkKey.cardState() != LynkKeyAutomation.CardState.READY
                || !Objects.equals(currentLock, grace.plan()) || vehicleDriving()
                || !app.lynkKey.readyForDisconnectLock(run)) {
            clearDisconnectLockGrace();
            return;
        }
        if (disconnectRefreshInFlight) return;
        var requestedRun = run;
        long selectionRevision = profiles.selectionRevision();
        var result = app.actions.executeLynkAutoLock(requestedRun, ControlDirection.LOCK,
                false, 0L,
                () -> !charging.blocksAutomation(app.pauseKeyWhileCharging())
                        && pendingDisconnectLock == grace && app.lynkKey.current(requestedRun)
                        && run == requestedRun && !manualOverride
                        && SystemClock.elapsedRealtime() <= grace.deadlineElapsedMs()
                        && !vehicleDriving() && app.lynkKey.readyForDisconnectLock(requestedRun),
                () -> !charging.blocksAutomation(app.pauseKeyWhileCharging())
                        && pendingDisconnectLock == grace && app.lynkKey.current(requestedRun)
                        && run == requestedRun && selectionRevision == profiles.selectionRevision()
                        && grace.manualDispatchSeq() == app.actions.nonProximityDispatchSeq()
                        && !vehicleDriving() && app.lynkKey.readyForDisconnectLock(requestedRun),
                false, true);
        if ("waiting".equals(result.state())) return;
        if ("readback".equals(result.state())) {
            if (!disconnectRefreshFailed) {
                disconnectRefreshInFlight = true;
                app.actions.refresh((state, note) -> {
                    disconnectRefreshInFlight = false;
                    disconnectRefreshFailed = !"refreshed".equals(state);
                    if (app.lynkKey.current(requestedRun) && run == requestedRun) scheduleNow();
                });
            }
            return;
        }
        clearDisconnectLockGrace();
        if ("dispatched".equals(result.state()) || "satisfied".equals(result.state())) {
            engine.suppressPocketVisit(SystemClock.elapsedRealtime());
        }
        reportAction("离车断连上锁", result);
    }

    private boolean unlockChoiceStillMatches(boolean pocketUnlock) {
        var now = LocalDateTime.now();
        if (pocketUnlock) {
            return window.phase() == KeyRangingWindow.Phase.ACTIVE
                    && engine.unlockSelectionRevision() == profiles.selectionRevision()
                    && engine.matchesPocketApproach(chooseUnlockProfile(now), pocket.coveredSince());
        }
        var choice = engine.activePolicy(ControlDirection.UNLOCK).sensitivity();
        var current = profiles.choose(location.current(), now);
        if (engine.unlockSelectionRevision() != profiles.selectionRevision() || current == null) return false;
        if (choice.activeAt(now) && Objects.equals(choice, current)) return true;
        return choice.fallback() && !current.fallback() && current.activeAt(now)
                && engine.smoothedRssi(ControlDirection.UNLOCK) >= current.dbm()
                && engine.activePolicy(ControlDirection.UNLOCK).medianRssi() >= current.dbm();
    }

    private GalaxyUnlockProfiles.Choice chooseUnlockProfile(LocalDateTime time) {
        return run.unlock() ? profiles.choose(location.current(), time) : null;
    }

    private GalaxyUnlockProfiles.Choice chooseLockProfile(CarProximityEngine distance, LocalDateTime time,
                                                         GalaxyUnlockProfiles.Choice unlock) {
        if (!run.lock()) return null;
        return profiles.chooseLock(location.current(), time, unlock, unlock == null ? null : distance.effectiveUnlockProfile());
    }

    private boolean lockChoiceStillMatches() {
        var time = LocalDateTime.now();
        var choice = engine.lockProfile();
        return choice != null && choice.equals(chooseLockProfile(engine, time, chooseUnlockProfile(time)));
    }

    private boolean eligible(GalaxyProximityPolicy.Proposal proposal) {
        ControlDirection direction = proposal.direction();
        long now = SystemClock.elapsedRealtime();
        return !charging.blocksAutomation(app.pauseKeyWhileCharging())
                && app.lynkKey.current(run) && run.enabled(direction) && !manualOverride
                && (!(proposal.pocketUnlock() || proposal.pocketResume() || proposal.lateConnection())
                        || manualDispatchSeq == app.actions.nonProximityDispatchSeq())
                && sameVehicle && engine.sampleFresh(now) && !vehicleDriving()
                && (direction == ControlDirection.LOCK ? lockChoiceStillMatches() : unlockChoiceStillMatches(proposal.pocketUnlock()))
                && app.lynkKey.connectedForControl(run);
    }

    private boolean shouldWatchPocket(GalaxyUnlockProfiles.Choice choice, long now) {
        return choice != null && choice.pocketUnlock() && window.phase() == KeyRangingWindow.Phase.ACTIVE && !manualOverride
                && manualDispatchSeq == app.actions.nonProximityDispatchSeq() && engine.pocketMonitoring(now);
    }

    private GalaxyKeyLockDeliveryPolicy.LockEvidence pocketLockEvidence(long nowWall) {
        return pocketLockEvidence(nowWall, null);
    }

    private GalaxyKeyLockDeliveryPolicy.LockEvidence pocketLockEvidence(long nowWall, ControlDirection allowStaleDirection) {
        if (!app.lynkKey.matchesWidget() || !(app.widgets instanceof LynkWidgets widgets)) {
            return GalaxyKeyLockDeliveryPolicy.LockEvidence.UNKNOWN;
        }
        var check = widgets.checkAutomaticLock(nowWall, allowStaleDirection);
        return check.locked() == null ? GalaxyKeyLockDeliveryPolicy.LockEvidence.UNKNOWN
                : new GalaxyKeyLockDeliveryPolicy.LockEvidence(true, check.locked(), check.observedAt());
    }

    private boolean hasPocketDepartureEvidence(GalaxyProximityPolicy.Proposal proposal) {
        if (!proposal.pocketDeparture()) return true;
        long wall = System.currentTimeMillis();
        return manualDispatchSeq == app.actions.nonProximityDispatchSeq()
                && GalaxyKeyLockDeliveryPolicy.confirmsUnlockedAfter(
                        pocketLockEvidence(wall, null), engine.pocketUnlockDispatchWall(), wall);
    }

    private boolean canConfirmProposal(GalaxyProximityPolicy.Proposal proposal, long rangeRevision, int departureDbm,
                                       boolean allowStale) {
        if (proposal.pocketUnlock()) {
            return engine.canConfirmPocketUnlock(proposal, chooseUnlockProfile(LocalDateTime.now()),
                    pocket.coveredSince(), SystemClock.elapsedRealtime());
        }
        var policy = engine.activePolicy(proposal.direction());
        if (proposal.pocketResume() && engine.rangingRevision() != rangeRevision) return false;
        if (proposal.lateConnection()) {
            long wall = System.currentTimeMillis();
            boolean fallbackUnlock = allowStale && proposal.direction() == ControlDirection.UNLOCK;
            var evidence = pocketLockEvidence(wall, fallbackUnlock ? ControlDirection.UNLOCK : null);
            if (engine.rangingRevision() != rangeRevision || !evidence.known() || !evidence.locked()) return false;
            if (!fallbackUnlock && evidence.observedWallMs() < proposal.minimumLockObservedAt(wall, SystemClock.elapsedRealtime())) {
                return false;
            }
        }
        if (proposal.pocketDeparture() && (engine.rangingRevision() != rangeRevision
                || policy.smoothedRssi() > departureDbm)) return false;
        return policy.signalBand() == (proposal.direction() == ControlDirection.UNLOCK
                ? GalaxyProximityPolicy.Band.NEAR : GalaxyProximityPolicy.Band.FAR);
    }

    private boolean vehicleDriving() {
        var widgets = app.widgets;
        var card = widgets == null ? null : widgets.primary();
        if (card == null) return false;
        long now = System.currentTimeMillis();
        long observedAt = widgets.freshLockObservedAt(card, now);
        return observedAt > 0L && observedAt <= now && widgets.read().motion().contains("行驶");
    }

    private void reportAction(String action, ActionRouter.DispatchResult result) {
        lastAction = action + " · " + result.note();
        app.appendEvent(action, result.note(), !("dispatched".equals(result.state()) || "satisfied".equals(result.state())));
    }

    private static String actionLabel(GalaxyProximityPolicy.Proposal proposal) {
        return proposal.direction() == ControlDirection.LOCK ? "离开上锁"
                : proposal.lateConnection() ? "到车补解锁" : "靠近解锁";
    }

    private void keepAwakeForRanging(long now) {
        if (rangingWake != null && (!rangingWake.isHeld() || now >= nextWakeRenewAt)) {
            rangingWake.acquire(RANGE_WAKE_MS);
            nextWakeRenewAt = now + WAKE_RENEW_MS;
        }
    }

    private void releaseWake() {
        nextWakeRenewAt = 0L;
        if (rangingWake != null && rangingWake.isHeld()) rangingWake.release();
    }

    private void stop(String status) {
        endRanging();
        app.lynkKey.finished(run, status);
        stopSelf();
    }

    private void endRanging() {
        charging.stop(this);
        peerEncryption.stop(this);
        chargingPaused = false;
        chargingSuppressions = 0L;
        main.removeCallbacks(tick);
        if (pocket != null) pocket.reset();
        reconnectDiscovery.clear();
        if (app != null) app.lynkKey.setMonitorObserver(null);
        if (windowAlarm != null) {
            getSystemService(AlarmManager.class).cancel(windowAlarm);
            windowAlarm = null;
        }
        scheduledWake = null;
        if (observingClock) {
            unregisterReceiver(clockChanged);
            observingClock = false;
        }
        if (observingBtState) {
            unregisterReceiver(btStateChanged);
            observingBtState = false;
        }
        if (officialWake != null) officialWake.cancel();
        if (location != null) location.stop();
        locationForeground = false;
        triedLocationForeground = false;
        transport.stop(this);
        if (connectedRssi != null) connectedRssi.stop();
        refreshCoordinator.resetAll();
        clearDisconnectLockGrace();
        releaseWake();
    }

    private void pauseForCharging() {
        if (chargingPaused) return;
        chargingPaused = true;
        long now = SystemClock.elapsedRealtime();
        if (scheduledWake != null) getSystemService(AlarmManager.class).cancel(windowAlarm);
        scheduledWake = null;
        window.invalidate();
        pocket.reset();
        sameVehicle = false;
        wakeAllowed = false;
        wakeVisit.reset();
        officialWake.cancel();
        reconnectDiscovery.clear();
        app.lynkKey.clearObservation();
        refreshCoordinator.resetAll();
        clearDisconnectLockGrace();
        connectedRssi.stop();
        broadcast.pause(GalaxyProximity.ScanState.PAUSED);
        releaseWake();
        location.stop();
        engine.suspendAutomation(now);
        broadcastDistance.suspendAutomation(now);
        broadcastDistanceSampleAt = -1L;
        engine.recordChargingSuppression(charging.plug(), ++chargingSuppressions);
        app.lynkKey.report(run, "充电中 · 自动解闭锁已暂停", GalaxyProximity.ScanState.PAUSED, null,
                engine.recentTransitions(), broadcastDistance.recentTransitions());
    }

    @Override public void onDestroy() {
        endRanging();
        if (app != null) app.lynkKey.finished(run, "领克钥匙监测已停止");
        super.onDestroy();
    }
}
