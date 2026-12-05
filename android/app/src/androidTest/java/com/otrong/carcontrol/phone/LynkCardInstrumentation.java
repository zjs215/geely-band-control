package com.otrong.carcontrol.phone;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RemoteViews;
import android.widget.TextView;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/** Runs the same scanner against a fixture and either supported official package. */
@SuppressLint("DiscouragedApi")
public final class LynkCardInstrumentation extends Instrumentation {
    private static final BrandConfig BRAND = BrandConfig.LYNKCO;
    private static final String UNLOCK = "fr_unlock";
    private static final String WINDOW = "fr_window";
    private final WidgetTree tree = new WidgetTree(BRAND);
    private final WidgetIcons icons = new WidgetIcons(BRAND);
    private boolean requireOfficial;
    private Bundle themeSmoke;
    private boolean keyPanelSmoke;
    private boolean pocketDetectorSmoke;
    private boolean widgetClickSmoke;
    private boolean wakeSmoke;
    private boolean wakeCallbacks;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        requireOfficial = arguments != null && "true".equals(arguments.getString("requireOfficial"));
        keyPanelSmoke = arguments != null && "true".equals(arguments.getString("keyPanel"));
        pocketDetectorSmoke = arguments != null && "true".equals(arguments.getString("pocketDetector"));
        widgetClickSmoke = arguments != null && "true".equals(arguments.getString("widgetClick"));
        wakeSmoke = arguments != null && "true".equals(arguments.getString("keyWake"));
        wakeCallbacks = arguments != null && "true".equals(arguments.getString("wakeCallbacks"));
        if (arguments != null && arguments.containsKey("theme")) themeSmoke = arguments;
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        if (keyPanelSmoke || pocketDetectorSmoke || widgetClickSmoke || wakeSmoke || themeSmoke != null) {
            try {
                String output;
                if (wakeSmoke) output = KeyPanelSmoke.exerciseWake(this);
                else if (keyPanelSmoke) output = KeyPanelSmoke.exercise(this);
                else if (pocketDetectorSmoke) output = KeyPanelSmoke.exercisePocketDetector(this);
                else if (widgetClickSmoke) output = NativeWidgetSmoke.exercise(this);
                else output = OnlineThemeSmoke.exercise(getTargetContext(), themeSmoke.getString("theme"),
                        Integer.parseInt(themeSmoke.getString("count", "2")));
                result.putString("stream", "\n" + output + "\n");
                finish(Activity.RESULT_OK, result);
            } catch (Exception | AssertionError failure) {
                result.putString("stream", "\nFAIL " + failure + "\n");
                finish(Activity.RESULT_CANCELED, result);
            }
            return;
        }
        FutureTask<String> check = new FutureTask<>(this::exerciseCards);
        runOnMainSync(check);
        try {
            result.putString("stream", "\n" + check.get() + "\n");
            finish(Activity.RESULT_OK, result);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            result.putString("stream", "\nFAIL: " + failure + "\n");
            finish(Activity.RESULT_CANCELED, result);
        } catch (ExecutionException failure) {
            result.putString("stream", "\nFAIL: " + failure.getCause() + "\n");
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private String exerciseCards() throws Exception {
        Context context = getTargetContext();
        Context test = getContext();
        Resources resources = test.getResources();
        String owner = test.getPackageName();
        checkReconnectFilters();
        scan(fixture(test, resources, owner), resources, owner, "fixture");

        PackageInfo pkg;
        try {
            pkg = context.getPackageManager().getPackageInfo(BRAND.packageName, 0);
        } catch (PackageManager.NameNotFoundException missing) {
            if (requireOfficial) throw new AssertionError("Install official Lynk 4.2.9 or 4.3.1 before this test.");
            return "PASS fixture. SKIP official Lynk (provider absent).";
        }
        if (!List.of("4.2.9", "4.3.1").contains(pkg.versionName)) {
            if (requireOfficial) throw new AssertionError("Expected Lynk 4.2.9 or 4.3.1, found " + pkg.versionName);
            return "PASS fixture. SKIP official Lynk (found " + pkg.versionName + ").";
        }
        resources = context.getPackageManager().getResourcesForApplication(BRAND.packageName);
        ViewGroup real = (ViewGroup) new RemoteViews(BRAND.packageName,
                id(resources, BRAND.packageName, BRAND.normalLayout, "layout")).apply(context, new FrameLayout(context));
        show(real, resources, BRAND.packageName, "rl_widget_state", false);
        show(real, resources, BRAND.packageName, "rl_widget_cal_state", true);
        show(real, resources, BRAND.packageName, "ll_loading_auth", false);
        show(real, resources, BRAND.packageName, "fr_sx", false);
        scan(real, resources, BRAND.packageName, pkg.getLongVersionCode() + ":test");
        officialSelectors(real, resources, pkg.getLongVersionCode() + ":test");
        officialQuickControlLockIcons(real, resources, pkg.getLongVersionCode() + ":test");
        checkObservedRefresh(context, resources);
        checkProximityConfirmation((GarageApp) context.getApplicationContext());
        if (wakeCallbacks) KeyPanelSmoke.checkWakeCallbacks(context);
        return "PASS fixture and installed official Lynk " + pkg.versionName + " resources."
                + " PASS Bluetooth name and reviewed address scan filters."
                + " PASS same-minute official refresh and matching automatic lock confirmation."
                + " PASS official refresh before layout and after a delayed click binding."
                + (wakeCallbacks ? " PASS wake callback and cleanup fixtures." : "");
    }

    private static void checkReconnectFilters() {
        String reviewed = "02:00:00:00:10:01";
        var addressOnly = BleCarTransport.scanFilters(reviewed, "");
        expect(addressOnly.size() == 1 && reviewed.equals(addressOnly.get(0).getDeviceAddress()),
                "ordinary ranging uses one reviewed address");
        for (String name : List.of("GeelyAuto", "Lynk&CoVehicle007")) {
            var recovery = BleCarTransport.scanFilters(reviewed, name);
            expect(recovery.size() == 2 && reviewed.equals(recovery.get(0).getDeviceAddress()),
                    "recovery keeps the reviewed address as an independent filter");
            expect(name.equals(recovery.get(1).getDeviceName()) && recovery.get(1).getDeviceAddress() == null,
                    "name discovery accepts new addresses");
        }
    }

    @SuppressWarnings("unchecked")
    private void checkObservedRefresh(Context context, Resources resources) throws Exception {
        var widgets = new LynkWidgets(context, context.getSharedPreferences("lynk_refresh_fixture", Context.MODE_PRIVATE),
                new Handler(Looper.getMainLooper()), id -> {}, BRAND);
        var pushes = new ArrayList<GalaxyWidgets.StatusPush>();
        widgets.setStatusPushListener(pushes::add);
        var view = widgets.new HostedView(context);
        var card = new GalaxyWidgets.Card(view.getAppWidgetId(), view, new ArrayList<>());
        var cards = GalaxyWidgets.class.getDeclaredField("cards");
        cards.setAccessible(true);
        ((Map<Integer, GalaxyWidgets.Card>) cards.get(widgets)).put(card.id, card);
        String oldTime = LocalDateTime.now().minusMinutes(2)
                .format(DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT));
        view.updateAppWidget(refreshFrame(resources, oldTime, true, false));
        expect(!widgets.showingPrimaryRefresh(), "initial loading without a prior reading");
        view.updateAppWidget(refreshFrame(resources, oldTime, false, false));
        long reading = widgets.read().updatedAt();
        expect(reading > 0 && widgets.freshLockObservedAt(card, System.currentTimeMillis()) == 0, "stale fixture");

        view.updateAppWidget(refreshFrame(resources, oldTime, true, true));
        expect(!widgets.showingPrimaryRefresh(), "login loading cannot start vehicle refresh");
        view.updateAppWidget(refreshFrame(resources, oldTime, false, false));
        expect(widgets.freshLockObservedAt(card, System.currentTimeMillis()) == 0, "same minute without refresh");
        expect(pushes.isEmpty(), "stale and repeated frames are not logged as new pushes");

        view.updateAppWidget(refreshFrame(resources, oldTime, true, false));
        expect(widgets.showingPrimaryRefresh(), "watch real official loading");
        var result = new ArrayList<String>();
        widgets.refresh((state, note) -> result.add(state));
        expect(result.isEmpty(), "join ongoing official refresh");
        view.updateAppWidget(refreshFrame(resources, oldTime, false, false));
        expect(result.equals(List.of("refreshed")) && widgets.read().updatedAt() == reading
                && widgets.freshLockObservedAt(card, System.currentTimeMillis()) > 0, "same-minute official response");
        expect(pushes.size() == 1 && pushes.get(0).officialAt() == reading
                && pushes.get(0).receivedAt() > reading, "passive response logs both timestamps");

        View icon = view.findViewById(id(resources, BRAND.packageName, BRAND.refresh, "id"));
        expect(icon != null && icon.getVisibility() == View.VISIBLE && !icon.hasOnClickListeners(),
                "official refresh icon is visible before a click binding arrives");
        int[] clicks = {0};
        icon.setOnClickListener(ignored -> clicks[0]++);
        icon.layout(0, 0, 0, 0);
        var offscreen = new ArrayList<String>();
        widgets.refresh((state, note) -> offscreen.add(state));
        expect(clicks[0] == 1 && offscreen.isEmpty(), "dispatch official click before layout");
        view.updateAppWidget(refreshFrame(resources, oldTime, true, false));
        expect(offscreen.isEmpty(), "loading frame must not complete refresh");
        view.updateAppWidget(refreshFrame(resources, oldTime, false, false));
        expect(offscreen.equals(List.of("refreshed")), "use the valid response to the offscreen click");
        expect(pushes.size() == 1, "an app-requested refresh does not duplicate the passive push log");

        icon = view.findViewById(id(resources, BRAND.packageName, BRAND.refresh, "id"));
        icon.setOnClickListener(null);
        var delayed = new ArrayList<String>();
        widgets.refresh((state, note) -> delayed.add(state));
        expect(delayed.isEmpty() && clicks[0] == 1, "wait briefly for the provider's refresh click binding");
        icon.setOnClickListener(ignored -> clicks[0]++);
        view.updateAppWidget(refreshFrame(resources, oldTime, false, false));
        expect(delayed.isEmpty() && clicks[0] == 2, "click once when the same card provides the binding");
        view.updateAppWidget(refreshFrame(resources, oldTime, false, false));
        expect(delayed.isEmpty() && clicks[0] == 2, "do not click twice or accept an unchanged idle frame");
        view.updateAppWidget(refreshFrame(resources, oldTime, true, false));
        view.updateAppWidget(refreshFrame(resources, oldTime, false, false));
        expect(delayed.equals(List.of("refreshed")), "use the completed refresh after the delayed click binding");
        long beforePush = System.currentTimeMillis();
        String currentMinute = LocalDateTime.now().format(DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT));
        view.updateAppWidget(refreshFrame(resources, currentMinute, false, false));
        expect(pushes.size() == 2 && pushes.get(1).officialAt() > reading, "advancing passive push");
        var pushed = pushes.get(1);
        long observed = widgets.freshLockObservedAt(card, System.currentTimeMillis());
        long expected = pushed.receivedAt() - pushed.officialAt() < 60_000L ? pushed.receivedAt() : 0L;
        expect(pushed.receivedAt() >= beforePush && observed == expected, "order fresh lock by receipt after reconnect");
        view.updateAppWidget(refreshFrame(resources, currentMinute, false, false));
        expect(pushes.size() == 2 && widgets.freshLockObservedAt(card, System.currentTimeMillis()) == observed,
                "repeated idle frame does not renew lock evidence");
    }

    private static RemoteViews refreshFrame(Resources resources, String reading, boolean loading, boolean authLoading) {
        String owner = BRAND.packageName;
        var frame = new RemoteViews(owner, id(resources, owner, BRAND.normalLayout, "layout"));
        frame.setViewVisibility(id(resources, owner, "rl_widget_state", "id"), View.GONE);
        frame.setViewVisibility(id(resources, owner, "rl_widget_cal_state", "id"), View.VISIBLE);
        frame.setViewVisibility(id(resources, owner, "fr_sx", "id"), loading ? View.VISIBLE : View.GONE);
        frame.setViewVisibility(id(resources, owner, "ll_loading_auth", "id"), authLoading ? View.VISIBLE : View.GONE);
        frame.setTextViewText(id(resources, owner, BRAND.mileageValue, "id"), "245");
        frame.setTextViewText(id(resources, owner, BRAND.mileageUnit, "id"), "km");
        frame.setTextViewText(id(resources, owner, BRAND.time, "id"), reading);
        return frame;
    }

    private static void checkProximityConfirmation(GarageApp app) throws Exception {
        var accept = new View(app);
        int[] clicks = {0};
        accept.setOnClickListener(v -> clicks[0]++);
        var cancel = new View(app);
        class Fixture extends GalaxyWidgets {
            final Card card = new Card(91, new HostedView(app), new ArrayList<>());
            WidgetTree.OfficialConfirmation prompt;
            long revision = 2;
            Fixture() {
                super(app, app.getSharedPreferences("lynk_confirmation_fixture", Context.MODE_PRIVATE),
                        new Handler(Looper.getMainLooper()), id -> {}, BRAND);
            }
            @Override Card primary() { return card; }
            @Override boolean hasValidReading(int cardId) { return cardId == card.id; }
            @Override boolean hasOfficialConfirmation(int cardId) { return cardId == card.id && prompt != null; }
            @Override WidgetTree.OfficialConfirmation officialConfirmation(Card selected) {
                return selected == card ? prompt : null;
            }
            @Override long revision(Card selected) { return selected == card ? revision : -1; }
        }
        var widget = new Fixture();
        var armed = GarageApp.class.getDeclaredField("armedCardId");
        armed.setAccessible(true);
        int previousId = armed.getInt(app);
        var previousWidgets = app.widgets;
        var previousBrand = app.brand;
        try {
            app.widgets = widget;
            app.brand = BRAND;
            armed.setInt(app, widget.card.id);
            var confirmation = new LegacyLynkConfirmation(app);
            var target = new BrandAdapter.Target(BRAND.brand, widget.card.id, 2, "fr_kjck", "lock",
                    "车锁", "", null, LynkWidgetIcons.Kind.CLOSED_LOCK, 0);
            boolean[] inRange = {true};
            var attempt = confirmation.prepare(target, LynkConfirmation.forLockDirection(ControlDirection.UNLOCK),
                    () -> inRange[0]);
            widget.prompt = new WidgetTree.OfficialConfirmation(accept, cancel, "确认解锁车门？");
            expect(!confirmation.submit(widget.card.id, -1, attempt).isEmpty(), "older revision");
            widget.revision++;
            widget.prompt = new WidgetTree.OfficialConfirmation(accept, cancel, "确认闭锁车辆？");
            expect(!confirmation.submit(widget.card.id, -1, attempt).isEmpty(), "opposite direction");
            widget.prompt = new WidgetTree.OfficialConfirmation(accept, cancel, "确认解锁车门？");
            inRange[0] = false;
            expect(!confirmation.submit(widget.card.id, -1, attempt).isEmpty(), "loss of proximity");
            inRange[0] = true;
            expect(clicks[0] == 0 && confirmation.submit(widget.card.id, -1, attempt).isEmpty(), "verified unlock");
            expect(!confirmation.submit(widget.card.id, widget.card.id, attempt).isEmpty(), "already handled");
            confirmation.revoke();
            expect(!confirmation.submit(widget.card.id, -1, attempt).isEmpty() && clicks[0] == 1, "revoked request");
        } finally {
            app.widgets = previousWidgets;
            app.brand = previousBrand;
            armed.setInt(app, previousId);
        }
    }

    private void scan(ViewGroup root, Resources resources, String owner, String version) {
        checkRefreshLoading(root, resources, owner);
        show(root, resources, owner, BRAND.confirm, false);
        ImageView first = enableSlot(root, resources, owner, UNLOCK, "打开后备箱", Color.WHITE);
        ImageView second = enableSlot(root, resources, owner, WINDOW, "关闭车窗", Color.GRAY);
        layout(root);
        WidgetTree.Button original = button(root, version, UNLOCK);
        expect(original != null && original.lynkIcon() == LynkWidgetIcons.Kind.TRUNK, "opening state");
        expect(state(root, UNLOCK, original) == LynkWidgets.SlotState.READY, "opening is ready");
        inspectUnavailableSlots(root, resources, owner, version, first);

        first.setContentDescription("关闭后备箱");
        WidgetTree.Button toggled = button(root, version, UNLOCK);
        expect(toggled != null && !original.fingerprint().equals(toggled.fingerprint()), "closing changes target identity");
        expect(state(root, UNLOCK, toggled) == LynkWidgets.SlotState.READY, "closing is ready");

        first.setVisibility(View.GONE);
        show(root, resources, owner, BRAND.slot(UNLOCK).progress(), true);
        expect(button(root, version, UNLOCK) == null, "loading has no click target");
        expect(state(root, UNLOCK, null) == LynkWidgets.SlotState.LOADING, "visible slot is loading");
        expect(button(root, version, WINDOW) != null, "other slot remains available");
        show(root, resources, owner, BRAND.slot(UNLOCK).progress(), false);
        expect(tree.slotVisible(root, UNLOCK), "slot container keeps its position");
        expect(state(root, UNLOCK, null) == LynkWidgets.SlotState.UNKNOWN, "missing icon yields unknown state");
        first.setVisibility(View.VISIBLE);
        first.setContentDescription("不可识别");
        layout(root);
        expect(state(root, UNLOCK, button(root, version, UNLOCK)) == LynkWidgets.SlotState.UNKNOWN,
                "unrecognizable button remains disabled");

        first.setContentDescription("关闭车窗");
        second.setContentDescription("打开后备箱");
        WidgetTree.Button moved = button(root, version, WINDOW);
        expect(moved != null && moved.lynkIcon() == LynkWidgetIcons.Kind.TRUNK, "label follows moved icon");
        expect(!original.fingerprint().equals(moved.fingerprint()), "old target identity cannot follow the move");

        first.setContentDescription(null);
        String previous = "";
        for (String suffix : List.of("off", "on", "off2", "on2")) {
            int glyph = resources.getIdentifier("ic_ck_cc_" + suffix, "mipmap", owner);
            if (glyph == 0) continue;
            first.setImageDrawable(resources.getDrawable(glyph, null));
            layout(root);
            WidgetTree.Button official = button(root, version, UNLOCK);
            expect(official != null && official.lynkIcon() == LynkWidgetIcons.Kind.WINDOW,
                    "official window glyph " + suffix);
            expect(!official.fingerprint().equals(previous), "official state changes identity");
            previous = official.fingerprint();
        }

        show(root, resources, owner, BRAND.confirm, true);
        ((TextView) view(root, resources, owner, BRAND.confirmTitle)).setText("是否确认操作");
        view(root, resources, owner, BRAND.accept).setOnClickListener(v -> {});
        view(root, resources, owner, BRAND.cancel).setOnClickListener(v -> {});
        layout(root);
        expect(tree.confirmation(root) != null, "official confirmation is recognized");
        expect(button(root, version, UNLOCK) == null, "ordinary buttons hidden by confirmation");
        expect(state(root, UNLOCK, null) == LynkWidgets.SlotState.CONFIRMING, "confirmation pauses the control");
    }

    private void inspectUnavailableSlots(ViewGroup root, Resources resources, String owner, String version, ImageView icon) {
        View container = view(root, resources, owner, UNLOCK);
        icon.setImageDrawable(null);
        var missing = sample(root, version, UNLOCK);
        expect(missing.result() == WidgetTree.LynkScanResult.NO_DRAWABLE && missing.button() == null, "missing drawable");
        expect(missing.evidence().source() == LynkWidgetIcons.Source.DESCRIPTION, "description survives missing drawable");
        icon.setImageDrawable(new StateListDrawable());
        var emptySelector = sample(root, version, UNLOCK);
        expect(emptySelector.result() == WidgetTree.LynkScanResult.NO_CURRENT_DRAWABLE, "empty selector has no active image");
        icon.setImageDrawable(new BitmapDrawable(resources, (Bitmap) null));
        var emptyBitmap = sample(root, version, UNLOCK);
        expect(emptyBitmap.evidence().icon().status() == LynkWidgetIcons.IconStatus.UNREADABLE_BITMAP, "empty bitmap evidence");
        expect(emptyBitmap.evidence().kind() == LynkWidgetIcons.Kind.TRUNK, "description survives an unreadable bitmap");
        icon.setImageDrawable(new ColorDrawable(Color.WHITE));
        layout(root);
        icon.layout(icon.getLeft(), icon.getTop(), icon.getLeft(), icon.getBottom());
        expect(sample(root, version, UNLOCK).result() == WidgetTree.LynkScanResult.ZERO_SIZE, "zero size");
        icon.requestLayout();
        layout(root);
        container.setOnClickListener(v -> {});
        var duplicate = sample(root, version, UNLOCK);
        expect(duplicate.result() == WidgetTree.LynkScanResult.MULTIPLE_CLICK_TARGETS
                && duplicate.nodes().clicks() == 2 && duplicate.button() == null, "duplicate click targets");
        container.setOnClickListener(null);
        container.setClickable(false);
        expect(!sample(root, version, UNLOCK).renderFingerprint().isEmpty(), "restored render fingerprint");
    }

    private void officialSelectors(ViewGroup root, Resources resources, String version) {
        record Selector(String suffix, String category, String unselected, String selected) {}
        List<Selector> selectors = List.of(
                new Selector("lock", "车锁", "ic_ck_js_off", "ic_ck_js_on"),
                new Selector("window", "车窗", "ic_ck_cc_off", "ic_ck_cc_on"),
                new Selector("engine", "发动机", "ic_ck_yq_off", "ic_ck_yq_on"),
                new Selector("fast_down_temperature", "快速降温", "ic_hj_jsjw_off", "ic_hj_jsjw_on"),
                new Selector("fast_up_temperature", "快速升温", "ic_hj_jssw_off", "ic_hj_jssw_on"),
                new Selector("sky_window", "天窗", "ic_ck_tc_off", "ic_ck_tc_on"),
                new Selector("trunk", "后备箱", "ic_ck_hbx_off3", "ic_ck_hbx_on3"));
        String owner = BRAND.packageName;
        show(root, resources, owner, BRAND.confirm, false);
        ImageView first = enableSlot(root, resources, owner, UNLOCK, null, Color.WHITE);
        for (Selector selector : selectors) {
            first.setImageDrawable(resources.getDrawable(id(resources, owner, "selector_widget_control_" + selector.suffix(), "drawable"), null));
            for (boolean selected : new boolean[]{false, true}) {
                first.setSelected(selected);
                layout(root);
                var scan = sample(root, version, UNLOCK);
                var evidence = scan.evidence();
                expect(evidence.kind() != null && selector.category().equals(evidence.kind().category), selector.suffix());
                expect(evidence.source() == LynkWidgetIcons.Source.SILHOUETTE, selector.suffix() + " source");
                expect(evidence.icon().resources().contains(selected ? selector.selected() : selector.unselected()), selector.suffix() + " resource");
                if ("lock".equals(selector.suffix())) {
                    expectLockReading(scan, !selected, "official lock selector");
                } else {
                    expect(evidence.lockAppearance() == LynkWidgetIcons.LockAppearance.UNKNOWN, "non-lock icon never decides lock state");
                }
            }
        }
        first.setContentDescription("关闭车窗");
        var conflict = sample(root, version, UNLOCK);
        expect(conflict.evidence().conflict() && conflict.button().lynkIcon() == null, "icon and description conflict");
    }

    private void officialQuickControlLockIcons(ViewGroup root, Resources resources, String version) {
        String owner = BRAND.packageName;
        String slot = "fr_kjck";
        ImageView image = enableSlot(root, resources, owner, slot, null, Color.WHITE);
        for (boolean locked : new boolean[]{true, false}) {
            String icon = locked ? "ic_kjck_js_off" : "ic_kjck_js_on";
            image.setImageDrawable(resources.getDrawable(id(resources, owner, icon, "mipmap"), null));
            layout(root);
            expectLockReading(sample(root, version, slot), locked, icon);
        }
    }

    private static void expectLockReading(WidgetTree.LynkSlotScan scan, boolean locked, String label) {
        var appearance = locked ? LynkWidgetIcons.LockAppearance.LOCKED : LynkWidgetIcons.LockAppearance.UNLOCKED;
        expect(scan.button() != null && scan.button().lynkLockAppearance() == appearance, label + " lock appearance");
        var reading = LynkWidgets.automaticLockReading(null, "", scan.button().lynkLockAppearance());
        expect(Boolean.valueOf(locked).equals(reading.locked())
                && reading.direction() == (locked ? ControlDirection.UNLOCK : ControlDirection.LOCK),
                label + " control direction");
    }

    private WidgetTree.LynkSlotScan sample(ViewGroup root, String version, String slot) {
        return tree.lynkSlots(root, version).stream().filter(scan -> scan.slot().equals(slot)).findFirst().orElseThrow();
    }

    private WidgetTree.Button button(ViewGroup root, String version, String slot) {
        return tree.buttons(root, version, true, icons).stream()
                .filter(candidate -> candidate.slot().equals(slot)).findFirst().orElse(null);
    }

    private LynkWidgets.SlotState state(View root, String slot, WidgetTree.Button button) {
        return LynkWidgets.slotState(tree, root, slot, button, false);
    }

    private static ViewGroup fixture(Context context, Resources resources, String owner) {
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        add(root, new View(context), resources, owner, "fr_sx");
        add(root, new View(context), resources, owner, "ll_loading_auth");
        for (String name : List.of(UNLOCK, WINDOW)) {
            BrandConfig.Slot slot = BRAND.slot(name);
            FrameLayout container = new FrameLayout(context);
            add(root, container, resources, owner, name);
            add(container, new ImageView(context), resources, owner, slot.icon());
            add(container, new View(context), resources, owner, slot.progress());
        }
        LinearLayout confirmation = new LinearLayout(context);
        confirmation.setOrientation(LinearLayout.VERTICAL);
        add(root, confirmation, resources, owner, BRAND.confirm);
        for (String name : List.of(BRAND.confirmTitle, BRAND.accept, BRAND.cancel)) {
            add(confirmation, new TextView(context), resources, owner, name);
        }
        return root;
    }

    private static void add(ViewGroup parent, View child, Resources resources, String owner, String name) {
        child.setId(id(resources, owner, name, "id"));
        parent.addView(child, new ViewGroup.LayoutParams(-1, 52));
    }

    private static void checkRefreshLoading(View root, Resources resources, String owner) {
        WidgetTree tree = new WidgetTree(BRAND);
        show(root, resources, owner, "fr_sx", false);
        show(root, resources, owner, "ll_loading_auth", false);
        expect(!tree.refreshLoading(root), "a normal card has no refresh progress");
        show(root, resources, owner, "fr_sx", true);
        expect(tree.refreshLoading(root), "the refresh progress is recognized");
        show(root, resources, owner, "ll_loading_auth", true);
        expect(!tree.refreshLoading(root), "authentication loading invalidates refresh progress");
        show(root, resources, owner, "fr_sx", false);
        expect(!tree.refreshLoading(root), "authentication loading alone does not count as a refresh");
        show(root, resources, owner, "ll_loading_auth", false);
    }

    private static ImageView enableSlot(View root, Resources resources, String owner, String name, String label, int color) {
        BrandConfig.Slot slot = BRAND.slot(name);
        View container = view(root, resources, owner, name);
        container.setVisibility(View.VISIBLE);
        container.setOnClickListener(null);
        container.setClickable(false);
        show(root, resources, owner, slot.progress(), false);
        ImageView image = (ImageView) view(root, resources, owner, slot.icon());
        image.setVisibility(View.VISIBLE);
        image.setImageDrawable(new ColorDrawable(color));
        image.setContentDescription(label);
        image.setOnClickListener(v -> {});
        return image;
    }

    private static int id(Resources resources, String owner, String name, String type) {
        int resource = resources.getIdentifier(name, type, owner);
        expect(resource != 0, "missing " + type + " " + name);
        return resource;
    }

    private static View view(View root, Resources resources, String owner, String name) {
        View view = root.findViewById(id(resources, owner, name, "id"));
        expect(view != null, "missing view " + name);
        return view;
    }

    private static void show(View root, Resources resources, String owner, String name, boolean visible) {
        view(root, resources, owner, name).setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private static void layout(View root) {
        root.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 800, 500);
    }

    private static void expect(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
