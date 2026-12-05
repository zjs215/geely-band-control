package com.otrong.carcontrol.phone;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;

import java.util.function.BooleanSupplier;

/** Watches phone-side proximity only while the existing key service has a ranging opportunity. */
final class PocketDetector {
    private static final long IDLE_MS = 60_000L;
    private static final long RETRY_MS = 60_000L;
    private static final long FIRST_FRAME_TIMEOUT_MS = 1_500L;
    private final SensorManager sensors;
    private final Sensor proximity;
    private final Sensor movementSensor;
    private final PowerManager power;
    private final Handler handler;
    private final Runnable changed;
    private final Runnable timedOut;
    private final BooleanSupplier charging;
    private final PocketMotion motion = new PocketMotion();
    private final Runnable firstFrameTimeout = () -> checkFirstFrame(SystemClock.elapsedRealtime());
    private final Runnable motionExpiry = this::onMotionExpired;
    private SensorEventListener listener;
    private long activityAt = -1;
    private long retryAt;
    private long coveredAt = -1;
    private long lastProximityNanos = -1;
    private long firstFrameDeadline = -1L;
    private boolean obstructed;
    private boolean received;
    private boolean degraded;
    private boolean reportedTimeout;

    PocketDetector(Context context, Handler handler, BooleanSupplier charging, Runnable changed, Runnable timedOut) {
        sensors = context.getSystemService(SensorManager.class);
        proximity = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY);
        movementSensor = sensors == null ? null : motionSensor(sensors);
        power = context.getSystemService(PowerManager.class);
        this.handler = handler;
        this.changed = changed;
        this.charging = charging;
        this.timedOut = timedOut;
    }

    static boolean supported(Context context) {
        SensorManager manager = context.getSystemService(SensorManager.class);
        return manager != null && manager.getDefaultSensor(Sensor.TYPE_PROXIMITY) != null && motionSensor(manager) != null;
    }

    private static Sensor motionSensor(SensorManager manager) {
        Sensor linear = manager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION);
        return linear != null ? linear : manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
    }

    void observe(boolean allowed, long sampleAt, long now, boolean nearby) {
        if (allowed && canWatch() && sampleAt <= now && now - sampleAt <= GalaxyProximityPolicy.SAMPLE_AGE_MS
                && (activityAt < 0 || nearby)) {
            activityAt = Math.max(activityAt, sampleAt);
        }
        update(allowed, now);
    }

    void update(boolean allowed, long now) {
        if (!allowed || !canWatch()) {
            reset();
        } else if (activityAt >= 0 && now - activityAt < IDLE_MS) {
            checkFirstFrame(now);
            if (listener == null && proximity != null && movementSensor != null && now >= retryAt) start(now);
        } else {
            unregister();
        }
    }

    long coveredSince() {
        return canWatch() && listener != null && motion.recent(SystemClock.elapsedRealtime()) ? coveredAt : -1L;
    }

    String status(long now) {
        if (proximity == null) return "无接近传感器";
        if (movementSensor == null) return "无运动传感器，使用普通测距";
        if (charging.getAsBoolean()) return "充电中，使用普通测距";
        if (!isScreenOff()) return "等待息屏";
        if (retryAt > now) return degraded ? "接近传感器首帧超时，使用普通测距" : "传感器暂不可用";
        if (listener == null) return "等待本车靠近信号";
        if (!received) return "等待传感器首帧";
        if (!obstructed) return "未遮挡";
        if (!motion.recent(now) || coveredAt < 0) return "检测到遮挡，等待手机移动";
        return now - coveredAt >= PocketApproach.COVER_DWELL_MS ? "已稳定遮挡" : "正在确认遮挡";
    }

    void reset() {
        activityAt = -1;
        unregister();
    }

    private boolean isScreenOff() {
        return power != null && !power.isInteractive();
    }

    private boolean canWatch() { return isScreenOff() && !charging.getAsBoolean(); }

    private void start(long now) {
        SensorEventListener registration = new SensorEventListener() {
            @Override public void onSensorChanged(SensorEvent event) {
                if (listener != this || !canWatch()) return;
                long sampleAt = event.timestamp / 1_000_000L;
                long current = SystemClock.elapsedRealtime();
                if (sampleAt < now || sampleAt > current) return;
                if (!received && sampleAt > firstFrameDeadline) {
                    checkFirstFrame(current);
                    return;
                }
                if (event.sensor == proximity) receiveProximity(event, current);
                else if (event.sensor == movementSensor) receiveMotion(event, sampleAt, current);
            }

            @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
        };
        try {
            listener = registration;
            if (sensors.registerListener(registration, proximity, SensorManager.SENSOR_DELAY_NORMAL, handler)
                    && sensors.registerListener(registration, movementSensor, SensorManager.SENSOR_DELAY_NORMAL, handler)) {
                firstFrameDeadline = now + FIRST_FRAME_TIMEOUT_MS;
                handler.postDelayed(firstFrameTimeout, FIRST_FRAME_TIMEOUT_MS);
                return;
            }
        } catch (IllegalArgumentException | SecurityException unavailable) {
            // Some devices expose a proximity sensor but cannot register it in this session.
        }
        unregister();
        retryAt = now + RETRY_MS;
    }

    private void receiveProximity(SensorEvent event, long now) {
        if (event.timestamp <= lastProximityNanos || event.values.length == 0
                || !Float.isFinite(event.values[0]) || event.values[0] < 0f) return;
        lastProximityNanos = event.timestamp;
        boolean first = !received;
        boolean wasObstructed = obstructed;
        received = true;
        degraded = false;
        obstructed = event.values[0] < Math.min(3f, proximity.getMaximumRange());
        handler.removeCallbacks(firstFrameTimeout);
        updateCovered(now, first || obstructed != wasObstructed);
    }

    private void receiveMotion(SensorEvent event, long at, long now) {
        if (event.values.length < 3 || now - at >= PocketMotion.RECENT_MS) return;
        double x = event.values[0];
        double y = event.values[1];
        double z = event.values[2];
        float magnitude = (float) Math.sqrt(x * x + y * y + z * z);
        if (movementSensor.getType() == Sensor.TYPE_ACCELEROMETER) magnitude = Math.abs(magnitude - SensorManager.GRAVITY_EARTH);
        motion.receive(at, magnitude);
        updateCovered(now, false);
    }

    private void updateCovered(long now, boolean readingChanged) {
        long previous = coveredAt;
        if (!obstructed || !motion.recent(now)) coveredAt = -1L;
        else if (coveredAt < 0L) {
            coveredAt = now;
            handler.postDelayed(motionExpiry, PocketMotion.RECENT_MS);
        }
        if (coveredAt < 0L) handler.removeCallbacks(motionExpiry);
        if (readingChanged || coveredAt != previous) changed.run();
    }

    private void onMotionExpired() {
        updateCovered(SystemClock.elapsedRealtime(), false);
        if (coveredAt >= 0L) handler.postDelayed(motionExpiry, 1_000L);
    }

    private void checkFirstFrame(long now) {
        if (listener == null || received || firstFrameDeadline < 0L || now < firstFrameDeadline) return;
        unregister();
        degraded = true;
        retryAt = now + RETRY_MS;
        if (!reportedTimeout) {
            reportedTimeout = true;
            timedOut.run();
        }
        changed.run();
    }

    private void unregister() {
        if (listener != null) {
            SensorEventListener old = listener;
            listener = null;
            sensors.unregisterListener(old);
        }
        handler.removeCallbacks(firstFrameTimeout);
        handler.removeCallbacks(motionExpiry);
        motion.reset();
        coveredAt = -1;
        lastProximityNanos = -1;
        firstFrameDeadline = -1L;
        obstructed = false;
        received = false;
    }
}
