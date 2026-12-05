package com.otrong.carcontrol.phone;

import android.app.Activity;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Bundle;
import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

class GalaxyWidgets implements BrandAdapter {
    static final int BIND_REQUEST = 71;
    static final int CONFIGURE_REQUEST = 72;
    private static final long REFRESH_TIMEOUT_MS = 9_000;
    private static final long LYNK_REFRESH_BUTTON_WAIT_MS = 1_200;
    private static final long PHONE_KEY_LOCK_MAX_AGE_MS = 45_000;
    private static final Control WAITING_FOR_WIDGET = new Control(null, "等待官方卡片更新");

    record Binding(String slot, String fingerprint, String action, String lockState, LynkMark mark) {
        Binding(String slot, String fingerprint, String action, String lockState) { this(slot, fingerprint, action, lockState, null); }
        boolean matches(WidgetTree.Button button) {
            return slot.equals(button.slot()) && fingerprint.equals(button.fingerprint())
                    && (mark == null || mark.matches(button.slot(), button.fingerprint(), button.label()));
        }
    }

    interface RefreshResult {
        void accept(String state, String note);
    }

    record StatusPush(long receivedAt, long officialAt) {}

    static final class Card {
        final int id;
        final HostedView view;
        final List<Binding> bindings;
        private Map<String, CarAction> lastMapped = Map.of();
        private final Map<String, LynkWidgets.SlotHistory> lynkSlots = new LinkedHashMap<>();
        private VehicleStatus latest = VehicleStatus.EMPTY;
        private boolean validReading;
        private long confirmedReadingWall;
        private long confirmedReadingElapsed = -1;
        private String lockReadingSignature = "";
        private long carImageRevision = -1;
        private CarImage.Packaged carImage;
        private final CarImage.Cache carImageCache = new CarImage.Cache(4);
        private long controlIconsRevision = -1;
        private Boolean controlIconsDay;
        private Map<String, CarImage.Packaged> controlIcons = Map.of();
        private final CarImage.Cache controlIconCache = new CarImage.Cache(32);

        Card(int id, HostedView view, List<Binding> bindings) {
            this.id = id;
            this.view = view;
            this.bindings = bindings;
        }

        private void confirmReadingAt(long receivedAt) {
            confirmedReadingWall = receivedAt;
            confirmedReadingElapsed = receivedAt > 0L ? SystemClock.elapsedRealtime() : -1L;
        }

        void clearImages() {
            carImage = null;
            carImageRevision = -1;
            carImageCache.clear();
            controlIcons = Map.of();
            controlIconsRevision = -1;
            controlIconsDay = null;
            controlIconCache.clear();
        }

        Binding binding(WidgetTree.Button button) {
            WidgetIcons.Match match = button.match();
            if (match != null) return new Binding(button.slot(), button.fingerprint(),
                    match.action().id, match.lockState());
            for (Binding binding : bindings) {
                if (binding.matches(button)) return binding;
            }
            return null;
        }
    }

    private static final class Refresh {
        final Card card;
        final long revision;
        final long previousTime;
        final List<RefreshResult> waiters = new ArrayList<>();
        boolean receivedSameTime;
        boolean sawLoading;
        boolean waitingForButton;
        boolean observedPassively;

        Refresh(Card card) {
            this.card = card;
            this.revision = card.view.revision;
            this.previousTime = card.latest.updatedAt();
        }
    }

    private final Context context;
    private final SharedPreferences prefs;
    private final Handler main;
    private final IntConsumer onChange;
    private Consumer<StatusPush> statusPushListener;
    private final AppWidgetManager manager;
    private final AppWidgetHost host;
    final BrandConfig config;
    private final WidgetTree tree;
    private final WidgetIcons icons;
    private final String packageName, cardsKey;
    private final ComponentName providerName;
    private final int heightDp;
    private final Map<Integer, Card> cards = new LinkedHashMap<>();
    private final Runnable refreshTimeout = this::finishTimedOutRefresh;
    private boolean listening;
    private Refresh refresh;

    GalaxyWidgets(Context context, SharedPreferences prefs, Handler main, IntConsumer onChange, BrandConfig config) {
        this.config = config;
        tree = new WidgetTree(config);
        icons = new WidgetIcons(config);
        packageName = config.packageName;
        providerName = new ComponentName(packageName, config.provider);
        cardsKey = config.cardsKey;
        heightDp = config.heightDp;
        this.context = context;
        this.prefs = prefs;
        this.main = main;
        this.onChange = onChange;
        manager = AppWidgetManager.getInstance(context);
        host = new AppWidgetHost(context, config.hostId) {
            @Override protected AppWidgetHostView onCreateView(Context viewContext, int id,
                                                              AppWidgetProviderInfo info) {
                return new HostedView(viewContext);
            }

            @Override public void onAppWidgetRemoved(int id) {
                super.onAppWidgetRemoved(id);
                forget(id);
            }
        };
    }

    final class HostedView extends AppWidgetHostView {
        private String layout = "";
        private long revision;

        HostedView(Context context) {
            super(context);
        }

        @Override public void updateAppWidget(RemoteViews views) {
            long receivedAt = System.currentTimeMillis();
            super.updateAppWidget(views);
            layout = layoutName(views);
            revision++;
            Card card = cards.get(getAppWidgetId());
            if (card != null && card.view == this) {
                var push = recordReading(card, receivedAt);
                if (push != null && statusPushListener != null) statusPushListener.accept(push);
                // The visible host may need a layout pass before its new buttons have bounds.
                main.post(() -> onChange.accept(card.id));
            }
        }
    }

    void setStatusPushListener(Consumer<StatusPush> listener) {
        statusPushListener = listener;
    }

    void setListening(boolean active) {
        if (active == listening) return;
        if (active) {
            restore();
            host.startListening();
        } else {
            host.stopListening();
        }
        listening = active;
    }

    @Override public BrandConfig config() { return config; }

    @Override public boolean probe() {
        return provider() != null;
    }

    Collection<Card> cards() {
        return Collections.unmodifiableCollection(cards.values());
    }

