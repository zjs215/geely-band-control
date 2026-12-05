package com.otrong.carcontrol.phone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.KeyguardManager;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import com.otrong.carcontrol.phone.MiHomeVoiceStatus.ControlStage;

import java.util.function.BooleanSupplier;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** The phone core is the only caller allowed to dispatch a resolved control. */
final class ActionRouter {
    private static final String TAG = "GarageApp";
    private static final int CONFIRM_NOTICE = 2;
    private static final String CONFIRM_CHANNEL = "galaxy_confirmation";
    private static final String UNMAPPED = "请在手机核对银河小组件配置";
    private static final String DISPATCHED = "已发送命令";
    private static final long CONTROL_WAIT_MS = 5_000;
    private static final long LYNK_PROXIMITY_WAIT_MS = 9_000;

    enum ControlPause {
        NONE("", ""),
        DISPATCH("blocked", "正在同步银河车况"),
        FUNCTION("blocked", "该功能正在处理中"),
        PHONE_CONFIRM("phone_confirm", "请在手机确认银河操作"),
        WIDGET_UPDATE("blocked", "已处理，等待银河更新");

        final String status;
        final String message;

        ControlPause(String status, String message) {
            this.status = status;
            this.message = message;
        }
    }

    enum VoiceRoute { REJECTED, TEST, CONFIRMATION_PAGE, LEGACY_MI_HOME_CONTROL }
    private enum LegacyEntry { MI_HOME, WEAR, PHONE_KEY, PROXIMITY, LYNK_PROXIMITY }

    private record AuthorizedTarget(LegacyEntry entry, WearTransport.Session session, CarAction action,
                                    BrandAdapter.Target target, LynkConfirmation expected, String voiceTitle,
                                    ControlDirection proximityDirection, BooleanSupplier confirmationSource,
                                    boolean allowStaleLock, boolean allowDisconnectLock) {
        AuthorizedTarget(LegacyEntry entry, WearTransport.Session session, CarAction action,
                         BrandAdapter.Target target, LynkConfirmation expected, String voiceTitle) {
            this(entry, session, action, target, expected, voiceTitle, null, null, false, false);
        }
    }
    private record VoiceObservation(String title, long previousReadingAt) {}
    private record Dispatch(int cardId, long widgetRevision, long dispatchedWall, CarAction action, String slot, String targetKey,
                            LegacyLynkConfirmation.Attempt lynkAttempt, VoiceObservation voice,
                            ControlDirection phoneLockDirection, LegacyEntry entry) {}
    private final class PendingControl {
        final Dispatch dispatch;
        final String function;
        final boolean exclusive;
        final boolean clicked;
        final Runnable timeout = () -> finishControlObservation(this, false, true);
        final LynkKeyAutomation.Run lynkRun;
        final long manualSequence;
        boolean sharedConfirmation;
        boolean confirmationSubmitted;

        PendingControl(Dispatch dispatch, String function, boolean exclusive, boolean clicked) {
            this.dispatch = dispatch;
            lynkRun = dispatch.entry() == LegacyEntry.LYNK_PROXIMITY ? app.lynkKey.run() : null;
            manualSequence = nonProximityDispatchSeq;
            this.function = function;
            this.exclusive = exclusive;
            this.clicked = clicked;
        }
    }
    record DispatchResult(String state, String note) {}
    record ProximityLockCheck(BrandAdapter.Target widget, OfficialKeyNotifications.Button notice,
                              String reason, boolean needsRefresh) {
        ProximityLockCheck(String reason) { this(null, null, reason, false); }

        boolean ready() { return widget != null || notice != null; }
    }
    record DispatchHistoryEntry(long timeMs, String entry, String action, String state, String note) {}
    private record RequestKey(ModuleRegistry.Wear transport, String device, String id) {}
    private record Receipt(BandMessage request, String state, String note) {}

    private final GarageApp app;
    private final Handler main;
    final ConfirmationCoordinator confirmations;
    private final LegacyLynkConfirmation legacyLynk;
    private final Map<RequestKey, Receipt> receipts = new LinkedHashMap<>();
    private final ControlDispatches<PendingControl> inFlight = new ControlDispatches<>();
    private final List<DispatchHistoryEntry> dispatchHistory = new ArrayList<>();
    private long nonProximityDispatchSeq;
    private boolean confirmationVisible;
    private int handledConfirmation = AppWidgetManager.INVALID_APPWIDGET_ID;

    ActionRouter(GarageApp app, SharedPreferences prefs, Handler main) {
        this.app = app;
        this.main = main;
        confirmations = new ConfirmationCoordinator(app, prefs, main);
        legacyLynk = new LegacyLynkConfirmation(app);
    }

    void revoke() {
        confirmations.clearWearable();
        confirmations.clearMiHome();
        confirmations.clearOppoPage();
        legacyLynk.revoke();
    }

    void onMiHomeDisabled() {
        confirmations.clearMiHome();
        legacyLynk.revoke();
    }

    void onBrandChanged() {
        for (PendingControl pending : inFlight.snapshot()) main.removeCallbacks(pending.timeout);
        inFlight.clear();
        receipts.clear();
        handledConfirmation = AppWidgetManager.INVALID_APPWIDGET_ID;
        updateConfirmationNotice();
    }

    void onWidgetChange(int id) {
        if (app.brand == BrandConfig.LYNKCO) confirmations.clearWearable();
        ConfirmationCoordinator.VoiceConfirmation pending = confirmations.currentMiHome();
        if (pending != null && !voiceTargetMatches(pending, control(pending.action()))) {
            confirmations.clearMiHome();
            app.reportMiHomeControl(pending.title(), ControlStage.BLOCKED, "车控按钮已变化，确认已取消");
        }
        boolean confirming = app.widgets.hasOfficialConfirmation(id);
        if (handledConfirmation == id && !confirming) {
            handledConfirmation = AppWidgetManager.INVALID_APPWIDGET_ID;
        }
        if (confirming) {
            for (PendingControl flight : confirmationCandidates(id)) {
                if (!flight.sharedConfirmation) finishControlObservation(flight, false);
            }
        } else {
            List<PendingControl> flights = inFlight.snapshot();
            if (!flights.isEmpty()) {
                Map<CarAction, BrandAdapter.Control> current = app.activeBrand().resolve();
                for (PendingControl flight : flights) {
                    Dispatch sent = flight.dispatch;
                    if (sent.cardId() != id) continue;
                    boolean updated = sent.entry() == LegacyEntry.LYNK_PROXIMITY
                            ? lynkLockReadBack(sent) : targetChanged(current.get(sent.action()), sent);
                    if (updated) finishControlObservation(flight, true);
                }
            }
        }
        updateConfirmationNotice();
    }

