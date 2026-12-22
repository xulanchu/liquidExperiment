package io.github.xulanchu.liquidExperiment;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;

/**
 * Cainiao splash shake-ad sensor block (v0.0.25, default off).
 *
 * <p>Probe v0.5.0 (clean) recorded the splash {@code AdsActivity}
 * showing a 「摇一摇」 node while
 * {@code com.bytedance.sdk.component.panglearmor.tm.i} registered
 * accelerometer (type 1) and magnetic-field (type 2) listeners
 * through {@code SensorManager.registerListener}. When the user
 * turns the switch on, registrations from exactly that listener
 * class (or its inner classes) are not handed to the system:
 * the hook reports success without registering, so the SDK sees
 * a normal registration that simply never delivers an event and
 * the shake trigger cannot fire. Every other listener — the
 * app's own sensors included — proceeds untouched.
 *
 * <p>This only removes the shake trigger; it does not promise
 * the splash ad page itself disappears. The switch is read from
 * the config loaded at Application onCreate (see
 * {@link LiquidGlassModule}), because registration happens
 * during the splash, before the home frame exists. Toggling
 * the switch therefore needs a Cainiao restart to take effect
 * on an already-registered listener, which the detail page
 * says out loud.
 */
final class CainiaoAdBlock {

    /** Exact listener class the probe recorded; nothing broader. */
    private static final String AD_LISTENER_CLASS =
            "com.bytedance.sdk.component.panglearmor.tm.i";

    private static volatile boolean sInstalled;
    private static volatile int sBlockedCount;
    private static volatile boolean sConfigMissLogged;

    private CainiaoAdBlock() {
    }

    /** Hooks every registerListener overload; Cainiao process only. */
    static void install() {
        if (sInstalled) {
            return;
        }
        sInstalled = true;
        int hooked = 0;
        hooked += hookRegister(new Class<?>[]{
                SensorEventListener.class, Sensor.class, int.class});
        hooked += hookRegister(new Class<?>[]{
                SensorEventListener.class, Sensor.class, int.class,
                Handler.class});
        hooked += hookRegister(new Class<?>[]{
                SensorEventListener.class, Sensor.class, int.class,
                int.class});
        hooked += hookRegister(new Class<?>[]{
                SensorEventListener.class, Sensor.class, int.class,
                int.class, Handler.class});
        LiquidGlassModule.log(android.util.Log.INFO,
                "cainiao ad-block sensor hook installed, overloads="
                        + hooked + " (switch default off)");
    }

    private static int hookRegister(Class<?>[] params) {
        try {
            java.lang.reflect.Method m = SensorManager.class
                    .getMethod("registerListener", params);
            LiquidGlassModule.hookIntercept(m, chain -> {
                Object listener = chain.getArg(0);
                if (listener != null && isAdListener(listener)
                        && adBlockEnabled()) {
                    int n = ++sBlockedCount;
                    if (n <= 4) {
                        Object sensor = chain.getArg(1);
                        int type = sensor instanceof Sensor
                                ? ((Sensor) sensor).getType() : -1;
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "cainiao ad-block: shake sensor"
                                        + " registration not delivered"
                                        + " listener="
                                        + listener.getClass().getName()
                                        + " sensorType=" + type
                                        + " blocked=" + n);
                        DiagLog.report("INFO",
                                "cainiao ad-block blocked shake sensor"
                                        + " type=" + type);
                    }
                    // Report success without registering: the SDK
                    // waits for events that never arrive instead of
                    // seeing a failure it might retry around.
                    return Boolean.TRUE;
                }
                return chain.proceed();
            });
            return 1;
        } catch (Throwable t) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "cainiao ad-block hook failed for one overload: " + t);
            return 0;
        }
    }

    private static boolean isAdListener(Object listener) {
        String name = listener.getClass().getName();
        return AD_LISTENER_CLASS.equals(name)
                || name.startsWith(AD_LISTENER_CLASS + "$");
    }

    /**
     * Switch state, honouring the global master switch. If the
     * config has not been confirmed through the provider yet,
     * try once through the current Application; still unknown
     * means allow the registration — blocking on a guess could
     * break a sensor the user never asked to touch.
     */
    private static boolean adBlockEnabled() {
        if (!GlassConfig.providerLoadedOnce()) {
            Context ctx = currentApplication();
            if (ctx != null) {
                DiagLog.attach(ctx, HostApp.CAINIAO);
                GlassConfig.load(ctx);
            }
        }
        if (!GlassConfig.providerLoadedOnce()) {
            if (!sConfigMissLogged) {
                sConfigMissLogged = true;
                LiquidGlassModule.log(android.util.Log.WARN,
                        "cainiao ad-block: config not confirmed yet,"
                                + " sensor registration allowed");
            }
            return false;
        }
        return GlassConfig.masterEnabled
                && GlassConfig.cainiaoAdBlockEnabled;
    }

    /** android.app.ActivityThread.currentApplication(), reflectively. */
    private static Context currentApplication() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
