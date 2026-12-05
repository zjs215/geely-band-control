package com.otrong.carcontrol.phone;

import android.Manifest;
import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Reads system location only for the local unlock sensitivity profiles. */
final class GalaxyUnlockLocation {
    private static final long MAX_AGE_MS = 5 * 60_000L;
    private static final long CAPTURE_MAX_AGE_MS = 30_000L;
    private static final long CAPTURE_TIMEOUT_MS = 20_000L;
    private static final long GPS_FALLBACK_DELAY_MS = 4_000L;
    private static final long UPDATE_MS = 45_000L;

    enum Failure { PERMISSION, LOCATION_DISABLED, NO_PROVIDER, NO_FIX }

    record Reading(GalaxyUnlockProfiles.Point point, long observedAt) {
        boolean freshAt(long now) { return now >= observedAt && now - observedAt <= MAX_AGE_MS; }
    }

    record CaptureResult(Reading reading, Failure failure) {
        CaptureResult(Reading reading) { this(reading, null); }
        CaptureResult(Failure failure) { this(null, failure); }
    }

    private final Context context;
    private final LocationManager manager;
    private Reading latest;
    private CancellationSignal inFlight;
    private long nextStartAt;

    GalaxyUnlockLocation(Context context) {
        this.context = context;
        manager = context.getSystemService(LocationManager.class);
    }

    static boolean allowed(Context context) {
        return preciseAllowed(context)
                || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean preciseAllowed(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    boolean locating() { return inFlight != null; }

    void startIfAvailable() {
        long now = SystemClock.elapsedRealtime();
        if (inFlight != null || now < nextStartAt || !allowed(context)) return;
        nextStartAt = now + UPDATE_MS;
        CancellationSignal signal = new CancellationSignal();
        inFlight = signal;
        capture(context, signal, result -> {
            if (inFlight != signal) return;
            inFlight = null;
            if (result.reading() != null) latest = result.reading();
            else if (result.failure() == Failure.LOCATION_DISABLED || result.failure() == Failure.PERMISSION) latest = null;
        });
    }

    void stop() {
        CancellationSignal signal = inFlight;
        inFlight = null;
        if (signal != null) signal.cancel();
        latest = null;
        nextStartAt = 0;
    }

    GalaxyUnlockProfiles.Point current() {
        return latest != null && latest.freshAt(SystemClock.elapsedRealtime()) && allowed(context)
                && manager != null && manager.isLocationEnabled() ? latest.point() : null;
    }

    @SuppressLint("MissingPermission")
    static void capture(Context context, CancellationSignal signal, Consumer<CaptureResult> result) {
        if (signal.isCanceled()) return;
        if (!allowed(context)) {
            result.accept(new CaptureResult(Failure.PERMISSION));
            return;
        }
        LocationManager manager = context.getSystemService(LocationManager.class);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager == null) {
            result.accept(new CaptureResult(Failure.NO_PROVIDER));
            return;
        }
        if (!manager.isLocationEnabled()) {
            result.accept(new CaptureResult(Failure.LOCATION_DISABLED));
            return;
        }
        List<String> enabled = manager.getProviders(true);
        List<String> providers = new ArrayList<>();
        for (String provider : List.of(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER,
                LocationManager.GPS_PROVIDER)) {
            if (enabled.contains(provider) && (!LocationManager.GPS_PROVIDER.equals(provider) || preciseAllowed(context))) {
                providers.add(provider);
            }
        }
        if (providers.isEmpty()) {
            result.accept(new CaptureResult(Failure.NO_PROVIDER));
            return;
        }

        Reading cached = null;
        for (String provider : providers) {
            try {
                Reading candidate = usableReading(manager.getLastKnownLocation(provider));
                if (candidate != null && (cached == null || candidate.point().accuracy() < cached.point().accuracy())) {
                    cached = candidate;
                }
            } catch (SecurityException | IllegalArgumentException | IllegalStateException unavailable) {
                // A provider may stop serving requests after enumeration.
            }
        }
        if (cached != null) result.accept(new CaptureResult(cached));
        else new Capture(manager, signal, providers, result).start();
    }

    @TargetApi(Build.VERSION_CODES.S)
    private static final class Capture {
        private final Handler main = new Handler(Looper.getMainLooper());
        private final LocationManager manager;
        private final CancellationSignal signal;
        private final List<String> providers;
        private final Consumer<CaptureResult> result;
        private final List<CancellationSignal> requests = new ArrayList<>();
        private final Runnable timeout = this::noFix;
        private final Runnable startGps = () -> request(LocationManager.GPS_PROVIDER);
        private int remaining;
        private boolean finished;

        Capture(LocationManager manager, CancellationSignal signal, List<String> providers,
                Consumer<CaptureResult> result) {
            this.manager = manager;
            this.signal = signal;
            this.providers = providers;
            this.result = result;
            remaining = providers.size();
        }

        void start() {
            signal.setOnCancelListener(() -> main.post(() -> finish(null)));
            main.postDelayed(timeout, CAPTURE_TIMEOUT_MS);
            for (String provider : providers) {
                if (LocationManager.GPS_PROVIDER.equals(provider) && providers.size() > 1) {
                    main.postDelayed(startGps, GPS_FALLBACK_DELAY_MS);
                } else {
                    request(provider);
                }
            }
        }

        @SuppressLint("MissingPermission")
        private void request(String provider) {
            if (finished || signal.isCanceled()) return;
            CancellationSignal request = new CancellationSignal();
            requests.add(request);
            try {
                manager.getCurrentLocation(provider, request, command -> main.post(command), this::onLocation);
            } catch (SecurityException | IllegalArgumentException | IllegalStateException unavailable) {
                onLocation(null);
            }
        }

        private void onLocation(Location location) {
            if (finished || signal.isCanceled()) return;
            Reading reading = usableReading(location);
            if (reading != null) finish(new CaptureResult(reading));
            else if (--remaining == 0) noFix();
        }

        private void noFix() {
            Failure failure = manager.isLocationEnabled() ? Failure.NO_FIX : Failure.LOCATION_DISABLED;
            finish(new CaptureResult(failure));
        }

        private void finish(CaptureResult outcome) {
            if (finished) return;
            finished = true;
            main.removeCallbacks(timeout);
            main.removeCallbacks(startGps);
            signal.setOnCancelListener(null);
            for (CancellationSignal request : requests) request.cancel();
            if (outcome != null && !signal.isCanceled()) result.accept(outcome);
        }
    }

    private static Reading usableReading(Location location) {
        if (location == null || !location.hasAccuracy()) return null;
        long observedAt = location.getElapsedRealtimeNanos() / 1_000_000L;
        long age = SystemClock.elapsedRealtime() - observedAt;
        if (age < 0 || age > CAPTURE_MAX_AGE_MS) return null;
        GalaxyUnlockProfiles.Point point = new GalaxyUnlockProfiles.Point(location.getLatitude(),
                location.getLongitude(), location.getAccuracy());
        return point.usable() ? new Reading(point, observedAt) : null;
    }
}