    private List<PendingControl> confirmationCandidates(int cardId) {
        List<PendingControl> flights = new ArrayList<>();
        for (PendingControl flight : inFlight.snapshot()) {
            if (flight.dispatch.cardId() == cardId) flights.add(flight);
        }
        // A card-level prompt does not identify a command when several commands overlap.
        if (flights.size() > 1) {
            for (PendingControl flight : flights) flight.sharedConfirmation = true;
        }
        return flights;
    }

    static VoiceRoute classifyVoice(VoiceAdapter.Proposal proposal, BrandConfig brand) {
        if (proposal.source() == null || !brand.namespace.equals(proposal.namespace())) return VoiceRoute.REJECTED;
        boolean hasControl = proposal.action() != null || proposal.toggle() != null || proposal.direction() != null;
        if (proposal.kind() == VoiceAdapter.Kind.TEST && !hasControl) return VoiceRoute.TEST;
        if (proposal.source() == ModuleRegistry.Voice.OPPO) {
            return proposal.kind() == VoiceAdapter.Kind.OPEN_CONFIRMATION && !hasControl
                    ? VoiceRoute.CONFIRMATION_PAGE : VoiceRoute.REJECTED;
        }
        return proposal.source() == ModuleRegistry.Voice.MI_HOME && proposal.kind() == VoiceAdapter.Kind.CONTROL && hasControl
                ? VoiceRoute.LEGACY_MI_HOME_CONTROL : VoiceRoute.REJECTED;
    }

    boolean onVoiceProposal(VoiceIngress.Accepted accepted) {
        VoiceAdapter.Proposal proposal = accepted.proposal();
        if (!app.voiceEnabled(proposal.source())) return false;
        VoiceRoute route = classifyVoice(proposal, app.activeBrand().config());
        if (route == VoiceRoute.REJECTED) return false;
        boolean miHome = proposal.source() == ModuleRegistry.Voice.MI_HOME;
        String source = miHome ? "米家" : "小布";
        Log.i(TAG, "event=voice_notification_received id=" + accepted.id() + " source=" + proposal.source()
                + " kind=" + proposal.kind() + " field=" + proposal.matchedField());
        app.appendEvent(source + "通知已接收", "已匹配「" + proposal.label() + "」 · " + proposal.matchedField(), false);
        switch (route) {
            case TEST -> app.recordVoiceTest(proposal);
            case CONFIRMATION_PAGE -> {
                confirmations.requestOppoPage(accepted.id(), proposal.postedAt());
                app.changed();
            }
            case LEGACY_MI_HOME_CONTROL -> routeMiHome(accepted.id(), proposal);
            case REJECTED -> { }
        }
        return true;
    }

    private void routeMiHome(String id, VoiceAdapter.Proposal proposal) {
        LynkConfirmation toggle = proposal.toggle();
        CarAction action;
        BrandAdapter.Control control;
        if (toggle != null) {
            String function = toggle.functionName();
            Map.Entry<CarAction, BrandAdapter.Control> selected = null;
            for (var entry : app.activeBrand().resolve().entrySet()) {
                BrandAdapter.Target target = entry.getValue().target();
                if (target == null || !matchesLynkToggle(target, toggle)) continue;
                if (selected != null) {
                    app.reportMiHomeControl(proposal.label(), ControlStage.BLOCKED,
                            "官方卡片有多个" + function + "按钮，请在穿戴端选择");
                    return;
                }
                selected = entry;
            }
            if (selected == null) {
                String notice = liveControlNotice(controlPause(), false);
                app.reportMiHomeControl(proposal.label(), ControlStage.BLOCKED,
                        notice.isEmpty() ? "未识别到可用的领克" + function + "按钮" : notice);
                return;
            }
            action = selected.getKey();
            control = selected.getValue();
        } else {
            Map<CarAction, BrandAdapter.Control> controls = app.activeBrand().resolve();
            action = proposal.action();
            if (action == CarAction.WINDOW_OPEN && proposal.direction() == ControlDirection.CLOSE) {
                action = WindowControl.preferredCloseAction(controls);
            }
            control = controls.get(action);
        }
        String blocked = voiceBlockedReason(action, control);
        if (blocked.isEmpty()) {
            if (toggle != null && !app.widgets.hasValidReading(control.target().cardId())) {
                blocked = "当前卡片状态不可读，请先刷新领克车况";
            } else if (toggle == null) {
                blocked = proposal.directionBlock(control.target().direction());
            }
        }
        if (confirmations.currentMiHome() != null && confirmations.pendingMiHome() == null) confirmations.clearMiHome();
        DispatchResult result;
        if (!blocked.isEmpty()) {
            result = new DispatchResult("blocked", blocked);
        } else if (confirmations.pendingMiHome() != null) {
            result = new DispatchResult("blocked", "已有语音指令等待手机确认");
        } else if (confirmations.confirmationSettings(action, control.target()).voice()) {
            confirmations.requestMiHome(id, action, control.target(), proposal.label(), toggle);
            result = new DispatchResult("confirm", "请在手机确认米家语音操作");
        } else {
            result = dispatchControl(new AuthorizedTarget(LegacyEntry.MI_HOME, null, action, control.target(),
                    lynkConfirmation(control.target()), proposal.label()));
        }
        Log.i(TAG, "event=dispatch_result id=" + id + " type=voice action=" + action.id
                + " result=" + result.state());
        if (!"dispatched".equals(result.state())) {
            recordDispatch(LegacyEntry.MI_HOME.name(), action.id, result.state(), result.note());
        }
        reportMiHomeResult(proposal.label(), result);
    }

    private void reportMiHomeResult(String title, DispatchResult result) {
        switch (result.state()) {
            case "dispatched" -> app.reportMiHomeControl(title, ControlStage.DISPATCHED, "");
            case "confirm" -> app.reportMiHomeControl(title, ControlStage.CONFIRM, result.note());
            case "blocked" -> app.reportMiHomeControl(title, ControlStage.BLOCKED, result.note());
            default -> app.reportMiHomeControl(title, ControlStage.UNKNOWN, "请到" + app.brand.appName + " App 查看");
        }
    }

