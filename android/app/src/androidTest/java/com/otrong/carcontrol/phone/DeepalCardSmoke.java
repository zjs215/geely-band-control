package com.otrong.carcontrol.phone;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Resources;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.RemoteViews;
import android.widget.TextView;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Replays widget views using the installed Deepal package's resources and local click listeners. */
@SuppressLint("DiscouragedApi")
final class DeepalCardSmoke {
    private static final BrandConfig BRAND = BrandConfig.DEEPAL;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long RECEIVED_AT = Instant.parse("2026-12-01T09:00:00Z").toEpochMilli();

    static String exercise(Context context) throws Exception {
        var packages = context.getPackageManager();
        var info = packages.getPackageInfo(BRAND.packageName, 0);
        var resources = packages.getResourcesForApplication(BRAND.packageName);
        var tree = new WidgetTree(BRAND);
        var icons = new WidgetIcons(BRAND);
        List<String> prefixes = List.of("", "night_", "follow_system_");
        for (String prefix : prefixes) {
            String layout = prefix + BRAND.normalLayout;
            expect(BRAND.isNormalLayout(layout), "Expected medium layout " + layout);
            ViewGroup root = (ViewGroup) new RemoteViews(BRAND.packageName, id(resources, layout, "layout"))
                    .apply(context, new FrameLayout(context));
            View guest = view(root, resources, "flNotLoginView");
            View owner = view(root, resources, "rlLoginView");
            guest.setVisibility(View.VISIBLE);
            owner.setVisibility(View.GONE);
            expect(tree.showsGuest(root), "Guest panel must be detected");
            expect(tree.read(root, RECEIVED_AT, ZONE).equals(VehicleStatus.EMPTY), "Guest readings");
            expect(tree.buttons(root, layout, true, icons).isEmpty(), "Guest controls");

            guest.setVisibility(View.GONE);
            owner.setVisibility(View.VISIBLE);
            expect(tree.read(root, RECEIVED_AT, ZONE).equals(VehicleStatus.EMPTY), "Widget template is empty");
            ((TextView) view(root, resources, "tvWidgetPowerMileage")).setText("119");
            ((TextView) view(root, resources, "tvWidgetOilAmount")).setText("129");
            ((TextView) view(root, resources, "tvWidgetTime")).setText("16:54");
            ((ProgressBar) view(root, resources, "pbWidgetBattery")).setProgress(64);
            VehicleStatus status = tree.read(root, RECEIVED_AT, ZONE);
            expect(Integer.valueOf(119).equals(status.electricKm()) && Integer.valueOf(129).equals(status.fuelKm()),
                    "Separate electric and fuel ranges");
            expect(status.totalKm() == null && Integer.valueOf(64).equals(status.electricPercent()), "Battery");
            expect(status.updatedAt() == RECEIVED_AT - 6 * 60_000, "Displayed time");

            var clicks = new AtomicInteger();
            for (BrandConfig.Slot slot : BRAND.slotModels) {
                view(root, resources, slot.container()).setOnClickListener(v -> clicks.incrementAndGet());
            }
            view(root, resources, BRAND.refresh).setOnClickListener(v -> clicks.incrementAndGet());
            layout(root);
            expect(tree.buttons(root, layout, false, icons).stream().allMatch(b -> !b.role().isEmpty()),
                    "Control slots require a valid reading");
            List<WidgetTree.Button> buttons = tree.buttons(root, layout, true, icons);
            expect(buttons.stream().anyMatch(b -> b.role().equals(BRAND.refresh)), "Refresh node");
            expectMatch(buttons, "llCarFirstBtn", new WidgetIcons.Match(CarAction.LOCK, WidgetTree.LOCKED));
            expectMatch(buttons, "llCarSecondBtn", new WidgetIcons.Match(CarAction.FIND, ""));
            expectMatch(buttons, "llCarThirdBtn", new WidgetIcons.Match(CarAction.CLIMATE, "", ControlDirection.OPEN));
            expectMatch(buttons, "llCarFourthBtn", new WidgetIcons.Match(CarAction.WINDOW_TOGGLE, ""));

            // These buttons are configurable, so match the current rendering instead of its slot number.
            ImageView first = (ImageView) view(root, resources, "ivCarFirstBtn");
            first.setImageResource(id(resources, prefix + "icon_widget_car_air_conditioning_open", "drawable"));
            ImageView third = (ImageView) view(root, resources, "ivCarThirdBtn");
            third.setImageResource(id(resources, prefix + "icon_widget_car_lock_open", "drawable"));
            ImageView fourth = (ImageView) view(root, resources, "ivCarFourthBtn");
            fourth.setImageResource(id(resources, prefix + "icon_widget_car_window_open", "drawable"));
            List<WidgetTree.Button> remapped = tree.buttons(root, layout, true, icons);
            expectMatch(remapped, "llCarFirstBtn", new WidgetIcons.Match(CarAction.CLIMATE, "", ControlDirection.CLOSE));
            expectMatch(remapped, "llCarThirdBtn", new WidgetIcons.Match(CarAction.LOCK, WidgetTree.UNLOCKED));
            expectMatch(remapped, "llCarFourthBtn", new WidgetIcons.Match(CarAction.WINDOW_TOGGLE, ""));
            fourth.setImageDrawable(null);
            expect(tree.buttons(root, layout, true, icons).stream().noneMatch(b -> b.match() != null
                    && b.match().action() == CarAction.WINDOW_TOGGLE), "Unknown or missing window icon");
            expect(clicks.get() == 0, "A scan must never invoke a control");
        }
        return "PASS Deepal " + info.versionName + " medium layout resources, readings and vector controls (3 themes).";
    }

    private static void expectMatch(List<WidgetTree.Button> buttons, String slot, WidgetIcons.Match expected) {
        expect(buttons.stream().anyMatch(b -> b.slot().equals(slot) && expected.equals(b.match())), "Icon in " + slot);
    }

    private static View view(ViewGroup root, Resources resources, String name) {
        View view = root.findViewById(id(resources, name, "id"));
        if (view == null) throw new AssertionError("Missing view " + name);
        return view;
    }

    private static int id(Resources resources, String name, String type) {
        int id = resources.getIdentifier(name, type, BRAND.packageName);
        if (id == 0) throw new AssertionError("Missing " + type + "/" + name);
        return id;
    }

    private static void layout(ViewGroup root) {
        int width = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY);
        int height = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY);
        root.measure(width, height);
        root.layout(0, 0, 800, 400);
    }

    private static void expect(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
