package io.github.xulanchu.liquidExperiment;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;

/**
 * Tunables read on every home-activity onResume so a change lands
 * without reinstalling the module or force-stopping the host.
 *
 * <p>Values flow one way: the settings UI writes them into the module
 * app's own SharedPreferences, and the code running inside a host app
 * reads them back through {@link ConfigProvider}, querying with its own
 * package name appended to the URI so each adapted app gets its own
 * values (per-app keys {@code <keyPrefix>BarOffsetDp} etc.; Taobao
 * keeps its historical unprefixed keys, so saved settings survive).
 * If the provider ever fails to answer, the host-side prefs file is
 * the fallback (the pre-bridge behaviour).
 */
final class GlassConfig {

    /** Read through the host app's context, so it lands in its data dir. */
    private static final String PREFS = "taobao_liquid_glass_cfg";

    /** ContentProvider authority served by the module app. */
    static final String PROVIDER_AUTHORITY = "io.github.xulanchu.liquidExperiment.config";

    static final Uri CONFIG_URI =
            Uri.parse("content://" + PROVIDER_AUTHORITY + "/config");

    /** Distance between the bottom of the glass pill and the screen edge, dp. */
    static volatile int barOffsetDp = 24;

    /**
     * Extra pill height on top of the tab content height, dp, split evenly
     * above and below the tabs.
     */
    static volatile int pillExtraHeightDp = 12;

    /** Side inset of the pill, dp, applied to both sides. */
    static volatile int pillSideInsetDp = 30;

    /**
     * Theme mode for the unselected tabs' icon/label colour. 0 follows the
     * system (light/dark), 1 forces light, 2 forces dark.
     */
    static volatile int themeMode = 0;

    /** Master switch for the current host's adapter (settings UI). */
    static volatile boolean enabled = true;

    /**
     * Global master switch (v0.0.19, home top). When off, no host
     * installs a pill or modifies anything, regardless of per-app
     * switches — the in-app equivalent of disabling the module in
     * Vector (e.g. for clean probe captures). Default on.
     */
    static volatile boolean masterEnabled = true;

    /** Hide Taobao's 视频 tab. Default on (v0.1.5 three-tab behaviour). */
    static volatile boolean hideVideoTab = true;

    /** Hide Taobao's 购物车 tab. Default on (v0.1.5 three-tab behaviour). */
    static volatile boolean hideCartTab = true;

    /** Hide Pinduoduo's 视频 entry. Default off (v0.0.8, opt-in). */
    static volatile boolean hidePddVideoTab = false;

    /** Hide Pinduoduo's 领券 entry. Default off (v0.0.8, opt-in). */
    static volatile boolean hidePddCouponTab = false;

    /** Hide WeChat 我-page entry rows. Default off (v0.0.8, opt-in). */
    static volatile boolean hideWeChatEmojiRow = false;
    static volatile boolean hideWeChatShopCardRow = false;
    static volatile boolean hideWeChatWorksRow = false;
    static volatile boolean hideWeChatMomentsRow = false;

    /** Hide Meituan's 小团 (default off) / 购物车 (default ON
     *  since v0.0.31, user direction: checkout bar covered). */
    static volatile boolean hideMeituanXiaotuanTab = false;
    static volatile boolean hideMeituanCartTab = true;

    /** Hide NetEase's 搜索 / 笔记 entries. Default off (v0.0.25). */
    static volatile boolean hideNeteaseSearchTab = false;
    static volatile boolean hideNeteaseNotesTab = false;

    /** Hide Cainiao's 发现 / 寄件券 entries. Default off (v0.0.25). */
    static volatile boolean hideCainiaoDiscoverTab = false;
    static volatile boolean hideCainiaoCouponTab = false;

    /**
     * Block Cainiao's splash shake-ad sensor listener (v0.0.25).
     * Default off; read early (Application onCreate) because the
     * ad SDK registers during the splash, before the home frame.
     */
    static volatile boolean cainiaoAdBlockEnabled = false;
    /** Xiaoheihe swipe-select (v0.0.32), default on. */
    static volatile boolean swipeSelect = true;

