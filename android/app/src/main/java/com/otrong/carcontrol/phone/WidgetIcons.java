package com.otrong.carcontrol.phone;

import android.annotation.SuppressLint;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.widget.ImageView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

final class WidgetIcons {
    private static final int DEEPAL_ICON_SIZE = 48;
    record Match(CarAction action, String lockState, ControlDirection direction) {
        Match(CarAction action, String lockState) {
            this(action, lockState, null);
        }
    }

    private record Icon(Bitmap bitmap, Match match) {}
    private record Catalog(String version, int density, List<Icon> icons) {}

    private final BrandConfig config;
    WidgetIcons(BrandConfig config) { this.config = config; }

    private final Map<Resources, Catalog> catalogs = new WeakHashMap<>();

    Match identify(ImageView image, String version) {
        if (config.iconPrefix == null) return null;
        Drawable drawable = image.getDrawable();
        if (drawable == null || config != BrandConfig.DEEPAL && !(drawable instanceof BitmapDrawable)) return null;
        Resources resources = image.getResources();
        int density = resources.getDisplayMetrics().densityDpi;
        Catalog catalog = catalogs.get(resources);
        if (catalog == null || !catalog.version().equals(version) || catalog.density() != density) {
            catalog = new Catalog(version, density, load(resources));
            catalogs.put(resources, catalog);
        }
        Bitmap bitmap = config == BrandConfig.DEEPAL ? renderIcon(drawable) : ((BitmapDrawable) drawable).getBitmap();
        if (bitmap == null || bitmap.isRecycled()) return null;
        try {
            return uniqueMatch(bitmap, catalog);
        } finally {
            if (config == BrandConfig.DEEPAL) bitmap.recycle();
        }
    }

    private static Match uniqueMatch(Bitmap bitmap, Catalog catalog) {
        Match match = null;
        for (Icon icon : catalog.icons()) {
            if (!bitmap.sameAs(icon.bitmap())) continue;
            if (match != null && !match.equals(icon.match())) return null;
            match = icon.match();
        }
        return match;
    }

    private List<Icon> load(Resources resources) {
        List<Icon> icons = new ArrayList<>();
        if (config == BrandConfig.DEEPAL) {
            addDeepal(icons, resources, new Match(CarAction.LOCK, WidgetTree.LOCKED), "lock");
            addDeepal(icons, resources, new Match(CarAction.LOCK, WidgetTree.UNLOCKED), "lock_open");
            addDeepal(icons, resources, new Match(CarAction.CLIMATE, "", ControlDirection.OPEN), "air_conditioning");
            addDeepal(icons, resources, new Match(CarAction.CLIMATE, "", ControlDirection.CLOSE), "air_conditioning_open");
            addDeepal(icons, resources, new Match(CarAction.FIND, ""), "light_honking", "light_honking_open");
            addDeepal(icons, resources, new Match(CarAction.WINDOW_TOGGLE, ""), "window", "window_open");
            return icons;
        }
        if (config == BrandConfig.ZEEKR) {
            add(icons, resources, new Match(CarAction.LOCK, WidgetTree.LOCKED), "lock");
            add(icons, resources, new Match(CarAction.LOCK, WidgetTree.UNLOCKED), "unlock");
            add(icons, resources, new Match(CarAction.CLIMATE, "", ControlDirection.OPEN), "air");
            add(icons, resources, new Match(CarAction.CLIMATE, "", ControlDirection.CLOSE), "air_open");
            add(icons, resources, new Match(CarAction.FIND, ""), "search");
            add(icons, resources, new Match(CarAction.TRUNK, ""), "back", "back_suv", "back_mpv");
            return icons;
        }
        if (config == BrandConfig.GEELY) {
            add(icons, resources, new Match(CarAction.LOCK, WidgetTree.LOCKED), "black_lock", "white_lock");
            add(icons, resources, new Match(CarAction.LOCK, WidgetTree.UNLOCKED), "black_unlock", "white_unlock");
            add(icons, resources, new Match(CarAction.CLIMATE, "", ControlDirection.OPEN), "black_air", "white_air");
            add(icons, resources, new Match(CarAction.CLIMATE, "", ControlDirection.CLOSE),
                    "black_air_opened", "white_air_opened");
            add(icons, resources, new Match(CarAction.FIND, ""),
                    "black_findcar", "white_findcar", "black_findcar_opened", "white_findcar_opened");
            return icons;
        }
        add(icons, resources, new Match(CarAction.LOCK, WidgetTree.LOCKED),
                "door_lock_off_black", "door_lock_off_white");
        add(icons, resources, new Match(CarAction.LOCK, WidgetTree.UNLOCKED), "door_lock_on");
        addDirectionalVariants(icons, resources, CarAction.CLIMATE, "climate");
        addDirectionalVariants(icons, resources, CarAction.WINDOW_VENT, "ventilate");
        addVariants(icons, resources, CarAction.TRUNK, "trunk");
        add(icons, resources, new Match(CarAction.TRUNK, ""), "trunk_open");
        addVariants(icons, resources, CarAction.FIND, "find_car");
        addDirectionalVariants(icons, resources, CarAction.WINDOW_OPEN, "window");
        addDirectionalVariants(icons, resources, CarAction.HEAT, "fast_heat");
        addDirectionalVariants(icons, resources, CarAction.COOL, "fast_cool");
        addDirectionalVariants(icons, resources, CarAction.PURIFY, "air_clean");
        addDirectionalVariants(icons, resources, CarAction.DEFROST, "defrost");
        addDirectionalVariants(icons, resources, CarAction.SENTRY, "vstd");
        return icons;
    }