    boolean hasVoiceCommand(CarAction action, BrandAdapter.Target target) {
        for (MiHomeVoice.Command command : MiHomeVoice.commands(app.brand.namespace)) {
            if (command == MiHomeVoice.Command.TEST) continue;
            LynkConfirmation toggle = MiHomeVoice.toggle(app.brand.namespace, command);
            if (toggle == null ? action == MiHomeVoice.action(app.brand.namespace, command) : matchesLynkToggle(target, toggle)) {
                return true;
            }
        }
        return false;
    }

    private static boolean voiceTargetMatches(ConfirmationCoordinator.VoiceConfirmation pending, BrandAdapter.Control control) {
        return control != null && control.target() != null && pending.targetKey().equals(control.target().key());
    }

    void respondToVoiceConfirmation(ConfirmationCoordinator.VoiceConfirmation pending, boolean accept) {
        if (!pending.equals(confirmations.pendingMiHome())) {
            app.setResult("米家语音确认已失效，请重新触发");
            return;
        }
        confirmations.clearMiHome();
        if (!accept) {
            app.reportMiHomeControl(pending.title(), ControlStage.CANCELLED, "");
            return;
        }
        BrandAdapter.Control control = control(pending.action());
        String blocked = voiceBlockedReason(pending.action(), control);
        if (!app.voiceEnabled() || pending.brand() != app.brand.brand || !voiceTargetMatches(pending, control)) blocked = "车控授权或按钮已变化";
        else if (pending.toggle() != null && !app.widgets.hasValidReading(control.target().cardId())) {
            blocked = "当前卡片状态不可读，请先刷新领克车况";
        }
        DispatchResult result = blocked.isEmpty()
                ? dispatchControl(new AuthorizedTarget(LegacyEntry.MI_HOME, null, pending.action(), control.target(),
                        lynkConfirmation(control.target()), pending.title()))
                : new DispatchResult("blocked", blocked);
        Log.i(TAG, "event=dispatch_result id=" + pending.id() + " type=voice_confirmation action="
                + pending.action().id + " result=" + result.state());
        reportMiHomeResult(pending.title(), result);
    }

    static boolean matchesLynkToggle(BrandAdapter.Target target, LynkConfirmation toggle) {
        return switch (toggle) {
            case WINDOW_TOGGLE -> target.isLynkWindow();
            case LOCK_TOGGLE -> target.isLynkLock();
            case TRUNK_TOGGLE -> target.isLynkTrunk();
            case FIND -> target.isLynkFind();
            case ENGINE -> target.isLynkEngine();
            case SUNROOF -> target.isLynkSunroof();
            case HEAT -> target.isLynkHeat();
            case COOL -> target.isLynkCool();
            default -> false;
        };
    }

    private static boolean legacyWear(WearTransport.Session session) {
        return session.transport() == ModuleRegistry.Wear.VELA || session.transport() == ModuleRegistry.Wear.SPP;
    }

    void prepare(WearTransport.Session session, BandMessage request) {
        if (!legacyWear(session) || !app.link.isCurrent(session)) return;
        if (request.brand().isEmpty() && app.brand.recognizedIconsOnly()) {
            app.reply(session, request, "blocked", "请更新穿戴端后使用" + app.brand.name + "车控");
            return;
        }
        if (!request.brand().isEmpty() && !app.brand.brand.name().equals(request.brand())) {
            app.reply(session, request, "blocked", "车辆品牌已切换，请核对车况后重新选择");
            return;
        }
        BrandAdapter.Control control = control(request.action());
        if (replyIfControlPending(session, request, control)) return;
        String blocked = wearBlockedReason(control);
        if (!blocked.isEmpty()) {
            if (request.action() == CarAction.LOCK) {
                app.appendEvent("车锁准备被拦截", blocked + " · 车辆状态「" + app.widgets.read().motion() + "」", true);
            }
            app.reply(session, request, "blocked", blocked);
            return;
        }
        BrandAdapter.Target target = control.target();
        if (app.brand != BrandConfig.LYNKCO && request.direction() == null && target.direction() == ControlDirection.CLOSE) {
            app.reply(session, request, "blocked", "请更新手环端后使用「" + target.title() + "」");
            return;
        }
        if (request.direction() != null && request.direction() != target.direction()) {
            app.reply(session, request, "blocked", "按钮状态已变化，请重新选择");
            return;
        }
        String token = confirmations.prepare(session, request.action(), target);
        LynkConfirmation known = lynkConfirmation(target);
        String title = known == null ? target.title() : "领克 · " + known.label;
        boolean confirmationRequired = confirmations.confirmationSettings(request.action(), target).wearable();
        app.send(session, request.id(), () -> BandMessage.reply(request.id(), "confirm", title)
                .put("token", token).put("action", request.action().id)
                .put("confirmationRequired", confirmationRequired));
    }

    void execute(WearTransport.Session session, BandMessage request) {
        if (!legacyWear(session) || !app.link.isCurrent(session)) return;
        Receipt previous = receipts.get(receiptKey(session, request));
        if (previous != null) {
            if (previous.request().equals(request)) {
                Log.i(TAG, "event=receipt_replayed" + requestFields(request) + " result=" + previous.state());
                app.reply(session, request, previous.state(), previous.note());
            } else {
                dispatchReply(session, request, "blocked", "请求已失效，请重新选择");
            }
            return;
        }
        BrandAdapter.Control control = control(request.action());
        if (replyIfControlPending(session, request, control)) return;
        String blocked = wearBlockedReason(control);
        BrandAdapter.Target target = blocked.isEmpty() ? control.target() : null;
        String key = target == null ? "" : target.key();
        boolean confirmed = confirmations.consume(session, request.action(), request.token(), key);
        if (!blocked.isEmpty()) {
            dispatchReply(session, request, "blocked", blocked);
            return;
        }
        if (!confirmed) {
            dispatchReply(session, request, "blocked", "确认已失效或按钮已变化，请重新选择");
            return;
        }
        LynkConfirmation expected = lynkConfirmation(target);
        DispatchResult result = dispatchControl(new AuthorizedTarget(LegacyEntry.WEAR, session, request.action(),
                target, expected, null));
        String note = result.note();
        if ("dispatched".equals(result.state())) {
            String command = target.title();
            if (target.brand() == BrandConfig.Brand.LYNKCO) {
                String label = expected == null ? target.lynkShortLabel() : expected.label;
                if (!label.isEmpty()) command = label;
            }
            note = "已发送「" + command + "」";
        }
        receipt(session, request, result.state(), note);
    }

