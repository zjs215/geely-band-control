package com.otrong.carcontrol.phone;

import android.content.Context;

import java.time.LocalDateTime;

/** Status text and signal values for the Galaxy and Lynk key panels. */
final class BluetoothKeyDisplay {
    private BluetoothKeyDisplay() {}

    static GalaxyProximity.Signal signal(CarProximityEngine engine, long now, boolean connected,
                                        boolean unlockInWindow, boolean lockOn) {
        if (!engine.sampleFresh(now)) return null;
        GalaxyProximityPolicy.Band band = null;
        if (unlockInWindow && engine.effectiveUnlockProfile() != null) {
            band = engine.activePolicy(ControlDirection.UNLOCK).signalBand();
        } else if (lockOn) {
            band = engine.activePolicy(ControlDirection.LOCK).signalBand();
        }
        return new GalaxyProximity.Signal(connected, engine.lastRssi(), band);
    }

    static String distanceStatus(CarProximityEngine engine, long now, boolean monitorLock, boolean monitorUnlock) {
        boolean locationMatched = engine.upcoming() != null;
        if (monitorLock && !monitorUnlock) return "仅监测离开上锁 · " + lockDistanceStatus(engine, now);
        if (monitorUnlock && !locationMatched && engine.sampleFresh(now)) {
            return monitorLock ? "靠近解锁 · 等待地点匹配\n离开上锁 · " + lockDistanceStatus(engine, now) : "靠近解锁 · 等待地点匹配";
        }
        if (!engine.sampleFresh(now)) return "等待车机测距信号";
        String unlock = "";
        if (monitorUnlock) {
            unlock = "靠近解锁 · " + unlockDistanceStatus(engine);
        }
        if (!monitorLock) return unlock;
        String lock = "离开上锁 · " + lockDistanceStatus(engine, now);
        return unlock.isEmpty() ? lock : unlock + "\n" + lock;
    }

    private static String unlockDistanceStatus(CarProximityEngine engine) {
        var proposal = engine.observed();
        if (proposal != null && proposal.direction() == ControlDirection.UNLOCK) {
            if (!engine.waitingReason().isEmpty()) return engine.waitingReason();
            if (proposal.lateConnection()) return "已确认靠近和本车连接，正在核对锁态";
            return "已确认靠近，正在核对解锁条件";
        }
        String reconnect = engine.reconnectProgress();
        if (!reconnect.isEmpty()) return reconnect;
        return switch (engine.activePolicy(ControlDirection.UNLOCK).visit()) {
            case WAITING, LEFT -> "等待连续远场";
            case AWAY -> "已确认远场，等待稳定靠近";
            case NEAR -> nearUnlockStatus(engine);
        };
    }

    private static String nearUnlockStatus(CarProximityEngine engine) {
        if (engine.unlockDispatchedThisApproach()) return "已发出解锁请求，等待车况确认";
        if (!engine.unlockEndReason().isEmpty()) return engine.unlockEndReason() + "，等待下一次靠近";
        if (engine.officialWakeChosen()) return "已唤醒官方钥匙，等待车辆响应";
        String reason = engine.lateHandoffEndReason();
        return reason.isEmpty() ? "已到近场，等待下一次靠近" : reason + "，等待下一次靠近";
    }

    private static String lockDistanceStatus(CarProximityEngine engine, long now) {
        if (engine.lockProfile() == null) return "等待上锁方案";
        if (!engine.sampleFresh(now)) return "等待车机测距信号";
        var proposal = engine.observed();
        if (proposal != null && proposal.direction() == ControlDirection.LOCK && !engine.waitingReason().isEmpty()) {
            return engine.waitingReason();
        }
        return switch (engine.activePolicy(ControlDirection.LOCK).visit()) {
            case WAITING, AWAY -> "等待确认近场";
            case NEAR -> "已确认车旁，等待持续远离";
            case LEFT -> "已确认远场，等待再次靠近";
        };
    }

    static String planMatchStatus(ControlDirection direction, boolean enabled, GalaxyUnlockProfiles profiles,
                                  GalaxyUnlockProfiles.Choice match, GalaxyUnlockLocation location,
                                  Context context, LocalDateTime now) {
        boolean lock = direction == ControlDirection.LOCK;
        if (!enabled) return lock ? "自动上锁已关闭" : "自动解锁已关闭";
        if (!(lock ? profiles.canLockAt(now) : profiles.canUnlockAt(now))) {
            return profiles.hasEnabledPlaces(direction) ? "时段外，暂无生效方案" : "暂无启用的方案";
        }
        if (match != null) return profileLabel(match);
        if (!GalaxyUnlockLocation.allowed(context)) return "等待定位权限";
        if (location.locating()) return "正在定位";
        return location.current() == null ? "等待可用位置" : "无唯一匹配的地点方案";
    }

    static String profileLabel(GalaxyUnlockProfiles.Choice choice) {
        return (choice.fallback() ? "默认方案" : choice.name()) + " · " + choice.dbm() + " dBm";
    }

}