    /**
     * Minimum width of each visible tab column, dp. Taobao defaults to
     * 103 (the v0.1.5 three-tab widening); other apps default to 0
     * (natural hug, no widening) until the user tunes them. The hug
     * cap still shrinks columns to fit the screen.
     */
    static volatile int tabMinWidthDp = 103;

    /** Prefs file in the module app, written by the settings UI. */
    static final String UI_PREFS = "liquid_glass14_cfg";

    /**
     * Whether the pill's unselected tabs should use the dark-mode colour
     * (white). Follows the system UI mode when themeMode is 0.
     */
    static boolean isDarkTheme(Context ctx) {
        if (themeMode == 1) {
            return false;
        }
        if (themeMode == 2) {
            return true;
        }
        try {
            int night = ctx.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            return night == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable t) {
            return false;
        }
    }

    private GlassConfig() {
    }

    /** True once the provider has answered in this process. */
    private static volatile boolean sProviderLoadedOnce;

    /** Whether the most recent load actually came from the provider. */
    static volatile boolean lastLoadViaProvider;

    static boolean providerLoadedOnce() {
        return sProviderLoadedOnce;
    }

    static void load(Context ctx) {
        HostApp app = LiquidGlassModule.app();
        boolean ok = false;
        try {
            ok = loadFromProvider(ctx, app);
        } catch (Throwable t) {
            LiquidGlassModule.logErr("config provider read failed, falling back", t);
        }
        lastLoadViaProvider = ok;
        if (ok) {
            sProviderLoadedOnce = true;
        }
        if (!ok && sProviderLoadedOnce) {
            // Transient provider failure (settings app cold / provider
            // race on host cold start) must not clobber a config we
            // already read successfully — for default-off apps (QQ /
            // WeChat) the fallback below would flip enabled back to
            // false and the pill would vanish for that launch, which
            // reads as "sometimes works, sometimes doesn't". Keep the
            // last known values; the next resume re-reads.
            LiquidGlassModule.log(android.util.Log.WARN,
                    "config provider transient failure, keeping last known"
                            + " config enabled=" + enabled);
        } else if (!ok) {
            try {
                SharedPreferences p = ctx.getSharedPreferences(PREFS, 0);
                barOffsetDp = p.getInt("barOffsetDp", barOffsetDp);
                pillExtraHeightDp = p.getInt("pillExtraHeightDp", pillExtraHeightDp);
                pillSideInsetDp = p.getInt("pillSideInsetDp", pillSideInsetDp);
                themeMode = p.getInt("themeMode", themeMode);
                enabled = p.getBoolean("enabled",
                        app != null ? app.defaultEnabled : enabled);
                hideVideoTab = p.getBoolean("hideVideoTab", hideVideoTab);
                hideCartTab = p.getBoolean("hideCartTab", hideCartTab);
                hidePddVideoTab = p.getBoolean("hidePddVideoTab", hidePddVideoTab);
                hidePddCouponTab = p.getBoolean("hidePddCouponTab", hidePddCouponTab);
                hideWeChatEmojiRow = p.getBoolean("hideWeChatEmojiRow", hideWeChatEmojiRow);
                hideWeChatShopCardRow = p.getBoolean("hideWeChatShopCardRow", hideWeChatShopCardRow);
                hideWeChatWorksRow = p.getBoolean("hideWeChatWorksRow", hideWeChatWorksRow);
                hideWeChatMomentsRow = p.getBoolean("hideWeChatMomentsRow", hideWeChatMomentsRow);
                hideMeituanXiaotuanTab = p.getBoolean("hideMeituanXiaotuanTab", hideMeituanXiaotuanTab);
                hideMeituanCartTab = p.getBoolean("hideMeituanCartTab", hideMeituanCartTab);
                hideNeteaseSearchTab = p.getBoolean("hideNeteaseSearchTab", hideNeteaseSearchTab);
                hideNeteaseNotesTab = p.getBoolean("hideNeteaseNotesTab", hideNeteaseNotesTab);
                hideCainiaoDiscoverTab = p.getBoolean("hideCainiaoDiscoverTab", hideCainiaoDiscoverTab);
                hideCainiaoCouponTab = p.getBoolean("hideCainiaoCouponTab", hideCainiaoCouponTab);
                cainiaoAdBlockEnabled = p.getBoolean("cainiaoAdBlockEnabled", cainiaoAdBlockEnabled);
                tabMinWidthDp = p.getInt("tabMinWidthDp", tabMinWidthDp);
            } catch (Throwable t) {
                LiquidGlassModule.logErr("config load failed", t);
            }
        }
        if (!ok && !sProviderLoadedOnce && app == HostApp.MEITUAN) {
            // v0.0.29 Meituan root cause: scope/entry/process name
            // are all correct and the probe injects fine, but the
            // formal module alone depends on ConfigProvider, and
            // the Meituan process apparently cannot reach it. The
            // v0.0.19 provider-race guard then refused to install
            // at all, and DiagLog (also provider-backed) produced
            // zero log lines — a silent dead adapter. Meituan is
            // default-ON, so when the provider has never answered
            // in this process it falls back to the provider's own
            // defaults (the exact values ConfigProvider would
            // serve for a fresh install) and installs with those.
            // Trade-off, Meituan only: per-app/master switches and
            // tuning cannot take effect until the provider answers
            // once; from that first answer on, the normal guard
            // and switch handling apply unchanged. Every other
            // host keeps the v0.0.19 guard exactly as before.
            barOffsetDp = 24;
            pillExtraHeightDp = 12;
            pillSideInsetDp = 30;
            themeMode = 0;
            enabled = true;
            masterEnabled = true;
            hideMeituanXiaotuanTab = false;
            hideMeituanCartTab = true;
            tabMinWidthDp = 0;
            // v0.0.31: the provider never answers inside Meituan
            // (field log viaProvider=false), so the hide switches
            // could never reach it — that is why 小团/购物车
            // toggles did nothing. Fallback channel: the settings
            // UI mirrors Meituan's switches to
            // Download/拟态实验室/meituan-config.txt via
            // MediaStore (the same route the diagnostic dual-write
            // proved writable from this process); read it back
            // here. Any failure keeps the defaults above (cart
            // hidden), never blocks install.
            // v0.0.34: broadcast channel first (persisted in
            // Meituan's own prefs), file mirror as backup.
            if (!MeituanConfigChannel.applyPersisted(ctx)) {
                readMeituanConfigFile(ctx);
            }
        }
        clamp();
        // v0.0.19: every config read lands in the diagnostic log so a
        // switch that "does nothing" can be traced to the exact value
        // the host saw (identical lines are throttled by DiagLog).
        DiagLog.report("INFO", "config read masterEnabled="
                + masterEnabled + " enabled=" + enabled
                + " tabMinWidthDp=" + tabMinWidthDp
                + " barOffsetDp=" + barOffsetDp
                + " pillExtraHeightDp=" + pillExtraHeightDp
                + " pillSideInsetDp=" + pillSideInsetDp
                + " viaProvider=" + ok
                + (app == HostApp.MEITUAN && !ok
                        && !sProviderLoadedOnce
                        ? " meituanDefaultConfig=true" : ""));
        LiquidGlassModule.log(android.util.Log.INFO,
                "config loaded: app=" + app + " enabled=" + enabled
                        + " hideVideo=" + hideVideoTab
                        + " hideCart=" + hideCartTab
                        + " hidePddVideo=" + hidePddVideoTab
                        + " hidePddCoupon=" + hidePddCouponTab
                        + " hideWeChatRows=" + hideWeChatEmojiRow + "/"
                        + hideWeChatShopCardRow + "/" + hideWeChatWorksRow
                        + "/" + hideWeChatMomentsRow
                        + " tabMinWidthDp=" + tabMinWidthDp
                        + " barOffsetDp=" + barOffsetDp
                        + " pillExtraHeightDp=" + pillExtraHeightDp
                        + " pillSideInsetDp=" + pillSideInsetDp
                        + " themeMode=" + themeMode
                        + " viaProvider=" + ok);
    }