    GalaxyWidgets.PhoneLockCheck checkGalaxyPhoneLock() {
        if (!canUseGalaxyPhoneKey()) {
            return new GalaxyWidgets.PhoneLockCheck(null, "请解锁手机并打开口袋车控的蓝牙钥匙页面");
        }
        String blocked = liveControlNotice(controlPause(), false);
        if (!blocked.isEmpty()) return new GalaxyWidgets.PhoneLockCheck(null, blocked);
        return app.widgets.checkGalaxyPhoneLock(System.currentTimeMillis());
    }

    String executeGalaxyPhoneLock(BrandAdapter.Target reviewed) {
        GalaxyWidgets.PhoneLockCheck check = checkGalaxyPhoneLock();
        String note;
        if (check.target() == null) {
            note = check.reason();
        } else if (!reviewed.equals(check.target())) {
            note = "官方卡片已变化，请重新核对按钮和车辆";
        } else {
            DispatchResult result = dispatchControl(new AuthorizedTarget(LegacyEntry.PHONE_KEY, null,
                    CarAction.LOCK, reviewed, null, null));
            note = result.state().equals("dispatched") ? "已点按官方小组件，请核对实车锁态" : result.note();
        }
        app.setResult("蓝牙钥匙 · " + reviewed.title() + " · " + note);
        return note;
    }

    private long nextLynkKeyActionAt;
    private Dispatch lastLynkAutoDispatch;

    DispatchResult executeLynkAutoLock(LynkKeyAutomation.Run run, ControlDirection direction,
                                       boolean requireConfirmedLock, long minimumLockObservedAt, BooleanSupplier stillEligible,
                                       BooleanSupplier canConfirm) {
        return executeLynkAutoLock(run, direction, requireConfirmedLock, minimumLockObservedAt,
                stillEligible, canConfirm, false);
    }

    DispatchResult executeLynkAutoLock(LynkKeyAutomation.Run run, ControlDirection direction,
                                       boolean requireConfirmedLock, long minimumLockObservedAt, BooleanSupplier stillEligible,
                                       BooleanSupplier canConfirm, boolean allowStaleForLock) {
        return executeLynkAutoLock(run, direction, requireConfirmedLock, minimumLockObservedAt,
                stillEligible, canConfirm, allowStaleForLock, false);
    }

    DispatchResult executeLynkAutoLock(LynkKeyAutomation.Run run, ControlDirection direction,
                                       boolean requireConfirmedLock, long minimumLockObservedAt, BooleanSupplier stillEligible,
                                       BooleanSupplier canConfirm, boolean allowStaleForLock, boolean allowDisconnectGrace) {
        if (!app.lynkKey.current(run) || !run.enabled(direction) || !stillEligible.getAsBoolean()) {
            return new DispatchResult("blocked", "自动动作或本车距离证据已失效");
        }
        if (SystemClock.elapsedRealtime() < nextLynkKeyActionAt || controlPause() != ControlPause.NONE
                || confirmations.pendingMiHome() != null) {
            return new DispatchResult("waiting", "等待当前车控操作完成");
        }
        if (!app.lynkKey.matchesWidget() || !(app.widgets instanceof LynkWidgets widgets)) {
            return new DispatchResult("blocked", "顶部小组件或授权已变化，请重新核对本车");
        }
        ControlDirection staleDirection = allowStaleForLock && direction == ControlDirection.UNLOCK
                ? direction : null;
        var check = widgets.checkAutomaticLock(System.currentTimeMillis(), staleDirection);
        if (check.needsRefresh()) return new DispatchResult("readback", check.reason());
        if (staleDirection == null && minimumLockObservedAt > 0L && check.observedAt() < minimumLockObservedAt) {
            return new DispatchResult("readback", "等待连上本车后的官方锁态");
        }
        Dispatch last = lastLynkAutoDispatch;
        if (last != null && check.target() != null && check.target().cardId() == last.cardId()
                && !check.newerThan(last.widgetRevision(), last.dispatchedWall())) {
            if (staleDirection == null || System.currentTimeMillis() - last.dispatchedWall() < 45_000L) {
                return new DispatchResult("readback", "等待上次自动车锁操作之后的新车况");
            }
        }
        if (check.locked() != null && check.locked() == (direction == ControlDirection.LOCK)) {
            return new DispatchResult("satisfied", check.locked() ? "顶部卡片已显示闭锁" : "顶部卡片已显示解锁");
        }
        if (requireConfirmedLock && !Boolean.TRUE.equals(check.locked())) {
            return new DispatchResult("blocked", "领克小组件尚未确认车辆已锁");
        }
        if (check.direction() != direction || !stillEligible.getAsBoolean()) {
            return new DispatchResult("blocked", check.reason().isEmpty() ? "车锁方向或本车距离证据已变化" : check.reason());
        }
        var result = dispatchControl(new AuthorizedTarget(LegacyEntry.LYNK_PROXIMITY, null, check.action(),
                check.target(), LynkConfirmation.forLockDirection(direction), null, direction, canConfirm,
                staleDirection != null, allowDisconnectGrace && direction == ControlDirection.LOCK));
        if ("dispatched".equals(result.state())) nextLynkKeyActionAt = SystemClock.elapsedRealtime() + 2_000L;
        return result;
    }

    private boolean canUseGalaxyPhoneKey() {
        if (app.brand != BrandConfig.GALAXY) return false;
        KeyguardManager keyguard = app.getSystemService(KeyguardManager.class);
        return app.widgets != null && app.phoneVisible() && keyguard != null && !keyguard.isKeyguardLocked();
    }

    ProximityLockCheck checkGalaxyProximityLock(GalaxyProximity.Binding selected, ControlDirection direction,
                                               boolean preferNotification) {
        return checkGalaxyProximityLock(selected, direction, preferNotification, false);
    }