    int allocate(Activity activity) {
        AppWidgetProviderInfo info = provider();
        if (info == null || primary() != null) return AppWidgetManager.INVALID_APPWIDGET_ID;
        int id = host.allocateAppWidgetId();
        Bundle options = widgetOptions();
        if (manager.bindAppWidgetIdIfAllowed(id, info.provider, options)) {
            finishBind(id);
            return AppWidgetManager.INVALID_APPWIDGET_ID;
        }
        Intent intent = new Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, options);
        try {
            activity.startActivityForResult(intent, BIND_REQUEST);
            return id;
        } catch (RuntimeException unavailable) {
            host.deleteAppWidgetId(id);
            throw unavailable;
        }
    }

    boolean finishBind(int id) {
        AppWidgetProviderInfo info = manager.getAppWidgetInfo(id);
        if (info == null || !providerName.equals(info.provider)) {
            host.deleteAppWidgetId(id);
            return false;
        }
        if (cards.containsKey(id)) return false;
        if (primary() != null) {
            host.deleteAppWidgetId(id);
            return false;
        }
        addCard(id, info, new ArrayList<>());
        persist();
        onChange.accept(id);
        return true;
    }

    void cancelBind(int id) {
        if (id != AppWidgetManager.INVALID_APPWIDGET_ID && !cards.containsKey(id)) {
            host.deleteAppWidgetId(id);
        }
    }

    void remove(int id) {
        if (!forget(id)) return;
        host.deleteAppWidgetId(id);
    }

    private boolean forget(int id) {
        Card removed = cards.remove(id);
        if (removed == null) return false;
        if (refresh != null && refresh.card == removed) finishRefresh("blocked", "车况卡片已移除");
        persist();
        onChange.accept(id);
        return true;
    }

    boolean configure(Activity activity, Card card) {
        if (card != primary()) return false;
        AppWidgetProviderInfo info = manager.getAppWidgetInfo(card.id);
        if (info == null || !providerName.equals(info.provider)) return false;
        if (info.configure != null) {
            host.startAppWidgetConfigureActivityForResult(activity, card.id, 0, CONFIGURE_REQUEST, null);
        } else {
            WidgetTree.Button settings = uniqueRole(card, config.settings);
            if (settings == null || !settings.view().performClick()) return false;
        }
        recheckAfterConfiguration();
        return true;
    }

    void recheckAfterConfiguration() {
        Card card = primary();
        if (card != null) {
            card.latest = VehicleStatus.EMPTY;
            card.validReading = false;
            card.confirmReadingAt(0L);
            card.lockReadingSignature = "";
            card.lastMapped = Map.of();
            for (LynkWidgets.SlotHistory slot : card.lynkSlots.values()) slot.label = "";
            card.clearImages();
        }
        cancelRefresh("卡片配置正在重新核对");
        onChange.accept(AppWidgetManager.INVALID_APPWIDGET_ID);
    }

    boolean showsSetup(Card card) {
        return cards.get(card.id) == card && (card.view.layout.equals(config.setupLayout)
                || hasNormalLayout(card) && tree.showsZeekrGuest(card.view));
    }

    boolean showsUnavailable(Card card) {
        return cards.get(card.id) == card && card.view.layout.equals(config.unavailableLayout);
    }

    List<WidgetTree.Button> buttons(Card card) {
        if (!hasNormalLayout(card)) return Collections.emptyList();
        String version = providerVersion();
        if (version == null) return Collections.emptyList();
        layoutForScan(card);
        return tree.buttons(card.view, version, card.validReading, icons);
    }

    boolean bindButton(Card card, WidgetTree.Button original, String action, String lockState) {
        if (card != primary()) return false;
        WidgetTree.Button current = null;
        for (WidgetTree.Button button : buttons(card)) {
            if (button.slot().equals(original.slot()) && button.fingerprint().equals(original.fingerprint())) {
                current = button;
                break;
            }
        }
        if (current == null || !current.role().isEmpty() || current.match() != null || config.recognizedIconsOnly()) return false;
        String fingerprint = current.fingerprint();
        if (config.slotMode == BrandConfig.SlotMode.CONFIGURABLE) {
            Binding replacement = null;
            if (!action.isEmpty()) {
                String[] evidence = lockState.split(":", -1);
                Binding neutral = LynkWidgets.binding(current);
                if (neutral == null || evidence.length != 2 || !LynkMark.CATEGORIES.contains(evidence[0])) return false;
                replacement = new Binding(current.slot(), fingerprint, neutral.action(), "",
                        new LynkMark(current.slot(), fingerprint, current.label(), evidence[0], evidence[1]));
            }
            card.bindings.removeIf(binding -> binding.slot().equals(original.slot()));
            if (replacement != null) card.bindings.add(replacement);
            LynkWidgets.SlotHistory history = card.lynkSlots.get(original.slot());
            if (history != null) {
                history.label = "";
                history.markInvalidatedAt = -1;
            }
            persist();
            onChange.accept(card.id);
            return true;
        }
        card.bindings.removeIf(binding -> binding.slot.equals(original.slot())
                && (action.isEmpty() || binding.fingerprint.equals(fingerprint) || !binding.action.equals(action)));
        if (!action.isEmpty()) {
            card.bindings.add(new Binding(original.slot(), fingerprint, action, lockState));
        }
        persist();
        onChange.accept(card.id);
        return true;
    }

    @Override public VehicleStatus read() {
        Card card = primary();
        return card == null ? VehicleStatus.EMPTY : card.latest;
    }

    CarImage.Packaged carImage() {
        Card card = primary();
        if (card == null || !hasNormalLayout(card) || tree.loading(card.view)
                || config == BrandConfig.ZEEKR && !card.validReading) return null;
        if (card.carImageRevision != card.view.revision) {
            layoutForScan(card);
            var view = tree.vehicleImage(card.view);
            CarImage.Packaged extracted = CarImage.extract(view);
            if (extracted != null) {
                card.carImage = extracted;
                card.carImageRevision = card.view.revision;
                card.carImageCache.remember(extracted);
            }
        }
        return card.carImage;
    }

    CarImage.Packaged carImage(String hash) {
        Card card = primary();
        return card == null ? null : card.carImageCache.get(hash);
    }

    Map<String, CarImage.Packaged> controlIcons(Map<CarAction, Control> controls, Boolean themeDay) {
        Card card = primary();
        if (card == null || !hasNormalLayout(card) || tree.loading(card.view) || controls == null || controls.isEmpty()) {
            return Map.of();
        }
        if (card.controlIconsRevision == card.view.revision
                && java.util.Objects.equals(card.controlIconsDay, themeDay)) {
            return card.controlIcons;
        }
        layoutForScan(card);
        Map<String, CarImage.Packaged> extracted = new LinkedHashMap<>();
        List<WidgetTree.Button> buttons = buttons(card);
        for (Map.Entry<CarAction, Control> entry : controls.entrySet()) {
            Target target = entry.getValue().target();
            WidgetTree.Button button = target == null ? null : findButton(buttons, target);
            View iconView = button == null ? null : button.iconView();
            if (iconView == null) continue;
            CarImage.Packaged icon = ControlIcons.extract(iconView, themeDay);
            if (icon == null) continue;
            extracted.put(entry.getKey().id, icon);
            card.controlIconCache.remember(icon);
        }
        card.controlIcons = extracted.isEmpty() ? Map.of() : Collections.unmodifiableMap(extracted);
        card.controlIconsRevision = card.view.revision;
        card.controlIconsDay = themeDay;
        return card.controlIcons;
    }

    CarImage.Packaged controlIcon(String hash) {
        if (hash == null || hash.isEmpty()) return null;
        Card card = primary();
        return card == null ? null : card.controlIconCache.get(hash);
    }

    boolean showsLastReading() {
        Card card = primary();
        return card != null && !card.validReading && card.latest.updatedAt() != 0;
    }

    boolean hasValidReading(int cardId) {
        Card card = primary();
        return card != null && card.id == cardId && card.validReading;
    }

    Card primary() {
        return cards.isEmpty() ? null : cards.values().iterator().next();
    }

    private boolean hasNormalLayout(Card card) {
        return cards.get(card.id) == card && config.normalLayout.equals(card.view.layout);
    }

    boolean canReadControlConfiguration(Card card) {
        return hasNormalLayout(card) && !showsSetup(card) && !showsUnavailable(card)
                && (config.slotMode == BrandConfig.SlotMode.CONFIGURABLE || card.validReading)
                && providerVersion() != null && !tree.loading(card.view) && !tree.confirmationVisible(card.view);
    }

    Set<String> visibleControlSlots(Card card) {
        Set<String> slots = new HashSet<>();
        for (String slot : config.slots) {
            if (tree.slotVisible(card.view, slot)) slots.add(slot);
        }
        return slots;
    }

    private StatusPush recordReading(Card card, long receivedAt) {
        if (showsUnavailable(card) || config.recognizedIconsOnly() && showsSetup(card)) {
            card.latest = VehicleStatus.EMPTY;
            card.validReading = false;
            card.confirmReadingAt(0L);
            card.lockReadingSignature = "";
            card.lastMapped = Map.of();
            for (LynkWidgets.SlotHistory slot : card.lynkSlots.values()) slot.label = "";
            card.clearImages();
            if (refresh != null && refresh.card == card) finishRefresh("blocked", "当前卡片没有可读取的车辆");
            return null;
        }
        boolean normal = hasNormalLayout(card);
        boolean primaryKeyCard = card == primary() && (config == BrandConfig.GALAXY || config == BrandConfig.LYNKCO);
        if (normal && primaryKeyCard) watchPrimaryRefresh(card);
        boolean responding = refresh != null && refresh.card == card && card.view.revision > refresh.revision;
        if (normal && tree.loading(card.view)) {
            if (responding) {
                refresh.sawLoading = tree.refreshLoading(card.view);
                if (refresh.waitingForButton && refresh.sawLoading) waitForRefreshResult();
            }
            if (primaryKeyCard) {
                card.validReading = false;
                return null;
            }
        }
        long readingAt = receivedAt > 0L ? receivedAt : System.currentTimeMillis();
        VehicleStatus update = normal ? tree.read(card.view, readingAt, ZoneId.systemDefault())
                : VehicleStatus.EMPTY;
        long previousTime = card.latest.updatedAt();
        String previousLockSignature = card.lockReadingSignature;
        card.validReading = update.updatedAt() != 0 && update.updatedAt() >= previousTime;
        if (!card.validReading) {
            if (responding) retryLynkRefreshButton(card);
            return null;
        }
        String lockSignature = normal && primaryKeyCard ? lockReadingSignature(card) : "";
        boolean lockStateFlipped = !previousLockSignature.isEmpty() && !lockSignature.isEmpty()
                && !lockSignature.equals(previousLockSignature);
        card.lockReadingSignature = lockSignature;
        card.latest = update;
        boolean canLogPush = primaryKeyCard && receivedAt > 0L && update.updatedAt() <= receivedAt;
        if (!responding) {
            boolean newReading = lockStateFlipped
                    || update.updatedAt() > previousTime
                            && (previousTime > 0L || receivedAt - update.updatedAt() <= PHONE_KEY_LOCK_MAX_AGE_MS);
            if (!canLogPush || refresh != null || !newReading) return null;
            // Date same-minute lock flips and minute-boundary recent pushes by receipt time.
            card.confirmReadingAt(confirmedLivePush(previousTime, update.updatedAt(), receivedAt, lockStateFlipped)
                    ? receivedAt : 0L);
            return new StatusPush(receivedAt, update.updatedAt());
        }
        if (refreshResponseConfirmed(refresh.previousTime, update.updatedAt(), refresh.sawLoading || lockStateFlipped)) {
            boolean passive = refresh.observedPassively;
            if (config == BrandConfig.GALAXY || config == BrandConfig.LYNKCO) {
                card.confirmReadingAt(receivedAt);
            }
            finishRefresh("refreshed", update.updatedAt() > refresh.previousTime
                    ? "已收到更新的车况" : "官方车况刷新已完成");
            return canLogPush && passive ? new StatusPush(receivedAt, update.updatedAt()) : null;
        } else {
            refresh.receivedSameTime = true;
            retryLynkRefreshButton(card);
        }
        return null;
    }

    static boolean refreshResponseConfirmed(long previousTime, long reportedTime, boolean sawLoading) {
        return reportedTime > 0 && (reportedTime > previousTime || sawLoading && reportedTime == previousTime);
    }

    static boolean confirmedCurrentPush(long previous, long reported, long received) {
        return previous > 0L && reported > previous && reported <= received && reported / 60_000L == received / 60_000L;
    }

    static boolean confirmedLivePush(long previous, long reported, long received, boolean lockStateFlipped) {
        if (confirmedCurrentPush(previous, reported, received)) return true;
        if (previous <= 0L || reported > received) return false;
        long age = received - reported;
        if (reported > previous && age <= 75_000L) return true;
        return lockStateFlipped && reported >= previous && age <= 90_000L;
    }

    private String lockReadingSignature(Card card) {
        StringBuilder out = new StringBuilder();
        if (config == BrandConfig.GALAXY) {
            for (WidgetTree.Button button : buttons(card)) {
                if (!button.role().isEmpty() || button.match() == null
                        || button.match().action() != CarAction.LOCK) continue;
                if (out.length() > 0) out.append('|');
                out.append(button.slot()).append(':').append(button.fingerprint()).append(':')
                        .append(button.match().lockState());
            }
            return out.toString();
        }
        if (config == BrandConfig.LYNKCO) {
            String version = providerVersion();
            if (version == null) return "";
            layoutForScan(card);
            for (WidgetTree.LynkSlotScan scan : tree.lynkSlots(card.view, version)) {
                if (!scan.visible() || LynkWidgets.actionForSlot(scan.slot()) != CarAction.LYNK_UNLOCK) continue;
                WidgetTree.Button button = scan.button();
                if (out.length() > 0) out.append('|');
                out.append(scan.slot()).append(':')
                        .append(button == null ? "" : button.fingerprint() + ":" + button.label()).append(':')
                        .append(scan.evidence().kind());
            }
            return out.toString();
        }
        return "";
    }

    @Override public Map<CarAction, Control> resolve() {
        Card card = primary();
        if (card == null || !hasNormalLayout(card)) return Collections.emptyMap();
        if (config.slotMode == BrandConfig.SlotMode.CONFIGURABLE) {
            layoutForScan(card);
            return lynkControls(card, tree.lynkSlots(card.view, providerVersion()), true);
        }
        Map<CarAction, Control> result = new LinkedHashMap<>();
        boolean loading = tree.loading(card.view);
        if (loading || tree.confirmationVisible(card.view)) {
            Control paused = loading ? new Control(null, "加载中", "loading", "") : WAITING_FOR_WIDGET;
            for (CarAction action : card.lastMapped.values()) result.put(action, paused);
            return result;
        }

        Map<CarAction, Control> live = new LinkedHashMap<>();
        Map<String, CarAction> liveSlots = new LinkedHashMap<>();
        List<WidgetTree.Button> buttons = buttons(card);
        for (WidgetTree.Button button : buttons) {
            if (!button.role().isEmpty()) continue;
            Binding binding = card.binding(button);
            CarAction action = binding == null ? null : CarAction.fromId(binding.action());
            if (action == null || live.containsKey(action)) continue;

            String title = action.label;
            String lockState = "";
            String blockedReason = "";
            ControlDirection direction = button.match() == null ? null : button.match().direction();
            if (action == CarAction.LOCK) {
                lockState = binding.lockState();
                blockedReason = LockControl.blockedReason(lockState);
                direction = ControlDirection.forLockState(lockState);
                if (direction == ControlDirection.UNLOCK) title = "解锁车门";
                if (direction == ControlDirection.LOCK) title = "上锁车门";
            } else if (action.isWindow()) {
                WindowControl.Decision decision = WindowControl.resolve(direction);
                direction = decision.direction();
                blockedReason = decision.blockedReason();
                if (direction == ControlDirection.CLOSE) title = "关闭车窗";
            } else if (action.isSwitch()) {
                if (direction == null) blockedReason = "请在手机核对" + action.label + "开关状态";
                else title = (direction == ControlDirection.OPEN ? "开启" : "关闭") + action.label;
            }
            Target target = target(card, button, title, lockState, direction, 0);
            boolean unknown = !blockedReason.isEmpty()
                    && (action == CarAction.LOCK || action.isWindow() || action.isSwitch())
                    && direction == null;
            live.put(action, new Control(target, blockedReason, unknown ? "unknown" : "", ""));
            liveSlots.put(button.slot(), action);
        }

        Map<String, CarAction> mapped = new LinkedHashMap<>();
        for (String slot : config.slots) {
            CarAction action = liveSlots.get(slot);
            Control control;
            if (action != null) {
                control = live.get(action);
            } else {
                action = card.lastMapped.get(slot);
                if (action == null || live.containsKey(action) || !tree.slotVisible(card.view, slot)) continue;
                control = tree.slotLoading(card.view, slot)
                        ? new Control(null, "加载中", "loading", "")
                        : new Control(null, "状态未知，请在官方 App 核对", "unknown", "");
            }
            mapped.put(slot, action);
            result.put(action, control);
        }
        card.lastMapped = mapped;
        blockLoadingFunctions(result);
        return result;
    }

    private static void blockLoadingFunctions(Map<CarAction, Control> controls) {
        Set<String> loading = new HashSet<>();
        controls.forEach((action, control) -> {
            if ("loading".equals(control.slotState())) loading.add(ControlDispatches.function(action, control));
        });
        if (loading.isEmpty()) return;
        controls.replaceAll((action, control) -> control.ready() && loading.contains(ControlDispatches.function(action, control))
                ? new Control(control.target(), "同一功能正在处理中", "loading", control.slotLabel()) : control);
    }

    private Map<CarAction, Control> lynkControls(Card card, List<WidgetTree.LynkSlotScan> scans, boolean update) {
        Map<CarAction, Control> result = new LinkedHashMap<>();
        Map<String, CarAction> mapped = new LinkedHashMap<>();
        boolean paused = tree.loading(card.view) || tree.confirmationVisible(card.view);
        boolean marksChanged = false;
        for (WidgetTree.LynkSlotScan scan : scans) {
            String slot = scan.slot();
            LynkWidgets.SlotHistory history = update
                    ? card.lynkSlots.computeIfAbsent(slot, name -> new LynkWidgets.SlotHistory()) : card.lynkSlots.get(slot);
            if (!scan.visible() && !(paused && card.lastMapped.containsKey(slot))) {
                if (update) history.label = "";
                continue;
            }
            CarAction action = LynkWidgets.actionForSlot(slot);
            mapped.put(slot, action);
            WidgetTree.Button button = scan.button();
            if (update && button != null) {
                if (history.observe(button.fingerprint())) {
                    history.signatureChangedAt = card.view.revision;
                    card.controlIconsRevision = -1;
                }
                boolean removed = card.bindings.removeIf(binding -> binding.mark() != null && binding.slot().equals(slot)
                        && binding.mark().observe(slot, button.fingerprint(), button.label()) == LynkMark.Observation.SIGNATURE_CHANGED);
                if (removed) {
                    history.label = "";
                    history.markInvalidatedAt = card.view.revision;
                    marksChanged = true;
                }
            }
            Binding binding = button == null ? null : card.binding(button);
            LynkMark mark = binding == null ? null : binding.mark();
            LynkWidgets.SlotState state = LynkWidgets.slotState(tree, card.view, slot, button, mark != null);
            if (state == LynkWidgets.SlotState.READY && scan.evidence().conflict()) state = LynkWidgets.SlotState.UNKNOWN;
            if (state != LynkWidgets.SlotState.READY) {
                boolean unknown = state == LynkWidgets.SlotState.UNKNOWN;
                String reason = unknown ? "状态未知，请在领克 App 核对"
                        : state == LynkWidgets.SlotState.LOADING ? "加载中" : WAITING_FOR_WIDGET.blockedReason();
                String label = history == null ? "" : history.label;
                if (unknown) {
                    // A partial scan can establish a category, but only current, visible evidence is shown.
                    label = switch (scan.result()) {
                        case NO_DRAWABLE, NO_CURRENT_DRAWABLE, NO_CLICK_TARGET, MULTIPLE_CLICK_TARGETS, RENDER_FAILED ->
                                Target.lynkShortLabel(Target.lynkCategory(scan.evidence().kind()), null);
                        default -> "";
                    };
                    if (update) history.label = "";
                }
                String wireState = unknown && !label.isEmpty() ? LynkWidgets.STATE_UNKNOWN : state.wireValue;
                result.put(action, new Control(null, reason, wireState, label));
                continue;
            }
            String category = mark == null ? "" : mark.category();
            ControlDirection direction = mark == null ? null : ControlDirection.fromId(mark.direction());
            String title = mark != null
                    ? action.label + " · 车主标记：" + category + (direction == null ? " · 请核对方向" : " · " + direction.id)
                    : button.lynkIcon() == null ? action.label : button.lynkIcon().label();
            Target target = target(card, button, title, category, direction, history == null ? 0 : history.generation);
            String label = target.lynkShortLabel();
            if (update) history.label = label;
            result.put(action, new Control(target, "", LynkWidgets.STATE_UNKNOWN, label));
        }
        if (update) {
            card.lastMapped = mapped;
            if (marksChanged) persist();
        }
        blockLoadingFunctions(result);
        return result;
    }

    private Target target(Card card, WidgetTree.Button button, String title, String state,
                          ControlDirection direction, long slotGeneration) {
        return new Target(config.brand, card.id, card.view.revision, button.slot(), button.fingerprint(),
                title, state, direction, button.lynkIcon(), slotGeneration);
    }

    private static WidgetTree.Button findButton(List<WidgetTree.Button> buttons, Target target) {
        for (WidgetTree.Button button : buttons) {
            if (button.role().isEmpty() && target.slot().equals(button.slot())
                    && target.fingerprint().equals(button.fingerprint())) return button;
        }
        return null;
    }

    record PhoneLockCheck(Target target, String reason, boolean needsRefresh, long observedAtWallMs, long revision) {
        PhoneLockCheck(Target target, String reason) { this(target, reason, false, 0L, -1L); }
        PhoneLockCheck(Target target, String reason, boolean needsRefresh) { this(target, reason, needsRefresh, 0L, -1L); }
    }

    long primaryRevision() {
        Card card = primary();
        return card == null ? -1L : card.view.revision;
    }

    String galaxyKeyCardSignature() {
        return galaxyKeyCardSignature(providerIdentity());
    }

    String galaxyKeyCardSignature(String identity) {
        return config == BrandConfig.GALAXY ? keyCardSignature(identity) : "";
    }

    String keyCardSignature(String identity) {
        if (identity == null) return "";
        Card card = primary();
        if (card == null) return "";
        CarImage.Packaged image = carImage();
        return image == null || card.carImageRevision != card.view.revision ? "" : identity + ":" + image.hash();
    }

    static boolean sameAppVersionAndCarImage(String saved, String live) {
        if (saved == null || live == null || saved.isEmpty() || live.isEmpty()) return false;
        if (saved.equals(live)) return true;
        String[] savedParts = saved.split(":");
        String[] liveParts = live.split(":");
        if (savedParts.length == 3 && liveParts.length == 3) {
            return savedParts[0].equals(liveParts[0]) && savedParts[2].equals(liveParts[2]);
        }
        // Tolerate legacy 4-segment signatures (version:updateTime:nightMask:hash) and updateTime refreshes.
        return savedParts.length == 4 && liveParts.length == 3
                && savedParts[0].equals(liveParts[0])
                && savedParts[3].equals(liveParts[2]);
    }

    boolean hasPersistedCard(int cardId) {
        if (cardId == AppWidgetManager.INVALID_APPWIDGET_ID) return false;
        if (cards.containsKey(cardId)) return true;
        try {
            JSONArray saved = new JSONArray(prefs.getString(cardsKey, "[]"));
            for (int i = 0; i < saved.length(); i++) {
                if (saved.getJSONObject(i).optInt("id", AppWidgetManager.INVALID_APPWIDGET_ID) == cardId) {
                    return true;
                }
            }
        } catch (JSONException ignored) {
        }
        return false;
    }

    PhoneLockCheck checkGalaxyPhoneLock(long now) {
        return checkGalaxyPhoneLock(now, (ControlDirection) null);
    }

    PhoneLockCheck checkGalaxyPhoneLock(long now, ControlDirection allowStaleDirection) {
        Card card = primary();
        if (config != BrandConfig.GALAXY || card == null) {
            return new PhoneLockCheck(null, "请先绑定银河官方小组件");
        }
        long observedAtWallMs = freshLockObservedAt(card, now);
        long cachedAt = cachedLockObservedAt(now);
        boolean fallbackValidReading = observedAtWallMs <= 0L
                && KeyLockRefreshCoordinator.canFallbackToStaleState(allowStaleDirection, now, cachedAt);
        if (observedAtWallMs <= 0L && !fallbackValidReading) {
            return new PhoneLockCheck(null, "请刷新银河车况后重新核对车锁", true);
        }
        Control control = resolve().get(CarAction.LOCK);
        if (control == null || !control.ready() || control.target() == null) {
            return new PhoneLockCheck(null, "官方卡片的车锁按钮当前不可用");
        }
        Target target = control.target();
        WidgetTree.Button button = null;
        for (WidgetTree.Button candidate : buttons(card)) {
            if (!candidate.role().isEmpty() || candidate.match() == null
                    || candidate.match().action() != CarAction.LOCK) continue;
            if (button != null) return new PhoneLockCheck(null, "官方卡片有多个车锁按钮，请核对");
            button = candidate;
        }
        if (button == null) return new PhoneLockCheck(null, "官方卡片车锁图标未证实，需核对");
        ControlDirection liveDirection = ControlDirection.forLockState(button.match().lockState());
        if (liveDirection == null || liveDirection != target.direction()
                || !button.slot().equals(target.slot()) || !button.fingerprint().equals(target.fingerprint())) {
            return new PhoneLockCheck(null, "官方卡片车锁方向未证实，需核对");
        }
        if (observedAtWallMs <= 0L) {
            if (liveDirection != allowStaleDirection) {
                return new PhoneLockCheck(null,
                        allowStaleDirection == ControlDirection.UNLOCK
                                ? "请刷新银河车况后重新核对解锁状态" : "请刷新银河车况后重新核对上锁状态",
                        true);
            }
            observedAtWallMs = cachedAt;
        }
        return new PhoneLockCheck(target, "", false, observedAtWallMs, card.view.revision);
    }

    long freshLockObservedAt(Card card, long now) {
        return card.validReading ? lockObservedAt(card.latest.updatedAt(), card.confirmedReadingWall,
                card.confirmedReadingElapsed, now, SystemClock.elapsedRealtime()) : 0L;
    }

    long cachedLockObservedAt(long now) {
        Card card = primary();
        if (card == null || !card.validReading) return 0L;
        long report = card.latest.updatedAt();
        long age = SystemClock.elapsedRealtime() - card.confirmedReadingElapsed;
        return card.confirmedReadingElapsed >= 0L && age >= 0L
                && age <= KeyLockRefreshCoordinator.MAX_STALE_LOCK_AGE_MS && card.confirmedReadingWall <= now
                ? Math.max(card.confirmedReadingWall, report) : report;
    }

    static long lockObservedAt(long reported, long received, long receivedElapsed, long now, long elapsedNow) {
        if (reported <= 0 || reported > now) return 0L;
        long official = now - reported <= PHONE_KEY_LOCK_MAX_AGE_MS ? reported : 0L;
        long age = elapsedNow - receivedElapsed;
        if (received > 0 && received <= now && receivedElapsed >= 0 && age >= 0 && age <= PHONE_KEY_LOCK_MAX_AGE_MS) {
            return Math.max(official, received);
        }
        return official;
    }

    boolean clickAuthorizedControl(CarAction action, Target authorized) {
        Card card = primary();
        if (card == null || card.id != authorized.cardId() || card.view.revision != authorized.revision()) return false;
        Control current = resolve().get(action);
        if (current == null || !current.ready() || !authorized.equals(current.target())) return false;
        WidgetTree.Button button = findButton(buttons(card), authorized);
        return button != null && button.view().performClick();
    }

    record LynkSample(JSONObject details, Map<CarAction, Control> controls) {}

    LynkSample lynkSample(Card card) throws JSONException {
        if (config != BrandConfig.LYNKCO || card == null || card != primary()) return null;
        String version = providerVersion();
        boolean normal = hasNormalLayout(card);
        layoutForScan(card);
        List<WidgetTree.LynkSlotScan> scans = tree.lynkSlots(card.view, normal ? version : null);
        Map<CarAction, Control> controls = normal ? lynkControls(card, scans, false) : Map.of();
        JSONArray slots = new JSONArray();
        for (WidgetTree.LynkSlotScan scan : scans) {
            String slot = scan.slot();
            CarAction action = LynkWidgets.actionForSlot(slot);
            Control control = controls.get(action);
            Target target = control == null ? null : control.target();
            WidgetTree.Button button = scan.button();
            LynkWidgetIcons.Evidence evidence = scan.evidence();
            WidgetTree.LynkNodes nodes = scan.nodes();
            LynkWidgets.SlotHistory history = card.lynkSlots.get(slot);
            String signature = button == null ? "" : button.fingerprint();
            JSONArray marks = new JSONArray();
            for (Binding binding : card.bindings) {
                if (binding.mark() == null || !binding.slot().equals(slot)) continue;
                marks.put(binding.mark().observe(slot, signature,
                        button == null ? "" : button.label()).name());
            }
            slots.put(new JSONObject().put("container", slot).put("action", action.id)
                    .put("scan", scan.result().name()).put("visible", scan.visible())
                    .put("containerCount", nodes.containers()).put("visibleContainerCount", nodes.visibleContainers())
                    .put("iconCount", nodes.icons()).put("visibleIconCount", nodes.visibleIcons())
                    .put("listenerCount", nodes.listeners()).put("clickCount", nodes.clicks())
                    .put("clickNode", scan.clickNode()).put("iconWidth", nodes.width()).put("iconHeight", nodes.height())
                    .put("descriptionSource", scan.descriptionSource()).put("clickDescription", scan.clickDescription())
                    .put("iconDescription", scan.iconDescription()).put("drawableType", evidence.drawableType())
                    .put("currentType", evidence.currentType()).put("iconStatus", evidence.icon().status().name())
                    .put("silhouetteFingerprint", evidence.silhouetteFingerprint()).put("renderFingerprint", scan.renderFingerprint())
                    .put("signature", signature).put("signatureChanged", history != null && history.changedFrom(signature))
                    .put("signatureChangedRevision", history == null ? -1 : history.signatureChangedAt)
                    .put("matchedResources", new JSONArray(evidence.icon().resources()))
                    .put("classificationSource", evidence.source().name()).put("describedCategory", Target.lynkCategory(evidence.descriptionKind()))
                    .put("iconCategory", Target.lynkCategory(evidence.icon().kind()))
                    .put("category", target != null && !target.lockState().isEmpty() ? target.lockState() : Target.lynkCategory(evidence.kind()))
                    .put("vehicleState", "unknown").put("nextAction", target == null || target.direction() == null ? "" : target.direction().id)
                    .put("marks", marks).put("markInvalidatedRevision", history == null ? -1 : history.markInvalidatedAt));
        }
        return new LynkSample(new JSONObject().put("brand", config.brand.name()).put("cardId", card.id)
                .put("provider", config.provider).put("providerVersion", version == null ? JSONObject.NULL : version)
                .put("layout", card.view.layout).put("revision", card.view.revision)
                .put("capturedAt", java.time.ZonedDateTime.now().toString())
                .put("loading", tree.loading(card.view)).put("confirming", tree.confirmationVisible(card.view))
                .put("readings", new JSONObject(tree.lynkReadingTexts(card.view))).put("slots", slots), controls);
    }

    void refresh(RefreshResult result) {
        Card card = primary();
        if (card == null) {
            result.accept("blocked", "请先添加" + config.name + "小组件");
            return;
        }
        watchPrimaryRefresh(card);
        if (refresh != null && refresh.card == card) {
            refresh.waiters.add(result);
            return;
        }
        boolean lynk = config == BrandConfig.LYNKCO;
        if (hasOfficialConfirmation() || lynk && tree.confirmationVisible(card.view)) {
            result.accept("phone_confirm", "请先在手机处理" + config.name + "官方确认");
            return;
        }
        View button = refreshButton(card);
        if (button == null) {
            if (lynk && hasNormalLayout(card) && !tree.loading(card.view)) {
                var waiting = startRefresh(card, LYNK_REFRESH_BUTTON_WAIT_MS);
                waiting.waitingForButton = true;
                waiting.waiters.add(result);
                return;
            }
            result.accept("cached", tree.loading(card.view)
                    ? config.name + "卡片正在获取车况" : "当前卡片没有可用的刷新按钮");
            return;
        }
        startRefresh(card, REFRESH_TIMEOUT_MS).waiters.add(result);
        clickRefresh(button);
    }

    private View refreshButton(Card card) {
        if (config == BrandConfig.LYNKCO) return hasNormalLayout(card) ? tree.lynkRefreshTarget(card.view) : null;
        var button = uniqueRole(card, config.refresh);
        return button == null ? null : button.view();
    }

    private void retryLynkRefreshButton(Card card) {
        if (refresh == null || refresh.card != card || !refresh.waitingForButton || card != primary()) return;
        View button = refreshButton(card);
        if (button == null) return;
        waitForRefreshResult();
        clickRefresh(button);
    }

    private void waitForRefreshResult() {
        refresh.waitingForButton = false;
        main.removeCallbacks(refreshTimeout);
        main.postDelayed(refreshTimeout, REFRESH_TIMEOUT_MS);
    }

    private void clickRefresh(View button) {
        try {
            if (!button.performClick()) finishRefresh("cached", config.name + "卡片刷新按钮暂不可用");
        } catch (RuntimeException unavailable) {
            finishRefresh("cached", config.name + "卡片刷新暂不可用");
        }
    }

    private Refresh startRefresh(Card card, long timeoutMs) {
        refresh = new Refresh(card);
        main.postDelayed(refreshTimeout, timeoutMs);
        return refresh;
    }

    private void watchPrimaryRefresh(Card card) {
        if (refresh == null && card.latest.updatedAt() > 0 && hasNormalLayout(card)
                && tree.refreshLoading(card.view) && !tree.confirmationVisible(card.view)) {
            var observed = startRefresh(card, REFRESH_TIMEOUT_MS);
            observed.sawLoading = true;
            observed.observedPassively = true;
        }
    }

    void cancelRefresh(String note) {
        finishRefresh("blocked", note);
    }

    boolean showingPrimaryRefresh() {
        Card card = primary();
        return refresh != null && refresh.card == card && hasNormalLayout(card) && tree.refreshLoading(card.view);
    }

    private void finishTimedOutRefresh() {
        if (refresh == null) return;
        String note = "刷新超时，尚未取得真实车况";
        if (refresh.waitingForButton) {
            note = "领克右上角刷新控件未提供可点击动作";
        } else if (refresh.receivedSameTime) {
            note = "卡片已回传，车况时间仍为 " + refresh.card.latest.updatedLabel();
        } else if (refresh.card.latest.updatedAt() != 0) {
            note = "刷新超时，仍显示上次车况";
        }
        finishRefresh("cached", note);
    }

    private void finishRefresh(String status, String note) {
        if (refresh == null) return;
        Refresh finished = refresh;
        refresh = null;
        main.removeCallbacks(refreshTimeout);
        for (RefreshResult result : finished.waiters) result.accept(status, note);
    }

    private WidgetTree.Button uniqueRole(Card card, String role) {
        if (!hasNormalLayout(card)) return null;
        layoutForScan(card);
        for (WidgetTree.Button button : tree.buttons(card.view, "", false, icons)) {
            if (role.equals(button.role())) return button;
        }
        return null;
    }

    boolean hasOfficialConfirmation() {
        Card card = primary();
        return card != null && hasOfficialConfirmation(card.id);
    }

    boolean hasOfficialConfirmation(int id) {
        Card card = cards.get(id);
        return card != null && hasNormalLayout(card) && tree.confirmationVisible(card.view);
    }

    Card confirmationCard(int handledId) {
        Card card = primary();
        return card != null && card.id != handledId && officialConfirmation(card) != null ? card : null;
    }

    WidgetTree.OfficialConfirmation officialConfirmation(Card card) {
        if (card == null || card != primary() || !hasNormalLayout(card)) return null;
        layoutForScan(card);
        return tree.confirmation(card.view);
    }

    long revision(Card card) {
        return hasNormalLayout(card) ? card.view.revision : -1;
    }

    private AppWidgetProviderInfo provider() {
        for (AppWidgetProviderInfo info : manager.getInstalledProvidersForPackage(packageName, Process.myUserHandle())) {
            if (providerName.equals(info.provider)) return info;
        }
        return null;
    }

    private String providerVersion() {
        String identity = providerIdentity();
        return identity == null ? null
                : identity + ":" + (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK);
    }

    String providerIdentity() {
        try {
            var info = context.getPackageManager().getPackageInfo(packageName, 0);
            return info.getLongVersionCode() + ":" + info.lastUpdateTime;
        } catch (PackageManager.NameNotFoundException uninstalled) {
            return null;
        }
    }

    private String layoutName(RemoteViews views) {
        if (views == null || !packageName.equals(views.getPackage())) return "";
        try {
            return context.getPackageManager().getResourcesForApplication(packageName)
                    .getResourceEntryName(views.getLayoutId());
        } catch (PackageManager.NameNotFoundException | Resources.NotFoundException unavailable) {
            return "";
        }
    }

    static int screenPaddingDp(Context context) {
        return Math.min(20, Math.max(4, (context.getResources().getConfiguration().screenWidthDp - 330) / 2));
    }

    private int widthDp() {
        return Math.max(1, context.getResources().getConfiguration().screenWidthDp - 2 * screenPaddingDp(context));
    }

    private Bundle widgetOptions() {
        int width = widthDp();
        Bundle options = new Bundle();
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width);
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width);
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, heightDp);
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, heightDp);
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN);
        return options;
    }

    private void addCard(int id, AppWidgetProviderInfo info, List<Binding> bindings) {
        HostedView view = (HostedView) host.createView(context, id, info);
        view.setPadding(0, 0, 0, 0);
        Card card = new Card(id, view, bindings);
        cards.put(id, card);
        layoutForScan(card);
        recordReading(card, 0L);
    }

    private void layoutForScan(Card card) {
        if (card.view.getWidth() > 0 && card.view.getHeight() > 0 && !card.view.isLayoutRequested()) return;
        // A widget update can replace the controls before the next layout pass.
        int width = card.view.getWidth() > 0 ? card.view.getWidth() : dp(widthDp());
        int height = card.view.getHeight() > 0 ? card.view.getHeight() : dp(heightDp);
        int left = card.view.getLeft();
        int top = card.view.getTop();
        card.view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        card.view.layout(left, top, left + width, top + height);
    }

    private int dp(int size) {
        return Math.round(context.getResources().getDisplayMetrics().density * size);
    }

    void restore() {
        if (!cards.isEmpty()) return;
        try {
            JSONArray saved = new JSONArray(prefs.getString(cardsKey, "[]"));
            for (int i = 0; i < saved.length(); i++) {
                JSONObject entry = saved.getJSONObject(i);
                int id = entry.getInt("id");
                AppWidgetProviderInfo info = manager.getAppWidgetInfo(id);
                if (info == null || !providerName.equals(info.provider)) continue;
                JSONArray entries = entry.getJSONArray("bindings");
                List<Binding> bindings = new ArrayList<>();
                for (int j = 0; j < entries.length(); j++) {
                    JSONObject item = entries.getJSONObject(j);
                    String slot = item.optString("slot");
                    if (!slot.isEmpty()) bindings.add(new Binding(slot, item.getString("fingerprint"),
                            item.getString("action"), item.optString("lockState"),
                            item.has("category") ? new LynkMark(slot, item.getString("fingerprint"), item.optString("description"),
                            item.getString("category"), item.optString("direction")) : null));
                }
                addCard(id, info, bindings);
            }
        } catch (JSONException corrupt) {
            android.util.Log.w("GalaxyWidgets", "Could not read local widget bindings", corrupt);
        }
    }

    private void persist() {
        try {
            JSONArray data = new JSONArray();
            for (Card card : cards.values()) {
                JSONArray entries = new JSONArray();
                for (Binding binding : card.bindings) {
                    JSONObject item = new JSONObject().put("slot", binding.slot).put("fingerprint", binding.fingerprint)
                            .put("action", binding.action).put("lockState", binding.lockState);
                    if (binding.mark() != null) item.put("category", binding.mark().category())
                            .put("description", binding.mark().description()).put("direction", binding.mark().direction());
                    entries.put(item);
                }
                data.put(new JSONObject().put("id", card.id).put("bindings", entries));
            }
            prefs.edit().putString(cardsKey, data.toString()).apply();
        } catch (JSONException invalid) {
            throw new IllegalStateException(invalid);
        }
    }
}
