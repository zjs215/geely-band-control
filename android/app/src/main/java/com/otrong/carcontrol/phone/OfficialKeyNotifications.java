package com.otrong.carcontrol.phone;

import android.app.Notification;
import android.app.PendingIntent;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.RemoteViews;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.Map;
import java.util.Set;

/** Tracks current official key notifications only. All calls run on the main thread. */
final class OfficialKeyNotifications {
    private static final Pattern ENGLISH_LOCK_STATE = Pattern.compile(
            "(?:(?:vehicle|car|doors?) (?:is |are )?)?(locked|unlocked)[.!]?");
    private static final Pattern NEGATED_UNLOCK = Pattern.compile("\\b(?:not|never) (?:yet )?unlocked\\b");
    private final String officialPackage;
    OfficialKeyNotifications() { this(BrandConfig.GALAXY.packageName); }
    OfficialKeyNotifications(String officialPackage) { this.officialPackage = officialPackage; }
    private final Map<String, KeyNotice> notices = new LinkedHashMap<>();
    private final Set<String> officialPosts = new LinkedHashSet<>();

    record Button(PendingIntent intent, View view) {
        boolean send() throws PendingIntent.CanceledException {
            if (intent != null) {
                intent.send();
                return true;
            }
            return view.performClick();
        }
    }

    record KeyNotice(Button unlock, Button lock, boolean ready, String deviceAddress, long postedAt, Boolean lockState) {
        KeyNotice(Button unlock, Button lock, boolean ready, String deviceAddress, long postedAt) {
            this(unlock, lock, ready, deviceAddress, postedAt, null);
        }

        boolean identifies(String address, long now) {
            return ready && !deviceAddress.isEmpty() && deviceAddress.equalsIgnoreCase(address)
                    && postedAt > 0 && now >= postedAt && now - postedAt <= 30_000L;
        }

        Button button(ControlDirection direction) {
            if (!ready || unlock != null && lock != null && unlock.intent() != null
                    && unlock.intent().equals(lock.intent())) return null;
            return switch (direction) {
                case LOCK -> lock;
                case UNLOCK -> unlock;
                default -> null;
            };
        }
    }

    void clear() {
        notices.clear();
        officialPosts.clear();
    }

    void remove(String key) {
        notices.remove(key);
        officialPosts.remove(key);
    }

    @SuppressWarnings("deprecation")
    void update(Context context, StatusBarNotification posted) {
        if (!officialPackage.equals(posted.getPackageName())) return;
        remove(posted.getKey());
        if (!Process.myUserHandle().equals(posted.getUser())
                || Build.VERSION.SDK_INT >= 29 && !officialPackage.equals(posted.getOpPkg())) return;
        try {
            int uid = context.getPackageManager().getPackageUid(officialPackage, 0);
            if (posted.getUid() != uid) return;
            Notification notification = posted.getNotification();
            officialPosts.add(posted.getKey());
            NoticeFields fields = readFields(context, notification.extras, notification.bigContentView);
            if (!fields.recognized() || !fields.hasButtons()) {
                NoticeFields compact = readFields(context, notification.extras, notification.contentView);
                if (compact.recognized()) {
                    if (!fields.recognized() || compact.hasButtons() && compact.ready == fields.ready
                            && compact.disconnected == fields.disconnected) fields = compact;
                    else fields.disconnected |= compact.disconnected;
                }
            }
            if (!fields.recognized()) return;
            EnumMap<ControlDirection, List<Button>> actions = new EnumMap<>(ControlDirection.class);
            if (notification.actions != null) {
                for (Notification.Action action : notification.actions) {
                    if (action == null || action.actionIntent == null || action.actionIntent.getCreatorUid() != uid
                            || !officialPackage.equals(action.actionIntent.getCreatorPackage())) continue;
                    add(actions, direction(action.title), new Button(action.actionIntent, null));
                }
            }
            boolean ready = fields.ready && !fields.disconnected;
            // Some notifications carry only a status label. Only an explicit device identifies the peer.
            Object device = notification.extras == null ? null : notification.extras.getParcelable(BluetoothDevice.EXTRA_DEVICE);
            notices.put(posted.getKey(), new KeyNotice(fields.choose(ControlDirection.UNLOCK, actions),
                    fields.choose(ControlDirection.LOCK, actions), ready,
                    device instanceof BluetoothDevice peer ? peer.getAddress() : "",
                    posted.getPostTime(), fields.lockState));
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            // A missing, replaced or incompatible official app cannot supply a control.
        }
    }