    ProximityLockCheck checkGalaxyProximityLock(GalaxyProximity.Binding selected, ControlDirection direction,
                                               boolean preferNotification, boolean allowStaleForLock) {
        GalaxyProximity proximity = app.loadedCarKey();
        if (proximity == null || !proximity.running() || !proximity.enabled(direction)
                || !proximity.matchesAuthorizedCard(selected)) {
            return new ProximityLockCheck("自动车锁授权或当前卡片已变化");
        }
        String blocked = liveControlNotice(controlPause(), false);
        if (!blocked.isEmpty()) return new ProximityLockCheck(blocked);
        if (confirmations.pendingMiHome() != null) {
            return new ProximityLockCheck("已有语音车控在等待确认");
        }
        long now = System.currentTimeMillis();
        OfficialKeyNotifications.Button notice = preferNotification
                ? automaticKeyButton(direction, now, allowStaleForLock) : null;
        if (notice != null && proximity.hasUniqueConnectedVehicle(selected) && proximity.matchesCardSignature(selected)) {
            return new ProximityLockCheck(null, notice, "", false);
        }
        GalaxyWidgets.PhoneLockCheck evidence = app.widgets.checkGalaxyPhoneLock(
                now, allowStaleForLock ? direction : null);
        if (evidence.target() != null && !proximity.matchesCardSignature(selected)) {
            return new ProximityLockCheck("车辆图或官方 App 版本已变化，请重新核对绑定");
        }
        return new ProximityLockCheck(evidence.target(), null, evidence.reason(), evidence.needsRefresh());
    }

    private OfficialKeyNotifications.Button automaticKeyButton(ControlDirection direction, long now, boolean staleUnlock) {
        var notices = app.galaxyKeyNotifications;
        long postedAt = notices.postedAt();
        boolean fresh = !GalaxyKeyLockDeliveryPolicy.isStaleNotification(postedAt, now);
        boolean boundedFallback = staleUnlock && Boolean.TRUE.equals(notices.explicitLockState())
                && KeyLockRefreshCoordinator.canFallbackToStaleState(direction, now, postedAt);
        return fresh || boundedFallback ? notices.button(direction) : null;
    }

    DispatchResult executeGalaxyProximityLock(GalaxyProximity.Binding selected, ControlDirection direction,
                                              boolean preferNotification, BooleanSupplier stillConnected, BooleanSupplier stillInRange) {
        return executeGalaxyProximityLock(selected, direction, preferNotification, stillConnected, stillInRange, false);
    }

    DispatchResult executeGalaxyProximityLock(GalaxyProximity.Binding selected, ControlDirection direction,
                                              boolean preferNotification, BooleanSupplier stillConnected, BooleanSupplier stillInRange,
                                              boolean allowStaleForLock) {
        GalaxyProximity proximity = app.loadedCarKey();
        if (proximity == null || !stillConnected.getAsBoolean()) {
            return new DispatchResult("blocked", "系统未能复核已绑定车机的蓝牙连接");
        }
        ProximityLockCheck check = checkGalaxyProximityLock(selected, direction, preferNotification, allowStaleForLock);
        if (!check.ready()) return new DispatchResult("blocked", check.reason());
        BrandAdapter.Target target = check.widget();
        if (target != null && target.direction() != direction) {
            return new DispatchResult("satisfied", direction == ControlDirection.LOCK ? "卡片当前已锁" : "卡片当前已解锁");
        }
        if (!stillInRange.getAsBoolean()) return new DispatchResult("blocked", "蓝牙距离证据已变化或过期");
        if (check.notice() != null) return dispatchGalaxyKeyNotification(selected, direction, check.notice(), allowStaleForLock);
        lastNotificationLockPostedAt = -1L;
        return dispatchControl(new AuthorizedTarget(LegacyEntry.PROXIMITY, null, CarAction.LOCK, target, null, null));
    }

    private long lastNotificationLockPostedAt = -1L;

    long consumeLastNotificationLockPostedAt() {
        long postedAt = lastNotificationLockPostedAt;
        lastNotificationLockPostedAt = -1L;
        return postedAt;
    }

    DispatchResult retryGalaxyProximityLock(GalaxyProximity.Binding selected, boolean preferNotification,
                                              BooleanSupplier stillInRange) {
        return retryGalaxyProximityLock(selected, preferNotification, stillInRange, false);
    }

    DispatchResult retryGalaxyProximityLock(GalaxyProximity.Binding selected, boolean preferNotification,
                                              BooleanSupplier stillInRange, boolean allowStaleForLock) {
        GalaxyProximity proximity = app.loadedCarKey();
        if (proximity != null && proximity.cardSignatureState(selected) == GalaxyProximity.SignatureState.LOADING) {
            return new DispatchResult("waiting", "官方卡片加载中，等待恢复车况");
        }
        ProximityLockCheck check = checkGalaxyProximityLock(selected, ControlDirection.LOCK,
                preferNotification, allowStaleForLock);
        if (check.needsRefresh()) return new DispatchResult("waiting", check.reason());
        if (!check.ready()) return new DispatchResult("blocked", check.reason());
        BrandAdapter.Target target = check.widget();
        if (target != null && target.direction() != ControlDirection.LOCK) {
            return new DispatchResult("satisfied", "卡片当前已锁");
        }
        if (!stillInRange.getAsBoolean()) return new DispatchResult("blocked", "补锁期限或蓝牙距离证据已失效");
        if (check.notice() != null) {
            return dispatchGalaxyKeyNotification(selected, ControlDirection.LOCK, check.notice(), false);
        }
        return dispatchControl(new AuthorizedTarget(LegacyEntry.PROXIMITY, null, CarAction.LOCK, target, null, null));
    }

    private DispatchResult dispatchGalaxyKeyNotification(GalaxyProximity.Binding selected, ControlDirection direction,
                                                         OfficialKeyNotifications.Button button, boolean allowStaleForUnlock) {
        long postedAt = app.galaxyKeyNotifications.postedAt();
        try {
            if (!button.send()) return new DispatchResult("unknown", "官方通知按钮未确认交付，请核对实车");
        } catch (PendingIntent.CanceledException canceled) {
            OfficialKeyNotifications.Button refreshed = automaticKeyButton(
                    direction, System.currentTimeMillis(), allowStaleForUnlock);
            if (refreshed != null && refreshed != button) {
                postedAt = app.galaxyKeyNotifications.postedAt();
                try {
                    if (!refreshed.send()) return new DispatchResult("unknown", "官方通知按钮未确认交付，请核对实车");
                } catch (PendingIntent.CanceledException | RuntimeException retryFailed) {
                    return new DispatchResult("blocked", "官方通知按钮已失效，请核对官方钥匙通知");
                }
            } else {
                return new DispatchResult("blocked", "官方通知按钮已失效，等待下一次有效接近或离开");
            }
        } catch (RuntimeException unavailable) {
            return new DispatchResult("unknown", "官方通知交付结果未知，请核对实车");
        }
        lastNotificationLockPostedAt = direction == ControlDirection.LOCK ? postedAt : -1L;
        Dispatch dispatch = new Dispatch(selected.cardId(), app.widgets.primaryRevision(), System.currentTimeMillis(),
                CarAction.LOCK, "", "", null, null, null, LegacyEntry.PROXIMITY);
        observeControl(dispatch, CarAction.LOCK.id, true, true);
        confirmations.clearWearable();
        confirmations.clearMiHome();
        String action = direction == ControlDirection.UNLOCK ? "解锁" : "上锁";
        return new DispatchResult("dispatched", "已通过官方通知派发" + action + "，请核对实车锁态");
    }

