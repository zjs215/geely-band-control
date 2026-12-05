package com.otrong.carcontrol.phone;

import android.os.SystemClock;
import android.util.Log;

import java.util.function.BooleanSupplier;

/** Submits a matching official prompt for an authorized Lynk request. */
final class LegacyLynkConfirmation {
    private static final long WINDOW_MS = 10_000;

    private record Approval(LynkConfirmation expected, long revision, long expiresAt, long authorization,
                            BooleanSupplier sourceReady) {}
    record Attempt(Approval approval, String fallback) {}

    private final GarageApp app;
    private long authorization;

    LegacyLynkConfirmation(GarageApp app) { this.app = app; }

    void revoke() { authorization++; }

    Attempt prepare(BrandAdapter.Target target, LynkConfirmation expected, BooleanSupplier sourceReady) {
        Approval approval = null;
        String fallback = "";
        long revision = target.revision();
        if (app.widgets.hasOfficialConfirmation(target.cardId()) || revision < 0) {
            fallback = "派发前卡片已经在确认中或不可读";
        } else if (!app.widgets.hasValidReading(target.cardId())) {
            fallback = "本次派发前没有读到有效的领克车况";
        } else if (expected == null) {
            fallback = "当前槽位未识别为可切换的车锁、车窗或后备箱，也没有已核对的动作方向";
        } else {
            approval = new Approval(expected, revision, SystemClock.elapsedRealtime() + WINDOW_MS,
                    authorization, sourceReady);
        }
        return new Attempt(approval, fallback);
    }

    /** An empty result means the matching official confirmation was submitted. */
    String submit(int cardId, int handledId, Attempt attempt) {
        Approval approval = attempt.approval();
        if (approval == null) {
            GalaxyWidgets.Card card = app.widgets.primary();
            WidgetTree.OfficialConfirmation prompt = card != null && card.id == cardId
                    ? app.widgets.officialConfirmation(card) : null;
            return prompt == null ? attempt.fallback()
                    : attempt.fallback() + "，官方弹窗为「" + prompt.title() + "」";
        }
        if (SystemClock.elapsedRealtime() >= approval.expiresAt()) return "官方确认超过 10 秒";
        if (!app.isArmed() || approval.authorization() != authorization || !approval.sourceReady().getAsBoolean()) {
            return "车控授权、连接或距离已变化";
        }
        GalaxyWidgets.Card card = app.widgets.primary();
        if (card == null || card.id != cardId || card.id == handledId
                || app.widgets.revision(card) <= approval.revision()) return "卡片已切换，或弹窗不是本次派发后出现";
        WidgetTree.OfficialConfirmation prompt = app.widgets.officialConfirmation(card);
        if (prompt == null) return "未读到可点击的官方确认按钮";
        if (!approval.expected().matches(prompt.title())) {
            return "已核对「" + approval.expected().label + "」，官方弹窗为「" + prompt.title() + "」";
        }
        try {
            if (!prompt.accept().performClick()) return "官方确认按钮当前不可点击";
            return "";
        } catch (RuntimeException unavailable) {
            Log.w("GarageApp", "Unable to submit matched Lynk confirmation", unavailable);
            return "提交官方确认时出现异常";
        }
    }
}
