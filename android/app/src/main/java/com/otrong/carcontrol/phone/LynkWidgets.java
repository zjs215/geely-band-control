package com.otrong.carcontrol.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.view.View;
import java.util.function.IntConsumer;

/** Configurable slot identities shared by 4.2.9 through 4.3.1. */
final class LynkWidgets extends GalaxyWidgets {

    record LockReading(ControlDirection direction, Boolean locked) {
        private static final LockReading UNKNOWN = new LockReading(null, null);
    }

    record LockCheck(CarAction action, Target target, ControlDirection direction, Boolean locked,
                     long observedAt, boolean needsRefresh, String reason) {
        LockCheck(String reason, boolean needsRefresh) { this(null, null, null, null, 0L, needsRefresh, reason); }

        boolean newerThan(long priorRevision, long sentAt) {
            return target != null && target.revision() > priorRevision && observedAt > sentAt;
        }

        boolean confirms(int cardId, String slot, long priorRevision, long sentAt, ControlDirection expected) {
            return newerThan(priorRevision, sentAt) && target.cardId() == cardId && target.slot().equals(slot)
                    && locked != null && locked == (expected == ControlDirection.LOCK);
        }
    }

    enum SlotState {
        READY(""), LOADING("loading"), UNKNOWN("unknown"), CONFIRMING("");

        final String wireValue;

        SlotState(String wireValue) { this.wireValue = wireValue; }
    }

    // Vehicle state is independent of whether the official toggle has a current click target.
    static final String STATE_UNKNOWN = "state_unknown";

    static final class SlotHistory {
        private String fingerprint = "";
        long generation;
        String label = "";
        long signatureChangedAt = -1;
        long markInvalidatedAt = -1;

        boolean changedFrom(String current) {
            return !current.isEmpty() && !fingerprint.isEmpty() && !fingerprint.equals(current);
        }

        boolean observe(String current) {
            if (current.isEmpty()) return false;
            boolean changed = changedFrom(current);
            if (changed) {
                generation++;
                label = "";
            }
            fingerprint = current;
            return changed;
        }
    }

    LynkWidgets(Context context, SharedPreferences prefs, Handler main, IntConsumer onChange, BrandConfig config) {
        super(context, prefs, main, onChange, config);
    }

    LockCheck checkAutomaticLock(long now) {
        return checkAutomaticLock(now, (ControlDirection) null);
    }

    LockCheck checkAutomaticLock(long now, ControlDirection allowStaleDirection) {
        Card card = primary();
        if (card == null) return new LockCheck("请先在首页绑定领克官方小组件", false);
        long observedAt = freshLockObservedAt(card, now);
        long cachedAt = cachedLockObservedAt(now);
        boolean fallbackValidReading = (observedAt <= 0 || observedAt > now)
                && KeyLockRefreshCoordinator.canFallbackToStaleState(allowStaleDirection, now, cachedAt);
        if ((observedAt <= 0 || observedAt > now) && !fallbackValidReading) {
            return new LockCheck("等待领克小组件返回新车况", true);
        }
        CarAction action = null;
        Target target = null;
        for (var entry : resolve().entrySet()) {
            var candidate = entry.getValue().target();
            if (!entry.getValue().ready() || candidate == null || !candidate.isLynkLock()) continue;
            if (target != null) return new LockCheck("小组件有多个车锁按钮，请核对", false);
            action = entry.getKey();
            target = candidate;
        }
        if (target != null) {
            for (WidgetTree.Button button : buttons(card)) {
                if (!target.slot().equals(button.slot()) || !target.fingerprint().equals(button.fingerprint())) continue;
                var reading = automaticLockReading(target.direction(), button.label(), button.lynkLockAppearance());
                if (observedAt <= 0 || observedAt > now) {
                    if (reading.direction() != allowStaleDirection) {
                        return new LockCheck("等待领克小组件返回新车况", true);
                    }
                    observedAt = cachedAt;
                }
                if (fallbackValidReading && !Boolean.TRUE.equals(reading.locked())) {
                    return new LockCheck("等待领克小组件确认车辆已锁", true);
                }
                return new LockCheck(action, target, reading.direction(), reading.locked(), observedAt, false,
                        reading.direction() == null ? "领克小组件车锁方向未核对" : "");
            }
        }
        return new LockCheck("领克小组件车锁按钮不可用", false);
    }

    static LockReading automaticLockReading(ControlDirection marked, String label, LynkWidgetIcons.LockAppearance appearance) {
        ControlDirection explicit = switch (label) {
            case "锁车", "上锁", "闭锁", "锁定车辆", "上锁车辆", "上锁车门" -> ControlDirection.LOCK;
            case "解锁", "解锁车辆", "解锁车门" -> ControlDirection.UNLOCK;
            default -> null;
        };
        if (explicit != null && marked != null && explicit != marked) return LockReading.UNKNOWN;
        ControlDirection direction = explicit != null ? explicit : marked;
        Boolean describedLock = explicitLocked(label);
        Boolean depictedLock = switch (appearance) {
            case LOCKED -> true;
            case UNLOCKED -> false;
            case UNKNOWN -> null;
        };
        if (depictedLock != null && describedLock != null && !depictedLock.equals(describedLock)) return LockReading.UNKNOWN;
        Boolean locked = describedLock != null ? describedLock : depictedLock;
        if (direction == null && depictedLock != null) direction = depictedLock ? ControlDirection.UNLOCK : ControlDirection.LOCK;
        if (direction != null && (direction != ControlDirection.LOCK && direction != ControlDirection.UNLOCK
                || locked != null && locked == (direction == ControlDirection.LOCK))) return LockReading.UNKNOWN;
        return new LockReading(direction, locked);
    }

    static Boolean explicitLocked(String label) {
        return switch (label) {
            case "车门已上锁", "车辆已上锁", "车门已锁", "车辆已锁", "车门已闭锁", "车辆已闭锁" -> true;
            case "车门已解锁", "车辆已解锁", "车门未锁", "车辆未锁" -> false;
            default -> null;
        };
    }

    static Binding binding(WidgetTree.Button button) {
        CarAction action = actionForSlot(button.slot());
        return action == null ? null : new Binding(button.slot(), button.fingerprint(), action.id, "");
    }

    static CarAction actionForSlot(String slot) {
        return switch (slot) {
            case "fr_unlock" -> CarAction.LYNK_UNLOCK;
            case "fr_window" -> CarAction.LYNK_WINDOW;
            case "fr_kjck" -> CarAction.LYNK_KJCK;
            case "fr_ccqk" -> CarAction.LYNK_CCQK;
            default -> null;
        };
    }

    static SlotState slotState(WidgetTree tree, View root, String slot,
                               WidgetTree.Button button, boolean ownerMarked) {
        if (tree.confirmationVisible(root)) return SlotState.CONFIRMING;
        if (tree.loading(root) || tree.slotLoading(root, slot)) return SlotState.LOADING;
        if (button == null || (!ownerMarked && button.match() == null && button.lynkIcon() == null)) {
            return SlotState.UNKNOWN;
        }
        return SlotState.READY;
    }
}
