package com.otrong.carcontrol.phone;

import android.app.Application;
import android.appwidget.AppWidgetManager;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.otrong.carcontrol.appearance.ThemeConfig;
import com.otrong.carcontrol.appearance.ThemeStyles;
import com.otrong.carcontrol.appearance.WearThemeSync;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import java.util.Set;

public final class GarageApp extends Application {
    final OfficialKeyNotifications galaxyKeyNotifications = new OfficialKeyNotifications();
    static final String DEFAULT_VEHICLE_NAME = "我的座驾";
    private static final String TAG = "GarageApp";
    private static final DateTimeFormatter OFFICIAL_STATUS_TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");
    private static final String ARMED_CARD_ID = "armedCardId";
    private static final String ARMED_BRAND = "armedBrand";
    private static final String VEHICLE_NAME_KEY = "vehicleName";
    private static final String PHONE_THEME_KEY = "phoneTheme";
    private static final String PHONE_THEME_DEFAULT_MIGRATED = "phoneThemeSystemDefaultMigrated";
    private static final String HIDE_FROM_RECENTS_KEY = "hideFromRecents";
    private static final String WEARABLE_THEME_KEY = "wearableTheme";
    private static final String THEME_FOLLOW_KEY = "wearableThemeFollowToken";
    private static final String THEME_RETRY_KEY = "wearableThemeRetryToken";
    private static final String BAND_DISPLAY_REV = "bandDisplayRevision";
    private static final String BAND_DISPLAY_TWO_PAGE = "bandDisplayTwoPage";
    private static final String HAPTICS_ENABLED_KEY = "wearableHapticsEnabled";
    private static final String AUTO_EXIT_SECONDS_KEY = "wearableAutoExitSeconds";
    static final int DEFAULT_AUTO_EXIT_SECONDS = 10;
    static final int MIN_AUTO_EXIT_SECONDS = 10;
    static final int MAX_AUTO_EXIT_SECONDS = 60;
    static final int MAX_VEHICLE_NAME_LENGTH = 10;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final VoiceIngress voiceIngress = new VoiceIngress();
    private int widgetGeneration;
    BrandConfig brand = BrandConfig.GALAXY;
    GalaxyWidgets widgets;
    WearLink link;
    ActionRouter actions;
    MiHomeVoiceStatus miHomeVoiceStatus;
    private GalaxyProximity carKey;
    LynkKeyAutomation lynkKey;
    private SharedPreferences prefs;
    private ModuleSettings modules;
    private Runnable observer;
    private boolean screenVisible;
    private boolean serviceRunning;
    private boolean voiceListenerConnected;
    private String vehicleName = DEFAULT_VEHICLE_NAME;
    private ThemeConfig phoneTheme = ThemeConfig.CLASSIC_SYSTEM;
    private ThemeConfig wearableTheme = ThemeConfig.CLASSIC_SYSTEM;
    private String themeFollowToken = "";
    private String themeRetryToken = "";
    private ThemeAssetReplies themeAssetReplies;
    private final WearThemeSyncStatus themeSync = new WearThemeSyncStatus();
    private final Runnable expireThemeSync = this::expireThemeSyncDevices;
    private BandDisplay bandDisplay = BandDisplay.INITIAL;
    private boolean wearableHaptics = true;
    private int wearableAutoExitSeconds = DEFAULT_AUTO_EXIT_SECONDS;
    private int armedCardId = AppWidgetManager.INVALID_APPWIDGET_ID;
    record UiEvent(long time, String title, String detail, boolean warning) {}
    private final List<UiEvent> uiEvents = new ArrayList<>();
    private String observedLink = "";
    private String observedBlock = "";
    private String observedWindowBlock = "";
    private boolean loggedMissingCarImage;
    private final Map<WearTransport.Session, Boolean> nodeThemeDay = new LinkedHashMap<>();
    private String lastResult = "";
    private String oppoTestResult = "";

