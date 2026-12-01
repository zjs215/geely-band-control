package com.otrong.carcontrol.phone;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.ViewOutlineProvider;
import android.view.accessibility.AccessibilityNodeInfo;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CheckedTextView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Switch;
import android.widget.Toast;
import com.otrong.carcontrol.appearance.OnlineTheme;
import com.otrong.carcontrol.appearance.ThemeArtwork;
import com.otrong.carcontrol.appearance.ThemeFiles;
import com.otrong.carcontrol.appearance.LauncherIcons;
import com.otrong.carcontrol.appearance.ThemeClock;
import com.otrong.carcontrol.appearance.ThemeConfig;
import com.otrong.carcontrol.appearance.ThemeDialogs;
import com.otrong.carcontrol.appearance.ThemeEditor;
import com.otrong.carcontrol.appearance.ThemeStyles;
import com.otrong.carcontrol.phone.MiHomeVoiceStatus.TestEntry;

import java.text.SimpleDateFormat;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.Locale;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public final class MainActivity extends Activity {
    static final String SHOW_CONFIRMATION = "com.garage.bandcontrol.SHOW_CONFIRMATION";
    static final String SHOW_VOICE_CONFIRMATION = "com.garage.bandcontrol.SHOW_VOICE_CONFIRMATION";
    static final String SHOW_OPPO_CONFIRMATION = "com.otrong.carcontrol.phone.SHOW_OPPO_CONFIRMATION";
    private static final int BG = Color.rgb(16, 22, 27);
    private static final int PANEL = Color.rgb(25, 35, 43);
    private static final int CONTROL = Color.rgb(35, 49, 59);
    private static final int PRIMARY_CONTROL = Color.rgb(32, 61, 56);
    private static final int INK = Color.rgb(239, 246, 247);
    private static final int MUTED = Color.rgb(164, 183, 189);
    private static final int MINT = Color.rgb(154, 232, 206);
    private static final int BLUETOOTH_REQUEST = 73;
    private static final int VOICE_NOTIFICATIONS_REQUEST = 74;
    private static final int GALAXY_PROXIMITY_REQUEST = 76;
    private static final long GALAXY_KEY_RETURN_TIMEOUT_MS = 120_000;
    private static final long GALAXY_KEY_RECHECK_DELAY_MS = 800;
    private static final String BIND_ID = "pendingWidgetId";
    private static final String SETTINGS_OPEN = "settingsOpen";
    private static final String DEFAULT_LAUNCHER_ALIAS = "com.garage.bandcontrol.MainActivity";
    private static final int NO_WIDGET = AppWidgetManager.INVALID_APPWIDGET_ID;
    private static final int EXPORT_DIAGNOSTICS_REQUEST = 4021;
    private static final int LOG_VIEW_HEIGHT_DP = 220;
    private static final int[][] BUTTON_STATES = {{-android.R.attr.state_enabled}, {android.R.attr.state_activated}, {}};

    private enum HomeFeature {
        BLUETOOTH_KEY("bluetooth_key", "蓝牙钥匙"),
        VOICE("voice", "语音助手"),
        WEARABLE("wearable", "穿戴设备"),
        LOGS("logs", "运行日志");

        final String key;
        final String label;

        HomeFeature(String key, String label) {
            this.key = key;
            this.label = label;
        }
    }

    private GarageApp app;
    private SharedPreferences homeDisplay;
    private final Map<HomeFeature, View> homeFeaturePanels = new EnumMap<>(HomeFeature.class);
    private int pendingBind = NO_WIDGET;
    private WidgetPreview preview;
    private FrameLayout widgetContainer;
    private Button lynkSample;
    private LinearLayout setupPanel;
    private TextView vehicleNameText;
    private TextView homeBrand;
    private View settingsPage;
    private TextView brandSetting;
    private TextView vehicleNameSetting;
    private TextView phoneThemeSetting;
    private TextView launcherIconSetting;
    private Object settingsBackCallback;
    private Switch hideFromRecentsSwitch;
    private TextView lockGuideStatus;
    private TextView setupStatus;
    private TextView controlStatus;
    private TextView linkStatus;
    private TextView connectedDevices;
    private ScrollView logScroll;
    private LinearLayout logRows;
    private String renderedLogs = "";
    private LinearLayout controlPanel;
    private TextView mappingStatus;
    private TextView lynkIconStatus;
    private TextView batteryStatus;
    private TextView wearModeSetting;
    private TextView voiceStatus;
    private Button voiceSetup;
    private final Runnable refreshVoiceTest = this::updateMiHomeVoiceStatus;
    private LinearLayout galaxyKeyPanel;
    private Runnable galaxyKeyStatusObserver;
    private TextView galaxyKeyDetails;
    private GalaxyKeyBindingReturn pendingGalaxyKeyReturn;
    private GalaxyUnlockProfileDialogs unlockProfileDialogs;
    private Runnable afterGalaxyPermissions;
    private boolean galaxyPermissionsGranted;
    private boolean resumed;
    private Button oppoTrial;
    private Button oppoConfirmation;
    private Button connection;
    private Button authorize;
    private Button addWidget;
    private Button liveControl;
    private Button phoneConfirmation;
    private Switch voiceToggle;
    private AlertDialog officialDialog;
    private AlertDialog voiceConfirmationDialog;
    private Button confirmationSettings;
    private Button voiceConfirmation;
    private ThemeClock themeClock;
    private final ThemeStyles themeStyles = new ThemeStyles();
    private final ThemeDialogs dialogs = new ThemeDialogs(this, themeStyles);
    private FrameLayout homeRoot;
    private ImageView homeBackdrop;
    private View homeFade;
    private View navigationShade;
    private FrameLayout themePreview;
    private TextView wearableThemeSyncStatus;
    private Button retryWearableTheme;
    private GradientDrawable themePreviewBackground;
    private ImageView themeImage;
    private View themePreviewShade;
    private TextView themeTitle;
    private TextView themeSummary;
    private Button bandDisplayButton;
    private Switch hapticsToggle;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        app = (GarageApp) getApplication();
        homeDisplay = getSharedPreferences("home_display", MODE_PRIVATE);
        if (state != null) pendingBind = state.getInt(BIND_ID, NO_WIDGET);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            getWindow().setStatusBarContrastEnforced(false);
            getWindow().setNavigationBarContrastEnforced(false);
        }
        FrameLayout content = new FrameLayout(this);
        content.addView(buildScreen());
        settingsPage = buildSettingsScreen();
        settingsPage.setVisibility(View.GONE);
        content.addView(settingsPage, new FrameLayout.LayoutParams(-1, -1));
        setContentView(content);
        themeClock = new ThemeClock(this, List.of(app::phoneTheme, app::wearableTheme), this::renderThemes);
        if (state != null && state.getBoolean(SETTINGS_OPEN)) setSettingsOpen(true);
        if (app.needsBrandSelection()) chooseBrand();
    }

    private void chooseBrand() {
        String[] names = BrandConfig.options().stream().map(config -> config.name).toArray(String[]::new);
        var choices = new ArrayAdapter<String>(dialogs.context(), android.R.layout.select_dialog_singlechoice, names) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                CheckedTextView row = (CheckedTextView) super.getView(position, convertView, parent);
                showBrandIcon(row, BrandConfig.options().get(position), 28);
                return row;
            }
        };
        boolean firstSelection = app.needsBrandSelection();
        AlertDialog.Builder picker = dialogs.builder().setTitle("选择车辆品牌")
                .setSingleChoiceItems(choices, BrandConfig.options().indexOf(app.brand),
                        (dialog, index) -> {
                            BrandConfig selected = BrandConfig.options().get(index);
                            dialog.dismiss();
                            if (firstSelection) selectBrand(selected);
                            else if (selected != app.brand) confirmBrandChange(selected);
                        });
        if (firstSelection) {
            picker.setCancelable(false).setPositiveButton("使用当前品牌", (dialog, which) -> app.selectBrand(app.brand));
        } else {
            picker.setNegativeButton("取消", null);
        }
        picker.show();
    }

    private void confirmBrandChange(BrandConfig selected) {
        dialogs.builder().setTitle("切换到" + selected.name + "？")
                .setMessage("切换后请核对或重新绑定" + selected.name + "的官方小组件，并重新开启车控授权。")
                .setNegativeButton("取消", null)
                .setPositiveButton("切换品牌", (dialog, which) -> selectBrand(selected))
                .show();
    }

    private void selectBrand(BrandConfig selected) {
        if (pendingBind != NO_WIDGET && app.widgets != null) app.widgets.cancelBind(pendingBind);
        pendingBind = NO_WIDGET;
        app.selectBrand(selected);
        recreate();
    }

    private void showBrandIcon(TextView view, BrandConfig brand, int sizeDp) {
        Drawable icon = brandIcon(brand);
        int size = dp(sizeDp);
        icon.setBounds(0, 0, size, size);
        view.setCompoundDrawablePadding(dp(7));
        view.setCompoundDrawablesRelative(icon, null, view.getCompoundDrawablesRelative()[2], null);
    }

    private Drawable brandIcon(BrandConfig brand) {
        if (brand == BrandConfig.LYNKCO) return getDrawable(R.drawable.ic_brand_lynkco);
        if (brand == BrandConfig.ZEEKR) return getDrawable(R.drawable.ic_brand_zeekr);
        PackageManager packages = getPackageManager();
        try {
            Intent launcher = packages.getLaunchIntentForPackage(brand.packageName);
            if (launcher != null) {
                Drawable icon = packages.getActivityIcon(launcher);
                if (!isSystemAppIcon(packages, icon)) return icon;
            }
            Drawable icon = packages.getApplicationIcon(brand.packageName);
            if (!isSystemAppIcon(packages, icon)) return icon;
        } catch (PackageManager.NameNotFoundException unavailable) {
            // The official app may be missing or have been removed since the last load.
        }
        if (brand == BrandConfig.DEEPAL) return getDrawable(android.R.drawable.ic_menu_directions);
        return getDrawable(brand == BrandConfig.GEELY ? R.drawable.ic_brand_geely : R.drawable.ic_brand_galaxy);
    }

    private static boolean isSystemAppIcon(PackageManager packages, Drawable icon) {
        if (Build.VERSION.SDK_INT >= 30) return packages.isDefaultApplicationIcon(icon);
        Drawable.ConstantState state = icon.getConstantState();
        return state != null && state.equals(packages.getDefaultActivityIcon().getConstantState());
    }

    @Override protected void onStart() {
        super.onStart();
        themeClock.start();
        app.setScreen(true, this::updateScreen);
        updateScreen();
        handleConfirmationIntent(getIntent());
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        app.syncNotificationListener();
        showBrandIcon(homeBrand, app.brand, 22);
        updateSettingsSummary();
        applyRecentTaskVisibility(app.hideFromRecents());
        updateVoiceControls();
        OppoVoiceShortcut.sync(this, app.oppoEnabled());
        Intent entry = getIntent();
        if (entry != null && SHOW_OPPO_CONFIRMATION.equals(entry.getAction())) {
            entry.setAction(null);
            showOppoConfirmation(entry.getData() == null ? null : entry.getData().getSchemeSpecificPart());
        }
        if (app.wearServiceEnabled() && !app.hasService() && canConnectBluetooth()) startBandService();
        continueGalaxyPermissionAction();
        resumeGalaxyKeyBinding();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleConfirmationIntent(intent);
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override protected void onStop() {
        themeClock.stop();
        voiceStatus.removeCallbacks(refreshVoiceTest);
        app.setScreen(false, null);
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt(BIND_ID, pendingBind);
        state.putBoolean(SETTINGS_OPEN, settingsPage.getVisibility() == View.VISIBLE);
        super.onSaveInstanceState(state);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (settingsPage.getVisibility() == View.VISIBLE) setSettingsOpen(false);
        else super.onBackPressed();
    }

    private View buildScreen() {
        homeRoot = new FrameLayout(this);
        homeBackdrop = new ImageView(this);
        homeBackdrop.setScaleType(ImageView.ScaleType.CENTER_CROP);
        homeBackdrop.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        homeRoot.addView(homeBackdrop, new FrameLayout.LayoutParams(-1, -1));
        homeFade = new View(this);
        homeFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        homeRoot.addView(homeFade, new FrameLayout.LayoutParams(-1, dp(248), Gravity.TOP));
        LinearLayout layout = column();
        homeRoot.addView(layout, new FrameLayout.LayoutParams(-1, -1));
        navigationShade = new View(this);
        navigationShade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        homeRoot.addView(navigationShade, new FrameLayout.LayoutParams(-1, 0, Gravity.BOTTOM));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        layout.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout screen = column();
        int horizontal = dp(GalaxyWidgets.screenPaddingDp(this));
        screen.setPadding(horizontal, dp(14), horizontal, dp(24));
        if (Build.VERSION.SDK_INT >= 30) {
            layout.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets bounds = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                layout.setPadding(bounds.left, bounds.top, bounds.right, 0);
                screen.setPadding(horizontal, dp(14), horizontal, dp(24) + bounds.bottom);
                ViewGroup.LayoutParams shade = navigationShade.getLayoutParams();
                if (shade.height != bounds.bottom) {
                    shade.height = bounds.bottom;
                    navigationShade.setLayoutParams(shade);
                }
                return insets;
            });
        }
        scroll.addView(screen, new ScrollView.LayoutParams(-1, -2));
        LinearLayout vehicleHeader = row();
        vehicleNameText = photoText(app.vehicleName(), 19, INK, true);
        vehicleNameText.setSingleLine(true);
        vehicleNameText.setEllipsize(TextUtils.TruncateAt.END);
        vehicleNameText.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        vehicleHeader.addView(vehicleNameText, new LinearLayout.LayoutParams(0, dp(48), 1));
        String brandLabel = app.brand == BrandConfig.GEELY ? "吉利" : app.brand.name;
        homeBrand = photoText(brandLabel, 14, MUTED, false);
        homeBrand.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        homeBrand.setSingleLine(true);
        homeBrand.setContentDescription("车辆品牌：" + app.brand.name);
        LinearLayout.LayoutParams brandBounds = new LinearLayout.LayoutParams(-2, dp(48));
        brandBounds.setMarginStart(dp(6));
        vehicleHeader.addView(homeBrand, brandBounds);

        addHeaderIcon(vehicleHeader, R.drawable.ic_settings, "设置", () -> setSettingsOpen(true));
        add(screen, vehicleHeader, 0);

        widgetContainer = new FrameLayout(this);
        widgetContainer.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(20));
            }
        });
        widgetContainer.setClipToOutline(true);
        LinearLayout.LayoutParams widgetBounds = new LinearLayout.LayoutParams(-1, dp(app.brand.heightDp));
        widgetBounds.topMargin = dp(10);
        screen.addView(widgetContainer, widgetBounds);

        lynkSample = button("查看领克卡片采样", this::showLynkSample);
        lynkSample.setVisibility(View.GONE);
        add(screen, lynkSample, 6);

        setupPanel = panel();
        add(setupPanel, text("银河官方小组件".replace("银河", app.brand.name), 19, INK, true), 0);
        setupStatus = text("", 14, MUTED, false);
        add(setupPanel, setupStatus, 5);
        String addWidgetLabel = app.brand == BrandConfig.ZEEKR ? "添加极氪大号小组件"
                : "添加" + app.brand.name + "中号小组件";
        addWidget = button(addWidgetLabel, this::bindWidget);
        addWidget.setActivated(true);
        add(setupPanel, addWidget, 12);
        add(screen, setupPanel, 18);

        controlPanel = panel();
        LinearLayout controlHeader = row();
        controlHeader.addView(text("车控授权", 18, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        mappingStatus = text("", 13, MINT, true);
        controlHeader.addView(mappingStatus);
        add(controlPanel, controlHeader, 0);

        lynkIconStatus = text("", 13, MUTED, false);
        lynkIconStatus.setVisibility(View.GONE);
        add(controlPanel, lynkIconStatus, 4);

        controlStatus = text("", 14, MUTED, false);
        add(controlPanel, controlStatus, 4);
        liveControl = button("允许车控", this::toggleControl);
        add(controlPanel, liveControl, 12);
        confirmationSettings = button("二次确认", this::showControlConfirmationSettings);
        add(controlPanel, confirmationSettings, 8);
        voiceConfirmation = button("确认米家语音操作", () -> showVoiceConfirmation(null));
        voiceConfirmation.setActivated(true);
        add(controlPanel, voiceConfirmation, 8);
        phoneConfirmation = button("处理银河官方确认".replace("银河", app.brand.name), this::showOfficialConfirmation);
        phoneConfirmation.setActivated(true);
        add(controlPanel, phoneConfirmation, 8);
        add(screen, controlPanel, 14);

        galaxyKeyPanel = buildGalaxyKeyPanel();
        addHomeFeature(screen, HomeFeature.BLUETOOTH_KEY, galaxyKeyPanel);

        LinearLayout voicePanel = panel();
        LinearLayout voiceHeader = row();
        voiceHeader.addView(text("语音助手", 18, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        voiceToggle = styledSwitch("米家语音");
        voiceToggle.setOnCheckedChangeListener((button, checked) -> {
            if (checked != app.voiceEnabled()) app.setVoiceEnabled(checked);
        });
        voiceHeader.addView(voiceToggle);
        add(voicePanel, voiceHeader, 0);
        voiceStatus = text("", 13, MUTED, false);
        add(voicePanel, voiceStatus, 4);
        LinearLayout voiceActions = row();
        voiceActions.addView(button("通知使用权", this::openNotificationAccess), new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams accessBounds = new LinearLayout.LayoutParams(0, -2, 1);
        accessBounds.setMarginStart(dp(8));
        voiceSetup = button("配置与测试", this::showVoiceSetup);
        voiceActions.addView(voiceSetup, accessBounds);
        add(voicePanel, voiceActions, 10);
        oppoTrial = button("小布语音试点", this::showOppoTrial);
        add(voicePanel, oppoTrial, 10);
        oppoConfirmation = button("查看小布确认请求", () -> showOppoConfirmation(null));
        add(voicePanel, oppoConfirmation, 8);
        addHomeFeature(screen, HomeFeature.VOICE, voicePanel);

        LinearLayout bandPanel = panel();
        add(bandPanel, text("穿戴设备", 18, INK, true), 0);
        linkStatus = text("", 14, MUTED, false);
        add(bandPanel, linkStatus, 4);
        connectedDevices = text("", 14, INK, false);
        connectedDevices.setLineSpacing(dp(3), 1f);
        add(bandPanel, connectedDevices, 4);
        connection = button("启动通信", this::toggleService);
        add(bandPanel, connection, 12);
        authorize = button("授权小米设备通信", () -> app.link.authorize());
        add(bandPanel, authorize, 8);
        add(bandPanel, buildWearableThemePreview(), 8);
        bandDisplayButton = button("手环布局", this::chooseBandDisplay);
        add(bandPanel, bandDisplayButton, 8);
        LinearLayout hapticsRow = row();
        hapticsRow.setPadding(dp(13), dp(10), dp(12), dp(10));
        bindSurface(hapticsRow, CONTROL, 12);
        LinearLayout hapticsCopy = column();
        hapticsCopy.addView(text("车控震动", 14, INK, false));
        add(hapticsCopy, text("轻量版手环确认、执行与异常提示时短震", 12, MUTED, false), 2);
        hapticsRow.addView(hapticsCopy, new LinearLayout.LayoutParams(0, -2, 1));
        hapticsToggle = styledSwitch("手环车控震动");
        hapticsToggle.setOnCheckedChangeListener((button, checked) -> {
            if (checked != app.wearableHaptics()) app.setWearableHaptics(checked);
        });
        hapticsRow.addView(hapticsToggle);
        hapticsRow.setOnClickListener(view -> hapticsToggle.toggle());
        add(bandPanel, hapticsRow, 8);
        add(bandPanel, text("仅在搭配小米手环或手表端「腕上车控」时需要启动通信。", 13, MUTED, false), 8);
        addHomeFeature(screen, HomeFeature.WEARABLE, bandPanel);

        LinearLayout logs = panel();
        LinearLayout logHeader = row();
        logHeader.addView(text("运行日志", 17, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        TextView copyLogs = text("复制", 13, MINT, false);
        copyLogs.setPadding(dp(12), dp(10), dp(12), dp(10));
        copyLogs.setOnClickListener(view -> copyDiagnostics());
        logHeader.addView(copyLogs);
        TextView exportLogs = text("导出", 13, MINT, false);
        exportLogs.setPadding(dp(12), dp(10), dp(12), dp(10));
        exportLogs.setOnClickListener(view -> exportDiagnosticsFile());
        logHeader.addView(exportLogs);
        TextView clear = text("清空", 13, MINT, false);
        clear.setPadding(dp(12), dp(10), 0, dp(10));
        clear.setOnClickListener(view -> app.clearUiEvents());
        logHeader.addView(clear);
        add(logs, logHeader, 0);
        logScroll = new ScrollView(this) {
            @Override public boolean onInterceptTouchEvent(MotionEvent ev) {
                if (canScrollVertically(1) || canScrollVertically(-1)) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return super.onInterceptTouchEvent(ev);
            }

            @Override public boolean onTouchEvent(MotionEvent ev) {
                if (canScrollVertically(1) || canScrollVertically(-1)) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                return super.onTouchEvent(ev);
            }
        };
        logScroll.setFillViewport(true);
        logScroll.setVerticalScrollBarEnabled(true);
        logScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        bindSurface(logScroll, BG, 12);
        logScroll.setClipToOutline(true);
        logRows = column();
        logRows.setPadding(dp(8), dp(8), dp(8), dp(8));
        logRows.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        logScroll.addView(logRows, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams logBounds = new LinearLayout.LayoutParams(-1, dp(LOG_VIEW_HEIGHT_DP));
        logBounds.topMargin = dp(6);
        logs.addView(logScroll, logBounds);
        addHomeFeature(screen, HomeFeature.LOGS, logs);

        return homeRoot;
    }

    private View buildSettingsScreen() {
        LinearLayout page = column();
        page.setAccessibilityPaneTitle("设置");
        bindSurface(page, BG, 0);
        int horizontal = dp(GalaxyWidgets.screenPaddingDp(this));
        page.setPadding(horizontal, dp(14), horizontal, 0);

        FrameLayout header = new FrameLayout(this);
        header.addView(button("返回", () -> setSettingsOpen(false)),
                new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL));
        TextView title = text("设置", 22, INK, true);
        title.setAccessibilityHeading(true);
        header.addView(title, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        add(page, header, 0);

        ScrollView scroll = new ScrollView(this);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout fields = column();
        fields.setPadding(0, dp(16), 0, dp(24));
        scroll.addView(fields, new ScrollView.LayoutParams(-1, -2));
        if (Build.VERSION.SDK_INT >= 30) {
            page.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets bounds = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                page.setPadding(horizontal + bounds.left, dp(14) + bounds.top, horizontal + bounds.right, 0);
                fields.setPadding(0, dp(16), 0, dp(24) + bounds.bottom);
                return insets;
            });
        }

        add(fields, text(getString(R.string.current_app_version, BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE), 13, MUTED, false), 0);
        LinearLayout vehicle = addSettingsGroup(fields, "车辆", 12);
        brandSetting = addSettingsRow(vehicle, "车辆品牌", app.brand.name, this::chooseBrand);
        vehicleNameSetting = addSettingsRow(vehicle, "车辆名称", app.vehicleName(), this::editVehicleName);

        LinearLayout appearance = addSettingsGroup(fields, "外观", 12);
        phoneThemeSetting = addSettingsRow(appearance, "手机主题", "", this::openPhoneTheme);
        launcherIconSetting = addSettingsRow(appearance, "桌面图标", "", this::openLauncherIcons);

        LinearLayout homeDisplayGroup = addSettingsGroup(fields, "首页功能展示", 12);
        for (HomeFeature feature : HomeFeature.values()) {
            CheckBox option = new CheckBox(this);
            option.setText(feature.label);
            option.setTextSize(15);
            option.setMinimumHeight(dp(48));
            option.setCompoundDrawablePadding(dp(6));
            option.setChecked(showsHomeFeature(feature));
            themeStyles.bind(option, (view, palette) -> {
                CheckBox check = (CheckBox) view;
                check.setTextColor(foreground(INK, palette));
                check.setButtonTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                        new int[]{foreground(MINT, palette), foreground(MUTED, palette)}));
            });
            option.setOnCheckedChangeListener((view, checked) -> {
                homeDisplay.edit().putBoolean(feature.key, checked).apply();
                updateHomeFeature(feature);
            });
            add(homeDisplayGroup, option, 0);
        }

        LinearLayout background = addSettingsGroup(fields, "后台运行", 12);
        add(background, buildHideFromRecentsSetting(), 8);
        wearModeSetting = addSettingsRow(background, "穿戴通信方式", "", () -> chooseWearMode(false));
        batteryStatus = addSettingsRow(background, "省电策略设置", "", this::showBatteryGuide);
        lockGuideStatus = addSettingsRow(background, "应用锁定引导", "", this::showLockGuide);
        return page;
    }

    private boolean showsHomeFeature(HomeFeature feature) {
        return homeDisplay.getBoolean(feature.key, true);
    }

    private void addHomeFeature(LinearLayout parent, HomeFeature feature, View card) {
        homeFeaturePanels.put(feature, card);
        updateHomeFeature(feature);
        add(parent, card, 12);
    }

    private void updateHomeFeature(HomeFeature feature) {
        if (feature == HomeFeature.BLUETOOTH_KEY && galaxyKeyStatusObserver != null) {
            galaxyKeyStatusObserver.run();
        } else {
            boolean show = feature != HomeFeature.BLUETOOTH_KEY && showsHomeFeature(feature);
            homeFeaturePanels.get(feature).setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    private LinearLayout addSettingsGroup(LinearLayout parent, String label, int top) {
        LinearLayout group = panel();
        TextView heading = text(label, 17, INK, true);
        heading.setAccessibilityHeading(true);
        add(group, heading, 0);
        add(parent, group, top);
        return group;
    }

    private TextView addSettingsRow(LinearLayout parent, String label, String summary, Runnable open) {
        LinearLayout item = row();
        item.setMinimumHeight(dp(48));
        item.setPaddingRelative(dp(10), dp(8), dp(10), dp(8));
        themeStyles.bind(item, (view, palette) -> applyButtonBackground(view, palette, false));
        LinearLayout copy = column();
        add(copy, text(label, 15, INK, false), 0);
        item.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        TextView detail = text(summary, 13, MUTED, false);
        add(copy, detail, 2);
        TextView chevron = text("›", 22, MUTED, false);
        chevron.setPaddingRelative(dp(8), 0, 0, 0);
        chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        item.addView(chevron);
        item.setFocusable(true);
        item.setOnClickListener(view -> open.run());
        add(parent, item, 8);
        return detail;
    }

    private View buildHideFromRecentsSetting() {
        LinearLayout item = column();
        item.setPaddingRelative(dp(10), 0, dp(10), dp(10));
        bindSurface(item, CONTROL, 12);
        hideFromRecentsSwitch = styledSwitch("从最近任务中隐藏");
        hideFromRecentsSwitch.setText("从最近任务中隐藏");
        hideFromRecentsSwitch.setTextSize(15);
        hideFromRecentsSwitch.setMinimumHeight(dp(48));
        themeStyles.bind(hideFromRecentsSwitch, (view, palette) -> ((Switch) view).setTextColor(foreground(INK, palette)));
        hideFromRecentsSwitch.setChecked(app.hideFromRecents());
        hideFromRecentsSwitch.setOnCheckedChangeListener((button, hide) -> {
            if (app.hideFromRecents() == hide) return;
            app.setHideFromRecents(hide);
            applyRecentTaskVisibility(hide);
            updateLockGuideStatus();
        });
        add(item, hideFromRecentsSwitch, 0);
        add(item, text("开启后，回到桌面再查看最近任务时会隐藏口袋车控卡片。仍可通过桌面图标打开应用。", 13, MUTED, false), 0);
        return item;
    }

    private void applyRecentTaskVisibility(boolean hide) {
        ActivityManager activityManager = getSystemService(ActivityManager.class);
        for (ActivityManager.AppTask task : activityManager.getAppTasks()) {
            try {
                task.setExcludeFromRecents(hide);
            } catch (IllegalArgumentException removed) {
                // The launcher or system may remove a task while its list is being applied.
                Log.d("MainActivity", "Recent task already removed", removed);
            }
        }
    }

    private void setSettingsOpen(boolean open) {
        settingsPage.setVisibility(open ? View.VISIBLE : View.GONE);
        homeRoot.setVisibility(open ? View.GONE : View.VISIBLE);
        if (Build.VERSION.SDK_INT >= 33) {
            if (open && settingsBackCallback == null) {
                OnBackInvokedCallback callback = () -> setSettingsOpen(false);
                getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
                settingsBackCallback = callback;
            } else if (!open && settingsBackCallback != null) {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback((OnBackInvokedCallback) settingsBackCallback);
                settingsBackCallback = null;
            }
        }
        if (open) {
            updateSettingsSummary();
            settingsPage.requestApplyInsets();
        }
        themeClock.refresh();
    }

    private void updateSettingsSummary() {
        showBrandIcon(brandSetting, app.brand, 20);
        launcherIconSetting.setText(LauncherIcons.currentTitle(this, DEFAULT_LAUNCHER_ALIAS));
        PowerManager power = getSystemService(PowerManager.class);
        boolean exempt = power.isIgnoringBatteryOptimizations(getPackageName());
        wearModeSetting.setText(app.wearMode().label);
        batteryStatus.setText(exempt ? "Android 电池优化已豁免" : "Android 电池优化未豁免");
        hideFromRecentsSwitch.setChecked(app.hideFromRecents());
        updateLockGuideStatus();
    }

    private void updateLockGuideStatus() {
        lockGuideStatus.setText(app.hideFromRecents() ? "请先关闭隐藏" : "在最近任务中锁定应用");
    }

    private View buildWearableThemePreview() {
        themePreview = new FrameLayout(this);
        themePreviewBackground = rounded(CONTROL, 14);
        themePreview.setBackground(themePreviewBackground);
        themePreview.setClipToOutline(true);
        themeImage = new ImageView(this);
        themeImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        themeImage.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        themePreview.addView(themeImage, new FrameLayout.LayoutParams(-1, dp(92)));
        themePreviewShade = new View(this);
        themePreviewShade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        themePreview.addView(themePreviewShade, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout copy = column();
        copy.setGravity(Gravity.CENTER_VERTICAL);
        copy.setPadding(dp(14), dp(12), dp(14), dp(12));
        themeTitle = text("穿戴主题", 16, INK, true);
        copy.addView(themeTitle);
        themeSummary = text("经典", 13, MUTED, false);
        themeSummary.setMaxLines(1);
        themeSummary.setEllipsize(TextUtils.TruncateAt.END);
        add(copy, themeSummary, 3);
        themePreview.addView(copy, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
        themePreview.setMinimumHeight(dp(92));
        themePreview.setOnClickListener(view -> openWearableTheme());
        LinearLayout section = column();
        add(section, themePreview, 0);
        wearableThemeSyncStatus = text("", 13, MUTED, false);
        wearableThemeSyncStatus.setVisibility(View.GONE);
        wearableThemeSyncStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(section, wearableThemeSyncStatus, 6);
        retryWearableTheme = button("重试同步", app::retryWearableTheme);
        retryWearableTheme.setVisibility(View.GONE);
        add(section, retryWearableTheme, 6);
        return section;
    }

    private void openPhoneTheme() {
        openThemeEditor(false);
    }

    private void openLauncherIcons() {
        LauncherIcons.show(this, dialogs, DEFAULT_LAUNCHER_ALIAS,
                R.mipmap.ic_launcher, R.mipmap.ic_launcher_mono, R.mipmap.ic_launcher_coral, R.mipmap.ic_launcher_cobalt,
                () -> launcherIconSetting.setText(LauncherIcons.currentTitle(this, DEFAULT_LAUNCHER_ALIAS)));
    }

    private void openWearableTheme() {
        openThemeEditor(true);
    }

    private void openThemeEditor(boolean wearable) {
        new Thread(() -> {
            var downloaded = new OnlineThemes(this).downloaded();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                var current = wearable ? app.wearableTheme() : app.phoneTheme();
                ThemeEditor.showOnPhone(this, themeStyles, current, downloaded, wearable ? "穿戴主题" : "手机主题",
                        wearable, () -> openOnlineThemes(wearable), theme -> {
                            if (wearable) app.setWearableTheme(theme);
                            else app.setPhoneTheme(theme);
                            themeClock.refresh();
                        });
            });
        }, "downloaded-themes").start();
    }

    private void openOnlineThemes(boolean wearable) {
        var current = wearable ? app.wearableTheme() : app.phoneTheme();
        Runnable back = wearable ? this::openWearableTheme : this::openPhoneTheme;
        new OnlineThemePicker(this, dialogs).open(wearable, current.online(), back, (selection, syncWearable) -> {
            if (!wearable) app.setPhoneTheme(app.phoneTheme().withOnline(selection));
            if (syncWearable) app.setWearableTheme(app.wearableTheme().withOnline(selection));
            themeClock.refresh();
        });
    }

    private void chooseBandDisplay() {
        int selected = app.bandDisplay().twoPage() ? 1 : 0;
        dialogs.builder().setTitle("手环布局")
                .setSingleChoiceItems(new String[]{"单屏 · 车况与车控上下滚动", "双屏 · 车况与车控分开展示"}, selected,
                        (dialog, which) -> {
                            app.selectBandDisplay(which == 1);
                            dialog.dismiss();
                        }).setNegativeButton("取消", null).show();
    }

    private void renderThemes(ZonedDateTime now) {
        ThemeConfig.Variant system = ThemeStyles.systemVariant(this);
        ThemeStyles.Palette phonePalette = renderPhoneTheme(now, system);
        renderWearableThemePreview(now, system, phonePalette);
    }

    private ThemeStyles.Palette renderPhoneTheme(ZonedDateTime now, ThemeConfig.Variant system) {
        ThemeConfig config = app.phoneTheme();
        ThemeConfig.Variant active = config.activeVariant(now, system);
        boolean day = active == ThemeConfig.Variant.DAY;
        int shade = day ? 0x00000000 : 0x180d1626;
        boolean themed = config.online() == null
                ? ThemeArtwork.show(homeBackdrop, config.asset(active), shade, 1)
                : ThemeArtwork.show(homeBackdrop, ThemeFiles.asset(this, config.online(), OnlineTheme.Asset.phone(active)), shade, 1);
        ThemeStyles.Palette palette = themed ? ThemeStyles.forVariant(active) : null;
        themeStyles.apply(palette);
        homeRoot.setBackgroundColor(themed ? palette.background() : BG);
        if (themed) {
            homeFade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x990d1724, 0x730d1724, 0x000d1724}));
            navigationShade.setBackgroundColor(0xb00d1724);
        } else {
            homeFade.setBackground(null);
            navigationShade.setBackgroundColor(BG);
        }
        phoneThemeSetting.setText(config.summary(active, ThemeConfig.SYSTEM_LABEL));
        boolean settingsOpen = settingsPage.getVisibility() == View.VISIBLE;
        int barColor = Build.VERSION.SDK_INT >= 30 ? Color.TRANSPARENT
                : settingsOpen && themed ? palette.background() : BG;
        ThemeStyles.applySystemBars(getWindow(), barColor, settingsOpen && palette == ThemeStyles.DAY);
        return palette;
    }

    private void renderWearableThemePreview(ZonedDateTime now, ThemeConfig.Variant system, ThemeStyles.Palette phonePalette) {
        ThemeConfig config = app.wearableTheme();
        ThemeConfig.Variant active = config.activeVariant(now, system);
        boolean previewHasArtwork = config.online() == null
                ? ThemeArtwork.show(themeImage, config.wearableAsset(active), 0)
                : ThemeArtwork.show(themeImage, ThemeFiles.asset(this, config.online(), OnlineTheme.Asset.watch(active)), 0, 2);
        boolean classic = config.isClassic();
        ThemeStyles.Palette previewPalette = classic ? ThemeStyles.forVariant(active) : phonePalette;
        themePreviewBackground.setColor(classic ? previewPalette.background() : surfaceColor(CONTROL, previewPalette));
        themePreviewShade.setBackground(previewHasArtwork
                ? new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xc40d1724, 0x880d1724, 0x1a0d1724})
                : null);
        themeTitle.setTextColor(previewHasArtwork ? 0xfff3f8fc : foreground(INK, previewPalette));
        themeSummary.setTextColor(previewHasArtwork ? 0xfff3f8fc : foreground(MUTED, previewPalette));
        String summary = config.wearableSummary(active);
        themeSummary.setText(summary);
        themePreview.setContentDescription("穿戴主题，" + summary);
    }

    private void updateScreen() {
        var sync = app.wearableThemeSync();
        if (!sync.text().contentEquals(wearableThemeSyncStatus.getText())) wearableThemeSyncStatus.setText(sync.text());
        wearableThemeSyncStatus.setVisibility(sync.text().isEmpty() ? View.GONE : View.VISIBLE);
        retryWearableTheme.setVisibility(sync.canRetry() ? View.VISIBLE : View.GONE);
        vehicleNameText.setText(app.vehicleName());
        vehicleNameSetting.setText(app.vehicleName());
        bandDisplayButton.setText("手环布局 · " + (app.bandDisplay().twoPage() ? "双屏" : "单屏"));
        hapticsToggle.setChecked(app.wearableHaptics());
        GalaxyWidgets.Card card = app.widgets == null ? null : app.widgets.primary();
        showWidget(card);
        String link = app.link.status();
        String compact = WearDiagnostics.compactLinkStatus(link, app.hasService());
        linkStatus.setText(compact);
        List<String> devices = app.link.connectedDevices();
        connectedDevices.setText(String.join("\n", devices));
        connectedDevices.setVisibility(devices.isEmpty() ? View.GONE : View.VISIBLE);
        connection.setText(app.hasService() ? "停止通信" : "启动通信");
        connection.setActivated(!app.hasService());
        boolean showAuthorize = app.link.canAuthorize() || app.link.isAuthorizing();
        authorize.setVisibility(showAuthorize ? View.VISIBLE : View.GONE);
        authorize.setEnabled(app.link.canAuthorize());
        authorize.setText(app.link.isAuthorizing() ? "正在等待小米运动健康授权…" : "授权小米设备通信");
        updateLogs();
        updateVoiceControls();
        if (galaxyKeyStatusObserver != null) galaxyKeyStatusObserver.run();
        controlPanel.setVisibility(card == null ? View.GONE : View.VISIBLE);
        if (card == null) {
            phoneConfirmation.setVisibility(View.GONE);
            boolean hasProvider = app.widgets != null && app.widgets.probe();
            setupStatus.setText(app.needsBrandSelection() ? "请先选择车辆品牌"
                    : hasProvider ? "授权添加后，同步卡片车况和四个车控按钮。"
                    : "请先安装并登录" + app.brand.appName + " App。");
            addWidget.setEnabled(hasProvider && pendingBind == NO_WIDGET);
            return;
        }
        updateBandControls(app.widgets.resolve());
        if (app.widgets.showsUnavailable(card)) {
            mappingStatus.setText("当前车辆不支持远程控制");
        } else if (app.brand.recognizedIconsOnly() && app.widgets.showsSetup(card)) {
            mappingStatus.setText("请在" + app.brand.appName + " App 绑定车辆并配置小组件");
        }
        preview.updateAccessibility();
    }

    private void updateVoiceControls() {
        voiceToggle.setChecked(app.voiceEnabled());
        voiceSetup.setEnabled(!app.needsBrandSelection());
        updateMiHomeVoiceStatus();
        boolean oppoAvailable = ModuleRegistry.Voice.OPPO.isInstalled(this);
        oppoTrial.setVisibility(oppoAvailable ? View.VISIBLE : View.GONE);
        oppoTrial.setEnabled(!app.needsBrandSelection());
        oppoConfirmation.setVisibility(oppoAvailable && app.oppoEnabled() && app.actions.confirmations.pendingOppoPage() != null
                ? View.VISIBLE : View.GONE);
    }

    private void updateMiHomeVoiceStatus() {
        voiceStatus.removeCallbacks(refreshVoiceTest);
        String listener = !MiHomeNotificationListener.hasAccess(this) ? "待授予通知使用权"
                : app.voiceListenerConnected() ? "监听已连接" : "监听未连接";
        StringBuilder status = new StringBuilder(app.voiceEnabled() ? "米家语音已开启" : "米家语音已关闭")
                .append(" · ").append(listener);
        if (app.needsBrandSelection()) {
            voiceStatus.setText(status);
            return;
        }
        if (app.brand == BrandConfig.ZEEKR) status.append("\n极氪目前开放 TEST");
        var attempt = app.miHomeVoiceStatus.testAttempt(app.brand);
        if (attempt != null) {
            long remaining = attempt.timeRemaining(System.currentTimeMillis());
            status.append("\n").append(attempt.entry().label)
                    .append(remaining > 0 ? " · 等待 TEST" : " · 本次测试超时");
            if (remaining > 0) voiceStatus.postDelayed(refreshVoiceTest, remaining);
        }
        SimpleDateFormat format = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault());
        var test = app.miHomeVoiceStatus.lastTest(app.brand);
        status.append("\n最近 TEST · ");
        if (test == null) {
            status.append("尚未收到");
        } else {
            status.append(format.format(new Date(test.time())));
            if (!test.detail().isEmpty()) status.append(" · 测试入口「").append(test.detail()).append("」");
        }
        var control = app.miHomeVoiceStatus.lastControl(app.brand);
        if (control != null) {
            status.append("\n最近车控 · ").append(format.format(new Date(control.time())))
                    .append(" · ").append(control.detail());
        }
        voiceStatus.setText(status);
    }

    private void updateLogs() {
        List<GarageApp.UiEvent> events = app.uiEvents();
        String signature = events.toString();
        if (signature.equals(renderedLogs)) return;
        renderedLogs = signature;
        logRows.removeAllViews();
        logScroll.scrollTo(0, 0);
        if (events.isEmpty()) {
            add(logRows, text("暂无记录", 14, MUTED, false), 8);
            return;
        }
        SimpleDateFormat time = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        for (int i = events.size() - 1; i >= 0; i--) {
            GarageApp.UiEvent event = events.get(i);
            boolean latest = i == events.size() - 1;
            int color = event.warning() ? 0xffffbd69 : latest ? MINT : INK;
            LinearLayout item = column();
            item.setPadding(dp(10), dp(9), dp(10), dp(9));
            if (latest) bindSurface(item, event.warning() ? 0xff3a3028 : PRIMARY_CONTROL, 10);
            LinearLayout heading = row();
            TextView title = text("•  " + event.title(), 14, color, latest);
            heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            TextView stamp = text(time.format(new Date(event.time())), 11, MUTED, false);
            stamp.setPadding(dp(8), 0, 0, 0);
            heading.addView(stamp);
            add(item, heading, 0);
            if (!event.detail().isEmpty()) add(item, text(event.detail(), 12, MUTED, false), 3);
            add(logRows, item, latest ? 0 : 3);
        }
    }

    private void editVehicleName() {
        EditText input = new EditText(dialogs.context());
        dialogs.styleInput(input);
        input.setSingleLine(true);
        input.setHint("最多 " + GarageApp.MAX_VEHICLE_NAME_LENGTH + " 个字符");
        input.setFilters(new InputFilter[]{(source, start, end, dest, dstart, dend) -> {
            if (start == end) return null;
            int retained = Character.codePointCount(dest, 0, dstart)
                    + Character.codePointCount(dest, dend, dest.length());
            int available = GarageApp.MAX_VEHICLE_NAME_LENGTH - retained;
            if (available <= 0) return "";
            if (Character.codePointCount(source, start, end) <= available) return null;
            return source.subSequence(start, Character.offsetByCodePoints(source, start, available));
        }});
        input.setText(app.vehicleName());
        input.setSelection(input.getText().length());
        LinearLayout container = column();
        container.setPadding(dp(24), dp(8), dp(24), dp(4));
        container.addView(input);
        dialogs.builder()
                .setTitle("自定义车辆名称")
                .setView(container)
                .setNeutralButton("恢复默认", (dialog, which) -> app.setVehicleName(""))
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, which) -> app.setVehicleName(input.getText().toString()))
                .show();
    }

    private void copyDiagnostics() {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) {
            toast("无法访问剪贴板");
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("口袋车控脱敏诊断包", app.exportDiagnostics()));
        toast("已复制脱敏诊断包");
    }

    private void exportDiagnosticsFile() {
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(new java.util.Date());
        Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, "pocket-car-control-diagnostics-" + stamp + ".txt");
        try {
            startActivityForResult(create, EXPORT_DIAGNOSTICS_REQUEST);
        } catch (ActivityNotFoundException unavailable) {
            copyDiagnostics();
            toast("当前系统不支持文件导出，已复制到剪贴板");
        }
    }

    private void openNotificationAccess() {
        try {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (ActivityNotFoundException unavailable) {
            toast("请在系统设置中搜索通知使用权");
        }
    }

    private void showOppoTrial() {
        if (app.needsBrandSelection()) return;
        BrandConfig selected = app.brand;
        boolean enabled = app.oppoEnabled();
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = column();
        content.setPadding(dp(24), dp(4), dp(24), dp(12));
        scroll.addView(content);
        String state = enabled ? "已为" + selected.name + "启用" : "当前品牌未启用";
        add(content, text(state + " · 连接测试与手机确认页", 15, INK, true), 0);
        if (enabled) {
            String dependency = !ModuleRegistry.Voice.OPPO.isInstalled(this) ? "未检测到小布指令应用"
                    : !MiHomeNotificationListener.hasAccess(this) ? "待授权通知使用权"
                    : app.voiceListenerConnected() ? "通知监听已连接" : "正在连接通知服务";
            add(content, text(dependency, 14, MUTED, false), 6);
            add(content, text("如系统支持发送固定文本通知，请把对应指令码完整填入通知字段。"
                    + "支持应用捷径的桌面也可打开确认页。", 14, MUTED, false), 6);
            if (!app.oppoTestResult().isEmpty()) add(content, text(app.oppoTestResult(), 14, INK, false), 6);
            add(content, button("通知使用权", this::openNotificationAccess), 10);
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                add(content, button("允许确认提醒", () -> {
                    if (app.oppoEnabled()) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                            VOICE_NOTIFICATIONS_REQUEST);
                }), 6);
            }
            add(content, button("复制 TEST 指令码", () -> copyOppoCommand(selected, OppoVoiceAdapter.TEST)), 6);
            add(content, button("复制确认页指令码", () -> copyOppoCommand(selected, OppoVoiceAdapter.OPEN_CONFIRMATION)), 6);
        }
        AlertDialog.Builder dialog = dialogs.builder().setTitle("小布语音试点").setView(scroll)
                .setNegativeButton("关闭", null)
                .setPositiveButton(enabled ? "停用" : "为当前品牌启用", (ignored, which) -> {
                    if (app.brand != selected) return;
                    app.setOppoEnabled(!enabled);
                    OppoVoiceShortcut.sync(this, app.oppoEnabled());
                    showOppoTrial();
                });
        if (enabled) dialog.setNeutralButton("打开确认页", (ignored, which) -> showOppoConfirmation(null));
        dialog.show();
    }

    private void copyOppoCommand(BrandConfig selected, String action) {
        if (selected != app.brand || !app.oppoEnabled()) return;
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) return;
        clipboard.setPrimaryClip(ClipData.newPlainText("小布指令码", selected.namespace + ":" + action));
        toast("已复制指令码");
    }

    private void showOppoConfirmation(String id) {
        android.app.KeyguardManager keyguard = getSystemService(android.app.KeyguardManager.class);
        if (!app.oppoEnabled() || keyguard == null || keyguard.isDeviceLocked()) return;
        ConfirmationCoordinator.OppoPage pending = app.actions.confirmations.pendingOppoPage();
        boolean requested = pending != null && (id == null || id.equals(pending.id()));
        dialogs.builder().setTitle("车控确认页")
                .setMessage(app.brand.name + " · " + (requested ? "已收到小布的确认页请求。" : "请核对当前车辆品牌。")
                        + "\n如需操作车辆，请在品牌官方 App 完成。")
                .setPositiveButton("完成核对", (dialog, which) -> {
                    if (requested) app.actions.confirmations.acknowledgeOppoPage(pending);
                }).show();
    }

    private void showVoiceSetup() {
        if (app.needsBrandSelection()) return;
        TestEntry[] entries = TestEntry.values();
        String[] choices = {"复制米家指令码", "米家手动测试", "手机按键锁屏测试", "穿戴小爱锁屏测试"};
        dialogs.builder().setTitle("米家语音配置与测试").setItems(choices, (dialog, index) -> {
            if (index == 0) showVoiceCommands();
            else showMiHomeTestGuide(entries[index - 1]);
        }).setNegativeButton("关闭", null).show();
    }

    private void showMiHomeTestGuide(TestEntry entry) {
        String steps = switch (entry) {
            case MANUAL -> "开始后切到米家，手动点一次「车控测试」场景。";
            case PHONE -> "先在手机系统设置开启按键唤醒小爱。开始后锁屏，用系统设置的按键唤起小爱，再说「执行车控测试」。";
            case WEARABLE -> "确认手环或手表已连接手机。开始后锁住手机，在穿戴设备上唤起小爱，再说「执行车控测试」。";
        };
        dialogs.builder().setTitle(entry.label + "测试")
                .setMessage("先在米家准备名为「车控测试」的手动场景，手机通知内容填入 "
                        + app.brand.namespace + ":TEST。\n\n" + steps
                        + "\n\n请在 3 分钟内仅用此次选定的入口触发，再回到这里查看时间或超时状态。TEST 只测试通知接收。")
                .setNegativeButton("返回", (dialog, which) -> showVoiceSetup())
                .setPositiveButton("开始测试", (dialog, which) -> {
                    if (!MiHomeNotificationListener.hasAccess(this)) {
                        toast("请先为口袋车控授予通知使用权");
                        openNotificationAccess();
                    } else if (!app.voiceEnabled()) {
                        toast("请先打开米家语音开关");
                    } else if (!app.miHomeReady()) {
                        toast("请等通知监听连接后再开始测试");
                    } else {
                        app.startMiHomeTest(entry);
                    }
                }).show();
    }

    private void showVoiceCommands() {
        String namespace = app.brand.namespace;
        MiHomeVoice.Command[] commands = MiHomeVoice.commands(namespace);
        String[] choices = new String[commands.length];
        String[] codes = new String[commands.length];
        for (int index = 0; index < commands.length; index++) {
            MiHomeVoice.Command command = commands[index];
            String label = "LYNKCO_V1".equals(namespace) ? switch (command) {
                case TEST -> command.label;
                case LOCK_TOGGLE -> "切换车锁（免标记，可上锁或解锁）";
                case WINDOW_TOGGLE -> "切换车窗（免标记，可开窗或关窗）";
                case TRUNK_TOGGLE -> "切换后备箱（免标记，可打开或关闭）";
                case FIND -> "寻车（无状态直达）";
                case ENGINE -> "发动机（远程启停）";
                case SUNROOF -> "天窗";
                case HEAT -> "快速升温";
                case COOL -> "快速降温";
                default -> command.label;
            } : command.label;
            codes[index] = namespace + ":" + command.name();
            choices[index] = label + "\n" + codes[index];
        }
        dialogs.builder()
                .setTitle("指令码")
                .setItems(choices, (dialog, index) -> showMiHomeSetupGuide(codes[index]))
                .setNegativeButton("返回", (dialog, which) -> showVoiceSetup())
                .show();
    }

    private void showMiHomeSetupGuide(String code) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = column();
        content.setPadding(dp(24), dp(2), dp(24), dp(12));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));

        TextView command = text(code, 16, INK, true);
        command.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        add(content, command, 0);
        String sceneName = code.endsWith(":TEST") ? "将测试场景命名为「车控测试」。"
                : "把手动控制名称设为要对小爱说的口令。";
        TextView steps = text("1. 在米家进入「智能」，点「＋」新建手动控制。\n"
                + "2. 点「添加执行动作」，选择「通知」（手机通知）。\n"
                + "3. 将指令码粘贴到通知内容。\n"
                + "4. " + sceneName + "然后保存。", 15, MUTED, false);
        steps.setLineSpacing(dp(4), 1f);
        add(content, steps, 10);
        add(content, text("米家示例 · 银河解锁", 13, MUTED, true), 14);
        add(content, miHomeSceneExample(), 6);

        dialogs.builder().setTitle("在米家添加手动控制").setView(scroll)
                .setNegativeButton("取消", (dialog, which) -> showVoiceCommands())
                .setPositiveButton("复制并打开米家", (dialog, which) -> copyVoiceCommandAndOpenMiHome(code))
                .show();
    }

    private View miHomeSceneExample() {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 2;
        Bitmap screenshot = BitmapFactory.decodeResource(getResources(), R.drawable.mihome_manual_control_example, options);
        // Frame the scene name and notification action, excluding the status bar and blank space.
        Rect source = new Rect(0, 150, screenshot.getWidth(), 725);
        View example = new View(this) {
            private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            private final Rect destination = new Rect();

            @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int width = MeasureSpec.getSize(widthMeasureSpec);
                setMeasuredDimension(width, Math.round((float) width * source.height() / source.width()));
            }

            @Override protected void onDraw(Canvas canvas) {
                destination.set(0, 0, getWidth(), getHeight());
                canvas.drawBitmap(screenshot, source, destination, paint);
            }
        };
        example.setContentDescription("米家手动控制示例，场景名为打开车门，动作是发送手机通知");
        example.setBackground(rounded(Color.WHITE, 12));
        example.setClipToOutline(true);
        return example;
    }

    private void copyVoiceCommandAndOpenMiHome(String code) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) {
            Toast.makeText(this, "无法访问剪贴板", Toast.LENGTH_SHORT).show();
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("米家指令码", code));
        Intent launch = getPackageManager().getLaunchIntentForPackage(MiHomeVoice.PACKAGE);
        if (launch == null) {
            Toast.makeText(this, "指令码已复制，请安装或启用米家", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(launch);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(this, "指令码已复制，请手动打开米家", Toast.LENGTH_SHORT).show();
        }
    }

    private void updateBandControls(Map<CarAction, BrandAdapter.Control> controls) {
        boolean armed = app.isArmed();
        boolean hasReady = controls.values().stream().anyMatch(BrandAdapter.Control::ready);
        mappingStatus.setText(app.brand == BrandConfig.LYNKCO
                ? "已同步 " + controls.size() + " 个功能"
                : "功能已同步 · " + controls.size() + "/" + app.brand.slots.size());
        List<String> recognized = new ArrayList<>();
        if (app.brand == BrandConfig.LYNKCO) {
            for (BrandAdapter.Control control : controls.values()) {
                if (control.target() == null) continue;
                LynkWidgetIcons.Kind icon = control.target().lynkIcon();
                if (icon != null && !recognized.contains(icon.label())) recognized.add(icon.label());
            }
        }
        lynkIconStatus.setVisibility(recognized.isEmpty() ? View.GONE : View.VISIBLE);
        if (!recognized.isEmpty()) lynkIconStatus.setText("自动识别 · " + String.join("、", recognized));
        String setupHint = app.brand.recognizedIconsOnly() ? "请刷新车况或在" + app.brand.appName + " App 核对小组件按钮"
                : "请先刷新车况或点按上方预览卡片补标按钮";
        String armedHint = app.brand == BrandConfig.ZEEKR ? "车控已授权 · 可用穿戴端控车"
                : "车控已授权 · 可用米家语音或穿戴端控车";
        controlStatus.setText(armed ? armedHint
                : hasReady ? "车控未授权 · 点击下方允许后即可控车" : setupHint);
        liveControl.setText(armed ? "关闭车控" : "允许车控");
        liveControl.setActivated(!armed);
        liveControl.setEnabled(armed || hasReady);
        confirmationSettings.setEnabled(controls.values().stream().anyMatch(control -> control.target() != null));
        voiceConfirmation.setVisibility(app.actions.confirmations.pendingMiHome() != null ? View.VISIBLE : View.GONE);
        phoneConfirmation.setVisibility(app.actions.phoneConfirmationCard() != null ? View.VISIBLE : View.GONE);
    }

    private void showControlConfirmationSettings() {
        List<Map.Entry<CarAction, BrandAdapter.Control>> controls = new ArrayList<>(app.widgets.resolve().entrySet());
        controls.removeIf(entry -> entry.getValue().target() == null);
        if (controls.isEmpty()) return;
        boolean hasVoice = controls.stream().anyMatch(entry -> app.actions.hasVoiceCommand(entry.getKey(), entry.getValue().target()));
        int switchWidth = dp(70);
        ScrollView scroll = new ScrollView(this);
        LinearLayout fields = column();
        fields.setPadding(dp(20), 0, dp(20), dp(10));
        scroll.addView(fields, new ScrollView.LayoutParams(-1, -2));
        LinearLayout heading = row();
        heading.addView(text("动作", 13, MUTED, true), new LinearLayout.LayoutParams(0, -2, 1));
        addConfirmationColumn(heading, "穿戴确认", switchWidth);
        if (hasVoice) addConfirmationColumn(heading, "米家确认", switchWidth);
        add(fields, heading, 0);

        List<ConfirmationDraft> drafts = new ArrayList<>();
        for (var entry : controls) {
            CarAction action = entry.getKey();
            BrandAdapter.Target target = entry.getValue().target();
            String label = confirmationLabel(action, target);
            ConfirmationCoordinator.Settings initial = app.actions.confirmations.confirmationSettings(action, target);
            LinearLayout line = row();
            line.addView(text(label, 15, INK, false), new LinearLayout.LayoutParams(0, -2, 1));
            Switch wearable = addConfirmationSwitch(line, label + "穿戴确认", initial.wearable(), switchWidth);
            Switch voice = null;
            if (app.actions.hasVoiceCommand(action, target)) {
                voice = addConfirmationSwitch(line, label + "米家确认", initial.voice(), switchWidth);
            } else if (hasVoice) {
                TextView unavailable = text("—", 13, MUTED, false);
                unavailable.setGravity(Gravity.CENTER);
                unavailable.setContentDescription(label + "不支持米家语音");
                line.addView(unavailable, new LinearLayout.LayoutParams(switchWidth, dp(48)));
            }
            drafts.add(new ConfirmationDraft(action, target, initial, wearable, voice));
            add(fields, line, 0);
        }
        if (hasVoice) add(fields, text("关闭对应动作的米家确认，即可设为语音直控。开启后可在手机通知或车控授权中确认，30 秒内有效。",
                13, MUTED, false), 4);
        dialogs.builder().setTitle("二次确认").setView(scroll).setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, which) -> saveConfirmationSettings(drafts)).show();
    }

    private String confirmationLabel(CarAction action, BrandAdapter.Target target) {
        if (app.brand != BrandConfig.LYNKCO) return action.label;
        if (target.isLynkLock()) return "车锁";
        if (target.isLynkWindow()) return "车窗";
        String label = target.lynkShortLabel();
        return label.isEmpty() ? action.label : label;
    }

    private void addConfirmationColumn(LinearLayout row, String label, int width) {
        TextView heading = text(label, 13, MUTED, true);
        heading.setGravity(Gravity.CENTER);
        heading.setAccessibilityHeading(true);
        row.addView(heading, new LinearLayout.LayoutParams(width, -2));
    }

    private Switch addConfirmationSwitch(LinearLayout row, String label, boolean checked, int width) {
        Switch toggle = styledSwitch(label);
        toggle.setChecked(checked);
        toggle.setMinWidth(dp(48));
        FrameLayout cell = new FrameLayout(this);
        cell.addView(toggle, new FrameLayout.LayoutParams(-2, -1, Gravity.CENTER));
        row.addView(cell, new LinearLayout.LayoutParams(width, dp(48)));
        return toggle;
    }

    private record ConfirmationDraft(CarAction action, BrandAdapter.Target target,
                                     ConfirmationCoordinator.Settings initial, Switch wearable, Switch voice) {}

    private void saveConfirmationSettings(List<ConfirmationDraft> drafts) {
        List<ConfirmationCoordinator.Change> changes = new ArrayList<>();
        boolean enabledVoice = false;
        for (ConfirmationDraft draft : drafts) {
            boolean voice = draft.voice() == null ? draft.initial().voice() : draft.voice().isChecked();
            var settings = new ConfirmationCoordinator.Settings(draft.wearable().isChecked(), voice);
            if (settings.equals(draft.initial())) continue;
            changes.add(new ConfirmationCoordinator.Change(draft.action(), draft.target(), settings));
            enabledVoice |= voice && !draft.initial().voice();
        }
        if (app.actions.confirmations.saveConfirmationSettings(changes) && enabledVoice && Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, VOICE_NOTIFICATIONS_REQUEST);
        }
    }

    private void handleConfirmationIntent(Intent intent) {
        if (intent == null) return;
        if (SHOW_CONFIRMATION.equals(intent.getAction())) {
            intent.setAction(null);
            showOfficialConfirmation();
        } else if (SHOW_VOICE_CONFIRMATION.equals(intent.getAction())) {
            intent.setAction(null);
            if (intent.getData() != null) showVoiceConfirmation(intent.getData().getSchemeSpecificPart());
        }
    }

    private void showVoiceConfirmation(String id) {
        ConfirmationCoordinator.VoiceConfirmation pending = app.actions.confirmations.pendingMiHome();
        if (pending == null || (id != null && !id.equals(pending.id()))) {
            Toast.makeText(this, "米家语音确认已失效", Toast.LENGTH_SHORT).show();
            return;
        }
        if (voiceConfirmationDialog != null) voiceConfirmationDialog.dismiss();
        voiceConfirmationDialog = dialogs.builder().setTitle("确认米家语音操作")
                .setMessage(app.brand.name + " · " + pending.title())
                .setNegativeButton("取消指令", (dialog, which) -> app.actions.respondToVoiceConfirmation(pending, false))
                .setPositiveButton("确认执行", (dialog, which) -> app.actions.respondToVoiceConfirmation(pending, true))
                .show();
    }

    private void showOfficialConfirmation() {
        if (officialDialog != null && officialDialog.isShowing()) return;
        GalaxyWidgets.Card card = app.actions.phoneConfirmationCard();
        WidgetTree.OfficialConfirmation prompt = card == null ? null : app.widgets.officialConfirmation(card);
        if (prompt == null) {
            toast("请打开" + app.brand.appName + "查看当前操作");
            return;
        }
        long revision = app.widgets.revision(card);
        officialDialog = dialogs.builder()
                .setTitle(prompt.title())
                .setMessage("由银河官方小组件请求确认。".replace("银河", app.brand.name))
                .setNeutralButton("返回", null)
                .setNegativeButton("取消", (dialog, which) -> app.actions.respondOnPhone(card, prompt, revision, false))
                .setPositiveButton("确认", (dialog, which) -> app.actions.respondOnPhone(card, prompt, revision, true))
                .show();
    }

    private void showBatteryGuide() {
        dialogs.builder()
                .setTitle("省电策略设置")
                .setMessage("在「口袋车控」的应用信息中，打开「电池用量」或「省电策略」，选择「无限制」。"
                        + "如果系统提供的是「允许后台活动」，请开启它。"
                        + "\n\n小米手机也可从「省电与电池 → 应用智能省电」为口袋车控选择「无限制」。"
                        + "\n\n使用 Android 电池优化列表时，选中口袋车控并设为「不优化」。")
                .setNegativeButton("返回", null)
                .setNeutralButton("电池优化列表", (dialog, which) -> openBatteryOptimizationSettings())
                .setPositiveButton("打开应用信息", (dialog, which) -> openApplicationSettings())
                .show();
    }

    private void showLockGuide() {
        if (app.hideFromRecents()) {
            dialogs.builder().setTitle("应用锁定引导")
                    .setMessage("请先关闭「从最近任务中隐藏」，再打开最近任务并锁定口袋车控的卡片。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        dialogs.builder()
                .setTitle("应用锁定引导")
                .setMessage("打开最近任务，找到「口袋车控」。长按卡片或打开卡片菜单，选择「锁定」或锁形图标。"
                        + "\n\n部分小米手机可在「手机管家 → 设置 → 优化加速 → 锁定任务」中开启。"
                        + "锁定后，一键清理时会保留这个任务。入口随手机系统而异。")
                .setPositiveButton("知道了", null)
                .show();
    }

    private void openBatteryOptimizationSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (ActivityNotFoundException unavailable) {
            openApplicationSettings();
        }
    }

    private void openApplicationSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
        } catch (ActivityNotFoundException unavailable) {
            toast("请在系统设置中搜索口袋车控");
        }
    }

    private enum GalaxyKeyStep {
        CARD("待添加卡片", "添加官方卡片"),
        AUTHORIZATION("待授权", "允许车控"),
        KEY("待绑定", "绑定蓝牙钥匙"),
        READY("未监测", "启用监测"),
        MONITORING("监测中", "停止监测"),
        INACTIVE("当前品牌未使用蓝牙钥匙", ""),
        UNSUPPORTED("系统版本过低", "");

        final String title;
        final String action;

        GalaxyKeyStep(String title, String action) {
            this.title = title;
            this.action = action;
        }
    }

    private GalaxyKeyStep galaxyKeyStep(GalaxyProximity proximity) {
        if (app.loadedCarKey() != proximity) return GalaxyKeyStep.INACTIVE;
        if (!GalaxyProximity.supported()) return GalaxyKeyStep.UNSUPPORTED;
        if (proximity.running()) return GalaxyKeyStep.MONITORING;
        if (app.widgets.primary() == null) return GalaxyKeyStep.CARD;
        if (!app.isArmed()) return GalaxyKeyStep.AUTHORIZATION;
        return proximity.matchesAuthorizedCard(proximity.binding()) ? GalaxyKeyStep.READY : GalaxyKeyStep.KEY;
    }

    private void runGalaxyKeyAction(GalaxyProximity proximity) {
        if (!resumed || app.loadedCarKey() != proximity) return;
        switch (galaxyKeyStep(proximity)) {
            case CARD -> {
                if (pendingBind != NO_WIDGET) return;
                if (app.widgets.probe()) bindWidget();
                else openGalaxyApp();
            }
            case AUTHORIZATION -> toggleControl();
            case KEY -> chooseGalaxyProximityKey(proximity);
            case READY -> startGalaxyMonitoring(proximity);
            case MONITORING -> confirmStopGalaxyMonitoring(proximity);
            case INACTIVE, UNSUPPORTED -> { }
        }
    }

    private void startGalaxyMonitoring(GalaxyProximity proximity) {
        if (!resumed || galaxyKeyStep(proximity) != GalaxyKeyStep.READY || !proximity.hasEnabledAction()) return;
        if (hasGalaxyProximityPermissions(() -> startGalaxyMonitoring(proximity))) {
            Toast.makeText(this, proximity.start(this), Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmStopGalaxyMonitoring(GalaxyProximity proximity) {
        long session = proximity.sessionId();
        dialogs.builder().setTitle("停止监测？")
                .setMessage("靠近自动解锁和离开自动上锁会暂停。钥匙档案和设置会保留，可随时点「启用监测」。")
                .setNegativeButton("取消", null)
                .setPositiveButton("停止监测", (dialog, which) -> {
                    if (resumed && app.loadedCarKey() == proximity && proximity.current(session)) {
                        proximity.stop();
                    }
                }).show();
    }

    private LinearLayout buildGalaxyKeyPanel() {
        LinearLayout card = panel();
        GalaxyProximity proximity = app.openCarKey();
        if (proximity == null) {
            card.setVisibility(View.GONE);
            return card;
        }
        LinearLayout header = row();
        header.addView(text("蓝牙钥匙", 18, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        TextView state = text("", 12, MUTED, true);
        state.setGravity(Gravity.CENTER);
        state.setPadding(dp(9), dp(4), dp(9), dp(4));
        themeStyles.bind(state, (view, palette) -> {
            GradientDrawable badge = rounded(surfaceColor(CONTROL, palette), 12);
            badge.setColor(new ColorStateList(BUTTON_STATES, new int[]{
                    surfaceColor(CONTROL, palette), surfaceColor(PRIMARY_CONTROL, palette), surfaceColor(CONTROL, palette)}));
            view.setBackground(badge);
            ((TextView) view).setTextColor(new ColorStateList(BUTTON_STATES, new int[]{
                    foreground(MUTED, palette), foreground(MINT, palette), foreground(MUTED, palette)}));
        });
        LinearLayout.LayoutParams stateBounds = new LinearLayout.LayoutParams(-2, -2);
        stateBounds.setMarginStart(dp(8));
        header.addView(state, stateBounds);
        add(card, header, 0);

        TextView keyIdentity = text("", 13, MUTED, false);
        keyIdentity.setMaxLines(2);
        keyIdentity.setEllipsize(TextUtils.TruncateAt.END);
        add(card, keyIdentity, 6);
        TextView status = text("", 14, MUTED, false);
        status.setLineSpacing(dp(4), 1f);
        add(card, status, 6);

        LinearLayout switches = column();
        switches.setPadding(dp(12), dp(2), dp(12), dp(2));
        bindSurface(switches, CONTROL, 14);
        Switch unlock = addProximitySwitch(switches, "靠近自动解锁", proximity, ControlDirection.UNLOCK);
        View divider = new View(this);
        themeStyles.bind(divider, (view, palette) -> view.setBackgroundColor(
                palette == null ? 0x254fd0b7 : (palette.border() & 0x00ffffff) | 0x65000000));
        switches.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
        Switch lock = addProximitySwitch(switches, "离开自动上锁", proximity, ControlDirection.LOCK);
        add(card, switches, 12);

        Button next = button("", () -> runGalaxyKeyAction(proximity));
        add(card, next, 10);
        LinearLayout tools = row();
        Button profiles = button("解锁方案", () -> showUnlockProfiles(proximity), true);
        Button settings = button("钥匙设置", () -> showGalaxyKeySettings(proximity), true);
        Button diagnostics = button("监测详情", () -> showGalaxyKeyDetails(proximity), true);
        tools.addView(profiles, new LinearLayout.LayoutParams(0, -2, 1));
        tools.addView(settings, new LinearLayout.LayoutParams(0, -2, 1));
        tools.addView(diagnostics, new LinearLayout.LayoutParams(0, -2, 1));
        add(card, tools, 4);

        galaxyKeyStatusObserver = () -> {
            GalaxyKeyStep step = galaxyKeyStep(proximity);
            boolean bound = step == GalaxyKeyStep.READY || step == GalaxyKeyStep.MONITORING;
            boolean missingOfficialApp = step == GalaxyKeyStep.CARD && !app.widgets.probe();
            String detail = switch (step) {
                case CARD -> missingOfficialApp ? "安装并登录银河 App 后可添加小组件。" : "先添加银河官方中号小组件。";
                case AUTHORIZATION -> "核对卡片车辆后授权。";
                case KEY -> "检测已连接的钥匙，确认同车后绑定。";
                case READY -> !proximity.hasEnabledAction() ? "开启要使用的自动动作后即可启用监测。"
                        : "监测已暂停".equals(proximity.status()) ? "" : proximity.status();
                case MONITORING -> proximity.status();
                case INACTIVE -> "";
                case UNSUPPORTED -> "自动监测需要 Android 12 或更新版本。";
            };
            card.setVisibility(showsHomeFeature(HomeFeature.BLUETOOTH_KEY) && step != GalaxyKeyStep.INACTIVE
                    ? View.VISIBLE : View.GONE);
            state.setActivated(step == GalaxyKeyStep.MONITORING);
            updateGalaxyText(state, step.title);
            keyIdentity.setVisibility(bound ? View.VISIBLE : View.GONE);
            if (bound) updateGalaxyText(keyIdentity, proximity.savedKeyLabel());
            updateGalaxyText(status, detail);
            status.setVisibility(detail.isEmpty() ? View.GONE : View.VISIBLE);
            updateGalaxyText(next, missingOfficialApp ? "打开银河 App" : step.action);
            next.setActivated(step != GalaxyKeyStep.MONITORING);
            boolean showAction = missingOfficialApp || step == GalaxyKeyStep.KEY || bound;
            next.setVisibility(showAction ? View.VISIBLE : View.GONE);
            next.setEnabled((step != GalaxyKeyStep.READY || proximity.hasEnabledAction())
                    && (step != GalaxyKeyStep.CARD || pendingBind == NO_WIDGET));
            tools.setVisibility(step.action.isEmpty() ? View.GONE : View.VISIBLE);
            switches.setVisibility(bound ? View.VISIBLE : View.GONE);
            profiles.setVisibility(bound ? View.VISIBLE : View.GONE);
            diagnostics.setVisibility(step == GalaxyKeyStep.MONITORING ? View.VISIBLE : View.GONE);
            if (galaxyKeyDetails != null) updateGalaxyText(galaxyKeyDetails, galaxyKeyDetailText(proximity));
            unlock.setChecked(proximity.enabled(ControlDirection.UNLOCK));
            lock.setChecked(proximity.enabled(ControlDirection.LOCK));
        };
        return card;
    }

    private static void updateGalaxyText(TextView view, String next) {
        if (!TextUtils.equals(view.getText(), next)) view.setText(next);
    }

    private void showGalaxyKeySettings(GalaxyProximity proximity) {
        if (app.loadedCarKey() != proximity) return;
        GalaxyKeyStep step = galaxyKeyStep(proximity);
        record Option(String title, Runnable action) {}
        List<Option> options = new ArrayList<>();
        if (step != GalaxyKeyStep.READY && step != GalaxyKeyStep.MONITORING) {
            options.add(new Option("解锁方案", () -> showUnlockProfiles(proximity)));
        }
        String route = proximity.prefersNotification() ? "优先官方通知" : "官方小组件";
        options.add(new Option("车控方式 · " + route, () -> showGalaxyControlRoute(proximity)));
        if (step == GalaxyKeyStep.READY) {
            options.add(new Option("重新绑定蓝牙钥匙", () -> chooseGalaxyProximityKey(proximity)));
        }
        String[] titles = options.stream().map(Option::title).toArray(String[]::new);
        dialogs.builder().setTitle("钥匙设置").setItems(titles, (dialog, index) -> options.get(index).action().run())
                .setNegativeButton("关闭", null).show();
    }

    private static String galaxyKeyDetailText(GalaxyProximity proximity) {
        String details = proximity.monitoringDetails();
        if (details.isEmpty()) return proximity.status();
        return proximity.status() + "\n\n" + details;
    }

    private void showGalaxyKeyDetails(GalaxyProximity proximity) {
        if (app.loadedCarKey() != proximity || !proximity.running()) return;
        AlertDialog detail = dialogs.builder().setTitle("监测详情").setMessage(galaxyKeyDetailText(proximity))
                .setPositiveButton("关闭", null).show();
        galaxyKeyDetails = detail.findViewById(android.R.id.message);
        detail.setOnDismissListener(dialog -> galaxyKeyDetails = null);
    }

    private void showGalaxyControlRoute(GalaxyProximity proximity) {
        if (app.loadedCarKey() != proximity) return;
        dialogs.builder().setTitle("银河自动车锁方式")
                .setSingleChoiceItems(new String[]{"官方小组件", "优先官方通知"}, proximity.prefersNotification() ? 1 : 0,
                        (dialog, index) -> {
                            dialog.dismiss();
                            if (app.loadedCarKey() != proximity) return;
                            proximity.setPrefersNotification(index == 1);
                            if (index == 1 && !MiHomeNotificationListener.hasAccess(this)) {
                                dialogs.builder().setTitle("需要通知使用权")
                                        .setMessage("授权后优先使用当前同车的官方钥匙通知和明确方向按钮。通知按钮不可用时，使用小组件核对锁态。")
                                        .setNegativeButton("稍后", null)
                                        .setPositiveButton("打开设置", (ignored, which) -> openNotificationAccess()).show();
                            }
                        }).setNegativeButton("取消", null).show();
    }

    private void showUnlockProfiles(GalaxyProximity proximity) {
        if (app.loadedCarKey() != proximity) return;
        unlockProfileDialogs = new GalaxyUnlockProfileDialogs(this, dialogs, proximity.unlockProfiles(), app::changed);
        unlockProfileDialogs.show();
    }

    private Switch addProximitySwitch(LinearLayout content, String label, GalaxyProximity proximity, ControlDirection direction) {
        LinearLayout line = row();
        line.addView(text(label, 15, INK, false), new LinearLayout.LayoutParams(0, -2, 1));
        Switch toggle = styledSwitch(label);
        toggle.setOnCheckedChangeListener((button, checked) -> {
            if (app.loadedCarKey() == proximity) proximity.setEnabled(direction, checked);
        });
        line.addView(toggle, new LinearLayout.LayoutParams(-2, dp(48)));
        add(content, line, 0);
        return toggle;
    }

    private boolean hasGalaxyProximityPermissions(Runnable continueAction) {
        String[] missing = GalaxyKeyScan.missingPermissions(this);
        if (missing.length == 0) return true;
        afterGalaxyPermissions = continueAction;
        galaxyPermissionsGranted = false;
        requestPermissions(missing, GALAXY_PROXIMITY_REQUEST);
        return false;
    }

    private void continueGalaxyPermissionAction() {
        if (!resumed || !galaxyPermissionsGranted || afterGalaxyPermissions == null) return;
        Runnable action = afterGalaxyPermissions;
        afterGalaxyPermissions = null;
        galaxyPermissionsGranted = false;
        action.run();
    }

    private record GalaxyKeyBindingReview(GalaxyProximity proximity, GalaxyProximity.Binding previousBinding,
                                          int cardId, String signature) {}

    private record GalaxyKeyBindingReturn(GalaxyKeyBindingReview review, long expiresAt) {}

    private void chooseGalaxyProximityKey(GalaxyProximity proximity) {
        if (!resumed || !galaxyKeyPanel.isShown() || app.loadedCarKey() != proximity) return;
        pendingGalaxyKeyReturn = null;
        if (!app.isArmed()) {
            Toast.makeText(this, "请先核对银河官方卡片并开启允许车控", Toast.LENGTH_LONG).show();
            return;
        }
        int cardId = app.widgets.primary().id;
        String signature = app.widgets.galaxyKeyCardSignature();
        if (signature.isEmpty()) {
            Toast.makeText(this, "请刷新能显示车辆图的银河官方卡片", Toast.LENGTH_LONG).show();
            return;
        }
        checkGalaxyKeyBinding(new GalaxyKeyBindingReview(proximity, proximity.binding(), cardId, signature));
    }

    private boolean isCurrentGalaxyKeyReview(GalaxyKeyBindingReview review) {
        return resumed && galaxyKeyPanel.isShown() && app.loadedCarKey() == review.proximity()
                && review.proximity().binding() == review.previousBinding() && app.isArmed()
                && app.widgets.primary().id == review.cardId()
                && app.widgets.galaxyKeyCardSignature().equals(review.signature());
    }

    private void checkGalaxyKeyBinding(GalaxyKeyBindingReview review) {
        if (!isCurrentGalaxyKeyReview(review)) {
            if (resumed && galaxyKeyPanel.isShown()) toast("车辆卡片或授权已变化，请重新核对绑定");
            return;
        }
        if (!hasGalaxyProximityPermissions(() -> checkGalaxyKeyBinding(review))) return;
        GalaxyProximity.KeyCandidate candidate = review.proximity().findKeyCandidate();
        if (candidate.peer() != null) {
            confirmGalaxyKeyBinding(review, candidate.peer());
            return;
        }
        AlertDialog.Builder help = dialogs.builder().setTitle("暂无法绑定钥匙")
                .setMessage(candidate.state().detail)
                .setNegativeButton("返回", null)
                .setPositiveButton("重新检测", (dialog, which) -> checkGalaxyKeyBinding(review));
        if (candidate.state().canOpenGalaxy()) {
            help.setNeutralButton("打开银河 App", (dialog, which) -> {
                if (isCurrentGalaxyKeyReview(review) && openGalaxyApp()) {
                    pendingGalaxyKeyReturn = new GalaxyKeyBindingReturn(review,
                            SystemClock.elapsedRealtime() + GALAXY_KEY_RETURN_TIMEOUT_MS);
                }
            });
        }
        help.show();
    }

    private void confirmGalaxyKeyBinding(GalaxyKeyBindingReview review, GalaxyKeyPeer key) {
        dialogs.builder().setTitle("确认是同一辆车")
                .setMessage("请确认「" + key.label() + "」对应当前银河小组件里的车辆。"
                        + "无法确认设备归属时请取消。试测期间请保持当前账号下的单车配置。"
                        + (review.previousBinding() != null ? "重新绑定后需要重新开启自动动作。" : ""))
                .setNegativeButton("取消", null).setPositiveButton("确认绑定", (dialog, which) -> {
                    if (isCurrentGalaxyKeyReview(review)) {
                        Toast.makeText(this, review.proximity().bind(key.address(), review.cardId(), review.signature()),
                                Toast.LENGTH_LONG).show();
                    } else {
                        toast("车辆卡片或授权已变化，请重新核对绑定");
                    }
                }).show();
    }

    private void resumeGalaxyKeyBinding() {
        GalaxyKeyBindingReturn request = pendingGalaxyKeyReturn;
        if (request == null) return;
        galaxyKeyPanel.postDelayed(() -> {
            if (!resumed || pendingGalaxyKeyReturn != request) return;
            pendingGalaxyKeyReturn = null;
            if (SystemClock.elapsedRealtime() <= request.expiresAt() && isCurrentGalaxyKeyReview(request.review())) {
                checkGalaxyKeyBinding(request.review());
            }
        }, GALAXY_KEY_RECHECK_DELAY_MS);
    }

    private boolean openGalaxyApp() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(BrandConfig.GALAXY.packageName);
        if (launch != null) {
            try {
                startActivity(launch);
                return true;
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                // Show the same guidance if the app was changed after the lookup.
            }
        }
        Toast.makeText(this, "请在手机打开银河官方 App", Toast.LENGTH_SHORT).show();
        return false;
    }

    private void toggleService() {
        if (app.hasService()) {
            app.setWearServiceEnabled(false);
            stopService(new Intent(this, BandService.class));
            return;
        }
        if (!app.hasWearMode() && !app.wearServiceEnabled()) {
            chooseWearMode(true);
        } else {
            requestWearCommunication();
        }
    }

    private void chooseWearMode(boolean start) {
        ModuleSettings.WearMode[] modes = ModuleSettings.WearMode.values();
        String[] labels = java.util.Arrays.stream(modes).map(mode -> mode.label).toArray(String[]::new);
        int selected = app.hasWearMode() || app.wearServiceEnabled() ? app.wearMode().ordinal() : -1;
        dialogs.builder().setTitle("穿戴通信方式").setSingleChoiceItems(labels, selected, (dialog, index) -> {
            dialog.dismiss();
            app.setWearMode(modes[index]);
            updateSettingsSummary();
            if (start) requestWearCommunication();
        }).setNegativeButton("取消", null).show();
    }

    private void requestWearCommunication() {
        List<String> permissions = new ArrayList<>();
        if (!canConnectBluetooth()) {
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !getPreferences(MODE_PRIVATE).getBoolean("askedNotifications", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("askedNotifications", true).apply();
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (permissions.isEmpty()) startBandService();
        else requestPermissions(permissions.toArray(new String[0]), BLUETOOTH_REQUEST);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == GalaxyUnlockProfileDialogs.LOCATION_REQUEST) {
            if (unlockProfileDialogs != null) unlockProfileDialogs.locationPermissionResult();
            return;
        }
        if (request == GALAXY_PROXIMITY_REQUEST) {
            galaxyPermissionsGranted = GalaxyKeyScan.missingPermissions(this).length == 0;
            if (galaxyPermissionsGranted) continueGalaxyPermissionAction();
            else {
                afterGalaxyPermissions = null;
                String notice = Build.VERSION.SDK_INT >= 31 ? "请在系统设置中授予附近设备权限"
                        : "请在系统设置中授予蓝牙检测所需的位置权限";
                Toast.makeText(this, notice, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (request != BLUETOOTH_REQUEST) return;
        if (!canConnectBluetooth()) {
            toast("请在系统设置里允许连接附近设备");
            return;
        }
        startBandService();
    }

    private boolean canConnectBluetooth() {
        return Build.VERSION.SDK_INT < 31
                || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private void startBandService() {
        try {
            startForegroundService(new Intent(this, BandService.class));
        } catch (RuntimeException unavailable) {
            toast("系统未能启动手环通信");
        }
    }

    private void toggleControl() {
        if (app.isArmed()) {
            app.disarm();
            return;
        }
        dialogs.builder()
                .setTitle("允许车控")
                .setMessage("请确认当前卡片选中目标车辆，且映射按钮与" + app.brand.name + "小组件配置一致。穿戴和米家语音会按各动作的二次确认选项触发对应的官方按钮。"
                        + (app.brand == BrandConfig.LYNKCO ? "领克语音无需穿戴设备。切换车锁、车窗或后备箱会点击对应的官方按钮，由车主判断当前状态。与本次动作匹配的官方弹窗可由伴侣提交。" : "")
                        + "\n\n安全与免责提示：本工具为独立开源项目，与吉利汽车及小米无官方关联。远程控车存在通信与刷新延迟，车辆实际状态以" + app.brand.appName + " App 为准；"
                        + "请谨慎设置米家触发口令；如搭配穿戴设备使用，请开启锁屏密码，离车或非本人佩戴时及时关闭车控授权。")
                .setNegativeButton("取消", null)
                .setPositiveButton("已知晓并允许", (dialog, which) -> app.arm())
                .show();
    }

    private void bindWidget() {
        try {
            app.disarm();
            pendingBind = app.widgets.allocate(this);
            updateScreen();
        } catch (RuntimeException unavailable) {
            toast("当前系统未能打开小组件授权页面");
        }
    }

    @Override protected void onActivityResult(int request, int resultCode, Intent data) {
        super.onActivityResult(request, resultCode, data);
        if (request == GalaxyWidgets.BIND_REQUEST && pendingBind != NO_WIDGET) {
            int id = pendingBind;
            pendingBind = NO_WIDGET;
            if (resultCode == RESULT_OK) {
                if (!app.widgets.finishBind(id)) toast("小组件绑定未完成");
            } else {
                app.widgets.cancelBind(id);
            }
            updateScreen();
        } else if (request == EXPORT_DIAGNOSTICS_REQUEST && resultCode == RESULT_OK && data != null && data.getData() != null) {
            try (java.io.OutputStream out = getContentResolver().openOutputStream(data.getData())) {
                if (out == null) throw new java.io.IOException("Output stream unavailable");
                out.write(app.exportDiagnostics().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                toast("已导出脱敏诊断包");
            } catch (java.io.IOException failed) {
                toast("导出失败：" + failed.getMessage());
            }
        }
    }

    private void showWidget(GalaxyWidgets.Card card) {
        widgetContainer.setVisibility(card == null ? View.GONE : View.VISIBLE);
        lynkSample.setVisibility(card != null && app.brand == BrandConfig.LYNKCO ? View.VISIBLE : View.GONE);
        setupPanel.setVisibility(card == null ? View.VISIBLE : View.GONE);
        if (card == (preview == null ? null : preview.card)) return;
        widgetContainer.removeAllViews();
        preview = null;
        if (card == null) return;
        if (card.view.getParent() instanceof ViewGroup parent) parent.removeView(card.view);
        preview = new WidgetPreview(card);
        widgetContainer.addView(preview, new FrameLayout.LayoutParams(-1, -1));
    }

    private void showLynkSample() {
        if (preview == null || app.brand != BrandConfig.LYNKCO) return;
        try {
            var report = app.lynkSample(preview.card);
            if (report == null) return;
            String text = report.toString(2);
            dialogs.builder().setTitle("领克卡片采样").setMessage(text)
                    .setNegativeButton("关闭", null)
                    .setPositiveButton("复制记录", (dialog, which) -> {
                        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                        if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("领克卡片采样", text));
                    }).show();
        } catch (org.json.JSONException invalid) {
            toast("暂时无法生成领克卡片采样");
        }
    }

    private void configure(GalaxyWidgets.Card card) {
        if (app.brand == BrandConfig.LYNKCO) {
            Intent launch = getPackageManager().getLaunchIntentForPackage(app.brand.packageName);
            if (launch != null) startActivity(launch);
            else toast("请安装中国版领克 App");
            return;
        }
        app.disarm();
        try {
            if (app.widgets.configure(this, card)) return;
        } catch (RuntimeException unavailable) {
            android.util.Log.w("GarageActivity", "Widget configuration did not open");
        }
        dialogs.builder().setTitle("在" + app.brand.appName + "里配置")
                .setMessage("打开官方 App 配置小组件，选择车辆和需要的按钮，保存后返回这里查看卡片。")
                .setNegativeButton("取消", null)
                .setPositiveButton("打开" + app.brand.appName, (dialog, which) -> {
                    Intent launch = getPackageManager().getLaunchIntentForPackage(app.brand.packageName);
                    if (launch != null) {
                        app.widgets.recheckAfterConfiguration();
                        startActivity(launch);
                    }
                }).show();
    }

    private void labelButton(GalaxyWidgets.Card card, WidgetTree.Button target) {
        if (app.brand == BrandConfig.LYNKCO && target.role().isEmpty()) {
            String[] choices = java.util.stream.Stream.concat(LynkMark.CATEGORIES.stream(), java.util.stream.Stream.of("清除标记")).toArray(String[]::new);
            String detected = target.lynkIcon() == null ? "" : "自动识别：" + target.lynkIcon().label() + "\n";
            dialogs.builder().setTitle(detected + "车主明确标记：" + target.slot() + "\n描述：" + target.label() + "\n签名：" + target.fingerprint())
                    .setItems(choices, (dialog, index) -> {
                        if (index == LynkMark.CATEGORIES.size()) { saveBinding(card, target, "", ""); return; }
                        String category = choices[index];
                        if ("寻车".equals(category) || "充电口".equals(category)) {
                            saveBinding(card, target, LynkWidgets.binding(target).action(), category + ":");
                            return;
                        }
                        String[] directions = category.equals("锁") ? new String[]{"当前已解锁 → 上锁", "当前已上锁 → 解锁", "未知"}
                                : new String[]{"当前关闭 → 打开（须已验证点按）", "当前开启 → 关闭（须已验证点按）", "未知"};
                        dialogs.builder().setTitle("核对卡片当前状态及真机点按方向")
                                .setItems(directions, (d, i) -> saveBinding(card, target, LynkWidgets.binding(target).action(),
                                        category + ":" + (i == 2 ? "" : category.equals("锁") ? (i == 0 ? "lock" : "unlock") : (i == 0 ? "open" : "close"))))
                                .setNegativeButton("取消", null).show();
                    }).setNegativeButton("取消", null).show();
            return;
        }
        if (target.role().equals(app.brand.settings)) {
            configure(card);
            return;
        }
        if (target.role().equals(app.brand.refresh)) {
            app.refreshOnPhone();
            return;
        }
        if (target.match() != null) {
            dialogs.builder().setTitle(buttonLabel(card, target))
                    .setMessage("修改功能请到这张卡片的银河官方配置页面。".replace("银河", app.brand.name))
                    .setPositiveButton("知道了", null).show();
            return;
        }
        if (app.brand.recognizedIconsOnly()) {
            toast("此按钮尚未识别，请在" + app.brand.appName + " App 核对");
            return;
        }
        CarAction[] actions = Arrays.stream(CarAction.values()).filter(action -> !action.id.startsWith("lynk_")).toArray(CarAction[]::new);
        String[] choices = Arrays.copyOf(Arrays.stream(actions).map(action -> action.label).toArray(String[]::new),
                actions.length + 1);
        choices[actions.length] = "清除标记";
        dialogs.builder().setTitle("补标卡片按钮")
                .setItems(choices, (dialog, index) -> {
                    if (index == actions.length) {
                        saveBinding(card, target, "", "");
                    } else {
                        CarAction action = actions[index];
                        if (action == CarAction.LOCK) chooseLockState(card, target);
                        else saveBinding(card, target, action.id, "");
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void chooseLockState(GalaxyWidgets.Card card, WidgetTree.Button target) {
        dialogs.builder().setTitle("此时的车门锁态")
                .setMessage("请先对照" + app.brand.appName + " App 的当前锁态。手环确认时会显示切换后的目标状态。")
                .setNeutralButton("取消", null)
                .setNegativeButton("当前已解锁", (dialog, which) ->
                        saveBinding(card, target, CarAction.LOCK.id, WidgetTree.UNLOCKED))
                .setPositiveButton("当前已上锁", (dialog, which) ->
                        saveBinding(card, target, CarAction.LOCK.id, WidgetTree.LOCKED)).show();
    }

    private void saveBinding(GalaxyWidgets.Card card, WidgetTree.Button target, String action, String lockState) {
        app.disarm();
        if (app.widgets.bindButton(card, target, action, lockState)) toast("已更新按钮标记");
        else toast("官方卡片刚刚更新，请重新选择按钮");
    }

    private String buttonLabel(GalaxyWidgets.Card card, WidgetTree.Button target) {
        if (!target.role().isEmpty()) return target.label();
        GalaxyWidgets.Binding binding = card.binding(target);
        if (binding == null && app.brand == BrandConfig.LYNKCO) binding = LynkWidgets.binding(target);
        CarAction action = binding == null ? null : CarAction.fromId(binding.action());
        if (action == null) return target.label().isEmpty() ? "待标记" : target.label() + "（待标记）";
        if (binding.mark() != null) return action.label + " · 车主标记：" + binding.mark().category() + " · " + binding.mark().direction();
        if (target.lynkIcon() != null) return target.lynkIcon().label() + " · 请核对方向";
        String source = target.match() != null ? "自动识别" : "手动标记";
        String state = switch (binding.lockState()) {
            case WidgetTree.LOCKED -> "，已上锁";
            case WidgetTree.UNLOCKED -> "，已解锁";
            default -> "";
        };
        return action.label + "（" + source + state + "）";
    }

    private int dp(int size) { return Math.round(getResources().getDisplayMetrics().density * size); }
    private void toast(String value) { app.note(value, "", false); }

    private LinearLayout column() {
        LinearLayout value = new LinearLayout(this);
        value.setOrientation(LinearLayout.VERTICAL);
        return value;
    }

    private LinearLayout row() {
        LinearLayout value = new LinearLayout(this);
        value.setGravity(Gravity.CENTER_VERTICAL);
        return value;
    }

    private LinearLayout panel() {
        LinearLayout value = column();
        value.setPadding(dp(16), dp(14), dp(16), dp(16));
        bindSurface(value, PANEL, 18);
        return value;
    }

    private void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    private TextView text(String value, int size, int color, boolean strong) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        themeStyles.bind(view, (target, palette) -> ((TextView) target).setTextColor(foreground(color, palette)));
        if (strong) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private TextView photoText(String value, int size, int color, boolean strong) {
        TextView view = text(value, size, color, strong);
        themeStyles.bind(view, (target, palette) -> ((TextView) target).setTextColor(
                palette == null ? color : color == MINT ? 0xffb5f1df : 0xfff3f8fc));
        return view;
    }

    private Button button(String title, Runnable clicked) {
        return button(title, clicked, false);
    }

    private void addHeaderIcon(LinearLayout row, int icon, String label, Runnable clicked) {
        ImageButton button = new ImageButton(this);
        button.setContentDescription(label);
        button.setTooltipText(label);
        button.setImageResource(icon);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setPadding(0, 0, 0, 0);
        button.setStateListAnimator(null);
        button.setElevation(0f);
        themeStyles.bind(button, (view, palette) -> {
            ((ImageButton) view).setImageTintList(ColorStateList.valueOf(palette == null ? INK : 0xfff3f8fc));
            applyButtonBackground(view, palette, true);
        });
        button.setOnClickListener(view -> clicked.run());
        LinearLayout.LayoutParams bounds = new LinearLayout.LayoutParams(dp(48), dp(48));
        bounds.setMarginStart(dp(6));
        row.addView(button, bounds);
    }

    private Button button(String title, Runnable clicked, boolean quiet) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextSize(quiet ? 13 : 14);
        button.setMinHeight(dp(46));
        button.setMinimumHeight(dp(46));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        int horizontal = dp(quiet ? 8 : 13);
        button.setPadding(horizontal, dp(6), horizontal, dp(6));
        button.setStateListAnimator(null);
        button.setElevation(0f);
        themeStyles.bind(button, (target, palette) -> {
            if (quiet) ((Button) target).setTextColor(palette == ThemeStyles.DAY ? palette.ink()
                    : palette == null ? MUTED : 0xffdce6ed);
            else ((Button) target).setTextColor(new ColorStateList(BUTTON_STATES, new int[]{
                    foreground(0xff81939a, palette), foreground(MINT, palette), foreground(INK, palette)}));
            applyButtonBackground(target, palette, quiet);
        });
        button.setOnClickListener(view -> clicked.run());
        return button;
    }

    private void applyButtonBackground(View view, ThemeStyles.Palette palette, boolean quiet) {
        int ripple = quiet && palette != ThemeStyles.DAY ? 0x25ffffff
                : (foreground(MINT, palette) & 0x00ffffff) | 0x29000000;
        if (quiet) {
            view.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), null, rounded(Color.WHITE, 12)));
            return;
        }
        int control = surfaceColor(CONTROL, palette);
        GradientDrawable surface = rounded(control, 12);
        surface.setColor(new ColorStateList(BUTTON_STATES, new int[]{control, surfaceColor(PRIMARY_CONTROL, palette), control}));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), surface, null));
    }

    private void bindSurface(View view, int color, int radius) {
        themeStyles.bind(view, (target, palette) -> target.setBackground(rounded(surfaceColor(color, palette), radius)));
    }

    private Switch styledSwitch(String description) {
        Switch toggle = new Switch(this);
        toggle.setContentDescription(description);
        themeStyles.bind(toggle, (view, palette) -> ((Switch) view).setThumbTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{foreground(MINT, palette), foreground(MUTED, palette)})));
        return toggle;
    }

    private static int foreground(int color, ThemeStyles.Palette palette) {
        if (palette == null) return color;
        if (color == MINT) return palette.accent();
        if (color == MUTED || color == 0xff81939a) return palette.muted();
        if (color == 0xffffbd69) return palette == ThemeStyles.DAY ? 0xff8d4b13 : color;
        return palette.ink();
    }

    private static int surfaceColor(int color, ThemeStyles.Palette palette) {
        if (palette == null) return color;
        if (color == BG) return palette.background();
        if (color == PANEL) return palette == ThemeStyles.DAY ? 0xe6f5f9fc : 0xe6132132;
        if (color == PRIMARY_CONTROL) return palette.primary();
        if (color == 0xff3a3028) return palette == ThemeStyles.DAY ? 0xfff6e7d6 : color;
        return palette.control();
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        return background;
    }

    private final class WidgetPreview extends FrameLayout {
        private final GalaxyWidgets.Card card;

        WidgetPreview(GalaxyWidgets.Card card) {
            super(MainActivity.this);
            this.card = card;
            addView(card.view, new FrameLayout.LayoutParams(-1, -1));
            updateAccessibility();
        }

        void updateAccessibility() {
            boolean setup = app.widgets.showsSetup(card);
            setImportantForAccessibility(setup ? View.IMPORTANT_FOR_ACCESSIBILITY_NO : View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            card.view.setImportantForAccessibility(setup
                    ? View.IMPORTANT_FOR_ACCESSIBILITY_AUTO : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            if (app.widgets.showsSetup(card)) return;
            VehicleStatus reading = app.widgets.read();
            StringBuilder label = new StringBuilder("银河官方小组件".replace("银河", app.brand.name));
            if (reading.totalKm() != null) label.append("，总续航 ").append(reading.totalKm()).append(" 公里");
            if (reading.electricKm() != null) label.append("，纯电 ").append(reading.electricKm()).append(" 公里");
            if (reading.fuelKm() != null) label.append("，燃油 ").append(reading.fuelKm()).append(" 公里");
            if (!reading.motion().isEmpty()) label.append("，").append(reading.motion());
            info.setContentDescription(label);
            info.setClickable(true);
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "小组件操作"));
        }

        @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
            if (action != AccessibilityNodeInfo.ACTION_CLICK || app.widgets.showsSetup(card)) {
                return super.performAccessibilityAction(action, arguments);
            }
            List<WidgetTree.Button> choices = app.widgets.buttons(card);
            if (choices.isEmpty()) return false;
            String[] names = choices.stream().map(target -> buttonLabel(card, target)).toArray(String[]::new);
            dialogs.builder().setTitle("小组件操作")
                    .setItems(names, (dialog, index) -> labelButton(card, choices.get(index))).show();
            return true;
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            return !app.widgets.showsSetup(card);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (app.widgets.showsSetup(card)) return super.onTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                WidgetTree.Button selected = null;
                long smallest = Long.MAX_VALUE;
                int x = (int) event.getX();
                int y = (int) event.getY();
                for (WidgetTree.Button target : app.widgets.buttons(card)) {
                    Rect box = target.bounds();
                    long area = (long) box.width() * box.height();
                    if (box.contains(x, y) && area < smallest) {
                        selected = target;
                        smallest = area;
                    }
                }
                if (selected != null) {
                    performClick();
                    labelButton(card, selected);
                }
            }
            return true;
        }

        @Override public boolean performClick() { return super.performClick(); }
    }
}