    private DispatchResult dispatchControl(AuthorizedTarget authorized) {
        DispatchResult result = executeDispatchControl(authorized);
        recordDispatch(authorized.entry().name(), authorized.action().id, result.state(), result.note());
        return result;
    }

    private void recordDispatch(String entry, String action, String state, String note) {
        if (!LegacyEntry.PROXIMITY.name().equals(entry) && !LegacyEntry.LYNK_PROXIMITY.name().equals(entry)) {
            nonProximityDispatchSeq++;
        }
        dispatchHistory.add(new DispatchHistoryEntry(System.currentTimeMillis(), entry, action, state,
                note == null ? "" : note));
        if (dispatchHistory.size() > 20) dispatchHistory.remove(0);
    }

    long nonProximityDispatchSeq() {
        return nonProximityDispatchSeq;
    }

    List<DispatchHistoryEntry> recentDispatches() {
        return List.copyOf(dispatchHistory);
    }

    private DispatchResult executeDispatchControl(AuthorizedTarget authorized) {
        boolean fromVoice = authorized.entry() == LegacyEntry.MI_HOME;
        GalaxyProximity proximity = app.loadedCarKey();
        boolean sourceReady = switch (authorized.entry()) {
            case MI_HOME -> app.miHomeReady();
            case WEAR -> app.hasService() && app.link.isCurrent(authorized.session());
            case PHONE_KEY -> canUseGalaxyPhoneKey();
            case PROXIMITY -> proximity != null && proximity.running() && proximity.enabled(authorized.target().direction());
            case LYNK_PROXIMITY -> canDispatchLynkWidget(authorized);
        };
        BrandAdapter.Target target = authorized.target();
        CarAction action = authorized.action();
        if (!sourceReady || !app.isArmed() || target.brand() != app.brand.brand) {
            return new DispatchResult("blocked", "车控授权或连接已变化");
        }
        boolean exclusive = authorized.entry() == LegacyEntry.PHONE_KEY || authorized.entry() == LegacyEntry.PROXIMITY
                || authorized.entry() == LegacyEntry.LYNK_PROXIMITY
                || lynkRequiresExclusive(target, authorized.expected());
        String function = ControlDispatches.function(action, target, "");
        ControlPause pause = controlPause(function, exclusive);
        if (pause != ControlPause.NONE) return new DispatchResult(pause.status, pause.message.replace("银河", app.brand.name));
        if (action == CarAction.LOCK) {
            if (proximity != null && authorized.entry() != LegacyEntry.PROXIMITY) {
                proximity.onOtherLockAction();
            }
            app.appendEvent("准备" + target.title(), "车辆状态「" + app.widgets.read().motion()
                    + "」 · 锁态「" + target.lockState() + "」", false);
        }
        LegacyLynkConfirmation.Attempt attempt = null;
        if (app.brand == BrandConfig.LYNKCO) {
            BooleanSupplier confirmationReady = switch (authorized.entry()) {
                case MI_HOME -> app::miHomeReady;
                case LYNK_PROXIMITY -> authorized.confirmationSource();
                default -> () -> app.hasService() && app.link.isCurrent(authorized.session());
            };
            attempt = legacyLynk.prepare(target, authorized.expected(), confirmationReady);
        }
        VoiceObservation voice = fromVoice
                ? new VoiceObservation(authorized.voiceTitle(), app.widgets.read().updatedAt()) : null;
        ControlDirection phoneLock = switch (authorized.entry()) {
            case PHONE_KEY, PROXIMITY -> target.direction();
            case LYNK_PROXIMITY -> authorized.proximityDirection();
            default -> null;
        };
        Dispatch dispatch = new Dispatch(target.cardId(), target.revision(), System.currentTimeMillis(), action,
                target.slot(), target.key(), attempt, voice,
                phoneLock, authorized.entry());
        try {
            if (!app.widgets.clickAuthorizedControl(action, target)) {
                return new DispatchResult("blocked", "官方按钮当前不可点击");
            }
        } catch (RuntimeException unavailable) {
            if (!exclusive || authorized.entry() == LegacyEntry.LYNK_PROXIMITY) {
                observeControl(dispatch, function, exclusive, false);
            }
            return new DispatchResult("unknown", "转交结果未知，请到" + app.brand.appName + " App 查看");
        }
        observeControl(dispatch, function, exclusive, true);
        confirmations.clearWearable();
        confirmations.clearMiHome();
        String note = switch (authorized.entry()) {
            case PROXIMITY, LYNK_PROXIMITY -> "已点按官方小组件，等待锁态回读";
            default -> DISPATCHED;
        };
        return new DispatchResult("dispatched", note);
    }

    private boolean canDispatchLynkWidget(AuthorizedTarget authorized) {
        var run = app.lynkKey.run();
        if (!app.lynkKey.current(run) || !run.enabled(authorized.proximityDirection())
                || !(app.widgets instanceof LynkWidgets widgets)) return false;
        boolean connected = app.lynkKey.connectedForControl(run)
                || authorized.allowDisconnectLock() && authorized.proximityDirection() == ControlDirection.LOCK
                        && app.lynkKey.readyForDisconnectLock(run);
        if (!connected) return false;
        ControlDirection staleDirection = authorized.allowStaleLock() ? authorized.proximityDirection() : null;
        var check = widgets.checkAutomaticLock(System.currentTimeMillis(), staleDirection);
        return check.direction() == authorized.proximityDirection() && check.action() == authorized.action()
                && authorized.target().equals(check.target());
    }

    private void observeControl(Dispatch dispatch, String function, boolean exclusive, boolean clicked) {
        if (dispatch.entry() == LegacyEntry.LYNK_PROXIMITY) lastLynkAutoDispatch = dispatch;
        PendingControl pending = new PendingControl(dispatch, function, exclusive, clicked);
        inFlight.add(function, pending, exclusive);
        main.postDelayed(pending.timeout, controlWaitMs(dispatch));
    }

