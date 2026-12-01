package com.otrong.carcontrol.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Modules compiled into the phone APK. Factories are invoked only for enabled entries. */
final class ModuleRegistry {
    private ModuleRegistry() {}

    private interface HostFactory {
        GalaxyWidgets create(Context context, SharedPreferences prefs, Handler main, IntConsumer changed, BrandConfig config);
    }

    private record BrandModule(BrandConfig config, HostFactory host) {}
    private static final List<BrandModule> BRANDS = List.of(
            new BrandModule(BrandConfig.GALAXY, GalaxyWidgets::new),
            new BrandModule(BrandConfig.LYNKCO, LynkWidgets::new),
            new BrandModule(BrandConfig.GEELY, GalaxyWidgets::new),
            new BrandModule(BrandConfig.ZEEKR, GalaxyWidgets::new),
            new BrandModule(BrandConfig.DEEPAL, GalaxyWidgets::new));
    static final List<BrandConfig> BRAND_CONFIGS = List.copyOf(BRANDS.stream().map(BrandModule::config)
            .collect(Collectors.toList()));

    static GalaxyWidgets openBrand(BrandConfig config, Context context, SharedPreferences prefs,
                                   Handler main, IntConsumer changed) {
        for (BrandModule entry : BRANDS) {
            if (entry.config() == config) return entry.host().create(context, prefs, main, changed, config);
        }
        throw new IllegalArgumentException("Unregistered brand");
    }

    enum Voice {
        MI_HOME(MiHomeVoice.PACKAGE, MiHomeVoice::new),
        OPPO(OppoVoiceAdapter.PACKAGE, OppoVoiceAdapter::new);

        final String sourcePackage;
        final Supplier<VoiceAdapter> factory;

        Voice(String sourcePackage, Supplier<VoiceAdapter> factory) {
            this.sourcePackage = sourcePackage;
            this.factory = factory;
        }

        static Voice fromPackage(String name) {
            for (Voice entry : values()) {
                if (entry.sourcePackage.equals(name)) return entry;
            }
            return null;
        }

        boolean isInstalled(Context context) {
            ApplicationInfo app = installedSource(context);
            return app != null && app.enabled;
        }

        boolean matchesUid(Context context, int uid) {
            ApplicationInfo app = installedSource(context);
            return app != null && app.enabled && app.uid == uid;
        }

        private ApplicationInfo installedSource(Context context) {
            try {
                return context.getPackageManager().getApplicationInfo(sourcePackage, 0);
            } catch (PackageManager.NameNotFoundException missing) {
                return null;
            }
        }
    }

    private interface CarKeyFactory {
        GalaxyProximity create(GarageApp app, SharedPreferences prefs);
    }

    enum CarKey {
        GALAXY(BrandConfig.GALAXY, GalaxyProximity::new, GalaxyProximity::revokeSavedBinding,
                GalaxyCapabilityPack.INSTANCE, BleCarTransport::new);

        private final BrandConfig brand;
        private final CarKeyFactory factory;
        private final Consumer<SharedPreferences> revokeSavedBinding;
        private final CapabilityPack capabilityPack;
        private final Supplier<CarTransport> transportFactory;

        CarKey(BrandConfig brand, CarKeyFactory factory, Consumer<SharedPreferences> revokeSavedBinding,
               CapabilityPack capabilityPack, Supplier<CarTransport> transportFactory) {
            this.brand = brand;
            this.factory = factory;
            this.revokeSavedBinding = revokeSavedBinding;
            this.capabilityPack = capabilityPack;
            this.transportFactory = transportFactory;
        }

        static CarKey forBrand(BrandConfig brand) {
            for (CarKey entry : values()) if (entry.brand == brand) return entry;
            return null;
        }

        GalaxyProximity open(GarageApp app, SharedPreferences prefs) { return factory.create(app, prefs); }

        CapabilityPack capabilityPack() { return capabilityPack; }

        CarTransport openTransport() { return transportFactory.get(); }

        void revokeSavedBinding(SharedPreferences prefs) { revokeSavedBinding.accept(prefs); }
    }

    private interface WearFactory {
        WearTransport create(Context context, Handler main, WearTransport.Receiver receiver,
                             Consumer<String> disconnected, Runnable changed, WearTransport.DiagnosticSink diagnostics);
    }

    enum Wear {
        VELA(XiaomiLink::new),
        SPP((context, main, receiver, disconnected, changed, diagnostics) ->
                new BluetoothWatchLink(context, main, receiver, disconnected, changed));

        private final WearFactory factory;

        Wear(WearFactory factory) { this.factory = factory; }

        WearTransport open(Context context, Handler main, WearTransport.Receiver receiver,
                           Consumer<String> disconnected, Runnable changed, WearTransport.DiagnosticSink diagnostics) {
            return factory.create(context, main, receiver, disconnected, changed, diagnostics);
        }
    }
}