    /** Meituan fallback config file (v0.0.31, see load()). */
    private static void readMeituanConfigFile(Context ctx) {
        // v0.0.33: field log showed "config file not found" on
        // every read. MediaStore Downloads rows are only visible
        // to their owner app under scoped storage: the settings
        // app wrote the file, Meituan's query could never see
        // it (the diagnostic dual-write worked only because
        // Meituan itself owned that file). Read direct paths
        // first: Meituan's own files dir (settings mirrors there
        // via the already-authorized root), then the public
        // Download path, then MediaStore as last resort.
        try {
            java.io.File ext = ctx.getExternalFilesDir(null);
            java.io.File[] direct = new java.io.File[]{
                    ext == null ? null : new java.io.File(ext,
                            "meituan-config.txt"),
                    new java.io.File(ctx.getFilesDir(),
                            "meituan-config.txt"),
                    new java.io.File(
                            "/sdcard/Download/\u62df\u6001\u5b9e\u9a8c\u5ba4"
                                    + "/meituan-config.txt")};
            for (java.io.File f : direct) {
                if (f == null) {
                    continue;
                }
                DiagLog.report("INFO", "meituan config direct probe "
                        + f.getPath() + " exists=" + f.exists()
                        + " canRead=" + f.canRead()
                        + " len=" + f.length());
                if (f.isFile() && f.length() > 0
                        && f.length() < 8192) {
                    String body = new String(
                            java.nio.file.Files.readAllBytes(
                                    f.toPath()),
                            java.nio.charset.StandardCharsets.UTF_8);
                    if (applyMeituanConfigBody(body)) {
                        DiagLog.report("INFO",
                                "meituan config file read (direct "
                                        + f.getParent() + ")"
                                        + " hideXiaotuan="
                                        + hideMeituanXiaotuanTab
                                        + " hideCart="
                                        + hideMeituanCartTab
                                        + " enabled=" + enabled
                                        + " masterEnabled="
                                        + masterEnabled);
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            String rel = android.os.Environment.DIRECTORY_DOWNLOADS
                    + "/拟态实验室";
            android.net.Uri uri = null;
            for (String path : new String[]{rel, rel + "/"}) {
                try (android.database.Cursor c = ctx.getContentResolver()
                        .query(android.provider.MediaStore.Downloads
                                        .EXTERNAL_CONTENT_URI,
                                new String[]{android.provider.MediaStore
                                        .Downloads._ID},
                                android.provider.MediaStore.Downloads
                                        .DISPLAY_NAME + "=? AND "
                                        + android.provider.MediaStore
                                                .Downloads.RELATIVE_PATH
                                        + "=?",
                                new String[]{"meituan-config.txt", path},
                                android.provider.MediaStore.Downloads
                                        ._ID + " DESC")) {
                    if (c != null && c.moveToFirst()) {
                        uri = android.content.ContentUris.withAppendedId(
                                android.provider.MediaStore.Downloads
                                        .EXTERNAL_CONTENT_URI,
                                c.getLong(0));
                        break;
                    }
                }
            }
            if (uri == null) {
                DiagLog.report("INFO",
                        "meituan config file not found, defaults apply");
                return;
            }
            StringBuilder sb = new StringBuilder();
            try (java.io.InputStream in = ctx.getContentResolver()
                    .openInputStream(uri)) {
                if (in == null) {
                    return;
                }
                byte[] buf = new byte[1024];
                int n;
                while ((n = in.read(buf)) > 0 && sb.length() < 8192) {
                    sb.append(new String(buf, 0, n,
                            java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            applyMeituanConfigBody(sb.toString());
            DiagLog.report("INFO", "meituan config file read"
                    + " hideXiaotuan=" + hideMeituanXiaotuanTab
                    + " hideCart=" + hideMeituanCartTab
                    + " enabled=" + enabled
                    + " masterEnabled=" + masterEnabled);
        } catch (Throwable t) {
            DiagLog.report("WARN", "meituan config file read failed: "
                    + t.getClass().getSimpleName());
        }
    }

    private static boolean applyMeituanConfigBody(String body) {
        boolean any = false;
        for (String line : body.split("\n")) {
            String[] kv = line.trim().split("=", 2);
            if (kv.length != 2) {
                continue;
            }
            boolean v = "1".equals(kv[1].trim());
            switch (kv[0].trim()) {
                case "hideXiaotuan":
                    hideMeituanXiaotuanTab = v;
                    any = true;
                    break;
                case "hideCart":
                    hideMeituanCartTab = v;
                    any = true;
                    break;
                case "enabled":
                    enabled = v;
                    any = true;
                    break;
                case "masterEnabled":
                    masterEnabled = v;
                    any = true;
                    break;
                default:
                    break;
            }
        }
        return any;
    }

    private static void clamp() {
        barOffsetDp = Math.max(0, Math.min(60, barOffsetDp));
        pillExtraHeightDp = Math.max(0, Math.min(40, pillExtraHeightDp));
        pillSideInsetDp = Math.max(0, Math.min(60, pillSideInsetDp));
        tabMinWidthDp = Math.max(0, Math.min(160, tabMinWidthDp));
        themeMode = Math.max(0, Math.min(2, themeMode));
    }

    /** Returns true when the provider answered. */
    private static boolean loadFromProvider(Context ctx, HostApp app) {
        Cursor c = null;
        try {
            Uri uri = app != null
                    ? Uri.withAppendedPath(CONFIG_URI, app.pkg)
                    : CONFIG_URI;
            c = ctx.getContentResolver().query(uri, null, null, null, null);
            if (c == null || !c.moveToFirst()) {
                return false;
            }
            barOffsetDp = intCol(c, "barOffsetDp", barOffsetDp);
            pillExtraHeightDp = intCol(c, "pillExtraHeightDp", pillExtraHeightDp);
            pillSideInsetDp = intCol(c, "pillSideInsetDp", pillSideInsetDp);
            themeMode = intCol(c, "themeMode", themeMode);
            enabled = intCol(c, "enabled", enabled ? 1 : 0) != 0;
            masterEnabled = intCol(c, "masterEnabled",
                    masterEnabled ? 1 : 0) != 0;
            hideVideoTab = intCol(c, "hideVideoTab", hideVideoTab ? 1 : 0) != 0;
            hideCartTab = intCol(c, "hideCartTab", hideCartTab ? 1 : 0) != 0;
            hidePddVideoTab = intCol(c, "hidePddVideoTab",
                    hidePddVideoTab ? 1 : 0) != 0;
            hidePddCouponTab = intCol(c, "hidePddCouponTab",
                    hidePddCouponTab ? 1 : 0) != 0;
            hideWeChatEmojiRow = intCol(c, "hideWeChatEmojiRow",
                    hideWeChatEmojiRow ? 1 : 0) != 0;
            hideWeChatShopCardRow = intCol(c, "hideWeChatShopCardRow",
                    hideWeChatShopCardRow ? 1 : 0) != 0;
            hideWeChatWorksRow = intCol(c, "hideWeChatWorksRow",
                    hideWeChatWorksRow ? 1 : 0) != 0;
            hideWeChatMomentsRow = intCol(c, "hideWeChatMomentsRow",
                    hideWeChatMomentsRow ? 1 : 0) != 0;
            hideMeituanXiaotuanTab = intCol(c, "hideMeituanXiaotuanTab",
                    hideMeituanXiaotuanTab ? 1 : 0) != 0;
            hideMeituanCartTab = intCol(c, "hideMeituanCartTab",
                    hideMeituanCartTab ? 1 : 0) != 0;
            hideNeteaseSearchTab = intCol(c, "hideNeteaseSearchTab",
                    hideNeteaseSearchTab ? 1 : 0) != 0;
            hideNeteaseNotesTab = intCol(c, "hideNeteaseNotesTab",
                    hideNeteaseNotesTab ? 1 : 0) != 0;
            hideCainiaoDiscoverTab = intCol(c, "hideCainiaoDiscoverTab",
                    hideCainiaoDiscoverTab ? 1 : 0) != 0;
            hideCainiaoCouponTab = intCol(c, "hideCainiaoCouponTab",
                    hideCainiaoCouponTab ? 1 : 0) != 0;
            cainiaoAdBlockEnabled = intCol(c, "cainiaoAdBlockEnabled",
                    cainiaoAdBlockEnabled ? 1 : 0) != 0;
            swipeSelect = intCol(c, "swipeSelect",
                    swipeSelect ? 1 : 0) != 0;
            tabMinWidthDp = intCol(c, "tabMinWidthDp", tabMinWidthDp);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static int intCol(Cursor c, String name, int fallback) {
        int idx = c.getColumnIndex(name);
        return idx >= 0 && !c.isNull(idx) ? c.getInt(idx) : fallback;
    }
}