    @Override public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("garage", MODE_PRIVATE);
        lynkKey = new LynkKeyAutomation(this, prefs);
        modules = new ModuleSettings(prefs);
        miHomeVoiceStatus = new MiHomeVoiceStatus(prefs);
        vehicleName = normalizeVehicleName(prefs.getString(VEHICLE_NAME_KEY, DEFAULT_VEHICLE_NAME));
        ThemeConfig savedWearableTheme = ThemeConfig.parse(prefs.getString(WEARABLE_THEME_KEY, ""));
        if (savedWearableTheme != null) wearableTheme = savedWearableTheme;
        themeFollowToken = prefs.getString(THEME_FOLLOW_KEY, "");
        themeRetryToken = prefs.getString(THEME_RETRY_KEY, "");
        if (!WearThemeSync.validToken(themeRetryToken)) themeRetryToken = "";
        if (wearableTheme.online() != null && !WearThemeSync.validToken(themeFollowToken)) {
            themeFollowToken = UUID.randomUUID().toString();
            prefs.edit().putString(THEME_FOLLOW_KEY, themeFollowToken).apply();
        }
        ThemeConfig savedPhoneTheme = ThemeConfig.parse(prefs.getString(PHONE_THEME_KEY, ""));
        if (!prefs.getBoolean(PHONE_THEME_DEFAULT_MIGRATED, false)) {
            // Older versions saved the classic phone theme with a preset schedule and hid its mode.
            if (ThemeConfig.CLASSIC.equals(savedPhoneTheme)) savedPhoneTheme = ThemeConfig.CLASSIC_SYSTEM;
            // Preserve a previously shared choice from versions with only a wearable theme key.
            if (!prefs.contains(PHONE_THEME_KEY)) savedPhoneTheme = savedWearableTheme;
            var edit = prefs.edit().putBoolean(PHONE_THEME_DEFAULT_MIGRATED, true);
            if (savedPhoneTheme != null) edit.putString(PHONE_THEME_KEY, savedPhoneTheme.encode());
            edit.apply();
        }
        if (savedPhoneTheme != null) phoneTheme = savedPhoneTheme;
        bandDisplay = new BandDisplay(prefs.getBoolean(BAND_DISPLAY_TWO_PAGE, false), prefs.getLong(BAND_DISPLAY_REV, 0));
        wearableHaptics = prefs.getBoolean(HAPTICS_ENABLED_KEY, true);
        wearableAutoExitSeconds = normalizeAutoExitSeconds(prefs.getInt(AUTO_EXIT_SECONDS_KEY, DEFAULT_AUTO_EXIT_SECONDS));
        try {
            JSONArray saved = new JSONArray(prefs.getString("uiEvents", "[]"));
            for (int i = Math.max(0, saved.length() - 40); i < saved.length(); i++) {
                JSONObject entry = saved.getJSONObject(i);
                uiEvents.add(new UiEvent(entry.getLong("time"), entry.getString("title"),
                        entry.optString("detail"), entry.optBoolean("warning")));
            }
        } catch (JSONException invalid) {
            uiEvents.clear();
        }
        brand = modules.brand();
        link = new WearLink(this, prefs, main, this::onBandMessage, this::onWearDisconnected, this::changed, this::note);
        actions = new ActionRouter(this, prefs, main);
        if (modules.hasBrand()) {
            widgets = createWidgets();
            restoreControlAuthorization();
            main.post(this::tryResumeKeyMonitoring);
        }
    }

    private GalaxyWidgets createWidgets() {
        int generation = ++widgetGeneration;
        var host = ModuleRegistry.openBrand(brand, this, prefs, main, id -> {
            if (generation == widgetGeneration) onWidgetChange(id);
        });
        host.setStatusPushListener(push -> {
            if (generation != widgetGeneration) return;
            String reported = OFFICIAL_STATUS_TIME.format(Instant.ofEpochMilli(push.officialAt()).atZone(ZoneId.systemDefault()));
            appendEvent(new UiEvent(push.receivedAt(), "收到" + brand.name + "官方车况推送", "车况更新时间 " + reported, false));
        });
        return host;
    }

    boolean needsBrandSelection() { return !modules.hasBrand(); }

    boolean hasCarKey() { return !needsBrandSelection() && ModuleRegistry.CarKey.forBrand(brand) != null; }

    GalaxyProximity openCarKey() {
        ModuleRegistry.CarKey entry = needsBrandSelection() ? null : ModuleRegistry.CarKey.forBrand(brand);
        if (entry == null) return null;
        if (carKey == null) carKey = entry.open(this, prefs);
        return carKey;
    }

    GalaxyProximity loadedCarKey() { return carKey; }

    private void revokeCarKey() {
        if (carKey != null) {
            carKey.revoke();
        } else {
            ModuleRegistry.CarKey entry = ModuleRegistry.CarKey.forBrand(brand);
            if (entry != null) entry.revokeSavedBinding(prefs);
        }
    }

    BrandAdapter activeBrand() { return widgets; }

    void selectBrand(BrandConfig selected) {
        if (widgets == null) {
            brand = selected;
            modules.selectBrand(selected, false);
            widgets = createWidgets();
            updateWidgetListening();
            syncNotificationListener();
            changed();
            return;
        }
        if (brand == selected) return;

        lynkKey.stop();
        disarm();
        carKey = null;
        voiceIngress.stop();
        miHomeVoiceStatus.cancelTest(brand);
        oppoTestResult = "";
        modules.selectBrand(selected, true);
        widgets.cancelRefresh("品牌已切换，请重新读取车况");
        widgets.setListening(false);
        brand = selected;
        widgets = createWidgets();
        actions.onBrandChanged();
        loggedMissingCarImage = false;
        lastResult = "品牌已切换，请核对或重新绑定" + brand.name + "小组件并重新授权";
        syncNotificationListener();
        updateWidgetListening();
        changed();
    }

    boolean isArmed() {
        GalaxyWidgets.Card card = widgets == null ? null : widgets.primary();
        return card != null && armedCardId == card.id
                && (!brand.recognizedIconsOnly() || !(widgets.showsSetup(card) || widgets.showsUnavailable(card)));
    }
    boolean hasService() { return serviceRunning; }
    boolean phoneVisible() { return screenVisible; }
    private long phoneForegroundRevision;
    long phoneForegroundRevision() { return phoneForegroundRevision; }
    String lastResult() { return lastResult; }
    boolean voiceEnabled() { return voiceEnabled(ModuleRegistry.Voice.MI_HOME); }
    boolean voiceEnabled(ModuleRegistry.Voice source) { return modules.voiceEnabled(source, brand); }
    boolean voiceListenerConnected() { return voiceListenerConnected; }
    String oppoTestResult() { return oppoTestResult; }
    String vehicleName() { return vehicleName; }

    ThemeConfig phoneTheme() { return phoneTheme; }

    void setPhoneTheme(ThemeConfig theme) {
        if (phoneTheme.equals(theme)) return;
        phoneTheme = theme;
        prefs.edit().putString(PHONE_THEME_KEY, theme.encode()).apply();
    }

    boolean hideFromRecents() { return prefs.getBoolean(HIDE_FROM_RECENTS_KEY, false); }

    boolean pauseKeyWhileCharging() { return prefs.getBoolean("bluetoothKey.pauseWhileCharging", true); }

    void setPauseKeyWhileCharging(boolean enabled) {
        prefs.edit().putBoolean("bluetoothKey.pauseWhileCharging", enabled).apply();
        if (carKey != null) carKey.recheckMonitoring();
        lynkKey.recheckMonitoring();
    }

    boolean quickRelockEnabled() { return prefs.getBoolean("bluetoothKey.quickRelock", false); }

    void setQuickRelockEnabled(boolean enabled) {
        prefs.edit().putBoolean("bluetoothKey.quickRelock", enabled).apply();
        if (carKey != null) carKey.recheckMonitoring();
    }

    void setHideFromRecents(boolean hide) {
        prefs.edit().putBoolean(HIDE_FROM_RECENTS_KEY, hide).apply();
    }

    ThemeConfig wearableTheme() { return wearableTheme; }

    void setWearableTheme(ThemeConfig theme) {
        wearableTheme = theme;
        themeFollowToken = UUID.randomUUID().toString();
        themeRetryToken = "";
        prefs.edit().putString(WEARABLE_THEME_KEY, theme.encode())
                .putString(THEME_FOLLOW_KEY, themeFollowToken).remove(THEME_RETRY_KEY).apply();
        changed();
    }

    WearThemeSyncStatus.Summary wearableThemeSync() {
        return wearableTheme.online() == null ? new WearThemeSyncStatus.Summary("", false)
                : themeSync.summary(themeRetryToken.isEmpty() ? themeFollowToken : themeRetryToken);
    }

    void retryWearableTheme() {
        if (!wearableThemeSync().canRetry()) return;
        themeRetryToken = UUID.randomUUID().toString();
        prefs.edit().putString(THEME_RETRY_KEY, themeRetryToken).apply();
        changed();
    }

    private void updateThemeSync(WearTransport.Session session, WearThemeSync.Report report) {
        var before = wearableThemeSync();
        themeSync.observe(session, report, SystemClock.elapsedRealtime());
        scheduleThemeSyncExpiry();
        if (!before.equals(wearableThemeSync())) changed();
    }

    private void scheduleThemeSyncExpiry() {
        main.removeCallbacks(expireThemeSync);
        long expiry = themeSync.nextExpiry();
        if (expiry > 0) main.postDelayed(expireThemeSync, Math.max(1, expiry - SystemClock.elapsedRealtime()));
    }

    private void expireThemeSyncDevices() {
        var before = wearableThemeSync();
        themeSync.expire(SystemClock.elapsedRealtime());
        scheduleThemeSyncExpiry();
        if (!before.equals(wearableThemeSync())) changed();
    }

    private JSONObject wearableThemeReply() throws JSONException {
        JSONObject theme = wearableTheme.forWearableSync(ThemeStyles.systemVariant(this)).json();
        if (!themeFollowToken.isEmpty()) theme.put(ThemeConfig.FOLLOW_TOKEN, themeFollowToken);
        if (!themeRetryToken.isEmpty()) theme.put(WearThemeSync.RETRY_TOKEN, themeRetryToken);
        return theme;
    }

    BandDisplay bandDisplay() { return bandDisplay; }

    void selectBandDisplay(boolean twoPage) {
        saveBandDisplay(bandDisplay.select(twoPage));
    }

    private void saveBandDisplay(BandDisplay next) {
        if (next.equals(bandDisplay)) return;
        bandDisplay = next;
        prefs.edit().putBoolean(BAND_DISPLAY_TWO_PAGE, next.twoPage()).putLong(BAND_DISPLAY_REV, next.revision()).apply();
        changed();
    }

    boolean wearableHaptics() { return wearableHaptics; }

    void setWearableHaptics(boolean enabled) {
        if (wearableHaptics == enabled) return;
        wearableHaptics = enabled;
        prefs.edit().putBoolean(HAPTICS_ENABLED_KEY, enabled).apply();
        changed();
    }

    static int normalizeAutoExitSeconds(int seconds) {
        return seconds <= 0 ? 0 : Math.max(MIN_AUTO_EXIT_SECONDS, Math.min(MAX_AUTO_EXIT_SECONDS, seconds));
    }

    int wearableAutoExitSeconds() { return wearableAutoExitSeconds; }

    void setWearableAutoExitSeconds(int seconds) {
        int next = normalizeAutoExitSeconds(seconds);
        if (wearableAutoExitSeconds == next) return;
        wearableAutoExitSeconds = next;
        prefs.edit().putInt(AUTO_EXIT_SECONDS_KEY, next).apply();
        changed();
    }

    static String normalizeVehicleName(String raw) {
        if (raw == null) return DEFAULT_VEHICLE_NAME;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return DEFAULT_VEHICLE_NAME;
        return trimmed.codePointCount(0, trimmed.length()) > MAX_VEHICLE_NAME_LENGTH
                ? trimmed.substring(0, trimmed.offsetByCodePoints(0, MAX_VEHICLE_NAME_LENGTH)).trim()
                : trimmed;
    }

    void setVehicleName(String raw) {
        String next = normalizeVehicleName(raw);
        if (next.equals(vehicleName)) return;
        vehicleName = next;
        prefs.edit().putString(VEHICLE_NAME_KEY, next).apply();
        appendEvent("车辆名称已更新", next, false);
        changed();
    }

    List<UiEvent> uiEvents() { return List.copyOf(uiEvents); }

    String exportDiagnostics() {
        String model = (Build.MANUFACTURER + " " + Build.MODEL).trim();
        GalaxyWidgets.Card card = widgets == null ? null : widgets.primary();
        boolean validReading = card != null && widgets.hasValidReading(card.id);
        String snapshot = WearDiagnostics.formatWidgetSnapshot(
                brand,
                card != null,
                validReading,
                isArmed(),
                widgets == null ? java.util.Map.of() : widgets.resolve());
        if (brand == BrandConfig.LYNKCO) snapshot += lynkKey.diagnostic();
        GalaxyProximity key = loadedCarKey();
        return WearDiagnostics.formatSanitizedDiagnosticBundle(
                BuildConfig.VERSION_NAME,
                Build.VERSION.SDK_INT,
                model,
                link.diagnosticSummary(),
                serviceRunning,
                link.status(),
                link.canAuthorize(),
                link.isAuthorizing(),
                snapshot,
                actions.recentDispatches(),
                brand == BrandConfig.LYNKCO ? lynkKey.recentTransitions() : key == null ? List.of() : key.recentTransitions(),
                uiEvents);
    }

    void clearUiEvents() {
        uiEvents.clear();
        saveUiEvents();
        changed();
    }

    void note(String title, String detail, boolean warning) {
        appendEvent(title, detail, warning);
        changed();
    }

    void appendEvent(String title, String detail, boolean warning) {
        appendEvent(new UiEvent(System.currentTimeMillis(), title, detail, warning));
    }

    private void appendEvent(UiEvent event) {
        uiEvents.add(event);
        if (uiEvents.size() > 40) uiEvents.remove(0);
        saveUiEvents();
    }

    private void saveUiEvents() {
        JSONArray saved = new JSONArray();
        try {
            for (UiEvent entry : uiEvents) saved.put(new JSONObject().put("time", entry.time())
                    .put("title", entry.title()).put("detail", entry.detail()).put("warning", entry.warning()));
            prefs.edit().putString("uiEvents", saved.toString()).apply();
        } catch (JSONException invalid) {
            Log.w(TAG, "Unable to save UI events", invalid);
        }
    }

    void setVoiceEnabled(boolean enabled) {
        if (voiceEnabled() == enabled) return;
        modules.setVoiceEnabled(ModuleRegistry.Voice.MI_HOME, brand, enabled);
        if (!enabled) {
            voiceIngress.stop(ModuleRegistry.Voice.MI_HOME);
            miHomeVoiceStatus.cancelTest(brand);
            actions.onMiHomeDisabled();
        }
        syncNotificationListener();
        appendEvent(enabled ? "语音直控已开启" : "语音直控已关闭", "米家语音", false);
        updateWidgetListening();
        changed();
    }

    boolean oppoEnabled() { return voiceEnabled(ModuleRegistry.Voice.OPPO); }

    void setOppoEnabled(boolean enabled) {
        if (oppoEnabled() == enabled || needsBrandSelection()) return;
        modules.setVoiceEnabled(ModuleRegistry.Voice.OPPO, brand, enabled);
        if (!enabled) {
            voiceIngress.stop(ModuleRegistry.Voice.OPPO);
            actions.confirmations.clearOppoPage();
            oppoTestResult = "";
        }
        syncNotificationListener();
        changed();
    }

    boolean needsNotificationListener() {
        return voiceEnabled() || oppoEnabled() || usesGalaxyKeyNotifications() || lynkKey.run() != null;
    }

    boolean usesGalaxyKeyNotifications() {
        return carKey != null && carKey.running() && carKey.canUseOfficialNotifications();
    }

    void syncNotificationListener() { MiHomeNotificationListener.syncBinding(this); }

    void setVoiceListenerConnected(boolean connected) {
        if (voiceListenerConnected == connected) return;
        voiceListenerConnected = connected;
        if (!connected) {
            voiceIngress.stop();
            actions.confirmations.clearMiHome();
            actions.confirmations.clearOppoPage();
        }
        String source = oppoEnabled() && !voiceEnabled() ? "小布语音试点" : "米家语音";
        appendEvent(connected ? "通知监听已连接" : "通知监听已断开", source, !connected);
        updateWidgetListening();
        changed();
    }

    boolean listensForVoice(String packageName) {
        ModuleRegistry.Voice source = ModuleRegistry.Voice.fromPackage(packageName);
        return source != null && voiceListenerConnected && voiceEnabled(source);
    }

    boolean onVoiceNotification(VoiceAdapter.Notice notice) {
        VoiceIngress.Accepted accepted = voiceIngress.receive(brand, notice, this::canReceiveVoice,
                System.currentTimeMillis(), SystemClock.elapsedRealtime());
        return accepted != null && actions.onVoiceProposal(accepted);
    }

    private boolean canReceiveVoice(ModuleRegistry.Voice source, BrandConfig current) {
        return voiceListenerConnected && modules.voiceEnabled(source, current)
                && MiHomeNotificationListener.hasAccess(this)
                && (source == ModuleRegistry.Voice.MI_HOME || source.isInstalled(this));
    }

    boolean miHomeReady() { return canReceiveVoice(ModuleRegistry.Voice.MI_HOME, brand); }

    void startMiHomeTest(MiHomeVoiceStatus.TestEntry entry) {
        miHomeVoiceStatus.startTest(brand, entry, System.currentTimeMillis());
        changed();
    }

    void recordVoiceTest(VoiceAdapter.Proposal proposal) {
        String field = proposal.matchedField();
        if (proposal.source() == ModuleRegistry.Voice.OPPO) {
            oppoTestResult = "已收到测试通知（" + field + "）";
            appendEvent("小布通知测试通过", "已收到测试通知 · " + field, false);
        } else {
            MiHomeVoiceStatus.TestEntry entry = miHomeVoiceStatus.recordTest(brand,
                    proposal.postedAt(), System.currentTimeMillis());
            String testEntry = entry == null ? "" : " · 测试入口「" + entry.label + "」";
            appendEvent("米家测试通过", brand.name + " · 已收到 TEST" + testEntry + " · " + field, false);
        }
        changed();
    }

    void reportMiHomeControl(String action, MiHomeVoiceStatus.ControlStage stage, String detail) {
        String outcome = stage.label + (detail.isEmpty() ? "" : " · " + detail);
        miHomeVoiceStatus.recordControl(brand, System.currentTimeMillis(), action + " · " + outcome);
        lastResult = "米家语音" + action + " · " + outcome;
        appendEvent(stage.label, "米家语音" + action + (detail.isEmpty() ? "" : " · " + detail), stage.warning);
        changed();
    }

    void setScreen(boolean visible, Runnable observer) {
        boolean opening = visible && !screenVisible;
        if (opening) phoneForegroundRevision++;
        screenVisible = visible;
        this.observer = observer;
        if (opening) link.discoverVela();
        updateWidgetListening();
        if (visible && carKey != null) carKey.recheckMonitoring();
        if (opening && lynkKey.run() != null) lynkKey.recheckMonitoring();
        if (visible) tryResumeKeyMonitoring();
    }

    boolean wearServiceEnabled() { return modules.wearEnabled(); }

    void setWearServiceEnabled(boolean enabled) { modules.setWearEnabled(enabled); }

    private void onWearDisconnected(WearTransport.Session session) {
        actions.confirmations.disconnect(session);
        nodeThemeDay.remove(session);
        if (themeSync.disconnected(session)) {
            scheduleThemeSyncExpiry();
            if (wearableTheme.online() != null) changed();
        }
    }

    void setService(boolean running) {
        if (serviceRunning == running) return;
        serviceRunning = running;
        if (running) {
            link.start(screenVisible);
        } else {
            if (widgets != null) widgets.cancelRefresh("穿戴通信已停止");
            actions.finishControlObservation();
            link.stop();
        }
        updateWidgetListening();
        changed();
    }

    void updateWidgetListening() {
        if (widgets == null) return;
        boolean armed = isArmed();
        boolean monitoringKey = armed || hasDeferredControlAuthorization();
        widgets.setListening(ControlPolicy.shouldListenWidgets(
                screenVisible, serviceRunning, voiceEnabled() && voiceListenerConnected, armed)
                || monitoringKey && (carKey != null && (carKey.running() || carKey.wantsMonitoring())
                || lynkKey.run() != null || lynkKey.wantsMonitoring()));
    }

    void galaxyProximityChanged() {
        syncNotificationListener();
        updateWidgetListening();
        changed();
    }

    boolean hasDeferredControlAuthorization() {
        return armedCardId != AppWidgetManager.INVALID_APPWIDGET_ID
                && widgets != null && widgets.primary() == null
                && brand.brand.name().equals(prefs.getString(ARMED_BRAND, ""))
                && widgets.hasPersistedCard(armedCardId);
    }

    void tryResumeKeyMonitoring() {
        if (widgets == null || needsBrandSelection()) return;
        if (widgets.primary() == null && armedCardId != AppWidgetManager.INVALID_APPWIDGET_ID
                && widgets.hasPersistedCard(armedCardId)) {
            widgets.restore();
        }
        if (!isArmed()) return;
        if (brand == BrandConfig.LYNKCO) {
            lynkKey.resumeMonitoring();
        } else if (hasCarKey()) {
            GalaxyProximity key = openCarKey();
            if (key != null) key.resumeMonitoring();
        }
    }

    private void restoreControlAuthorization() {
        armedCardId = prefs.getInt(ARMED_CARD_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        if (armedCardId == AppWidgetManager.INVALID_APPWIDGET_ID) return;
        if (brand.brand.name().equals(prefs.getString(ARMED_BRAND, ""))) {
            widgets.restore();
            if (isArmed() || hasDeferredControlAuthorization()) {
                updateWidgetListening();
                return;
            }
        }
        disarm();
    }

    void arm() {
        GalaxyWidgets.Card card = widgets.primary();
        boolean hasReady = card != null && widgets.resolve().values().stream()
                .anyMatch(BrandAdapter.Control::ready);
        if (ControlPolicy.canArm(card != null, hasReady)) {
            armedCardId = card.id;
            prefs.edit().putInt(ARMED_CARD_ID, card.id).putString(ARMED_BRAND, brand.brand.name()).apply();
            appendEvent("车控授权已开启", "当前" + brand.name + "中号卡片", false);
            updateWidgetListening();
            changed();
        } else {
            setResult("请先核对" + brand.name + "卡片按钮和车况");
        }
    }

    void disarm() {
        actions.revoke();
        if (brand == BrandConfig.LYNKCO) lynkKey.revokeWidget();
        if (armedCardId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            revokeCarKey();
            return;
        }
        armedCardId = AppWidgetManager.INVALID_APPWIDGET_ID;
        prefs.edit().remove(ARMED_CARD_ID).remove(ARMED_BRAND).apply();
        revokeCarKey();
        appendEvent("车控授权已关闭", "车控与语音直控", false);
        updateWidgetListening();
        changed();
    }

    void refreshOnPhone() {
        ActionRouter.ControlPause pause = actions.controlPause();
        if (pause == ActionRouter.ControlPause.DISPATCH || pause == ActionRouter.ControlPause.WIDGET_UPDATE) return;
        actions.refresh((state, note) -> setResult(note));
    }

    void changed() {
        if (link != null && !observedLink.equals(link.status())) {
            observedLink = link.status();
            appendEvent("手环通信", observedLink, WearDiagnostics.isWarningStatus(observedLink));
        }
        if (widgets != null) {
            Map<CarAction, BrandAdapter.Control> current = widgets.resolve();
            BrandAdapter.Control lock = current.get(CarAction.LOCK);
            String block = isArmed() && lock != null && !isTransientBlock(lock) ? lock.blockedReason() : "";
            observedBlock = recordObservedBlock("车锁暂不可用", block, observedBlock);

            String windowBlock = "";
            if (isArmed()) {
                for (Map.Entry<CarAction, BrandAdapter.Control> entry : current.entrySet()) {
                    BrandAdapter.Control item = entry.getValue();
                    if (entry.getKey().isWindow() && !item.blockedReason().isEmpty() && !isTransientBlock(item)) {
                        windowBlock = entry.getKey().label + ": " + item.blockedReason();
                        break;
                    }
                }
            }
            observedWindowBlock = recordObservedBlock("车窗暂不可用", windowBlock, observedWindowBlock);
        }
        if (observer != null) observer.run();
    }

    private static boolean isTransientBlock(BrandAdapter.Control control) {
        return ControlPolicy.isTransientWidgetBlock(control.slotState(), control.blockedReason());
    }

    private String recordObservedBlock(String title, String block, String previous) {
        if (!block.equals(previous) && !block.isEmpty()) {
            appendEvent(title, block + " · 车辆状态「" + widgets.read().motion() + "」", true);
        }
        return block;
    }

    private void onWidgetChange(int id) {
        if (widgets != null && widgets.primary() == null
                && armedCardId != AppWidgetManager.INVALID_APPWIDGET_ID && widgets.hasPersistedCard(armedCardId)) {
            widgets.restore();
        }
        if (armedCardId != AppWidgetManager.INVALID_APPWIDGET_ID && !isArmed()
                && !hasDeferredControlAuthorization()) {
            disarm();
        }
        if (lynkKey.run() != null && lynkKey.cardState() == LynkKeyAutomation.CardState.NEEDS_REVIEW) lynkKey.revokeWidget();
        actions.onWidgetChange(id);
        tryResumeKeyMonitoring();
        changed();
    }

    void setResult(String value) {
        lastResult = value;
        boolean warning = value.contains("失败") || value.contains("未知") || value.contains("超时")
                || value.contains("请") || value.contains("不可") || value.contains("失效");
        String message = value.replace("已发送命令", "指令已发送");
        int separator = message.indexOf(" · ");
        if (separator > 0) appendEvent(message.substring(separator + 3), message.substring(0, separator), warning);
        else appendEvent(message, "", warning);
        changed();
    }

    private void onBandMessage(WearTransport.Session session, byte[] data) {
        if (widgets == null || !link.isCurrent(session)) return;
        try {
            BandMessage request = BandMessage.decode(data);
            if (request == null) return;
            link.confirm(session);
            Log.i(TAG, "event=request_received" + ActionRouter.requestFields(request));
            switch (request.type()) {
                case "hello" -> sendReply(session, request.id(), () -> {
                    JSONObject hello = BandMessage.helloReply(request.id(), BuildConfig.VERSION_NAME)
                            .put("brand", brand.brand.name())
                            .put("haptics", wearableHaptics)
                            .put("theme", wearableThemeReply());
                    if (session.transport() == ModuleRegistry.Wear.VELA) {
                        hello.put("bandDisplay", bandDisplay.json()).put("autoExitSeconds", wearableAutoExitSeconds);
                    }
                    hello.getJSONArray("features").put(BandMessage.COMPACT_EXECUTE_ACK).put(WearThemeSync.FEATURE);
                    return hello;
                });
                case "status" -> {
                    updateThemeSync(session, request.themeSync());
                    if (request.themeDay() != null) nodeThemeDay.put(session, request.themeDay());
                    if (session.transport() == ModuleRegistry.Wear.VELA) saveBandDisplay(bandDisplay.accept(request.bandDisplay()));
                    reply(session, request, "ready", "已读取手机车况");
                }
                case "refresh" -> actions.refresh((state, note) -> reply(session, request, state, note));
                case "prepare" -> actions.prepare(session, request);
                case "execute" -> actions.execute(session, request);
                case "cancel" -> actions.confirmations.cancel(session, request.token());
                case "car_image" -> sendCarImageChunk(session, request);
                case "control_icon" -> sendControlIconChunk(session, request);
                case BandMessage.THEME_ASSET_FEATURE -> sendThemeAssetChunk(session, request);
            }
        } catch (JSONException invalid) {
            Log.w(TAG, "Invalid band message");
        }
    }

    void reply(WearTransport.Session session, BandMessage request, String state, String note) {
        if ("prepare".equals(request.type()) && !"confirm".equals(state)) {
            note("操作暂不可用", request.action().label + " · " + note, true);
        }
        if ("refresh".equals(request.type())) {
            note(note, "手环刷新", !"refreshed".equals(state));
        }
        if ("execute".equals(request.type()) && request.compactAck()) {
            sendReply(session, request.id(), () -> BandMessage.executeAck(request.id(), state, note));
        } else {
            send(session, request.id(), () -> BandMessage.reply(request.id(), state, note));
        }
    }

    private void sendThemeAssetChunk(WearTransport.Session session, BandMessage request) {
        if (themeAssetReplies == null) themeAssetReplies = new ThemeAssetReplies(this);
        boolean vela = session.transport() == ModuleRegistry.Wear.VELA;
        String text = BandMessage.encodeReply(request.id(),
                () -> themeAssetReplies.reply(request, wearableTheme.online(), vela),
                error -> Log.e(TAG, "event=theme_asset_reply_failed", error));
        link.send(session, text, failure -> Log.i(TAG, "event=theme_asset_send_failed"));
    }

    private void sendCarImageChunk(WearTransport.Session session, BandMessage request) {
        CarImage.Packaged image = widgets.carImage(request.imageHash());
        if (request.imageIndex() == 0 && image != null) {
            appendEvent("同步车辆图片", "向穿戴端发送官方卡片车图（" + image.chunks().size() + " 片）", false);
        }
        sendPackagedChunk(session, request, image, false);
    }

    private void sendControlIconChunk(WearTransport.Session session, BandMessage request) {
        sendPackagedChunk(session, request, widgets.controlIcon(request.imageHash()), true);
    }

    private void sendPackagedChunk(WearTransport.Session session, BandMessage request, CarImage.Packaged packaged, boolean controlIcon) {
        String hash = request.imageHash();
        int index = request.imageIndex();
        String label = controlIcon ? "control_icon" : "car_image";
        String text = BandMessage.encodeReply(request.id(), () -> {
            if (packaged == null || !packaged.hash().equals(hash) || index < 0 || index >= packaged.chunks().size()) {
                return controlIcon ? BandMessage.controlIconReply(request.id(), hash, index, 0, "")
                        : BandMessage.carImageReply(request.id(), hash, index, 0, "");
            }
            return controlIcon
                    ? BandMessage.controlIconReply(request.id(), hash, index, packaged.chunks().size(), packaged.chunks().get(index))
                    : BandMessage.carImageReply(request.id(), hash, index, packaged.chunks().size(), packaged.chunks().get(index));
        }, error -> Log.e(TAG, "event=" + label + "_reply_failed id=" + request.id(), error));
        link.send(session, text, reason -> Log.i(TAG, "event=" + label + "_send_failed id=" + request.id() + " reason=" + reason));
    }

    void send(WearTransport.Session session, String id, BandMessage.ReplyBuilder builder) {
        Boolean themeDay = nodeThemeDay.get(session);
        sendReply(session, id, () -> {
            JSONObject response = withState(builder.build(), themeDay);
            if (session.transport() == ModuleRegistry.Wear.VELA) {
                response.put("bandDisplay", bandDisplay.json()).put("autoExitSeconds", wearableAutoExitSeconds);
            }
            return response;
        });
    }

    private void sendReply(WearTransport.Session session, String id, BandMessage.ReplyBuilder builder) {
        String text = BandMessage.encodeReply(id, builder,
                error -> Log.e(TAG, "event=reply_state_failed id=" + id, error));
        link.send(session, text,
                reason -> {
                    Log.i(TAG, "event=reply_send_failed id=" + id + " reason=" + reason);
                    note("手环回复发送失败", "请求 " + id + " · " + reason, true);
                });
    }

    private JSONObject withState(JSONObject response, Boolean themeDay) throws JSONException {
        JSONArray available = new JSONArray();
        response.put("mode", "live")
                .put("vehicleName", vehicleName)
                .put("haptics", wearableHaptics)
                .put("theme", wearableThemeReply())
                .put("brand", brand.brand.name()).put("available", available).put("vehicle", widgets.read().json());

        ActionRouter.ControlPause pause = actions.wearControlPause();
        String notice = actions.liveControlNotice(pause, true);
        JSONObject blocked = new JSONObject();
        JSONObject directions = new JSONObject();
        Map<CarAction, BrandAdapter.Control> controls = widgets.resolve();
        Set<CarAction> busy = EnumSet.noneOf(CarAction.class);
        if (notice.isEmpty()) {
            for (var entry : controls.entrySet()) {
                if (actions.wearFunctionPending(entry.getKey(), entry.getValue())) busy.add(entry.getKey());
            }
        }
        putControlDisplay(response, controls, brand == BrandConfig.LYNKCO, busy);
        for (Map.Entry<CarAction, BrandAdapter.Control> entry : controls.entrySet()) {
            String id = entry.getKey().id;
            BrandAdapter.Control control = entry.getValue();
            if (control.ready()) {
                BrandAdapter.Target target = control.target();
                if (entry.getKey() == CarAction.LOCK) response.put("lockState", target.lockState());
                if (target.direction() != null) directions.put(id, target.direction().id);
            }
            if (!notice.isEmpty()) continue;
            if (busy.contains(entry.getKey())) blocked.put(id, ActionRouter.ControlPause.FUNCTION.message);
            else if (control.ready()) available.put(id);
            else blocked.put(id, control.blockedReason());
        }
        if (!notice.isEmpty()) response.put("controlNotice", notice);
        if (blocked.length() > 0) response.put("blocked", blocked);
        Map<String, CarImage.Packaged> icons = widgets.controlIcons(controls, themeDay);
        if (!icons.isEmpty()) {
            JSONObject actionIcons = new JSONObject();
            for (Map.Entry<String, CarImage.Packaged> icon : icons.entrySet()) {
                CarImage.Packaged packaged = icon.getValue();
                actionIcons.put(icon.getKey(), new JSONArray().put(packaged.hash()).put(packaged.chunks().size()));
            }
            response.put("actionIcons", actionIcons);
        }
        CarImage.Packaged carImage = widgets.carImage();
        if (carImage != null) {
            loggedMissingCarImage = false;
            response.put("carImageHash", carImage.hash()).put("carImageChunks", carImage.chunks().size());
        } else if (!loggedMissingCarImage && widgets.read().updatedAt() > 0) {
            loggedMissingCarImage = true;
            appendEvent("未提取到官方车辆图", "本次车况将使用穿戴端默认车辆图", true);
        }
        return response.put("controlDirections", directions)
                .put("vehicleCached", widgets.showsLastReading())
                .put("phoneConfirmation", pause == ActionRouter.ControlPause.PHONE_CONFIRM)
                .put("controlPending", pause != ActionRouter.ControlPause.NONE);
    }

    JSONObject lynkSample(GalaxyWidgets.Card card) throws JSONException {
        if (widgets == null) return null;
        GalaxyWidgets.LynkSample sample = widgets.lynkSample(card);
        if (sample == null) return null;
        JSONObject report = sample.details();
        putControlDisplay(report, sample.controls(), true, Set.of());
        ActionRouter.ControlPause pause = actions.controlPause();
        return report.put("phoneConfirmation", pause == ActionRouter.ControlPause.PHONE_CONFIRM)
                .put("controlPending", pause != ActionRouter.ControlPause.NONE);
    }

    private static void putControlDisplay(JSONObject response, Map<CarAction, BrandAdapter.Control> controls,
                                          boolean lynk, Set<CarAction> busy) throws JSONException {
        JSONArray mapped = new JSONArray();
        JSONObject labels = new JSONObject();
        JSONObject states = new JSONObject();
        for (Map.Entry<CarAction, BrandAdapter.Control> entry : controls.entrySet()) {
            String id = entry.getKey().id;
            BrandAdapter.Control control = entry.getValue();
            mapped.put(id);
            if (!control.slotLabel().isEmpty()) labels.put(id, control.slotLabel());
            String state = busy.contains(entry.getKey()) ? "loading" : control.slotState();
            if (!state.isEmpty()) states.put(id, state);
        }
        response.put("mapped", mapped);
        if (lynk) response.put("controlLabels", labels);
        if (states.length() > 0) response.put("controlStates", states);
    }
}