    private NoticeFields readFields(Context context, Bundle extras, RemoteViews remote) {
        NoticeFields fields = new NoticeFields();
        if (extras != null) {
            for (String key : List.of(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT,
                    Notification.EXTRA_BIG_TEXT, Notification.EXTRA_SUB_TEXT)) {
                fields.observeText(extras.getCharSequence(key));
            }
        }
        if (remote != null && officialPackage.equals(remote.getPackage())) {
            try {
                fields.visit(remote.apply(context, new FrameLayout(context)));
            } catch (RuntimeException incompatibleView) {
                // A posting can still expose standard actions and status text.
            }
        }
        return fields;
    }

    boolean ready() {
        KeyNotice notice = singleNotice();
        return notice != null && notice.ready();
    }

    boolean identifies(String address, long now) {
        KeyNotice notice = singleNotice();
        return notice != null && notice.identifies(address, now);
    }

    String status() {
        if (notices.isEmpty()) {
            return officialPosts.isEmpty() ? "未读到银河通知" : "读到银河通知，未识别钥匙状态";
        }
        if (notices.size() != 1) return "存在多条钥匙通知";
        return ready() ? "钥匙已就绪" : "钥匙通知未就绪";
    }

    Button button(ControlDirection direction) {
        KeyNotice notice = singleNotice();
        return notice == null ? null : notice.button(direction);
    }

    long postedAt() {
        KeyNotice notice = singleNotice();
        return notice == null ? 0L : notice.postedAt();
    }

    Boolean explicitLockState() {
        KeyNotice notice = singleNotice();
        return notice == null ? null : notice.lockState();
    }

    private KeyNotice singleNotice() {
        return notices.size() == 1 ? notices.values().iterator().next() : null;
    }

    static ControlDirection direction(CharSequence text) {
        return switch (normalize(text)) {
            case "解锁", "解锁车门", "解锁车辆", "unlock", "unlock doors", "unlock vehicle" -> ControlDirection.UNLOCK;
            case "上锁", "闭锁", "锁车", "lock", "lock doors", "lock vehicle" -> ControlDirection.LOCK;
            default -> null;
        };
    }

    static boolean readyText(String text) {
        return switch (normalize(text)) {
            case "已连接", "已连接车辆", "车辆已连接", "蓝牙钥匙已连接", "手机钥匙已连接", "连接状态：已连接", "连接状态:已连接" -> true;
            case "connected", "vehicle connected", "connected to vehicle", "digital key connected",
                    "bluetooth key connected", "phone key connected", "connection status: connected" -> true;
            default -> false;
        };
    }