    private static long controlWaitMs(Dispatch dispatch) {
        return dispatch.entry() == LegacyEntry.LYNK_PROXIMITY ? LYNK_PROXIMITY_WAIT_MS : CONTROL_WAIT_MS;
    }

    private LynkConfirmation lynkConfirmation(BrandAdapter.Target target) {
        if (app.brand != BrandConfig.LYNKCO || !app.widgets.hasValidReading(target.cardId())) return null;
        LynkConfirmation marked = LynkConfirmation.forMark(target.lockState(), target.direction());
        if (marked == null) {
            if (target.isLynkWindow()) return LynkConfirmation.WINDOW_TOGGLE;
            if (target.isLynkLock()) return LynkConfirmation.LOCK_TOGGLE;
            if (target.isLynkTrunk()) return LynkConfirmation.TRUNK_TOGGLE;
        }
        return marked;
    }

    private boolean replyIfControlPending(WearTransport.Session session, BandMessage request, BrandAdapter.Control control) {
        ControlPause pause = manualControlPause(request.action(), control);
        if (pause == ControlPause.NONE) return false;
        String note = pause.message.replace("银河", app.brand.name);
        if ("execute".equals(request.type())) dispatchReply(session, request, pause.status, note);
        else app.reply(session, request, pause.status, note);
        return true;
    }

    void finishControlObservation() {
        for (PendingControl pending : inFlight.snapshot()) finishControlObservation(pending, false);
    }

    private void finishControlObservation(PendingControl pending, boolean widgetUpdated) {
        finishControlObservation(pending, widgetUpdated, false);
    }

    private void finishControlObservation(PendingControl pending, boolean widgetUpdated, boolean timedOut) {
        Dispatch finished = pending.dispatch;
        boolean confirming = app.widgets.hasOfficialConfirmation(finished.cardId());
        if (confirming && pending.confirmationSubmitted && !timedOut) return;
        if (confirming) confirmationCandidates(finished.cardId());
        if (!inFlight.remove(pending.function, pending)) return;
        main.removeCallbacks(pending.timeout);
        VoiceObservation voice = pending.clicked ? finished.voice() : null;
        if (confirming) {
            if (pending.confirmationSubmitted) {
                app.setResult("领克自动车锁 · 官方确认已提交，锁态待核对");
                return;
            }
            if (pending.sharedConfirmation) {
                updateConfirmationNotice();
                app.changed();
                return;
            }
            if (pending.clicked && app.brand == BrandConfig.LYNKCO && finished.lynkAttempt() != null) {
                String fallback = legacyLynk.submit(finished.cardId(), handledConfirmation, finished.lynkAttempt());
                if (fallback.isEmpty()) {
                    handledConfirmation = finished.cardId();
                    if (finished.entry() == LegacyEntry.LYNK_PROXIMITY) {
                        pending.confirmationSubmitted = true;
                        inFlight.add(pending.function, pending, pending.exclusive);
                        main.postDelayed(pending.timeout, LYNK_PROXIMITY_WAIT_MS);
                    }
                    updateConfirmationNotice();
                    String note = "已提交领克官方确认，等待车况回传";
                    if (voice == null) app.setResult(note);
                    else app.reportMiHomeControl(voice.title(), ControlStage.DISPATCHED, note);
                    return;
                }
                app.appendEvent("领克仍需手机确认", fallback, true);
            }
            String note = ControlPause.PHONE_CONFIRM.message.replace("银河", app.brand.name);
            if (voice == null) app.setResult(note);
            else app.reportMiHomeControl(voice.title(), ControlStage.CONFIRM, note);
        } else if (voice != null && (pending.exclusive || widgetUpdated)
                && app.widgets.hasValidReading(finished.cardId())
                && app.widgets.read().updatedAt() > voice.previousReadingAt()) {
            app.reportMiHomeControl(voice.title(), ControlStage.READ_BACK, "官方卡片返回新车况");
        } else if (finished.entry() == LegacyEntry.LYNK_PROXIMITY) {
            if (!lynkObservationCurrent(pending)) return;
            if (lynkLockReadBack(finished)) reportLynkReadBack(finished);
            else if (timedOut) {
                app.setResult("领克自动车锁 · 正在刷新顶部卡片核对结果");
                refresh((state, note) -> {
                    if (!lynkObservationCurrent(pending)) return;
                    if (lynkLockReadBack(finished)) reportLynkReadBack(finished);
                    else app.setResult("领克自动车锁 · 结果待核对");
                });
            } else app.setResult("领克自动车锁 · 结果待核对");
        } else if (finished.phoneLockDirection() != null && app.isArmed()) {
            BrandAdapter.Target observed = app.widgets.checkGalaxyPhoneLock(System.currentTimeMillis()).target();
            if (observed != null && observed.cardId() == finished.cardId() && observed.slot().equals(finished.slot())
                    && observed.direction() != finished.phoneLockDirection()) {
                String source = finished.entry() == LegacyEntry.PROXIMITY ? "银河自动车锁" : "蓝牙钥匙";
                app.setResult(source + " · 官方卡片回读" + (observed.direction() == ControlDirection.UNLOCK ? "已锁" : "已解锁"));
            } else {
                app.changed();
            }
        } else {
            app.changed();
        }
    }

    private boolean lynkObservationCurrent(PendingControl pending) {
        return pending.dispatch == lastLynkAutoDispatch && app.lynkKey.current(pending.lynkRun)
                && pending.manualSequence == nonProximityDispatchSeq
                && app.lynkKey.matchesWidget();
    }

    private boolean lynkLockReadBack(Dispatch sent) {
        if (!app.lynkKey.matchesWidget() || !(app.widgets instanceof LynkWidgets widgets)) return false;
        return widgets.checkAutomaticLock(System.currentTimeMillis()).confirms(sent.cardId(), sent.slot(),
                sent.widgetRevision(), sent.dispatchedWall(), sent.phoneLockDirection());
    }

    private void reportLynkReadBack(Dispatch sent) {
        app.setResult("领克自动车锁 · 顶部卡片回读" + (sent.phoneLockDirection() == ControlDirection.LOCK ? "已锁" : "已解锁"));
    }

    private static RequestKey receiptKey(WearTransport.Session session, BandMessage request) {
        return new RequestKey(session.transport(), session.node(), request.id());
    }

