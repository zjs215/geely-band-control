package com.mario.lynkband;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.widget.ImageView;
import androidx.test.platform.app.InstrumentationRegistry;
import com.mario.lynkband.transport.ControlCategory;
import org.junit.Test;
import static org.junit.Assert.*;

public class CardTypeSwitchTest {
    @Test public void reloadsTypeForChangedIconAndVehicleInSameSlot() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Resources base = context.getResources();
        Resources glyphs = new Resources(base.getAssets(), base.getDisplayMetrics(), base.getConfiguration()) {
            @Override public int getIdentifier(String name, String type, String pkg) {
                if ("ic_ck_js_off".equals(name)) return android.R.drawable.ic_lock_lock;
                if ("ic_ck_kt_on".equals(name)) return android.R.drawable.ic_menu_compass;
                return 0;
            }
        };
        ImageView icon = new ImageView(new ContextWrapper(context) {
            @Override public Resources getResources() { return glyphs; }
        });
        WristApp app = (WristApp) context.getApplicationContext();
        String a = "test/card/car-a/fr_unlock", b = "test/card/car-b/fr_unlock";
        CardContent.Slot lock = slot(icon, a, "lock"), climate = slot(icon, a, "climate");
        icon.setImageDrawable(glyphs.getDrawable(android.R.drawable.ic_lock_lock, null));
        assertEquals(ControlCategory.LOCK, app.selectedItem(lock));
        icon.setImageDrawable(glyphs.getDrawable(android.R.drawable.ic_menu_compass, null));
        assertEquals(ControlCategory.CLIMATE, app.selectedItem(climate));
        assertEquals("关空调", app.label(climate));
        android.content.SharedPreferences prefs = context.getSharedPreferences("buttonLabels", 0);
        String override = "iconType:" + climate.signature();
        try {
            prefs.edit().putString(override, "OTHER").apply();
            assertEquals(ControlCategory.OTHER, app.selectedItem(climate));
            assertEquals(ControlCategory.CLIMATE, app.selectedItem(slot(icon, b, "climate")));
            assertEquals(ControlCategory.OTHER, app.selectedItem(climate));
            icon.setImageDrawable(new ColorDrawable(Color.RED));
            assertEquals(ControlCategory.OTHER, app.selectedItem(slot(icon, b, "unknown")));
            assertEquals("", app.label(slot(icon, b, "unknown")));
        } finally { prefs.edit().remove(override).apply(); }
    }

    private static CardContent.Slot slot(ImageView icon, String binding, String glyph) {
        return new CardContent.Slot("fr_unlock", binding + "/" + glyph, icon, icon, binding, false, true);
    }
}