    private static String normalize(CharSequence text) {
        return text == null ? "" : text.toString().strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    static Boolean exactLockState(CharSequence label) {
        String text = normalize(label);
        var english = ENGLISH_LOCK_STATE.matcher(text);
        if (english.matches()) return "locked".equals(english.group(1));
        return switch (text) {
            case "已锁", "已上锁", "已闭锁", "已锁定", "车门已锁", "车辆已上锁", "车辆已闭锁", "车门已闭锁" -> true;
            case "已解锁", "未上锁", "车门已解锁", "车辆已解锁", "车门未上锁", "车辆未上锁" -> false;
            default -> null;
        };
    }

    static Boolean lockStateFromText(CharSequence label) {
        Boolean exact = exactLockState(label);
        if (exact != null) return exact;
        String text = normalize(label);
        if (text.contains("未解锁") || text.contains("没有解锁") || text.contains("还没解锁")
                || text.contains("不是已解锁") || text.contains("解锁失败")
                || text.contains("未锁定") && text.contains("已锁定")
                || NEGATED_UNLOCK.matcher(text).find()) return null;
        boolean locked = text.contains("已上锁") || text.contains("已闭锁") || text.contains("已锁定");
        boolean unlocked = text.contains("已解锁") || text.contains("未上锁");
        if (locked == unlocked) return null;
        return locked;
    }

    private static void add(Map<ControlDirection, List<Button>> slots, ControlDirection direction, Button button) {
        if (direction != null) slots.computeIfAbsent(direction, ignored -> new ArrayList<>()).add(button);
    }

    private static final class NoticeFields {
        final EnumMap<ControlDirection, List<Button>> views = new EnumMap<>(ControlDirection.class);
        final EnumMap<ControlDirection, List<Button>> identifiedViews = new EnumMap<>(ControlDirection.class);
        boolean keyNotice;
        boolean ready;
        boolean disconnected;
        Boolean lockState;
        int lockStatePriority;

        boolean recognized() { return keyNotice && (ready || disconnected); }
        boolean hasButtons() { return !views.isEmpty() || !identifiedViews.isEmpty(); }

        void observeText(CharSequence value) {
            observeText(value, false);
        }

        private void observeText(CharSequence value, boolean knownStatusView) {
            if (value == null) return;
            String text = normalize(value);
            String compact = text.replace(" ", "");
            keyNotice |= compact.contains("蓝牙钥匙") || compact.contains("手机钥匙")
                    || text.contains("bluetooth key") || text.contains("digital key") || text.contains("phone key");
            ready |= readyText(text) || readyText(compact);
            disconnected |= compact.contains("未连接") || compact.contains("已断开") || compact.contains("连接中")
                    || text.contains("disconnected") || text.contains("not connected") || text.contains("connecting");
            Boolean exact = exactLockState(text);
            Boolean parsed = exact != null ? exact : lockStateFromText(text);
            if (parsed == null) return;
            int priority = knownStatusView ? 3 : exact != null ? 2 : 1;
            if (priority > lockStatePriority) {
                lockStatePriority = priority;
                lockState = parsed;
            } else if (priority == lockStatePriority && !parsed.equals(lockState)) {
                lockState = null;
            }
        }

        void visit(View view) {
            if (view == null || view.getVisibility() != View.VISIBLE) return;
            String id = "";
            if (view.getId() != View.NO_ID) {
                try {
                    id = view.getResources().getResourceEntryName(view.getId());
                } catch (android.content.res.Resources.NotFoundException ignored) {
                    // Some rendered views have generated IDs.
                }
            }
            switch (id) {
                case "notif_tv_status_conn" -> { keyNotice = true; ready = true; }
                case "notif_layout_lock_unlock" -> { keyNotice = true; ready = true; }
                case "notif_tv_status_disconn", "notif_tv_status_no" -> { keyNotice = true; disconnected = true; }
                case "notif_tv_lock", "notif_tv_unlock" -> keyNotice = true;
                default -> { }
            }
            if (view instanceof TextView text) {
                observeText(text.getText(), "notif_tv_status_conn".equals(id) || idDirection(id) != null);
                if (view.isEnabled() && view.hasOnClickListeners()) {
                    ControlDirection direction = viewDirection(id, text.getText());
                    add(idDirection(id) == null ? views : identifiedViews, direction, new Button(null, view));
                }
            }
            if (view instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) visit(group.getChildAt(i));
            }
        }

        Button choose(ControlDirection direction, Map<ControlDirection, List<Button>> actions) {
            List<Button> identified = identifiedViews.getOrDefault(direction, List.of());
            if (identified.size() == 1) return identified.get(0);
            if (identified.size() > 1) return null;
            List<Button> standard = actions.getOrDefault(direction, List.of());
            if (standard.size() == 1) return standard.get(0);
            List<Button> rendered = views.getOrDefault(direction, List.of());
            return rendered.size() == 1 ? rendered.get(0) : null;
        }
    }

    static ControlDirection viewDirection(String id, CharSequence label) {
        ControlDirection text = direction(label);
        ControlDirection resource = idDirection(id);
        if (text != null && resource != null && text != resource) return null;
        return resource != null ? resource : text;
    }

    private static ControlDirection idDirection(String id) {
        return switch (id) {
            case "notif_tv_lock" -> ControlDirection.LOCK;
            case "notif_tv_unlock" -> ControlDirection.UNLOCK;
            default -> null;
        };
    }
}