    private static boolean targetChanged(BrandAdapter.Control updated, Dispatch dispatched) {
        if (updated == null || !updated.ready()) return false;
        BrandAdapter.Target target = updated.target();
        return target.cardId() == dispatched.cardId() && target.slot().equals(dispatched.slot())
                && !target.key().equals(dispatched.targetKey());
    }

    private void receipt(WearTransport.Session session, BandMessage request, String state, String note) {
        receipts.put(receiptKey(session, request), new Receipt(request, state, note));
        if (receipts.size() > 24) receipts.remove(receipts.keySet().iterator().next());
        app.setResult(note);
        dispatchReply(session, request, state, note);
    }

    private void dispatchReply(WearTransport.Session session, BandMessage request, String state, String note) {
        String result = "phone_confirm".equals(state) ? "blocked" : state;
        Log.i(TAG, "event=dispatch_result" + requestFields(request) + " result=" + result);
        app.reply(session, request, state, note);
    }

    static String requestFields(BandMessage request) {
        String action = request.action() == null ? "-" : request.action().id;
        return " id=" + request.id() + " type=" + request.type() + " action=" + action;
    }

    void respondOnPhone(GalaxyWidgets.Card card, WidgetTree.OfficialConfirmation shown, long revision, boolean accept) {
        WidgetTree.OfficialConfirmation current = app.widgets.officialConfirmation(card);
        if (current == null || app.widgets.revision(card) != revision || !current.equals(shown)) {
            app.setResult("官方确认已变化，请重新打开卡片核对");
            return;
        }
        if (handledConfirmation == card.id) {
            app.setResult("这次官方确认已处理");
            return;
        }
        try {
            boolean clicked = (accept ? current.accept() : current.cancel()).performClick();
            if (clicked) handledConfirmation = card.id;
            updateConfirmationNotice();
            app.setResult(clicked ? "已点击" + app.brand.name + "的" + (accept ? "确认" : "取消") : "官方确认按钮当前不可点击");
        } catch (RuntimeException unavailable) {
            app.setResult("操作结果未知，请打开" + app.brand.appName + " App 查看");
        }
    }

    private void updateConfirmationNotice() {
        boolean visible = controlPause() == ControlPause.PHONE_CONFIRM;
        if (visible == confirmationVisible) return;
        confirmationVisible = visible;
        NotificationManager manager = app.getSystemService(NotificationManager.class);
        if (!visible) {
            manager.cancel(CONFIRM_NOTICE);
            return;
        }
        if (!manager.areNotificationsEnabled()) return;
        manager.createNotificationChannel(new NotificationChannel(CONFIRM_CHANNEL, "车控官方确认",
                NotificationManager.IMPORTANCE_DEFAULT));
        Intent open = new Intent(app, MainActivity.class).setAction(MainActivity.SHOW_CONFIRMATION)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openNotification = PendingIntent.getActivity(app, CONFIRM_NOTICE, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        manager.notify(CONFIRM_NOTICE, new Notification.Builder(app, CONFIRM_CHANNEL)
                .setSmallIcon(R.drawable.ic_garage)
                .setContentTitle(app.getString(R.string.app_name))
                .setContentText(ControlPause.PHONE_CONFIRM.message.replace("银河", app.brand.name))
                .setContentIntent(openNotification)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .build());
    }

    GalaxyWidgets.Card phoneConfirmationCard() {
        return app.widgets == null ? null : app.widgets.confirmationCard(handledConfirmation);
    }

    ControlPause controlPause() { return controlPause(null, true); }

    ControlPause wearControlPause() { return controlPause(null, false); }

    boolean wearFunctionPending(CarAction action, BrandAdapter.Control control) {
        ControlPause pause = manualControlPause(action, control);
        return pause == ControlPause.FUNCTION || pause == ControlPause.DISPATCH;
    }

    private ControlPause manualControlPause(CarAction action, BrandAdapter.Control control) {
        BrandAdapter.Target target = control == null ? null : control.target();
        boolean exclusive = target != null && target.brand() == BrandConfig.Brand.LYNKCO
                && lynkRequiresExclusive(target, lynkConfirmation(target));
        return controlPause(ControlDispatches.function(action, control), exclusive);
    }

    private static boolean lynkRequiresExclusive(BrandAdapter.Target target, LynkConfirmation expected) {
        // Preserve the single originating click for the established Lynk confirmation flow.
        return target.brand() == BrandConfig.Brand.LYNKCO && (expected != null || target.lynkCategory().isEmpty());
    }

    private ControlPause controlPause(String function, boolean exclusive) {
        GalaxyWidgets.Card card = app.widgets == null ? null : app.widgets.primary();
        if (card != null && app.widgets.hasOfficialConfirmation(card.id)) {
            return card.id == handledConfirmation ? ControlPause.WIDGET_UPDATE : ControlPause.PHONE_CONFIRM;
        }
        return switch (inFlight.block(function, exclusive)) {
            case NONE -> ControlPause.NONE;
            case FUNCTION -> ControlPause.FUNCTION;
            case ALL -> ControlPause.DISPATCH;
        };
    }

    String liveControlNotice(ControlPause pause, boolean requireWearService) {
        return ControlPolicy.liveControlNotice(
                pause == ControlPause.NONE ? "" : pause.message.replace("银河", app.brand.name),
                requireWearService,
                app.hasService(),
                app.isArmed());
    }

    private BrandAdapter.Control control(CarAction action) {
        return app.activeBrand().resolve().get(action);
    }

    private String wearBlockedReason(BrandAdapter.Control control) {
        if (control == null) return UNMAPPED.replace("银河", app.brand.name);
        String notice = liveControlNotice(ControlPause.NONE, true);
        return notice.isEmpty() ? control.blockedReason() : notice;
    }

    private String voiceBlockedReason(CarAction action, BrandAdapter.Control control) {
        String notice = liveControlNotice(manualControlPause(action, control), false);
        if (!notice.isEmpty()) return notice;
        return control == null ? UNMAPPED.replace("银河", app.brand.name) : control.blockedReason();
    }

    void refresh(GalaxyWidgets.RefreshResult result) {
        if (app.widgets == null) {
            result.accept("blocked", "请先选择车辆品牌");
            return;
        }
        if (inFlight.block(null, true) != ControlDispatches.Block.NONE) {
            result.accept("cached", ControlPause.DISPATCH.message);
            return;
        }
        app.widgets.refresh(result);
    }
}
