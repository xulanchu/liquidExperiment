package io.github.xulanchu.liquidExperiment;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

import java.util.List;

/**
 * Serves per-app tuning values to the module code inside host apps.
 *
 * <p>The settings UI and a hooked host process run under different
 * UIDs, so neither can read the other's SharedPreferences directly.
 * The UI writes into the module app's prefs; this provider (exported)
 * hands values back through a query whose URI carries the asking
 * host's package name ({@code /config/<pkg>}), so each adapted app
 * reads its own keys. Taobao keeps its historical unprefixed keys;
 * other apps use {@code <keyPrefix>BarOffsetDp}-style keys. Values are
 * plain dp numbers/flags, not secrets.
 *
 * <p>Update accepts two write-backs from whitelisted host packages:
 * the injection heartbeat (settings home status card) and diagnostic
 * log lines (settings log page, ring-buffered). A spoofed write could
 * only fake that status/log, nothing else. Insert/delete are no-ops.
 */
public class ConfigProvider extends ContentProvider {

    private static final String PREFS = GlassConfig.UI_PREFS;

    /** Host packages allowed to report heartbeat / diagnostic lines. */
    private static final String[] HOST_PACKAGES = {
            "com.taobao.taobao",
            "com.xunmeng.pinduoduo",
            "com.tencent.mm",
            "com.tencent.mobileqq",
            "com.eg.android.AlipayGphone",
            "com.sankuai.meituan",
            "com.netease.cloudmusic",
            "com.cainiao.wireless",
            "com.max.xiaoheihe",
    };

