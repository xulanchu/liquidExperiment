package io.github.xulanchu.liquidExperiment;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;

/**
 * v0.0.34 Meituan config channel, third route.
 *
 * <p>Field evidence killed the first two: the ConfigProvider never
 * answers inside Meituan (viaProvider=false on every read — its
 * targetSdk 36 package visibility cannot see the module app), and
 * the mirrored config file was never readable in-process either
 * ("config file not found" on every v0.0.33 read even though the
 * root mirror reported ok: scoped-storage owner visibility on the
 * Download path, SELinux labelling on the root-written private
 * file). Broadcasts cross both walls: the settings app sends the
 * switches as intent extras addressed to Meituan's package, this
 * receiver (registered dynamically in-process, exported) applies
 * them and persists them into Meituan's own prefs so the next
 * cold start reads them before any broadcast arrives. On every
 * main-interface resume Meituan also broadcasts a request; the
 * settings app's manifest receiver answers with the current
 * switches, so a toggle made while Meituan was dead still lands
 * on its next launch without the user opening the settings UI.
 * Values are plain flags, same trust level as the exported
 * read-only ConfigProvider. Meituan only; every other host keeps
 * the provider path untouched.
 */
final class MeituanConfigChannel {

    static final String ACTION_CONFIG =
            "io.github.xulanchu.liquidExperiment.MEITUAN_CONFIG";
    static final String ACTION_REQUEST =
            "io.github.xulanchu.liquidExperiment.MEITUAN_CONFIG_REQUEST";
    private static final String PREFS = "meituan_cfg_channel";
    private static volatile boolean sRegistered;

    private MeituanConfigChannel() {
    }

    /** Register once per Meituan process; safe on every resume. */
    static void ensureRegistered(Context ctx) {
        if (sRegistered) {
            return;
        }
        synchronized (MeituanConfigChannel.class) {
            if (sRegistered) {
                return;
            }
            try {
                Context app = ctx.getApplicationContext();
                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, Intent intent) {
                        try {
                            boolean xiaotuan = intent.getBooleanExtra(
                                    "hideXiaotuan",
                                    GlassConfig.hideMeituanXiaotuanTab);
                            boolean cart = intent.getBooleanExtra(
                                    "hideCart",
                                    GlassConfig.hideMeituanCartTab);
                            boolean enabled = intent.getBooleanExtra(
                                    "enabled", GlassConfig.enabled);
                            boolean master = intent.getBooleanExtra(
                                    "masterEnabled",
                                    GlassConfig.masterEnabled);
                            GlassConfig.hideMeituanXiaotuanTab = xiaotuan;
                            GlassConfig.hideMeituanCartTab = cart;
                            GlassConfig.enabled = enabled;
                            GlassConfig.masterEnabled = master;
                            c.getSharedPreferences(PREFS, 0).edit()
                                    .putBoolean("hideXiaotuan", xiaotuan)
                                    .putBoolean("hideCart", cart)
                                    .putBoolean("enabled", enabled)
                                    .putBoolean("masterEnabled", master)
                                    .putBoolean("seen", true)
                                    .commit();
                            DiagLog.attach(c, HostApp.MEITUAN);
                            DiagLog.report("INFO",
                                    "meituan config broadcast received"
                                            + " hideXiaotuan=" + xiaotuan
                                            + " hideCart=" + cart
                                            + " enabled=" + enabled
                                            + " masterEnabled=" + master);
                        } catch (Throwable t) {
                            LiquidGlassModule.logErr(
                                    "meituan config broadcast failed", t);
                        }
                    }
                };
                app.registerReceiver(receiver,
                        new IntentFilter(ACTION_CONFIG),
                        Context.RECEIVER_EXPORTED);
                sRegistered = true;
                DiagLog.report("INFO",
                        "meituan config receiver registered");
            } catch (Throwable t) {
                LiquidGlassModule.logErr(
                        "meituan config receiver register failed", t);
            }
        }
    }

    /** Ask the settings app to re-send the current switches. */
    static void requestConfig(Context ctx) {
        try {
            Intent intent = new Intent(ACTION_REQUEST);
            intent.setPackage("io.github.xulanchu.liquidExperiment");
            ctx.sendBroadcast(intent);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Apply the last broadcast values persisted in Meituan's own
     * prefs. Returns true when a broadcast was ever received.
     */
    static boolean applyPersisted(Context ctx) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREFS, 0);
            if (!p.getBoolean("seen", false)) {
                return false;
            }
            GlassConfig.hideMeituanXiaotuanTab =
                    p.getBoolean("hideXiaotuan", false);
            GlassConfig.hideMeituanCartTab =
                    p.getBoolean("hideCart", true);
            GlassConfig.enabled = p.getBoolean("enabled", true);
            GlassConfig.masterEnabled =
                    p.getBoolean("masterEnabled", true);
            DiagLog.report("INFO",
                    "meituan config from persisted broadcast"
                            + " hideXiaotuan="
                            + GlassConfig.hideMeituanXiaotuanTab
                            + " hideCart="
                            + GlassConfig.hideMeituanCartTab
                            + " enabled=" + GlassConfig.enabled
                            + " masterEnabled="
                            + GlassConfig.masterEnabled);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
