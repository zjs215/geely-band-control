package com.mario.lynkband;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.Button;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.xiaomi.xms.wearable.node.Node;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.FutureTask;

@RunWith(AndroidJUnit4.class)
public class FitnessDevicesTest {
    @Test public void sameModelDevicesStayDistinctAndOpaqueNodeUsesBluetoothPicker() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = instrumentation.getTargetContext();
        Intent intent = new Intent(context, FitnessDevicesActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        FitnessDevicesActivity activity = (FitnessDevicesActivity) instrumentation.startActivitySync(intent);
        try {
            FutureTask<Void> check = new FutureTask<>(() -> {
                Node first = node("node-1234");
                Node second = node("node-5678");
                activity.showNodes(Arrays.asList(first, null, first, second));
                assertEquals(1, matches(activity, "Redmi Watch 6 · 1234").size());
                assertEquals(1, matches(activity, "Redmi Watch 6 · 5678").size());
                activity.showInstallStatus(second, false);
                assertEquals(1, matches(activity, "手表尚未安装小领通").size());
                assertEquals(1, matches(activity, "手动选择目标手表").size());
                ((Button) matches(activity, "选择 RPK").get(0)).performClick();
                assertTrue(activity.isFinishing());
                return null;
            });
            instrumentation.runOnMainSync(check);
            check.get();
        } finally {
            instrumentation.runOnMainSync(activity::finish);
        }
    }

    private static Node node(String id) {
        Node node = new Node(id, "Redmi Watch 6");
        node.id = id;
        node.name = "Redmi Watch 6";
        return node;
    }

    private static ArrayList<View> matches(Activity activity, String text) {
        ArrayList<View> matches = new ArrayList<>();
        activity.getWindow().getDecorView().findViewsWithText(matches, text, View.FIND_VIEWS_WITH_TEXT);
        return matches;
    }
}