    @SuppressLint("DiscouragedApi")
    private void addDeepal(List<Icon> icons, Resources resources, Match match, String... names) {
        for (String prefix : List.of("", "night_", "follow_system_")) {
            for (String name : names) {
                int id = resources.getIdentifier(prefix + config.iconPrefix + name, "drawable", config.packageName);
                if (id == 0) continue;
                try {
                    icons.add(new Icon(renderIcon(resources.getDrawable(id, null)), match));
                } catch (Resources.NotFoundException unavailable) {
                    // This variant is absent from the installed provider.
                }
            }
        }
    }

    private static Bitmap renderIcon(Drawable drawable) {
        Rect bounds = drawable.copyBounds();
        Bitmap bitmap = Bitmap.createBitmap(DEEPAL_ICON_SIZE, DEEPAL_ICON_SIZE, Bitmap.Config.ARGB_8888);
        try {
            drawable.setBounds(0, 0, DEEPAL_ICON_SIZE, DEEPAL_ICON_SIZE);
            drawable.draw(new Canvas(bitmap));
            return bitmap;
        } catch (RuntimeException renderFailed) {
            bitmap.recycle();
            throw renderFailed;
        } finally {
            drawable.setBounds(bounds);
        }
    }

    private void addVariants(List<Icon> icons, Resources resources, CarAction action, String name) {
        add(icons, resources, new Match(action, ""), name + "_off_black", name + "_off_white", name + "_on");
    }

    private void addDirectionalVariants(List<Icon> icons, Resources resources, CarAction action, String name) {
        add(icons, resources, new Match(action, "", ControlDirection.OPEN),
                name + "_off_black", name + "_off_white", name + "_off");
        add(icons, resources, new Match(action, "", ControlDirection.CLOSE),
                name + "_on", name + "_on_black", name + "_on_white",
                name + "_open", name + "_opened", name + "_open_black", name + "_open_white");
    }

    @SuppressLint("DiscouragedApi")
    private void add(List<Icon> icons, Resources resources, Match match, String... names) {
        BitmapFactory.Options unscaled = new BitmapFactory.Options();
        unscaled.inScaled = false;
        TypedValue value = new TypedValue();
        for (String name : names) {
            // Resolve the installed provider's resource names instead of using build-specific IDs.
            int id = resources.getIdentifier(config.iconPrefix + name, "mipmap", config.packageName);
            if (id == 0) id = resources.getIdentifier(config.iconPrefix + name, "drawable", config.packageName);
            if (id == 0) continue;
            try {
                if (resources.getDrawable(id, null) instanceof BitmapDrawable drawable
                        && drawable.getBitmap() != null) {
                    icons.add(new Icon(drawable.getBitmap(), match));
                    resources.getValue(id, value, true);
                    if (value.density != TypedValue.DENSITY_NONE
                            && value.density != resources.getDisplayMetrics().densityDpi) {
                        Bitmap raw = BitmapFactory.decodeResource(resources, id, unscaled);
                        if (raw != null) icons.add(new Icon(raw, match));
                    }
                }
            } catch (Resources.NotFoundException unavailable) {
                // A missing variant can still be marked manually for the current card.
            }
        }
    }
}