    /** Diagnostic ring buffer: prefs key, line cap and char cap. */
    static final String DIAG_KEY = "diagLog";
    private static final int DIAG_MAX_LINES = 200;
    private static final int DIAG_MAX_CHARS = 60_000;

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        Context ctx = getContext();
        if (ctx == null) {
            return null;
        }
        SharedPreferences p = ctx.getSharedPreferences(PREFS, 0);
        // v0.0.18 rollback: QQ tab width back to natural hug (0),
        // the v0.0.7-0.0.10 form. One-time migration drops a stored
        // 84dp from the v0.0.15 default era.
        if (!p.getBoolean("qqWidthRollback18", false)) {
            SharedPreferences.Editor e = p.edit()
                    .putBoolean("qqWidthRollback18", true);
            if (p.getInt("qqTabMinWidthDp", 0) == 84) {
                e.remove("qqTabMinWidthDp");
            }
            e.apply();
        }
        // v0.0.21 one-time: drop an explicitly stored 0 width so
        // the restored WeChat/QQ defaults take effect.
        if (!p.getBoolean("widthRestore21", false)) {
            SharedPreferences.Editor e = p.edit()
                    .putBoolean("widthRestore21", true);
            if (p.getInt("wechatTabMinWidthDp", -1) == 0) {
                e.remove("wechatTabMinWidthDp");
            }
            if (p.getInt("qqTabMinWidthDp", -1) == 0) {
                e.remove("qqTabMinWidthDp");
            }
            e.apply();
        }
        // v0.0.22: QQ default width one notch wider again (user:
        // still cramped at 903px). Drop a stored 74dp from the
        // v0.0.21 default era so the 84dp default (~1000px total)
        // takes effect; a deliberately tuned other value stays.
        if (!p.getBoolean("qqWidth84v22", false)) {
            SharedPreferences.Editor e = p.edit()
                    .putBoolean("qqWidth84v22", true);
            if (p.getInt("qqTabMinWidthDp", -1) == 74) {
                e.remove("qqTabMinWidthDp");
            }
            e.apply();
        }
        // v0.0.24: QQ default width wider again at the user's
        // direction (112dp per tab). Drop a stored 84dp from the
        // v0.0.22/v0.0.23 default era so the 112dp default takes
        // effect; a deliberately tuned other value stays.
        if (!p.getBoolean("qqWidth112v24", false)) {
            SharedPreferences.Editor e = p.edit()
                    .putBoolean("qqWidth112v24", true);
            if (p.getInt("qqTabMinWidthDp", -1) == 84) {
                e.remove("qqTabMinWidthDp");
            }
            e.apply();
        }
        // v0.0.28: Cainiao default width 112dp per tab (same as
        // QQ, user direction). Drop a stored 0 from the natural-
        // width era so the new default takes effect.
        if (!p.getBoolean("cainiaoWidth112v28", false)) {
            SharedPreferences.Editor e = p.edit()
                    .putBoolean("cainiaoWidth112v28", true);
            if (p.getInt("cainiaoTabMinWidthDp", -1) == 0) {
                e.remove("cainiaoTabMinWidthDp");
            }
            e.apply();
        }
        // v0.0.31: Meituan cart entry hidden by default (user
        // direction; checkout bar would be covered by the pill,
        // same as Taobao). Drop a stored false from the
        // default-off era once; a later explicit choice stays.
        if (!p.getBoolean("meituanCartDefaultV31", false)) {
            SharedPreferences.Editor e = p.edit()
                    .putBoolean("meituanCartDefaultV31", true);
            if (!p.getBoolean("meituanHideCartTab", false)) {
                e.remove("meituanHideCartTab");
            }
            e.apply();
        }
        List<String> seg = uri.getPathSegments();
        String pkg = seg.size() >= 2 ? seg.get(1) : "com.taobao.taobao";
        HostApp app = HostApp.forPackage(pkg);
        String prefix = app != null ? app.keyPrefix : "taobao";
        boolean legacy = "taobao".equals(prefix);
        boolean defEnabled = app == null || app.defaultEnabled;
        // v0.0.21: restore pre-probe default pill widths (user:
        // v0.0.20 too narrow). At density 3.5, shadowPad=49px and
        // row pad=14px: WeChat 81dp x4 -> hostW ~1258px (was 1254),
        // QQ 112dp x3 -> hostW ~1300px (v0.0.24, user direction;
        // 84dp/~1000px in v0.0.22-23, 74dp/903px in v0.0.21).
        // Plain minimums in
        // hugContentWidth; heights untouched.
        MatrixCursor c = new MatrixCursor(new String[]{
                "barOffsetDp", "pillExtraHeightDp", "pillSideInsetDp", "themeMode",
                "enabled", "hideVideoTab", "hideCartTab", "tabMinWidthDp",
                "hidePddVideoTab", "hidePddCouponTab",
                "hideWeChatEmojiRow", "hideWeChatShopCardRow",
                "hideWeChatWorksRow", "hideWeChatMomentsRow",
                "hideMeituanXiaotuanTab", "hideMeituanCartTab",
                "hideNeteaseSearchTab", "hideNeteaseNotesTab",
                "hideCainiaoDiscoverTab", "hideCainiaoCouponTab",
                "cainiaoAdBlockEnabled", "swipeSelect",
                "masterEnabled"});
        c.addRow(new Object[]{
                intPref(p, prefix, "BarOffsetDp", legacy, 24),
                intPref(p, prefix, "PillExtraHeightDp", legacy, 12),
                intPref(p, prefix, "PillSideInsetDp", legacy,
                        "xiaoheihe".equals(prefix) ? 16 : 30),
                intPref(p, prefix, "ThemeMode", legacy, 0),
                p.getBoolean(prefix + "Enabled", defEnabled) ? 1 : 0,
                p.getBoolean("hideVideoTab", true) ? 1 : 0,
                p.getBoolean("hideCartTab", true) ? 1 : 0,
                intPref(p, prefix, "TabMinWidthDp", legacy,
                        legacy ? 103
                                : "wechat".equals(prefix) ? 81
                                : "qq".equals(prefix) ? 112
                                : "cainiao".equals(prefix) ? 112 : 0),
                p.getBoolean("pinduoduoHideVideoTab", false) ? 1 : 0,
                p.getBoolean("pinduoduoHideCouponTab", false) ? 1 : 0,
                p.getBoolean("wechatHideEmojiRow", false) ? 1 : 0,
                p.getBoolean("wechatHideShopCardRow", false) ? 1 : 0,
                p.getBoolean("wechatHideWorksRow", false) ? 1 : 0,
                p.getBoolean("wechatHideMomentsRow", false) ? 1 : 0,
                p.getBoolean("meituanHideXiaotuanTab", false) ? 1 : 0,
                p.getBoolean("meituanHideCartTab", true) ? 1 : 0,
                p.getBoolean("neteaseHideSearchTab", false) ? 1 : 0,
                p.getBoolean("neteaseHideNotesTab", false) ? 1 : 0,
                p.getBoolean("cainiaoHideDiscoverTab", false) ? 1 : 0,
                p.getBoolean("cainiaoHideCouponTab", false) ? 1 : 0,
                p.getBoolean("cainiaoAdBlockEnabled", false) ? 1 : 0,
                p.getBoolean("xiaoheiheSwipeSelect", true) ? 1 : 0,
                p.getBoolean("masterEnabled", true) ? 1 : 0});
        return c;
    }

    /**
     * Per-app int pref. Taobao's historical keys are unprefixed with a
     * lowercase first letter ({@code barOffsetDp}); other apps use
     * {@code <prefix>BarOffsetDp} and fall back to the default, never
     * to Taobao's tuned values.
     */
    private static int intPref(SharedPreferences p, String prefix,
                               String suffix, boolean legacy, int def) {
        if (legacy) {
            String key = Character.toLowerCase(suffix.charAt(0))
                    + suffix.substring(1);
            return p.getInt(key, def);
        }
        return p.getInt(prefix + suffix, def);
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.item/vnd.io.github.xulanchu.liquidExperiment.config";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null; // read-only; the tuning UI writes the prefs directly
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0; // read-only
    }

    private static boolean whitelisted(String pkg) {
        for (String p : HOST_PACKAGES) {
            if (p.equals(pkg)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        Context ctx = getContext();
        if (ctx == null || values == null) {
            return 0;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, 0);

        String diagPkg = values.getAsString("diagPkg");
        String diagLine = values.getAsString("diagLine");
        if (diagPkg != null || diagLine != null) {
            if (!whitelisted(diagPkg) || diagLine == null
                    || diagLine.isEmpty() || diagLine.length() > 600) {
                return 0;
            }
            String old = prefs.getString(DIAG_KEY, "");
            String merged = (old == null || old.isEmpty())
                    ? diagLine : old + "\n" + diagLine;
            String[] lines = merged.split("\n");
            if (lines.length > DIAG_MAX_LINES) {
                StringBuilder sb = new StringBuilder();
                for (int i = lines.length - DIAG_MAX_LINES;
                     i < lines.length; i++) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(lines[i]);
                }
                merged = sb.toString();
            }
            if (merged.length() > DIAG_MAX_CHARS) {
                merged = merged.substring(merged.length() - DIAG_MAX_CHARS);
                int nl = merged.indexOf('\n');
                if (nl >= 0) {
                    merged = merged.substring(nl + 1);
                }
            }
            prefs.edit().putString(DIAG_KEY, merged).apply();
            return 1;
        }

        String pkg = values.getAsString("heartbeatPkg");
        Long at = values.getAsLong("heartbeatAt");
        if (!whitelisted(pkg) || at == null || at <= 0) {
            return 0;
        }
        String framework = values.getAsString("heartbeatFramework");
        prefs.edit()
                .putString("heartbeatPkg", pkg)
                .putLong("heartbeatAt", at)
                .putString("heartbeatFramework",
                        framework != null ? framework : "")
                .apply();
        return 1;
    }
}
