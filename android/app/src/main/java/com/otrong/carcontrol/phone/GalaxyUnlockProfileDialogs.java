package com.otrong.carcontrol.phone;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.otrong.carcontrol.appearance.ThemeDialogs;
import com.otrong.carcontrol.appearance.ThemeStyles;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class GalaxyUnlockProfileDialogs {
    static final int LOCATION_REQUEST = 77;
    private static final String[] DAYS = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};

    private final Activity activity;
    private final ThemeDialogs dialogs;
    private final GalaxyUnlockProfiles profiles;
    private final Runnable onChanged;
    private final boolean galaxy;
    private final Runnable reviewVehicle;
    private final Runnable keyUtility;
    private final BooleanSupplier officialWakeEnabled;
    private final Consumer<Boolean> setOfficialWakeEnabled;
    private Runnable afterLocationPermission;
    private int listScrollY;

    GalaxyUnlockProfileDialogs(Activity activity, ThemeDialogs dialogs, GalaxyUnlockProfiles profiles, Runnable onChanged,
                              boolean galaxy, Runnable reviewVehicle, Runnable keyUtility,
                              BooleanSupplier officialWakeEnabled, Consumer<Boolean> setOfficialWakeEnabled) {
        this.activity = activity;
        this.dialogs = dialogs;
        this.profiles = profiles;
        this.onChanged = onChanged;
        this.galaxy = galaxy;
        this.reviewVehicle = reviewVehicle;
        this.keyUtility = keyUtility;
        this.officialWakeEnabled = officialWakeEnabled;
        this.setOfficialWakeEnabled = setOfficialWakeEnabled;
    }

    AlertDialog show() {
        GarageApp app = (GarageApp) activity.getApplication();
        LinearLayout content = column();
        LinearLayout fallback = surface();
        LinearLayout fallbackRow = row();
        LinearLayout fallbackEdit = group();
        add(fallbackEdit, label("未匹配地点或时段时使用", 16, true, dialogs.palette().ink()), 0);
        add(fallbackEdit, label(actionsLabel(profiles.defaults())), 3);
        add(fallbackEdit, summary("编辑  ›"), 7);
        fallbackRow.addView(fallbackEdit, new LinearLayout.LayoutParams(0, -2, 1));
        add(fallback, fallbackRow, 0);
        add(content, heading("默认方案"), 0);
        add(content, fallback, 8);

        List<GalaxyUnlockProfiles.Profile> places = profiles.profiles();
        TextView enabledCount = summary("");
        LinearLayout placesTitle = row();
        placesTitle.addView(heading("地点方案"), new LinearLayout.LayoutParams(0, -2, 1));
        placesTitle.addView(enabledCount);
        add(content, placesTitle, 20);
        if (places.isEmpty()) {
            LinearLayout empty = surface();
            add(empty, label("按地点和时段选择自动动作，并设置各自的距离。"), 0);
            add(content, empty, 8);
        } else {
            updateEnabledCount(enabledCount);
        }

        ScrollView scroll = scroll(content);
        AlertDialog list = planDialog("自动车锁方案").setView(scroll).setNegativeButton("关闭", null)
                .setPositiveButton("新建方案", (dialog, which) -> {
                    listScrollY = scroll.getScrollY();
                    editProfile(null);
                }).show();
        clickable(fallbackEdit, () -> {
            listScrollY = scroll.getScrollY();
            list.dismiss();
            editDefault();
        });
        for (var profile : places) {
            add(content, profileRow(profile, enabledCount, () -> {
                listScrollY = scroll.getScrollY();
                list.dismiss();
            }), 8);
        }
        LinearLayout key = surface();
        add(key, heading("车辆与权限"), 0);
        if (reviewVehicle != null) {
            add(key, button("核对车机", () -> {
                list.dismiss();
                reviewVehicle.run();
            }), 6);
        }
        add(key, button(galaxy ? "通知授权" : "打开领克 App", keyUtility), 6);
        add(content, key, 18);

        LinearLayout keyWake = surface();
        Switch wake = addActionToggle(keyWake, "允许唤醒官方钥匙", officialWakeEnabled.getAsBoolean());
        wake.setEnabled(reviewVehicle != null);
        wake.setOnCheckedChangeListener((view, enabled) -> setOfficialWakeEnabled.accept(enabled));
        Switch charging = addActionToggle(keyWake, "充电时暂停自动解闭锁", app.pauseKeyWhileCharging());
        charging.setOnCheckedChangeListener((view, enabled) -> app.setPauseKeyWhileCharging(enabled));
        if (galaxy) {
            Switch quickRelock = addActionToggle(keyWake, "短离车快速回解", app.quickRelockEnabled());
            quickRelock.setOnCheckedChangeListener((view, enabled) -> app.setQuickRelockEnabled(enabled));
            add(keyWake, summary("确认车辆已上锁，短暂拉远再靠近时生效。"), 3);
        }
        add(content, keyWake, 8);

        scroll.post(() -> scroll.scrollTo(0, listScrollY));
        return list;
    }

    private LinearLayout profileRow(GalaxyUnlockProfiles.Profile profile, TextView enabledCount, Runnable closeList) {
        LinearLayout card = surface();
        LinearLayout top = row();
        LinearLayout edit = group();
        add(edit, label(profile.name(), 16, true, dialogs.palette().ink()), 0);
        String schedule = switch (profile.periods().size()) {
            case 0 -> "全天生效";
            case 1 -> periodLabel(profile.periods().get(0));
            default -> profile.periods().size() + " 个生效时段";
        };
        add(edit, label(actionsLabel(profile.actions())), 3);
        add(edit, label(schedule), 3);
        if (!profile.nearbyAddress().isEmpty()) {
            TextView address = label(profile.nearbyAddress());
            address.setMaxLines(2);
            address.setEllipsize(TextUtils.TruncateAt.END);
            add(edit, address, 3);
        }
        edit.setMinimumHeight(dp(48));
        edit.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(edit, new LinearLayout.LayoutParams(0, -2, 1));
        Switch enabled = addProfileSwitch(top, "启用" + profile.name(), profile.enabled());
        enabled.setOnCheckedChangeListener((view, checked) -> {
            profiles.setEnabled(profile.id(), checked);
            updateEnabledCount(enabledCount);
            onChanged.run();
        });
        add(card, top, 0);

        TextView editLabel = summary("编辑  ›");
        add(edit, editLabel, 7);
        clickable(edit, () -> {
            closeList.run();
            editProfile(profile.withEnabled(enabled.isChecked()));
        });
        return card;
    }

    private Switch addProfileSwitch(LinearLayout row, String description, boolean checked) {
        Switch enabled = new Switch(dialogs.context());
        enabled.setContentDescription(description);
        enabled.setMinimumHeight(dp(48));
        enabled.setChecked(checked);
        enabled.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{dialogs.palette().accent(), dialogs.palette().muted()}));
        LinearLayout.LayoutParams bounds = new LinearLayout.LayoutParams(-2, -2);
        bounds.setMarginStart(dp(12));
        row.addView(enabled, bounds);
        return enabled;
    }

    private void updateEnabledCount(TextView count) {
        long enabled = profiles.profiles().stream().filter(GalaxyUnlockProfiles.Profile::enabled).count();
        count.setText("已启用 " + enabled + " 项");
    }

    void locationPermissionResult() {
        Runnable pending = afterLocationPermission;
        afterLocationPermission = null;
        if (pending != null) pending.run();
    }

    AlertDialog editDefault() {
        LinearLayout content = column();
        add(content, label("按所选动作启用默认方案，地点或时段未匹配时生效。"), 0);
        ActionEditor actions = addActions(content, profiles.defaults());
        AlertDialog editor = planDialog("默认方案").setView(scroll(content))
                .setNegativeButton("返回", (dialog, which) -> show())
                .setPositiveButton("保存", null).show();
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            var settings = actions.value();
            if (!checkDistances(settings)) return;
            profiles.setDefaults(settings);
            editor.dismiss();
            onChanged.run();
            show();
        });
        returnToListOnBack(editor);
        return editor;
    }

    private static final class Draft {
        GalaxyUnlockProfiles.Point point;
        String nearbyAddress = "";
        final List<GalaxyUnlockProfiles.Period> periods = new ArrayList<>();
        CancellationSignal capture;

        Draft(GalaxyUnlockProfiles.Profile original) {
            if (original != null) {
                point = original.point();
                nearbyAddress = original.nearbyAddress();
                periods.addAll(original.periods());
            }
        }
    }

    AlertDialog editProfile(GalaxyUnlockProfiles.Profile original) {
        Draft draft = new Draft(original);
        LinearLayout content = column();
        EditText name = new EditText(dialogs.context());
        name.setSingleLine(true);
        name.setHint("例如 家里");
        name.setContentDescription("方案名称");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        if (original != null) name.setText(original.name());
        dialogs.styleInput(name);
        name.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        add(content, heading("方案名称"), 0);
        add(content, name, 7);

        LinearLayout location = surface();
        TextView pointLabel = label(draft.point == null ? "尚未标记" : locationSummary("已标记", draft.point));
        add(location, valueRow("地点", null), 0);
        add(location, pointLabel, 5);
        TextView address = label(draft.nearbyAddress);
        address.setVisibility(draft.nearbyAddress.isEmpty() ? View.GONE : View.VISIBLE);
        add(location, address, 4);
        Button mark = button(draft.point == null ? "使用当前位置" : "更新当前位置", null);
        mark.setTextColor(dialogs.palette().accent());
        add(location, mark, 8);
        Button locationHelp = button("", null);
        locationHelp.setVisibility(View.GONE);
        add(location, locationHelp, 6);
        add(content, location, 12);

        var defaults = profiles.defaults();
        ActionEditor actions = addActions(content, original == null
                ? new GalaxyUnlockProfiles.Actions(true, defaults.unlockDbm(), false, defaults.lockDbm())
                : original.actions());
        add(content, heading("生效时段"), 17);
        LinearLayout periods = group();
        add(content, periods, 4);
        Runnable refreshPeriods = () -> showPeriods(periods, draft);
        refreshPeriods.run();
        add(content, button("添加时段", () -> editPeriod(null, period -> {
            draft.periods.add(period);
            refreshPeriods.run();
        }, null)), 6);
        Button remove = original == null ? null : button("删除方案", null);
        if (remove != null) {
            remove.setTextColor(dialogs.palette() == ThemeStyles.DAY ? 0xff9f3543 : 0xffffb1b8);
            add(content, remove, 12);
        }

        AlertDialog editor = planDialog(original == null ? "新建自动车锁方案" : "编辑自动车锁方案")
                .setView(scroll(content)).setNegativeButton("返回", (dialog, which) -> show())
                .setPositiveButton("保存", null).show();
        returnToListOnBack(editor);
        editor.setOnDismissListener(dialog -> {
            afterLocationPermission = null;
            if (draft.capture != null) draft.capture.cancel();
        });
        Runnable capture = () -> capturePoint(editor, draft, mark, pointLabel, locationHelp, address);
        mark.setOnClickListener(view -> {
            if (GalaxyUnlockLocation.allowed(activity)) capture.run();
            else {
                afterLocationPermission = capture;
                activity.requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION_REQUEST);
            }
        });
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (draft.capture != null) {
                message("请等当前位置标记完成");
                return;
            }
            String label = name.getText().toString().trim();
            if (label.isEmpty()) {
                name.setError("请填写方案名称");
                name.requestFocus();
                return;
            }
            if (draft.point == null) {
                message("请先用当前位置标记地点");
                return;
            }
            var settings = actions.value();
            if (!checkDistances(settings)) return;
            String id = original == null ? UUID.randomUUID().toString() : original.id();
            profiles.save(new GalaxyUnlockProfiles.Profile(id, label, draft.point, settings,
                    draft.periods, draft.nearbyAddress, original != null && original.enabled()));
            editor.dismiss();
            onChanged.run();
            show();
        });
        if (remove != null) remove.setOnClickListener(view -> dialogs.builder()
                .setTitle("删除方案").setMessage("删除「" + original.name() + "」的地点、距离和启用时段？")
                .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, which) -> {
                    profiles.remove(original.id());
                    editor.dismiss();
                    onChanged.run();
                    show();
                }).show());
        if (draft.point != null && draft.nearbyAddress.isEmpty()) lookupAddress(editor, draft, address);
        return editor;
    }

    private void capturePoint(AlertDialog editor, Draft draft, Button mark, TextView status, Button help, TextView address) {
        if (!editor.isShowing() || draft.capture != null) return;
        CancellationSignal capture = new CancellationSignal();
        draft.capture = capture;
        mark.setEnabled(false);
        help.setVisibility(View.GONE);
        status.setText("正在获取当前位置…");
        GalaxyUnlockLocation.capture(activity, capture, result -> {
            if (!editor.isShowing() || draft.capture != capture) return;
            draft.capture = null;
            mark.setEnabled(true);
            if (result.reading() != null) {
                draft.point = result.reading().point();
                draft.nearbyAddress = "";
                status.setText(locationSummary("已标记", draft.point));
                mark.setText("更新当前位置");
                lookupAddress(editor, draft, address);
                return;
            }
            String detail = switch (result.failure()) {
                case PERMISSION -> "请允许口袋车控访问位置。";
                case LOCATION_DISABLED -> "系统定位已关闭。";
                case NO_PROVIDER -> "当前没有可用的系统定位来源。";
                case NO_FIX -> "暂未获取到可用位置。可开启 Wi-Fi，或到空旷处重试。";
            };
            status.setText(draft.point == null ? detail : detail + "已保存的地点仍可使用。");
            updateLocationHelp(result.failure(), help, () -> capturePoint(editor, draft, mark, status, help, address));
        });
    }

    private void lookupAddress(AlertDialog editor, Draft draft, TextView address) {
        GalaxyUnlockProfiles.Point point = draft.point;
        address.setText("正在查询附近地址…");
        address.setVisibility(View.VISIBLE);
        GalaxyPlaceAddress.lookup(activity, point, nearby -> {
            if (!editor.isShowing() || activity.isDestroyed() || draft.point != point) return;
            draft.nearbyAddress = nearby;
            address.setText(nearby);
            address.setVisibility(nearby.isEmpty() ? View.GONE : View.VISIBLE);
        });
    }

    private static String locationSummary(String status, GalaxyUnlockProfiles.Point point) {
        return status + " · 精度约 " + Math.round(point.accuracy()) + " 米";
    }

    private void updateLocationHelp(GalaxyUnlockLocation.Failure failure, Button help, Runnable retry) {
        switch (failure) {
            case PERMISSION -> {
                help.setText("打开应用权限设置");
                help.setOnClickListener(view -> openSettings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", activity.getPackageName(), null))));
            }
            case LOCATION_DISABLED -> {
                help.setText("打开系统定位设置");
                help.setOnClickListener(view -> openSettings(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));
            }
            case NO_PROVIDER, NO_FIX -> {
                if (GalaxyUnlockLocation.preciseAllowed(activity)) return;
                help.setText("允许精确位置并重试");
                help.setOnClickListener(view -> {
                    afterLocationPermission = retry;
                    activity.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION_REQUEST);
                });
            }
        }
        help.setVisibility(View.VISIBLE);
    }

    private void openSettings(Intent intent) {
        try {
            activity.startActivity(intent);
        } catch (ActivityNotFoundException unavailable) {
            message("请在系统设置中打开定位或检查口袋车控的位置权限");
        }
    }

    private void showPeriods(LinearLayout container, Draft draft) {
        container.removeAllViews();
        if (draft.periods.isEmpty()) add(container, label("全天生效"), 2);
        for (int i = 0; i < draft.periods.size(); i++) {
            int index = i;
            GalaxyUnlockProfiles.Period period = draft.periods.get(index);
            add(container, button(periodLabel(period) + "  ›", () -> editPeriod(period, updated -> {
                draft.periods.set(index, updated);
                showPeriods(container, draft);
            }, () -> {
                draft.periods.remove(index);
                showPeriods(container, draft);
            })), 6);
        }
    }

    private void editPeriod(GalaxyUnlockProfiles.Period initial, Consumer<GalaxyUnlockProfiles.Period> save, Runnable remove) {
        int[] days = {initial == null ? GalaxyUnlockProfiles.EVERY_DAY : initial.days()};
        int[] start = {initial == null ? 8 * 60 : initial.startMinute()};
        int[] end = {initial == null ? 18 * 60 : initial.endMinute()};
        LinearLayout fields = column();
        Button weekdays = button(dayLabel(days[0]), null);
        weekdays.setOnClickListener(view -> chooseDays(days[0], selected -> {
            days[0] = selected;
            weekdays.setText(dayLabel(selected));
        }));
        add(fields, heading("开始日期"), 0);
        add(fields, weekdays, 6);
        addTime(fields, "开始", start);
        addTime(fields, "结束", end);
        add(fields, label("结束早于开始时，延续到次日。"), 8);
        AlertDialog.Builder builder = planDialog("生效时段").setView(scroll(fields))
                .setNegativeButton("取消", null).setPositiveButton("确定", null);
        if (remove != null) builder.setNeutralButton("移除此时段", (dialog, which) -> remove.run());
        AlertDialog editor = builder.show();
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            var period = new GalaxyUnlockProfiles.Period(days[0], start[0], end[0]);
            if (!period.valid()) {
                message(days[0] == 0 ? "请至少选一天" : "开始和结束时间需不同，全天可移除时段");
                return;
            }
            editor.dismiss();
            save.accept(period);
        });
    }

    private void chooseDays(int days, Consumer<Integer> selected) {
        boolean[] checked = new boolean[DAYS.length];
        for (int i = 0; i < checked.length; i++) checked[i] = (days & (1 << i)) != 0;
        dialogs.builder().setTitle("选择开始日期")
                .setMultiChoiceItems(DAYS, checked, (dialog, which, state) -> checked[which] = state)
                .setNegativeButton("取消", null).setPositiveButton("确定", (dialog, which) -> {
                    int mask = 0;
                    for (int i = 0; i < checked.length; i++) if (checked[i]) mask |= 1 << i;
                    selected.accept(mask);
                }).show();
    }

    private void addTime(LinearLayout fields, String name, int[] value) {
        Button button = button(name + " " + clock(value[0]), null);
        button.setOnClickListener(view -> new TimePickerDialog(dialogs.context(), (picker, hour, minute) -> {
            value[0] = hour * 60 + minute;
            button.setText(name + " " + clock(value[0]));
        }, value[0] / 60, value[0] % 60, true).show());
        add(fields, button, 7);
    }

    private record ActionEditor(Switch unlock, SeekBar unlockDistance, Switch lock, SeekBar lockDistance,
                                Switch pocket, Switch notification) {
        GalaxyUnlockProfiles.Actions value() {
            return new GalaxyUnlockProfiles.Actions(unlock.isChecked(), GalaxyUnlockProfiles.MIN_DBM + unlockDistance.getProgress(),
                    lock.isChecked(), GalaxyUnlockProfiles.MIN_LOCK_DBM + lockDistance.getProgress(),
                    pocket.isChecked(), notification != null && notification.isChecked());
        }
    }

    private ActionEditor addActions(LinearLayout content, GalaxyUnlockProfiles.Actions settings) {
        add(content, heading("自动动作"), 17);
        Switch unlock = addActionToggle(content, "靠近解锁", settings.unlock());
        LinearLayout unlockDistance = group();
        SeekBar unlockSlider = addSensitivity(unlockDistance, "解锁距离", settings.unlockDbm(),
                GalaxyUnlockProfiles.MIN_DBM, GalaxyUnlockProfiles.MAX_DBM);
        Switch pocket = addActionToggle(unlockDistance, "口袋补偿", settings.pocketUnlock());
        if (!PocketDetector.supported(activity)) {
            pocket.setEnabled(false);
            add(unlockDistance, label("口袋补偿需要手机支持接近和运动传感器"), 2);
        }
        add(content, unlockDistance, 0);
        Switch lock = addActionToggle(content, "离开上锁", settings.lock());
        LinearLayout lockDistance = group();
        SeekBar lockSlider = addSensitivity(lockDistance, "上锁距离", settings.lockDbm(),
                GalaxyUnlockProfiles.MIN_LOCK_DBM, GalaxyUnlockProfiles.MAX_LOCK_DBM);
        add(content, lockDistance, 0);
        TextView gap = summary("同时启用时，上锁信号需比解锁弱至少 " + GalaxyUnlockProfiles.MIN_DISTANCE_GAP_DBM + " dBm。");
        add(content, gap, 4);
        LinearLayout route = group();
        Switch notification = null;
        if (galaxy) {
            add(route, heading("控锁方式"), 0);
            notification = addActionToggle(route, "优先官方通知", settings.preferNotification());
            add(route, label("通知按钮可用时优先使用，其余情况使用官方小组件。"), 3);
            add(content, route, 12);
        }
        Runnable showDistances = () -> {
            unlockDistance.setVisibility(unlock.isChecked() ? View.VISIBLE : View.GONE);
            lockDistance.setVisibility(lock.isChecked() ? View.VISIBLE : View.GONE);
            gap.setVisibility(unlock.isChecked() && lock.isChecked() ? View.VISIBLE : View.GONE);
            route.setVisibility(unlock.isChecked() || lock.isChecked() ? View.VISIBLE : View.GONE);
        };
        unlock.setOnCheckedChangeListener((view, checked) -> showDistances.run());
        lock.setOnCheckedChangeListener((view, checked) -> showDistances.run());
        showDistances.run();
        return new ActionEditor(unlock, unlockSlider, lock, lockSlider, pocket, notification);
    }

    private Switch addActionToggle(LinearLayout content, String action, boolean enabled) {
        LinearLayout row = row();
        row.addView(label(action), new LinearLayout.LayoutParams(0, -2, 1));
        Switch toggle = addProfileSwitch(row, action, enabled);
        add(content, row, 4);
        return toggle;
    }

    private boolean checkDistances(GalaxyUnlockProfiles.Actions settings) {
        if (settings.distancesValid()) return true;
        message("上锁距离请设为 " + thresholdLabel(GalaxyUnlockProfiles.maxLockDbm(settings.unlockDbm())) + " 或更远");
        return false;
    }

    private static String actionsLabel(GalaxyUnlockProfiles.Actions actions) {
        List<String> labels = new ArrayList<>();
        if (actions.unlock()) {
            labels.add("解锁 " + thresholdLabel(actions.unlockDbm()));
            if (actions.pocketUnlock()) labels.add("口袋补偿");
        }
        if (actions.lock()) labels.add("上锁 " + thresholdLabel(actions.lockDbm()));
        if (!labels.isEmpty() && actions.preferNotification()) labels.add("优先官方通知");
        return labels.isEmpty() ? "未启用自动动作" : String.join(" · ", labels);
    }

    private SeekBar addSensitivity(LinearLayout content, String title, int initial, int min, int max) {
        LinearLayout card = surface();
        TextView current = summary(thresholdLabel(initial));
        LinearLayout header = row();
        header.addView(label(title, 15, true, dialogs.palette().ink()), new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(current);
        add(card, header, 0);

        SeekBar slider = new SeekBar(dialogs.context());
        slider.setContentDescription(title + "阈值");
        slider.setMax(max - min);
        slider.setProgress(initial - min);
        slider.setThumbTintList(ColorStateList.valueOf(dialogs.palette().accent()));
        slider.setProgressTintList(ColorStateList.valueOf(dialogs.palette().accent()));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar view, int progress, boolean fromUser) {
                current.setText(thresholdLabel(min + progress));
            }
            @Override public void onStartTrackingTouch(SeekBar view) {}
            @Override public void onStopTrackingTouch(SeekBar view) {}
        });
        card.addView(slider, new LinearLayout.LayoutParams(-1, dp(44)));
        LinearLayout endpoints = row();
        endpoints.addView(label("较远触发"), new LinearLayout.LayoutParams(0, -2, 1));
        endpoints.addView(label("更近触发"));
        add(card, endpoints, 0);
        add(content, card, 12);
        return slider;
    }

    private static String thresholdLabel(int dbm) { return String.valueOf(dbm).replace('-', '−') + " dBm"; }

    private static String periodLabel(GalaxyUnlockProfiles.Period period) {
        return dayLabel(period.days()) + " · " + clock(period.startMinute()) + "–"
                + (period.endMinute() < period.startMinute() ? "次日 " : "") + clock(period.endMinute());
    }

    private static String dayLabel(int days) {
        if (days == GalaxyUnlockProfiles.EVERY_DAY) return "每天";
        List<String> names = new ArrayList<>();
        for (int i = 0; i < DAYS.length; i++) if ((days & (1 << i)) != 0) names.add(DAYS[i]);
        return names.isEmpty() ? "选择日期" : String.join("、", names);
    }

    private static String clock(int minute) { return String.format(Locale.ROOT, "%02d:%02d", minute / 60, minute % 60); }

    private LinearLayout column() {
        LinearLayout content = group();
        content.setPadding(dp(20), dp(2), dp(20), dp(16));
        return content;
    }

    private LinearLayout group() {
        LinearLayout view = new LinearLayout(dialogs.context());
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(dialogs.context());
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private LinearLayout valueRow(String title, String value) {
        LinearLayout row = row();
        row.addView(label(title, 16, true, dialogs.palette().ink()), new LinearLayout.LayoutParams(0, -2, 1));
        if (value != null) row.addView(summary(value));
        return row;
    }

    private LinearLayout surface() {
        LinearLayout panel = group();
        panel.setBackground(rounded(dialogs.palette().control(), 14));
        panel.setPadding(dp(13), dp(11), dp(13), dp(11));
        return panel;
    }

    private void clickable(View view, Runnable action) {
        int ripple = (dialogs.palette().accent() & 0x00ffffff) | 0x28000000;
        view.setForeground(new RippleDrawable(ColorStateList.valueOf(ripple), null, rounded(Color.WHITE, 12)));
        view.setFocusable(true);
        view.setOnClickListener(ignored -> action.run());
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }

    private ScrollView scroll(LinearLayout content) {
        ScrollView scroll = new ScrollView(dialogs.context());
        scroll.setClipToPadding(false);
        scroll.addView(content);
        return scroll;
    }

    private void returnToListOnBack(AlertDialog editor) {
        editor.setCanceledOnTouchOutside(false);
        editor.setOnCancelListener(dialog -> show());
    }

    private TextView heading(String value) {
        TextView view = label(value, 14, true, dialogs.palette().ink());
        view.setAccessibilityHeading(true);
        return view;
    }

    private TextView summary(String value) { return label(value, 13, true, dialogs.palette().accent()); }

    private TextView label(String value) { return label(value, 13, false, dialogs.palette().muted()); }

    private TextView label(String value, int size, boolean bold, int color) {
        TextView text = new TextView(dialogs.context());
        text.setText(value);
        text.setGravity(Gravity.START | Gravity.TOP);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setLineSpacing(dp(2), 1f);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    private AlertDialog.Builder planDialog(String title) {
        TextView heading = label(title, 22, true, dialogs.palette().ink());
        heading.setPaddingRelative(dp(24), dp(22), dp(24), dp(12));
        heading.setAccessibilityHeading(true);
        return dialogs.builder().setTitle(title).setCustomTitle(heading);
    }

    private Button button(String title, Runnable click) {
        Button button = new Button(dialogs.context());
        dialogs.styleField(button);
        button.setAllCaps(false);
        button.setLetterSpacing(0);
        button.setText(title);
        if (click != null) button.setOnClickListener(view -> click.run());
        return button;
    }

    private void message(String text) { Toast.makeText(activity, text, Toast.LENGTH_SHORT).show(); }
}
