package io.github.xulanchu.liquidExperiment;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.provider.MediaStore;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.view.ViewOutlineProvider;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Desktop entry + settings UI for 拟态实验室 (LiquidExperiment).
 *
 * <p>Two-level structure (v0.0.2, about page enriched in v0.0.3, Miuix-style skin + Xposed heartbeat status in v0.0.4, installed-app filtering + More card in v0.0.5, adapted-version check in v0.0.6): the home page is only the app list —
 * one row per app (avatar initial, name, status, enable switch at the
 * row end). Tapping an adapted app opens its detail page with all the
 * tuning controls; the system back key returns to the list. No tuning
 * controls live on the home page.
 *
 * <p>Plain native views, no Compose. Settings are written to this app's
 * SharedPreferences ({@link GlassConfig#UI_PREFS}); the code running
 * inside a host app reads them back through {@link ConfigProvider}.
 * Config keys are unchanged from v0.0.1, so saved settings survive.
 * Per-app enable keys follow {@code <app>Enabled} (e.g.
 * {@code taobaoEnabled}); future apps add their own prefixed keys.
 */
public class MainActivity extends Activity {

    /** One row of the home app list. */
    private static final class AppEntry {
        final String name;
        final String initial;
        final int avatarColor;
        final String packageName;
        /** Enable-switch pref key; null while the app is not adapted. */
        final String enabledKey;
        /** Verified adapted versionName; null until adapted. */
        final String adaptedVersion;
        /** Install source of the verified build, e.g. Google Play. */
        final String adaptedSource;
        /** Enable-switch default (WeChat/QQ off: account risk). */
        final boolean defaultEnabled;
        /** Settings key prefix for per-app tuning keys. */
        final String keyPrefix;
        /** Refreshed every time the home page is shown. */
        boolean installed;
        /** Installed versionName; null when not installed. */
        String installedVersion;

        AppEntry(String name, String initial, int avatarColor,
                 String packageName, String enabledKey) {
            this(name, initial, avatarColor, packageName, enabledKey,
                    null, null, true, null);
        }

        AppEntry(String name, String initial, int avatarColor,
                 String packageName, String enabledKey,
                 String adaptedVersion, String adaptedSource,
                 boolean defaultEnabled, String keyPrefix) {
            this.name = name;
            this.initial = initial;
            this.avatarColor = avatarColor;
            this.packageName = packageName;
            this.enabledKey = enabledKey;
            this.adaptedVersion = adaptedVersion;
            this.adaptedSource = adaptedSource;
            this.defaultEnabled = defaultEnabled;
            this.keyPrefix = keyPrefix;
        }

        boolean adapted() {
            return enabledKey != null;
        }
    }

    /** Full adaptation catalog (24 apps); nine in scope, each with
     *  its build version and source shown for reference only
     *  (v0.1.0: no adapted/unadapted prompt). */
    private static final AppEntry[] APPS = {
            new AppEntry("微信", "微", Color.rgb(7, 193, 96), "com.tencent.mm", "wechatEnabled",
                    "8.0.80", "Google Play", false, "wechat"),
            new AppEntry("QQ", "Q", Color.rgb(18, 183, 245), "com.tencent.mobileqq", "qqEnabled",
                    "9.3.90", "应用商店", false, "qq"),
            new AppEntry("支付宝", "支", Color.rgb(22, 119, 255), "com.eg.android.AlipayGphone", "alipayEnabled",
                    "12.12.66.8000", "应用商店", false, "alipay"),
            new AppEntry("抖音", "抖", Color.rgb(25, 25, 25), "com.ss.android.ugc.aweme", null),
            new AppEntry("抖音极速版", "抖", Color.rgb(60, 60, 60), "com.ss.android.ugc.aweme.lite", null),
            new AppEntry("快手", "快", Color.rgb(255, 102, 0), "com.smile.gifmaker", null),
            new AppEntry("快手极速版", "快", Color.rgb(255, 140, 40), "com.kuaishou.nebula", null),
            new AppEntry("网易云音乐", "云", Color.rgb(236, 65, 65), "com.netease.cloudmusic", "neteaseEnabled",
                    "9.6.45", "应用商店", true, "netease"),
            new AppEntry("酷狗音乐", "酷", Color.rgb(0, 170, 240), "com.kugou.android", null),
            new AppEntry("QQ音乐", "Q", Color.rgb(49, 194, 124), "com.tencent.qqmusic", null),
            new AppEntry("王者营地", "王", Color.rgb(200, 150, 60), "com.tencent.gamehelper.smoba", null),
            new AppEntry("哔哩哔哩", "哔", Color.rgb(251, 114, 153), "tv.danmaku.bili", null),
            new AppEntry("千问", "千", Color.rgb(98, 80, 240), "com.aliyun.tongyi", null),
            new AppEntry("菜鸟", "菜", Color.rgb(0, 170, 255), "com.cainiao.wireless", "cainiaoEnabled",
                    "8.11.1207", "应用商店", true, "cainiao"),
            new AppEntry("小红书", "红", Color.rgb(255, 36, 66), "com.xingin.xhs", null),
            new AppEntry("百词斩", "百", Color.rgb(0, 180, 140), "com.jiongji.andriod.card", null),
            new AppEntry("腾讯元宝", "元", Color.rgb(80, 140, 255), "com.tencent.hunyuan.app.chat", null),
            new AppEntry("作业帮", "作", Color.rgb(60, 160, 255), "com.baidu.homework", null),
            new AppEntry("拼多多", "拼", Color.rgb(224, 32, 32), "com.xunmeng.pinduoduo", "pinduoduoEnabled",
                    "8.35.0", "应用商店", true, "pinduoduo"),
            new AppEntry("美团", "美", Color.rgb(255, 200, 0), "com.sankuai.meituan", "meituanEnabled",
                    "12.63.474", "Google Play", true, "meituan"),
            new AppEntry("淘宝", "淘", Color.rgb(255, 90, 0), "com.taobao.taobao", "taobaoEnabled",
                    "10.70.1.603", "Google Play", true, "taobao"),
            new AppEntry("小黑盒", "盒", Color.rgb(40, 40, 48), "com.max.xiaoheihe", "xiaoheiheEnabled",
                    "1.3.405", "应用商店", true, "xiaoheihe"),
            new AppEntry("红果短剧", "果", Color.rgb(255, 60, 60), "com.phoenix.read.oversea.gp", null),
            new AppEntry("中国移动云盘", "移", Color.rgb(0, 140, 220), "com.chinamobile.mcloud", null),
    };

    /** Bump when the agreement text changes to re-prompt everyone. */
    private static final int AGREEMENT_VERSION = 1;
    private static final String AGREEMENT_KEY = "agreementAcceptedVersion";
    private static final String AGREEMENT_PHRASE = "我已确认风险继续使用";
    private static final String AGREEMENT_TEXT =
            "用户协议与风险告知（v" + AGREEMENT_VERSION + "）\n\n"
            + "1. 本软件「拟态实验室」是 Xposed 模块，启用后会注入淘宝等目标应用，"
            + "修改其界面与运行行为。\n\n"
            + "2. 注入可能导致目标应用异常、闪退、功能失效，或触发其账号风控"
            + "（如限制功能、封号）。由此产生的一切后果由使用者自行承担。\n\n"
            + "3. 本软件为非官方产品，与淘宝、拼多多、微信、QQ、支付宝等各应用厂商"
            + "无任何隶属或合作关系，各应用名称与商标归其权利人所有。\n\n"
            + "4. 本软件仅供学习与研究使用，请勿用于破坏目标应用正常运行、"
            + "绕过其安全机制或任何违法违规用途。\n\n"
            + "5. 本软件采用与上游一致的 MIT 协议开源：保留版权与许可声明即可"
            + "自由使用、复制、修改、逆向工程、分发与再发布；软件按「现状」"
            + "提供，不作任何明示或暗示的担保；"
            + "作者不对使用本软件造成的任何损失负责。\n\n"
            + "6. 用户自行对本软件进行破解、篡改等行为造成不可逆损坏的，"
            + "开发者不承担责任。\n\n"
            + "7. 继续使用即表示你已阅读、理解并自愿承担上述风险。";

    private static final String GITHUB_USER = "xulanchu";
    private static final String GITHUB_PROFILE_URL = "https://github.com/xulanchu";
    private static final String REPO_URL =
            "https://github.com/xulanchu/liquidExperiment";
    private static final String AVATAR_URL = "https://github.com/xulanchu.png";
    private static final String RELEASES_API_URL =
            "https://api.github.com/repos/xulanchu/liquidExperiment/releases/latest";
    private static final String AVATAR_CACHE_NAME = "github_avatar.png";
    /** v0.1.0: check GitHub Releases once on launch (default on). */
    private static final String AUTO_UPDATE_KEY = "autoCheckUpdate";
    private static boolean sAutoUpdateChecked;

    private SharedPreferences prefs;
    private boolean dark;
    private int textColor;
    private int subColor;
    private int cardColor;
    private int bgColor;
    private int accentColor;
    private int dividerColor;
    /** Warm light-theme helpers (v0.0.9, reference-style palette). */
    private int secondaryColor;
    private int statusOkCardColor;
    private int statusWarnCardColor;
    /** 0 = home, 1 = detail, 2 = about, 3 = agreement gate, 4 = agreement view. */
    private int pageState;
    /** Home "More" card expanded; session-only, not persisted. */
    private boolean moreExpanded;
    private boolean logFromAbout;

    /** Settings-UI appearance (v0.0.8): 0 follow system, 1 light, 2 dark. */
    private static final String APPEARANCE_MODE_KEY = "appearanceMode";
    private static final String ACCENT_INDEX_KEY = "accentColorIndex";
    private static final String[] ACCENT_NAMES =
            {"澎湃蓝", "翡翠绿", "葡萄紫", "活力橙", "樱花粉",
                    "勃艮第酒红"};
    private static final int[][] ACCENT_COLORS = {
            {Color.rgb(52, 130, 255), Color.rgb(91, 155, 255)},
            {Color.rgb(0, 168, 107), Color.rgb(52, 199, 123)},
            {Color.rgb(122, 82, 220), Color.rgb(167, 139, 250)},
            {Color.rgb(240, 110, 20), Color.rgb(255, 159, 67)},
            {Color.rgb(232, 84, 140), Color.rgb(255, 130, 175)},
            // v0.0.25 勃艮第酒红: deep wine #722F37 on light;
            // lifted to #C25E6B on dark so it keeps contrast
            // against black cards and under white button text.
            // Appended last: stored indices 0-4 keep meaning.
            {Color.rgb(114, 47, 55), Color.rgb(194, 94, 107)},
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(GlassConfig.UI_PREFS, MODE_PRIVATE);
        // v0.0.31: mirror Meituan switches to the fallback file
        // channel (its process cannot reach ConfigProvider).
        writeMeituanConfigFile();
        applyAppearancePalette();
        if (prefs.getInt(AGREEMENT_KEY, 0) < AGREEMENT_VERSION) {
            showAgreement(false);
        } else {
            showHome();
            maybeAutoCheckUpdate();
        }
    }

    @Override
    public void onBackPressed() {
        if (pageState == 1 || pageState == 2) {
            showHome();
        } else if (pageState == 5) {
            if (logFromAbout) {
                showAbout();
            } else {
                showHome();
            }
        } else if (pageState == 4 || pageState == 6 || pageState == 7) {
            showAbout();
        } else {
            // Home, or the agreement gate (cannot be bypassed with back).
            super.onBackPressed();
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) {
            t.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return t;
    }

    private LinearLayout page() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(24), dp(16), dp(36));
        return root;
    }

    private ScrollView scrollOf(LinearLayout root) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        return scroll;
    }

    private LinearLayout.LayoutParams matchWrap(int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topMarginDp);
        return lp;
    }

    private void applyRipple(View v) {
        TypedValue tv = new TypedValue();
        if (getTheme().resolveAttribute(
                android.R.attr.selectableItemBackground, tv, true)) {
            v.setForeground(getDrawable(tv.resourceId));
        }
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    /** Miuix-style pill button: filled accent, or quiet grey secondary. */
    private void styleButton(Button b, boolean primary) {
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(primary ? Color.WHITE : textColor);
        b.setBackground(rounded(primary ? accentColor
                : secondaryColor, 24));
        b.setPadding(dp(20), dp(12), dp(20), dp(12));
        b.setStateListAnimator(null);
    }

    private void tintSwitch(Switch sw) {
        ColorStateList track = new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{accentColor,
                        dark ? Color.rgb(72, 72, 80) : Color.rgb(216, 208, 198)});
        sw.setTrackTintList(track);
        sw.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
    }

    private void tintCheckable(android.widget.CompoundButton cb) {
        cb.setButtonTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{accentColor,
                        dark ? Color.rgb(110, 110, 120) : Color.rgb(180, 180, 190)}));
    }

    /**
     * Recompute the settings-UI palette from the appearance prefs
     * (v0.0.8): light/dark/follow-system plus a user-picked accent.
     * Defaults (follow system + 澎湃蓝) reproduce the pre-v0.0.8 look.
     * Only the settings UI is affected; per-app icon colour in host
     * apps stays the separate themeMode tuning.
     */
    private void applyAppearancePalette() {
        int mode = prefs.getInt(APPEARANCE_MODE_KEY, 0);
        boolean systemDark = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        dark = mode == 1 ? false : mode == 2 ? true : systemDark;
        int idx = prefs.getInt(ACCENT_INDEX_KEY, 0);
        if (idx < 0 || idx >= ACCENT_COLORS.length) {
            idx = 0;
        }
        // Miuix (HyperOS) inspired palette, hand-drawn with native views.
        // Light theme (v0.0.9) follows the user's reference screenshot:
        // warm off-white page, white big-radius cards, soft green status
        // card, near-black titles, warm-grey group labels. Dark unchanged.
        textColor = dark ? Color.rgb(242, 242, 245) : Color.rgb(24, 22, 20);
        subColor = dark ? Color.rgb(158, 158, 168) : Color.rgb(138, 130, 120);
        cardColor = dark ? Color.rgb(28, 28, 32) : Color.WHITE;
        bgColor = dark ? Color.BLACK : Color.rgb(250, 246, 240);
        accentColor = ACCENT_COLORS[idx][dark ? 1 : 0];
        dividerColor = dark ? Color.rgb(48, 48, 54) : Color.rgb(240, 234, 226);
        secondaryColor = dark ? Color.rgb(44, 44, 50)
                : Color.rgb(243, 238, 231);
        statusOkCardColor = dark ? Color.rgb(24, 46, 32)
                : Color.rgb(222, 244, 226);
        statusWarnCardColor = dark ? Color.rgb(52, 40, 20)
                : Color.rgb(252, 238, 214);
        getWindow().getDecorView().setBackgroundColor(bgColor);
        getWindow().setStatusBarColor(bgColor);
        getWindow().setNavigationBarColor(bgColor);
        getWindow().getDecorView().setSystemUiVisibility(dark ? 0
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                        | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    /** Appearance card for the about page: mode radio + accent swatches. */
    private void buildAppearanceCard(LinearLayout root) {
        LinearLayout box = card(root, "外观（设置界面）");
        RadioGroup mode = new RadioGroup(this);
        mode.setOrientation(LinearLayout.HORIZONTAL);
        String[] modeNames = {"跟随系统", "浅色", "深色"};
        int currentMode = prefs.getInt(APPEARANCE_MODE_KEY, 0);
        for (int i = 0; i < modeNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            tintCheckable(rb);
            rb.setText(modeNames[i]);
            rb.setTextColor(textColor);
            rb.setId(i + 1);
            rb.setChecked(currentMode == i);
            mode.addView(rb);
        }
        mode.setOnCheckedChangeListener((g, id) -> {
            prefs.edit().putInt(APPEARANCE_MODE_KEY, id - 1).apply();
            applyAppearancePalette();
            showAbout();
        });
        addRow(box, mode);
        addRow(box, text("主题色", 15, textColor, false));
        LinearLayout swatches = new LinearLayout(this);
        swatches.setOrientation(LinearLayout.HORIZONTAL);
        int currentAccent = prefs.getInt(ACCENT_INDEX_KEY, 0);
        for (int i = 0; i < ACCENT_NAMES.length; i++) {
            final int index = i;
            TextView sw = text(i == currentAccent ? "✓" : "", 16,
                    Color.WHITE, true);
            sw.setGravity(Gravity.CENTER);
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(ACCENT_COLORS[i][dark ? 1 : 0]);
            sw.setBackground(circle);
            sw.setContentDescription(ACCENT_NAMES[i]);
            sw.setClickable(true);
            sw.setOnClickListener(v -> {
                prefs.edit().putInt(ACCENT_INDEX_KEY, index).apply();
                applyAppearancePalette();
                showAbout();
            });
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(dp(40), dp(40));
            lp.rightMargin = dp(14);
            swatches.addView(sw, lp);
        }
        addRow(box, swatches);
        addRow(box, text("当前主题色：" + ACCENT_NAMES[
                Math.max(0, Math.min(ACCENT_NAMES.length - 1, currentAccent))]
                + "。只影响本软件设置界面，不改变各应用内药丸外观。",
                13, subColor, false));
    }

    // ---------------------------------------------------------------- home

    /**
     * Global master switch card (v0.0.19), pinned at the home top:
     * off means no host installs a pill or is modified at all,
     * above every per-app switch — the in-app equivalent of
     * disabling the module in Vector. Persisted with commit() so
     * the value is on disk before any host process reads it.
     */
    private View masterSwitchCard() {
        LinearLayout cardBox = new LinearLayout(this);
        cardBox.setOrientation(LinearLayout.HORIZONTAL);
        cardBox.setGravity(Gravity.CENTER_VERTICAL);
        cardBox.setBackground(rounded(cardColor, dark ? 24 : 28));
        cardBox.setPadding(dp(18), dp(16), dp(18), dp(16));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text("总开关", 18, textColor, true));
        texts.addView(text("关闭后所有软件都不渲染、不做任何修改"
                + "（优先级高于各软件开关）", 13, subColor, false));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cardBox.addView(texts, tlp);
        Switch sw = new Switch(this);
        tintSwitch(sw);
        sw.setChecked(prefs.getBoolean("masterEnabled", true));
        sw.setOnCheckedChangeListener((v, on) -> {
            prefs.edit().putBoolean("masterEnabled", on).commit();
            writeMeituanConfigFile();
        });
        cardBox.addView(sw);
        return cardBox;
    }

    private void showHome() {
        pageState = 0;
        LinearLayout root = page();

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        int iconRes = getResources().getIdentifier(
                "ic_launcher", "mipmap", getPackageName());
        if (iconRes != 0) {
            icon.setImageResource(iconRes);
        }
        header.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams titlesLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titlesLp.leftMargin = dp(14);
        titles.addView(text("拟态实验室", 32, textColor, true));
        titles.addView(text("LiquidExperiment v" + versionName() + " · 基于 Android 14（其他版本未检测）",
                14, subColor, false));
        header.addView(titles, titlesLp);
        TextView aboutBtn = text("关于", 16, textColor, false);
        aboutBtn.setPadding(dp(12), dp(10), dp(4), dp(10));
        aboutBtn.setClickable(true);
        applyRipple(aboutBtn);
        aboutBtn.setOnClickListener(v -> showAbout());
        header.addView(aboutBtn);
        root.addView(header);

        root.addView(masterSwitchCard(), matchWrap(20));
        root.addView(xposedStatusCard(), matchWrap(12));
        root.addView(rootStatusCard(), matchWrap(12));
        root.addView(rootRestartCard(), matchWrap(12));

        TextView hint = text("选择要作用的软件，点击进入微调。", 14, subColor, false);
        hint.setPadding(dp(4), 0, 0, 0);
        root.addView(hint, matchWrap(22));

        refreshInstalled();

        // Home shows only adapted AND installed apps; everything else
        // (not yet adapted, or adapted but not installed) is folded into
        // the "More" card below.
        java.util.List<AppEntry> mainApps = new java.util.ArrayList<>();
        java.util.List<AppEntry> moreApps = new java.util.ArrayList<>();
        for (AppEntry app : APPS) {
            if (app.adapted() && app.installed) {
                mainApps.add(app);
            } else {
                moreApps.add(app);
            }
        }

        root.addView(appListCard(mainApps,
                "暂无已安装的应用"), matchWrap(12));

        if (!moreApps.isEmpty()) {
            root.addView(moreCard(moreApps.size()), matchWrap(12));
            if (moreExpanded) {
                root.addView(appListCard(moreApps, null), matchWrap(12));
            }
        }

        TextView foot = text(
                "「更多」中是未安装或尚未适配的应用；已安装的应用会移到"
                        + "上方列表。模块需在 Vector/LSPosed 中启用并勾选"
                        + "对应软件的作用域。",
                13, subColor, false);
        foot.setPadding(dp(4), 0, dp(4), 0);
        root.addView(foot, matchWrap(16));

        // v0.0.12 user-requested tip: leftover rendering from another
        // module can mix two styles; clearing the host app's cache
        // (not its data) fixes it.
        TextView cacheTip = text(
                "提示：如果您曾经使用过其他模块进行渲染，发现出现两种不同"
                        + "样式的渲染效果，请先清除该软件的缓存"
                        + "（注意：是清除缓存，不是清除所有数据）。",
                13, subColor, false);
        cacheTip.setPadding(dp(4), 0, dp(4), 0);
        root.addView(cacheTip, matchWrap(12));

        // v0.0.30: bottom floating nav （首页/日志/关于） removed
        // at user request; 关于 stays top-right, 日志 via the
        // Xposed status card.
        setContentView(scrollOf(root));
    }

    // ------------------------------------------------------- root restart

    /**
     * Root card (v0.0.9): one button that, via a single su session
     * (first tap triggers the root manager's authorization prompt),
     * force-stops every adapted + enabled + installed host app so the
     * module re-injects cleanly. Only host apps are stopped — never
     * system processes. No root / denied authorization lands in a
     * friendly toast and a diagnostic-log line, never a crash.
     */
    /**
     * Root status card (v0.0.11): same size/style as the Xposed
     * status card. Authorization is separate from restarting scopes:
     * this card only requests/checks root (su id) and remembers the
     * result; the restart card below does the force-stopping.
     */
    private View rootStatusCard() {
        boolean authorized = prefs.getBoolean("rootAuthorized", false);
        LinearLayout cardBox = new LinearLayout(this);
        cardBox.setOrientation(LinearLayout.HORIZONTAL);
        cardBox.setGravity(Gravity.CENTER_VERTICAL);
        cardBox.setBackground(rounded(authorized ? statusOkCardColor
                : statusWarnCardColor, dark ? 24 : 28));
        cardBox.setPadding(dp(18), dp(16), dp(18), dp(16));
        TextView dot = new TextView(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(authorized ? Color.rgb(52, 199, 89)
                : Color.rgb(255, 159, 10));
        dot.setBackground(dotBg);
        cardBox.addView(dot, new LinearLayout.LayoutParams(dp(12), dp(12)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(14);
        texts.addView(text(authorized ? "Root 已授权" : "Root 未授权",
                17, dark ? textColor
                        : (authorized ? Color.rgb(22, 128, 57)
                                : Color.rgb(180, 83, 9)), true));
        texts.addView(text(authorized
                ? "可使用下方「重启作用域」一键强停已启用应用。"
                : "授权后可用 Root 一键重启作用域，不用逐个强停应用。",
                13, subColor, false));
        cardBox.addView(texts, tlp);
        if (!authorized) {
            Button btn = new Button(this);
            styleButton(btn, true);
            btn.setText("授权 Root");
            btn.setOnClickListener(v -> authorizeRoot(btn));
            cardBox.addView(btn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return cardBox;
    }

    private void authorizeRoot(Button btn) {
        authorizeRoot(btn, null);
    }

    /** onDone (nullable) runs on the UI thread with the result. */
    private void authorizeRoot(Button btn,
                               java.util.function.Consumer<Boolean> onDone) {
        btn.setEnabled(false);
        btn.setText("请求中…");
        new Thread(() -> {
            boolean ok = false;
            String result;
            try {
                Process proc = new ProcessBuilder("su", "-c",
                        "id && echo LIQUID_ROOT_OK")
                        .redirectErrorStream(true).start();
                StringBuilder out = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(proc.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        out.append(line).append('\n');
                    }
                }
                ok = proc.waitFor() == 0
                        && out.toString().contains("LIQUID_ROOT_OK");
                result = out.toString();
            } catch (Throwable t) {
                result = String.valueOf(t);
            }
            final boolean fOk = ok;
            prefs.edit().putBoolean("rootAuthorized", fOk).apply();
            appendLocalDiag(fOk ? "INFO" : "WARN",
                    "root authorize " + (fOk ? "ok" : "failed: " + result));
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                Toast.makeText(this, fOk ? "Root 已授权"
                        : "未获得 Root 授权或设备无 Root",
                        Toast.LENGTH_LONG).show();
                if (onDone != null) {
                    btn.setEnabled(true);
                    btn.setText("重启该应用");
                    onDone.accept(fOk);
                } else {
                    showHome();
                }
            });
        }).start();
    }

    private View rootRestartCard() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(cardColor, dark ? 24 : 28));
        box.setPadding(dp(18), dp(14), dp(18), dp(16));
        box.addView(text("重启作用域", 17, textColor, true));
        TextView desc = text(
                "改完设置后，用 Root 强停已启用应用，下次打开即重新注入生效，"
                        + "不用逐个去系统设置里强停。只强停已启用的应用，"
                        + "不动系统进程。", 13, subColor, false);
        box.addView(desc, matchWrap(6));
        Button btn = new Button(this);
        styleButton(btn, true);
        btn.setText("重启作用域");
        btn.setOnClickListener(v -> {
            if (!prefs.getBoolean("rootAuthorized", false)) {
                Toast.makeText(this, "请先在上方授权 Root",
                        Toast.LENGTH_LONG).show();
                return;
            }
            restartScopesWithRoot(btn);
        });
        box.addView(btn, matchWrap(12));
        return box;
    }

    private void restartScopesWithRoot(Button btn) {
        refreshInstalled();
        java.util.List<AppEntry> targets = new java.util.ArrayList<>();
        for (AppEntry app : APPS) {
            if (app.adapted() && app.installed
                    && prefs.getBoolean(app.enabledKey, app.defaultEnabled)) {
                targets.add(app);
            }
        }
        if (targets.isEmpty()) {
            Toast.makeText(this, "没有已启用的应用，无需重启",
                    Toast.LENGTH_LONG).show();
            return;
        }
        btn.setEnabled(false);
        btn.setText("正在重启作用域…");
        new Thread(() -> {
            String result;
            boolean ok = false;
            try {
                // One su session for everything: a single authorization
                // prompt, then id (proves root) + force-stop per host.
                // Package names come from the fixed catalog constants.
                StringBuilder cmd = new StringBuilder("id");
                for (AppEntry app : targets) {
                    cmd.append(" && am force-stop ").append(app.packageName);
                }
                cmd.append(" && echo LIQUID_RESTART_OK");
                Process proc = new ProcessBuilder("su", "-c", cmd.toString())
                        .redirectErrorStream(true).start();
                StringBuilder out = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(proc.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        out.append(line).append('\n');
                    }
                }
                int exit = proc.waitFor();
                ok = exit == 0
                        && out.toString().contains("LIQUID_RESTART_OK");
                result = ok ? "exit=0" : "exit=" + exit + " out=" + out;
            } catch (Throwable t) {
                result = String.valueOf(t);
            }
            final boolean fOk = ok;
            final String fResult = result;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                btn.setEnabled(true);
                btn.setText("重启作用域");
                String names = "";
                for (AppEntry app : targets) {
                    names += (names.isEmpty() ? "" : "、") + app.name;
                }
                prefs.edit().putBoolean("rootAuthorized", fOk).apply();
                if (fOk) {
                    // Queue item: short toast, no app-name list
                    // (names stay in the diagnostic log only).
                    Toast.makeText(this, "已强停作用域应用，重新打开即生效",
                            Toast.LENGTH_LONG).show();
                    appendLocalDiag("INFO", "root restart scopes ok: " + names);
                } else {
                    Toast.makeText(this,
                            "未获得 Root 授权或设备无 Root，未强停任何应用",
                            Toast.LENGTH_LONG).show();
                    appendLocalDiag("WARN",
                            "root restart scopes failed: " + fResult);
                }
            });
        }).start();
    }

    /**
     * Single-app restart card (v0.0.23) on every adapted app's detail
     * page (Taobao/PDD/WeChat/QQ/Alipay): Root force-stop just this
     * app so changed settings re-inject on next open, without
     * stopping the other scopes. Package name is the fixed catalog
     * constant. Unauthorized taps run the existing Root authorization
     * flow first, then restart on success; no root lands in a
     * friendly toast, never a crash. Home "重启作用域" (all) stays.
     */
    private void buildRestartAppCard(LinearLayout root, AppEntry app) {
        LinearLayout box = card(root, "重启应用");
        addRow(box, text(
                "改完上面的设置后，用 Root 只强停" + app.name
                        + "，重新打开即生效，不影响其他应用。",
                13, subColor, false));
        Button btn = new Button(this);
        styleButton(btn, true);
        btn.setText("重启该应用");
        btn.setOnClickListener(v -> {
            refreshInstalled();
            if (!app.installed) {
                Toast.makeText(this, app.name + "未安装，无需重启",
                        Toast.LENGTH_LONG).show();
                return;
            }
            if (!prefs.getBoolean("rootAuthorized", false)) {
                authorizeRoot(btn, ok -> {
                    if (ok) {
                        restartSingleApp(btn, app);
                    }
                });
                return;
            }
            restartSingleApp(btn, app);
        });
        box.addView(btn, matchWrap(12));
    }

    private void restartSingleApp(Button btn, AppEntry app) {
        btn.setEnabled(false);
        btn.setText("正在重启" + app.name + "…");
        new Thread(() -> {
            String result;
            boolean ok = false;
            try {
                Process proc = new ProcessBuilder("su", "-c",
                        "id && am force-stop " + app.packageName
                                + " && echo LIQUID_RESTART_OK")
                        .redirectErrorStream(true).start();
                StringBuilder out = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(proc.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        out.append(line).append('\n');
                    }
                }
                int exit = proc.waitFor();
                ok = exit == 0
                        && out.toString().contains("LIQUID_RESTART_OK");
                result = ok ? "exit=0" : "exit=" + exit + " out=" + out;
            } catch (Throwable t) {
                result = String.valueOf(t);
            }
            final boolean fOk = ok;
            final String fResult = result;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                btn.setEnabled(true);
                btn.setText("重启该应用");
                prefs.edit().putBoolean("rootAuthorized", fOk).apply();
                if (fOk) {
                    Toast.makeText(this, "已重启" + app.name
                            + "，重新打开即生效", Toast.LENGTH_LONG).show();
                    appendLocalDiag("INFO",
                            "root restart single ok: " + app.name);
                } else {
                    Toast.makeText(this,
                            "未获得 Root 授权或设备无 Root，未强停"
                                    + app.name,
                            Toast.LENGTH_LONG).show();
                    appendLocalDiag("WARN", "root restart single failed: "
                            + app.name + " " + fResult);
                }
            });
        }).start();
    }

    /** Append one line to the diagnostic log buffer shown on the log page. */
    private void appendLocalDiag(String level, String message) {
        try {
            String time = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)
                    .format(new Date());
            String line = time + " [" + level + "] "
                    + getPackageName() + " " + message;
            if (line.length() > 500) {
                line = line.substring(0, 500);
            }
            String old = prefs.getString(ConfigProvider.DIAG_KEY, "");
            String merged = (old == null || old.isEmpty())
                    ? line : old + "\n" + line;
            if (merged.length() > 60_000) {
                merged = merged.substring(merged.length() - 60_000);
            }
            prefs.edit().putString(ConfigProvider.DIAG_KEY, merged).apply();
        } catch (Throwable ignored) {
            // Diagnostics must never break the settings UI.
        }
    }

    /** Re-detect which catalog apps are installed (queries in manifest). */
    private void refreshInstalled() {
        PackageManager pm = getPackageManager();
        for (AppEntry app : APPS) {
            try {
                app.installedVersion =
                        pm.getPackageInfo(app.packageName, 0).versionName;
                app.installed = true;
            } catch (PackageManager.NameNotFoundException e) {
                app.installed = false;
                app.installedVersion = null;
            }
        }
    }

    /** Grouped card of app rows; placeholder row when empty and asked. */
    private View appListCard(java.util.List<AppEntry> apps, String emptyText) {
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackground(rounded(cardColor, dark ? 24 : 28));
        list.setPadding(0, dp(4), 0, dp(4));
        if (apps.isEmpty() && emptyText != null) {
            TextView empty = text(emptyText, 15, subColor, false);
            empty.setPadding(dp(16), dp(18), dp(16), dp(18));
            list.addView(empty);
            return list;
        }
        for (int i = 0; i < apps.size(); i++) {
            list.addView(appRow(apps.get(i)));
            if (i < apps.size() - 1) {
                View divider = new View(this);
                divider.setBackgroundColor(dividerColor);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2));
                dlp.leftMargin = dp(76);
                list.addView(divider, dlp);
            }
        }
        return list;
    }

    /**
     * Same-size card folding away every app that is not both adapted and
     * installed; tapping expands/collapses the rows below it.
     */
    private View moreCard(int count) {
        LinearLayout cardBox = new LinearLayout(this);
        cardBox.setOrientation(LinearLayout.HORIZONTAL);
        cardBox.setGravity(Gravity.CENTER_VERTICAL);
        cardBox.setBackground(rounded(cardColor, dark ? 24 : 28));
        cardBox.setPadding(dp(16), dp(14), dp(16), dp(14));
        cardBox.setClickable(true);
        applyRipple(cardBox);

        TextView avatar = text("更", 18, Color.WHITE, true);
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(rounded(
                dark ? Color.rgb(70, 70, 78) : Color.rgb(160, 160, 170), 14));
        cardBox.addView(avatar, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams namesLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        namesLp.leftMargin = dp(14);
        names.addView(text("更多", 17, textColor, false));
        names.addView(text(count + " 个应用 · 待适配 / 未安装",
                13, subColor, false));
        cardBox.addView(names, namesLp);

        TextView chevron = text(moreExpanded ? "⌃" : "⌄", 22, subColor, false);
        cardBox.addView(chevron);
        cardBox.setOnClickListener(v -> {
            moreExpanded = !moreExpanded;
            showHome();
        });
        return cardBox;
    }

    /**
     * Xposed enable status, from the injection heartbeat: the module code
     * inside a host app reports back through ConfigProvider on every home
     * resume (throttled). The settings app cannot read framework state
     * directly (no XposedService helper in the bundled libxposed API), so
     * this shows the most recent confirmed injection, with its time —
     * never a fabricated live framework readout.
     */
    private View xposedStatusCard() {
        long at = prefs.getLong("heartbeatAt", 0L);
        String pkg = prefs.getString("heartbeatPkg", "");
        String framework = prefs.getString("heartbeatFramework", "");
        boolean injected = at > 0 && pkg != null && !pkg.isEmpty();

        LinearLayout cardBox = new LinearLayout(this);
        cardBox.setOrientation(LinearLayout.HORIZONTAL);
        cardBox.setGravity(Gravity.CENTER_VERTICAL);
        // Soft tinted status card, like the reference light style.
        cardBox.setBackground(rounded(injected ? statusOkCardColor
                : statusWarnCardColor, dark ? 24 : 28));
        cardBox.setPadding(dp(18), dp(16), dp(18), dp(16));

        TextView dot = new TextView(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(injected ? Color.rgb(52, 199, 89)
                : Color.rgb(255, 159, 10));
        dot.setBackground(dotBg);
        cardBox.addView(dot, new LinearLayout.LayoutParams(dp(12), dp(12)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(14);
        if (injected) {
            String hostName = hostDisplayName(pkg);
            String time = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                    .format(new Date(at));
            texts.addView(text("Xposed 已启用", 17, dark ? textColor : Color.rgb(22, 128, 57), true));
            texts.addView(text(hostName + "已注入 · " + time
                    + (framework == null || framework.isEmpty()
                            ? "" : " · " + framework),
                    13, subColor, false));
        } else {
            texts.addView(text("未检测到 Xposed 注入", 17, dark ? textColor : Color.rgb(180, 83, 9), true));
            texts.addView(text("请在 Vector/LSPosed 中启用本模块并勾选对应软件作用域，"
                    + "再强停该软件重新打开，状态会更新为已注入。",
                    13, subColor, false));
        }
        // v0.0.30: sole log entry — pale hint line on the card.
        TextView logHint = text("点击查看日志", 12,
                dark ? Color.rgb(140, 140, 150)
                        : Color.rgb(165, 170, 180), false);
        logHint.setPadding(0, dp(4), 0, 0);
        texts.addView(logHint);
        cardBox.addView(texts, tlp);
        cardBox.setClickable(true);
        applyRipple(cardBox);
        cardBox.setOnClickListener(v -> showLogPage(false));
        return cardBox;
    }

    /** Real app icon when installed; initial-letter avatar otherwise. */
    private View appAvatar(AppEntry app) {
        if (app.installed) {
            try {
                Drawable icon = getPackageManager()
                        .getApplicationIcon(app.packageName);
                ImageView iv = new ImageView(this);
                iv.setImageDrawable(icon);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setClipToOutline(true);
                iv.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(),
                                view.getHeight(), dp(14));
                    }
                });
                return iv;
            } catch (PackageManager.NameNotFoundException e) {
                // Fall through to the initial-letter avatar.
            }
        }
        TextView avatar = text(app.initial, 18, Color.WHITE, true);
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(rounded(app.adapted() ? app.avatarColor
                : (dark ? Color.rgb(70, 70, 78) : Color.rgb(190, 190, 198)), 14));
        return avatar;
    }

    /** Adapted-version line; null when the app has no adapted version. */
    private String adaptedVersionLine(AppEntry app) {
        if (app.adaptedVersion == null) {
            return null;
        }
        String line = "构建版本 " + app.adaptedVersion;
        if (app.adaptedSource != null && !app.adaptedSource.isEmpty()) {
            line += "（" + app.adaptedSource + "）";
        }
        if (app.installed && app.installedVersion != null) {
            line += " · 当前版本 " + app.installedVersion;
        }
        return line;
    }

    private View appRow(AppEntry app) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(14), dp(16), dp(14));
        row.setClickable(true);
        applyRipple(row);

        row.addView(appAvatar(app),
                new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams namesLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        namesLp.leftMargin = dp(14);
        names.addView(text(app.name, 17,
                app.adapted() && app.installed ? textColor : subColor, false));
        TextView status = text("", 13, subColor, false);
        names.addView(status);
        String versionLine = adaptedVersionLine(app);
        if (versionLine != null) {
            names.addView(text(versionLine, 12, subColor, false));
        }
        row.addView(names, namesLp);

        if (app.adapted() && app.installed) {
            Switch sw = new Switch(this);
            tintSwitch(sw);
            sw.setChecked(prefs.getBoolean(app.enabledKey, app.defaultEnabled));
            updateStatus(status, sw.isChecked());
            sw.setOnCheckedChangeListener((v, on) -> {
                prefs.edit().putBoolean(app.enabledKey, on).commit();
                updateStatus(status, on);
            });
            row.addView(sw);
            TextView chevron = text("›", 22, subColor, false);
            LinearLayout.LayoutParams chevLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            chevLp.leftMargin = dp(8);
            row.addView(chevron, chevLp);
            row.setOnClickListener(v -> showDetail(app));
        } else if (app.adapted()) {
            status.setText("未安装");
            row.setOnClickListener(v -> Toast.makeText(this,
                    app.name + "未安装，安装后会移到上方列表",
                    Toast.LENGTH_SHORT).show());
        } else if ("com.cainiao.wireless".equals(app.packageName)) {
            status.setText(app.installed ? "待适配 · 已安装" : "待适配 · 未安装");
            row.setOnClickListener(v -> showDetail(app));
        } else {
            status.setText(app.installed ? "待适配 · 已安装" : "待适配 · 未安装");
            row.setOnClickListener(v -> Toast.makeText(this,
                    app.name + "待适配，适配完成后可在此启用",
                    Toast.LENGTH_SHORT).show());
        }
        return row;
    }

    private void updateStatus(TextView status, boolean enabled) {
        status.setText(enabled ? "已启用" : "已停用");
    }

    // -------------------------------------------------------------- detail

    private void showDetail(AppEntry app) {
        pageState = 1;
        LinearLayout root = page();

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("‹", 30, textColor, false);
        back.setPadding(0, 0, dp(14), 0);
        back.setClickable(true);
        applyRipple(back);
        back.setOnClickListener(v -> showHome());
        header.addView(back);
        header.addView(text(app.name, 28, textColor, true));
        root.addView(header);
        TextView sub = text("微调 · 改完强停" + app.name + "再打开生效",
                14, subColor, false);
        root.addView(sub, matchWrap(4));

        if ("taobao".equals(app.keyPrefix)) {
            buildTaobaoDetail(root, app);
        } else {
            buildGenericDetail(root, app);
        }

        if (app.adapted()) {
            buildRestartAppCard(root, app);
        }

        setContentView(scrollOf(root));
    }

    /**
     * Miuix preference group: small grey category title above a
     * big-radius card. Returns the card body to add rows into.
     */
    private LinearLayout card(LinearLayout parent, String title) {
        TextView label = text(title, 14, subColor, true);
        label.setPadding(dp(6), 0, 0, 0);
        parent.addView(label, matchWrap(22));
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rounded(cardColor, dark ? 24 : 28));
        c.setPadding(dp(18), dp(10), dp(18), dp(16));
        parent.addView(c, matchWrap(8));
        return c;
    }

    private void addRow(LinearLayout parent, View row) {
        parent.addView(row, matchWrap(10));
    }


    /** Per-app tuning key; Taobao keeps historical unprefixed keys. */
    private String tuneKey(AppEntry app, String suffix) {
        if ("taobao".equals(app.keyPrefix)) {
            return Character.toLowerCase(suffix.charAt(0)) + suffix.substring(1);
        }
        return app.keyPrefix + suffix;
    }

    private String hostDisplayName(String pkg) {
        for (AppEntry app : APPS) {
            if (app.packageName.equals(pkg)) {
                return app.name;
            }
        }
        return pkg;
    }

    /**
     * Detail page for adapted apps without app-specific controls
     * （拼多多/微信/QQ, restored from upstream in v0.0.7). Tuning keys
     * are per-app; the version card shows build + current version
     * only, with no adapted/unadapted prompt (v0.1.0).
     */
    private void buildGenericDetail(LinearLayout root, AppEntry app) {
        LinearLayout versionCard = card(root, "构建版本");
        String line = app.adaptedVersion != null
                ? adaptedVersionLine(app)
                : (app.installedVersion != null
                        ? "当前版本 " + app.installedVersion
                        : "未安装");
        addRow(versionCard, text(line, 14, subColor, false));

        LinearLayout main = card(root, "作用开关");
        Switch enabled = new Switch(this);
        tintSwitch(enabled);
        enabled.setText("对" + app.name + "启用液态玻璃");
        enabled.setTextColor(textColor);
        enabled.setTextSize(16);
        enabled.setChecked(prefs.getBoolean(app.enabledKey, app.defaultEnabled));
        enabled.setOnCheckedChangeListener((v, on) -> {
            prefs.edit().putBoolean(app.enabledKey, on).commit();
            if ("meituan".equals(app.keyPrefix)) {
                writeMeituanConfigFile();
            }
        });
        addRow(main, enabled);
        if (!app.defaultEnabled) {
            addRow(main, text(
                    "风险提示：" + app.name + "对注入较敏感，启用存在账号风控风险，"
                            + "故默认关闭，请自行评估后开启。模块仅作用于主界面底栏，"
                            + "不触碰钱包、支付、红包、转账等任何二级页面。",
                    13, subColor, false));
        } else {
            addRow(main, text(
                    "模块仅作用于主界面底栏，不触碰钱包、支付等二级页面。",
                    13, subColor, false));
        }

        if ("wechat".equals(app.keyPrefix)) {
            LinearLayout meRows = card(root, "「我」页面入口");
            addRow(meRows, check("隐藏「表情」入口",
                    "wechatHideEmojiRow", false));
            addRow(meRows, check("隐藏「小店与卡包」入口",
                    "wechatHideShopCardRow", false));
            addRow(meRows, check("隐藏「作品」入口",
                    "wechatHideWorksRow", false));
            addRow(meRows, check("隐藏「朋友圈」入口",
                    "wechatHideMomentsRow", false));
            addRow(meRows, text(
                    "只隐藏微信主界面「我」页面的这四行，默认关闭；"
                            + "服务/收藏/设置及钱包、支付等二级页面不受影响。"
                            + "勾选后必须强停微信再打开才生效；"
                            + "若仍显示，请到诊断日志查看 wechat me-row 记录。",
                    13, subColor, false));
        }

        if ("pinduoduo".equals(app.keyPrefix)) {
            LinearLayout tabs = card(root, "底栏格子");
            addRow(tabs, check("隐藏底部「视频」入口",
                    "pinduoduoHideVideoTab", false));
            addRow(tabs, check("隐藏底部「领券」入口",
                    "pinduoduoHideCouponTab", false));
            addRow(tabs, text(
                    "按底栏格标签/描述包含「视频」「领券」匹配隐藏，默认关闭；"
                            + "改完强停拼多多再打开生效。",
                    13, subColor, false));
        }

        if ("meituan".equals(app.keyPrefix)) {
            LinearLayout tabs = card(root, "底栏格子");
            addRow(tabs, check("隐藏底部「小团」入口",
                    "meituanHideXiaotuanTab", false));
            addRow(tabs, check("隐藏底部「购物车」入口",
                    "meituanHideCartTab", true));
            addRow(tabs, text(
                    "PS：购物车结算栏可能被药丸遮挡，建议保持隐藏"
                            + "（默认已隐藏）。",
                    13, subColor, false));
            addRow(tabs, text(
                    "按底栏格描述匹配隐藏；隐藏后药丸格数与宽度"
                            + "自适应，取消勾选恢复。点「小团」可能跳到独立"
                            + "页面，返回主界面后药丸按选中态跟随。",
                    13, subColor, false));
        }

        if ("netease".equals(app.keyPrefix)) {
            LinearLayout tabs = card(root, "底栏格子");
            addRow(tabs, check("隐藏底部「搜索」入口",
                    "neteaseHideSearchTab", false));
            addRow(tabs, check("隐藏底部「笔记」入口",
                    "neteaseHideNotesTab", false));
            addRow(tabs, text(
                    "按底栏格文案匹配隐藏，默认关闭；若网易云已自行隐藏"
                            + "该入口（格不存在），不报错、药丸按现有格数"
                            + "自适应。底栏运行时识别，识别不到时保持原生"
                            + "底栏并在诊断日志转储底部结构，迷你播放条"
                            + "不会被误装。",
                    13, subColor, false));
        }

        if ("cainiao".equals(app.keyPrefix)) {
            LinearLayout tabs = card(root, "底栏格子");
            addRow(tabs, check("隐藏底部「发现」入口",
                    "cainiaoHideDiscoverTab", false));
            addRow(tabs, check("隐藏底部「寄件券」入口",
                    "cainiaoHideCouponTab", false));
            addRow(tabs, text(
                    "按底栏格文案匹配隐藏，默认关闭；隐藏后药丸格数与宽度"
                            + "自适应，取消勾选恢复。底栏运行时识别，识别"
                            + "不到时保持原生底栏并在诊断日志转储底部结构。",
                    13, subColor, false));
            LinearLayout ads = card(root, "广告屏蔽");
            Switch adBlock = new Switch(this);
            tintSwitch(adBlock);
            adBlock.setText("屏蔽摇一摇 / 开屏广告");
            adBlock.setTextColor(textColor);
            adBlock.setTextSize(16);
            adBlock.setChecked(prefs.getBoolean(
                    "cainiaoAdBlockEnabled", false));
            adBlock.setOnCheckedChangeListener((v, on) ->
                    prefs.edit().putBoolean("cainiaoAdBlockEnabled", on)
                            .commit());
            addRow(ads, adBlock);
            addRow(ads, text(
                    "默认关闭。开启后只拦截开屏广告 SDK 的摇一摇传感器"
                            + "监听（加速度/磁场），其他传感器不受影响；"
                            + "不保证开屏广告页本身消失。传感器在开屏时"
                            + "注册，开关变更需重启菜鸟后生效（可用下方"
                            + "「重启该应用」）。",
                    13, subColor, false));
        }

        if ("xiaoheihe".equals(app.keyPrefix)) {
            // v0.0.32 overlay: pill follows the native RadioGroup
            // rect; only the side inset is ours to tune (capped by
            // the outermost icons, ~16dp max in the overlay).
            LinearLayout pill = card(root, "药丸微调");
            addRow(pill, slider("药丸左右边距",
                    tuneKey(app, "PillSideInsetDp"), 0, 16, 16));
            addRow(pill, check("横向滑动底栏切换标签",
                    "xiaoheiheSwipeSelect", true));
            addRow(pill, text(
                    "小黑盒采用叠加层方式，药丸尺寸跟随原生底栏，"
                            + "仅左右边距可调（受最外侧图标限制，"
                            + "实际收缩上限约 16dp）。",
                    13, subColor, false));
        } else if (!"alipay".equals(app.keyPrefix)) {
            LinearLayout pill = card(root, "药丸微调");
            addRow(pill, slider("每格最小宽度（0=自然宽度）",
                    tuneKey(app, "TabMinWidthDp"), 0, 130,
                    "wechat".equals(app.keyPrefix) ? 81
                            : "qq".equals(app.keyPrefix) ? 112
                            : "cainiao".equals(app.keyPrefix) ? 112 : 0));
            addRow(pill, slider("药丸底部偏移",
                    tuneKey(app, "BarOffsetDp"), 0, 60, 24));
            addRow(pill, slider("药丸额外高度",
                    tuneKey(app, "PillExtraHeightDp"), 0, 40, 12));
            addRow(pill, slider("药丸左右边距",
                    tuneKey(app, "PillSideInsetDp"), 0, 16, 16));
            addRow(pill, check("横向滑动底栏切换标签",
                    "xiaoheiheSwipeSelect", true));
        }
        // Alipay (v0.0.20 overlay): no size sliders — the glass follows
        // the native bar's measured rectangle, so there is no pill
        // width/height/offset of ours to tune. Switch, risk note,
        // appearance and notes below are all that remains.

        LinearLayout themeCard = card(root, "外观");
        addRow(themeCard, themeRadio(app));

        LinearLayout notes = card(root, "说明");
        addRow(notes, text(
                "xiaoheihe".equals(app.keyPrefix)
                        ? "小黑盒采用叠加层方式：不移动、不改尺寸原生底栏，"
                                + "玻璃尺寸跟随原生底栏实测矩形。仅作用于主界面底栏。"
                                + "改完强停小黑盒再打开生效；若同时启用了独立的小黑盒液态玻璃模块，"
                                + "请先停用其一，避免双层叠加。"
                        : "alipay".equals(app.keyPrefix)
                        ? "支付宝采用叠加层方式：不移动、不改尺寸原生底栏，"
                                + "玻璃尺寸跟随原生底栏实测矩形，故无尺寸微调项。"
                                + "仅作用于主界面底栏，不触碰钱包、支付、转账等二级页面。"
                                + "改完强停支付宝再打开生效；若同时启用了独立的支付宝液态玻璃模块，"
                                + "请先停用其一，避免双层叠加。"
                        : "改完强停" + app.name + "再打开生效；偏移/高度/格宽回到前台时也会热更新。",
                14, subColor, false));
        Button reset = new Button(this);
        styleButton(reset, false);
        reset.setText("恢复" + app.name + "默认设置");
        reset.setOnClickListener(v -> {
            prefs.edit()
                    .remove(app.enabledKey)
                    .remove(tuneKey(app, "TabMinWidthDp"))
                    .remove(tuneKey(app, "BarOffsetDp"))
                    .remove(tuneKey(app, "PillExtraHeightDp"))
                    .remove(tuneKey(app, "PillSideInsetDp"))
                    .remove(tuneKey(app, "ThemeMode"))
                    .remove("pinduoduoHideVideoTab")
                    .remove("pinduoduoHideCouponTab")
                    .remove("wechatHideEmojiRow")
                    .remove("wechatHideShopCardRow")
                    .remove("wechatHideWorksRow")
                    .remove("wechatHideMomentsRow")
                    .remove("meituanHideXiaotuanTab")
                    .remove("meituanHideCartTab")
                    .remove("neteaseHideSearchTab")
                    .remove("neteaseHideNotesTab")
                    .remove("cainiaoHideDiscoverTab")
                    .remove("cainiaoHideCouponTab")
                    .remove("cainiaoAdBlockEnabled")
                    .remove("xiaoheiheSwipeSelect")
                    .apply();
            writeMeituanConfigFile();
            showDetail(app);
        });
        LinearLayout.LayoutParams resetLp = matchWrap(14);
        resetLp.gravity = Gravity.CENTER_HORIZONTAL;
        notes.addView(reset, resetLp);
    }

    private View themeRadio(AppEntry app) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(text("未选中图标颜色", 15, textColor, false));
        RadioGroup theme = new RadioGroup(this);
        theme.setOrientation(LinearLayout.HORIZONTAL);
        String[] themeNames = {"跟随系统", "浅色", "深色"};
        String key = tuneKey(app, "ThemeMode");
        int themeMode = prefs.getInt(key, 0);
        for (int i = 0; i < themeNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            tintCheckable(rb);
            rb.setText(themeNames[i]);
            rb.setTextColor(textColor);
            rb.setId(i + 1);
            rb.setChecked(themeMode == i);
            theme.addView(rb);
        }
        theme.setOnCheckedChangeListener((g, id) ->
                prefs.edit().putInt(key, id - 1).apply());
        box.addView(theme);
        return box;
    }

    private void buildTaobaoDetail(LinearLayout root, AppEntry app) {
        String versionLine = adaptedVersionLine(app);
        if (versionLine != null) {
            LinearLayout versionCard = card(root, "构建版本");
            addRow(versionCard, text(versionLine, 14, subColor, false));
        }
        LinearLayout main = card(root, "作用开关");
        Switch enabled = new Switch(this);
        tintSwitch(enabled);
        enabled.setText("对淘宝启用液态玻璃");
        enabled.setTextColor(textColor);
        enabled.setTextSize(16);
        enabled.setChecked(prefs.getBoolean("taobaoEnabled", true));
        enabled.setOnCheckedChangeListener((v, on) ->
                prefs.edit().putBoolean("taobaoEnabled", on).commit());
        addRow(main, enabled);

        LinearLayout tabs = card(root, "底栏格子");
        addRow(tabs, check("隐藏「视频」格", "hideVideoTab", true));
        addRow(tabs, check("隐藏「购物车」格", "hideCartTab", true));
        addRow(tabs, text(
                "PS：因购物车结算界面渲染问题，若开启购物车入口，"
                        + "结算栏可能被药丸遮挡或显示异常，建议保持隐藏。",
                13, subColor, false));

        LinearLayout pill = card(root, "药丸微调");
        addRow(pill, slider("每格最小宽度", "tabMinWidthDp", 80, 130, 103));
        addRow(pill, slider("药丸底部偏移", "barOffsetDp", 0, 60, 24));
        addRow(pill, slider("药丸额外高度", "pillExtraHeightDp", 0, 40, 12));
        addRow(pill, slider("药丸左右边距", "pillSideInsetDp", 0, 60, 30));

        LinearLayout themeCard = card(root, "外观");
        addRow(themeCard, text("未选中图标颜色", 15, textColor, false));
        RadioGroup theme = new RadioGroup(this);
        theme.setOrientation(LinearLayout.HORIZONTAL);
        String[] themeNames = {"跟随系统", "浅色", "深色"};
        int themeMode = prefs.getInt("themeMode", 0);
        for (int i = 0; i < themeNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            tintCheckable(rb);
            rb.setText(themeNames[i]);
            rb.setTextColor(textColor);
            rb.setId(i + 1);
            rb.setChecked(themeMode == i);
            theme.addView(rb);
        }
        theme.setOnCheckedChangeListener((g, id) ->
                prefs.edit().putInt("themeMode", id - 1).apply());
        addRow(themeCard, theme);

        LinearLayout notes = card(root, "说明");
        addRow(notes, text(
                "偏移/高度/格宽在淘宝回到前台时也会热更新；开关与隐藏格建议强停淘宝后看。\n\n"
                        + "默认即 v0.1.5 行为：淘宝开、隐藏视频+购物车（三格）、格宽 103dp、"
                        + "底部偏移 24dp、额外高度 12dp、左右边距 30dp。",
                14, subColor, false));
        Button reset = new Button(this);
        styleButton(reset, false);
        reset.setText("恢复淘宝默认设置");
        reset.setOnClickListener(v -> {
            prefs.edit()
                    .remove("taobaoEnabled")
                    .remove("hideVideoTab")
                    .remove("hideCartTab")
                    .remove("tabMinWidthDp")
                    .remove("barOffsetDp")
                    .remove("pillExtraHeightDp")
                    .remove("pillSideInsetDp")
                    .remove("themeMode")
                    .apply();
            showDetail(app);
        });
        LinearLayout.LayoutParams resetLp = matchWrap(14);
        resetLp.gravity = Gravity.CENTER_HORIZONTAL;
        notes.addView(reset, resetLp);
    }


    /**
     * v0.0.31 Meituan fallback config channel: its process cannot
     * reach ConfigProvider (field log viaProvider=false), so the
     * hide/enable switches never arrived. Mirror them to
     * Download/拟态实验室/meituan-config.txt via MediaStore;
     * GlassConfig inside Meituan reads it back. Best-effort,
     * background thread, never blocks the UI.
     */
    private static final java.util.concurrent.ExecutorService
            MEITUAN_CFG_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    private void writeMeituanConfigFile() {
        final String body = "hideXiaotuan="
                + (prefs.getBoolean("meituanHideXiaotuanTab", false)
                        ? 1 : 0)
                + "\nhideCart="
                + (prefs.getBoolean("meituanHideCartTab", true)
                        ? 1 : 0)
                + "\nenabled="
                + (prefs.getBoolean("meituanEnabled", true) ? 1 : 0)
                + "\nmasterEnabled="
                + (prefs.getBoolean("masterEnabled", true) ? 1 : 0)
                + "\n";
        // v0.0.34: broadcast channel first — provider and file
        // routes both proved unreachable inside Meituan. The
        // in-process receiver applies + persists these flags;
        // Meituan also re-requests them on every main resume
        // (MeituanConfigReceiver), so a dead-process toggle
        // still lands on next launch.
        try {
            Intent cfg = new Intent(
                    MeituanConfigChannel.ACTION_CONFIG);
            cfg.setPackage("com.sankuai.meituan");
            cfg.putExtra("hideXiaotuan",
                    prefs.getBoolean("meituanHideXiaotuanTab", false));
            cfg.putExtra("hideCart",
                    prefs.getBoolean("meituanHideCartTab", true));
            cfg.putExtra("enabled",
                    prefs.getBoolean("meituanEnabled", true));
            cfg.putExtra("masterEnabled",
                    prefs.getBoolean("masterEnabled", true));
            sendBroadcast(cfg);
        } catch (Throwable ignored) {
        }
        // v0.0.32: serial executor (no delete/insert races) and
        // delete EVERY same-name row first. MediaStore normalizes
        // RELATIVE_PATH to a trailing slash, so the v0.0.31 delete
        // (no slash) never matched the inserted row: each write
        // added another copy ("meituan-config (1).txt"...) and
        // Meituan kept reading the first, stale file — which is
        // why 小团 could never be hidden (cart only looked right
        // because hidden is also the hardcoded default).
        MEITUAN_CFG_EXECUTOR.execute(() -> {
            try {
                String rel = android.os.Environment.DIRECTORY_DOWNLOADS
                        + "/拟态实验室";
                android.content.ContentResolver cr =
                        getContentResolver();
                for (String path : new String[]{rel, rel + "/"}) {
                    try (android.database.Cursor c = cr.query(
                            android.provider.MediaStore.Downloads
                                    .EXTERNAL_CONTENT_URI,
                            new String[]{android.provider.MediaStore
                                    .Downloads._ID},
                            android.provider.MediaStore.Downloads
                                    .DISPLAY_NAME + " LIKE ? AND "
                                    + android.provider.MediaStore
                                            .Downloads.RELATIVE_PATH
                                    + "=?",
                            new String[]{"meituan-config%", path},
                            null)) {
                        if (c != null) {
                            while (c.moveToNext()) {
                                cr.delete(android.content.ContentUris
                                        .withAppendedId(
                                                android.provider
                                                        .MediaStore
                                                        .Downloads
                                                        .EXTERNAL_CONTENT_URI,
                                                c.getLong(0)),
                                        null, null);
                            }
                        }
                    }
                }
                android.content.ContentValues values =
                        new android.content.ContentValues();
                values.put(android.provider.MediaStore.Downloads
                        .DISPLAY_NAME, "meituan-config.txt");
                values.put(android.provider.MediaStore.Downloads
                        .MIME_TYPE, "text/plain");
                values.put(android.provider.MediaStore.Downloads
                        .RELATIVE_PATH, rel);
                android.net.Uri uri = cr.insert(
                        android.provider.MediaStore.Downloads
                                .EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    try (java.io.OutputStream out =
                                 cr.openOutputStream(uri, "wt")) {
                        if (out != null) {
                            out.write(body.getBytes(
                                    java.nio.charset
                                            .StandardCharsets.UTF_8));
                        }
                    }
                }
            } catch (Throwable t) {
                android.util.Log.w("LiquidExperiment",
                        "meituan config mirror failed", t);
            }
            // v0.0.33: MediaStore rows are owner-only under
            // scoped storage, so Meituan never saw the file
            // above (field log: config file not found, every
            // time). Mirror via the already-authorized root
            // into Meituan's own files dir (always readable
            // in-process) and the public Download path.
            if (!prefs.getBoolean("rootAuthorized", false)) {
                return;
            }
            try {
                String b64 = android.util.Base64.encodeToString(
                        body.getBytes(java.nio.charset
                                .StandardCharsets.UTF_8),
                        android.util.Base64.NO_WRAP);
                String cmd = "mkdir -p /data/data/com.sankuai.meituan/files"
                        + " /sdcard/Android/data/com.sankuai.meituan/files"
                        + " /sdcard/Download/拟态实验室"
                        + " && echo " + b64 + " | base64 -d"
                        + " > /data/data/com.sankuai.meituan/files"
                        + "/meituan-config.txt"
                        + " && echo " + b64 + " | base64 -d"
                        + " > /sdcard/Android/data/com.sankuai.meituan"
                        + "/files/meituan-config.txt"
                        + " && echo " + b64 + " | base64 -d"
                        + " > /sdcard/Download/拟态实验室"
                        + "/meituan-config.txt"
                        + " && chown $(stat -c %u:%g"
                        + " /data/data/com.sankuai.meituan)"
                        + " /data/data/com.sankuai.meituan/files"
                        + "/meituan-config.txt"
                        // v0.0.34: root-written files in app data
                        // carry the wrong SELinux label/category
                        // and the app cannot read them (v0.0.33
                        // field log). Relabel from the parent
                        // dir and widen mode; log ls -lZ so the
                        // next field log proves the label.
                        + " && (restorecon"
                        + " /data/data/com.sankuai.meituan/files"
                        + "/meituan-config.txt 2>/dev/null;"
                        + " chcon --reference="
                        + "/data/data/com.sankuai.meituan/files"
                        + " /data/data/com.sankuai.meituan/files"
                        + "/meituan-config.txt 2>/dev/null; true)"
                        + " && chmod 644"
                        + " /data/data/com.sankuai.meituan/files"
                        + "/meituan-config.txt"
                        + " && chmod 666"
                        + " /sdcard/Android/data/com.sankuai.meituan"
                        + "/files/meituan-config.txt"
                        + " /sdcard/Download/拟态实验室"
                        + "/meituan-config.txt"
                        + " && ls -lZ"
                        + " /data/data/com.sankuai.meituan/files"
                        + "/meituan-config.txt"
                        + " && echo LIQUID_MEITUAN_CFG_OK";
                Process proc = new ProcessBuilder("su", "-c", cmd)
                        .redirectErrorStream(true).start();
                StringBuilder out = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(
                                proc.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        out.append(line).append('\n');
                    }
                }
                boolean ok = proc.waitFor() == 0
                        && out.toString().contains(
                                "LIQUID_MEITUAN_CFG_OK");
                appendLocalDiag(ok ? "INFO" : "WARN",
                        "meituan config root mirror "
                                + (ok ? "ok" : "failed: " + out));
            } catch (Throwable t) {
                appendLocalDiag("WARN",
                        "meituan config root mirror failed: " + t);
            }
        });
    }

    private CheckBox check(String label, String key, boolean def) {
        CheckBox cb = new CheckBox(this);
        tintCheckable(cb);
        cb.setText(label);
        cb.setTextColor(textColor);
        cb.setTextSize(16);
        cb.setChecked(prefs.getBoolean(key, def));
        cb.setOnCheckedChangeListener((v, on) -> {
            prefs.edit().putBoolean(key, on).commit();
            if (key.startsWith("meituan")) {
                writeMeituanConfigFile();
            }
        });
        return cb;
    }

    private View slider(String label, String key, int min, int max, int def) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int value = Math.max(min, Math.min(max, prefs.getInt(key, def)));
        TextView title = text(label + "：" + value + " dp", 15, textColor, false);
        box.addView(title);
        SeekBar bar = new SeekBar(this);
        bar.setProgressTintList(ColorStateList.valueOf(accentColor));
        bar.setThumbTintList(ColorStateList.valueOf(accentColor));
        bar.setMax(max - min);
        bar.setProgress(value - min);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                int v = min + progress;
                title.setText(label + "：" + v + " dp");
                prefs.edit().putInt(key, v).apply();
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                // v0.0.22: commit on release. apply() alone can be
                // lost if the settings process is killed before the
                // async disk write lands, which read as "the slider
                // does nothing" on the next host resume.
                prefs.edit().putInt(key, min + sb.getProgress()).commit();
            }
        });
        box.addView(bar);
        return box;
    }

    // --------------------------------------------------------------- about


    // ----------------------------------------------------------------- log

    /**
     * Diagnostic log page: anomalies reported by the module code inside
     * host apps (render/install failures), ring-buffered by
     * ConfigProvider. Copy/share for GitHub Issue reports.
     */
    private void showLogPage(boolean fromAbout) {
        pageState = 5;
        logFromAbout = fromAbout;
        LinearLayout root = page();
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("‹", 30, textColor, false);
        back.setPadding(0, 0, dp(14), 0);
        back.setClickable(true);
        applyRipple(back);
        back.setOnClickListener(v -> {
            if (logFromAbout) {
                showAbout();
            } else {
                showHome();
            }
        });
        header.addView(back);
        header.addView(text("诊断日志", 28, textColor, true));
        root.addView(header);

        String log = prefs.getString(ConfigProvider.DIAG_KEY, "");
        // v0.0.30: keyword search filters log lines live.
        EditText search = new EditText(this);
        search.setHint("搜索日志关键词");
        search.setSingleLine(true);
        search.setTextSize(15);
        search.setTextColor(textColor);
        search.setHintTextColor(subColor);
        search.setBackground(rounded(
                dark ? Color.rgb(44, 44, 52)
                        : Color.rgb(240, 238, 234), 16));
        search.setPadding(dp(16), dp(12), dp(16), dp(12));
        root.addView(search, matchWrap(16));
        LinearLayout box = card(root, "最近异常记录");
        addRow(box, text(
                "模块在宿主应用内渲染/安装异常时自动记录于此（最近 200 条）。"
                        + "提交 GitHub Issue 时可附上本页内容。\n\n"
                        + "请注意：复制或分享（提交）日志时，将自动在日志头部"
                        + "包含你的机型识别码与系统版本（"
                        + deviceSummary() + "），便于定位问题；"
                        + "如不希望包含，请勿直接提交，或先自行删去头部。",
                13, subColor, false));
        TextView body = text(log == null || log.isEmpty()
                ? "暂无异常记录。" : log, 13, textColor, false);
        body.setTextIsSelectable(true);
        addRow(box, body);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a,
                    int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a,
                    int b, int c) {
                String kw = s == null ? ""
                        : s.toString().trim().toLowerCase();
                if (kw.isEmpty()) {
                    body.setText(log == null || log.isEmpty()
                            ? "暂无异常记录。" : log);
                    return;
                }
                StringBuilder hit = new StringBuilder();
                if (log != null) {
                    for (String line : log.split("\n")) {
                        if (line.toLowerCase().contains(kw)) {
                            if (hit.length() > 0) {
                                hit.append("\n");
                            }
                            hit.append(line);
                        }
                    }
                }
                body.setText(hit.length() == 0
                        ? "没有匹配「" + s + "」的记录。"
                        : hit.toString());
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        LinearLayout actions = card(root, "操作");
        Button copy = new Button(this);
        styleButton(copy, false);
        copy.setText("复制日志");
        copy.setOnClickListener(v -> {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager)
                            getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText(
                        "拟态实验室诊断日志", logExportText(log)));
                Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
            }
        });
        addRow(actions, copy);
        Button share = new Button(this);
        styleButton(share, false);
        share.setText("分享日志");
        share.setOnClickListener(v -> {
            try {
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_SUBJECT, "拟态实验室诊断日志");
                send.putExtra(Intent.EXTRA_TEXT, logExportText(log));
                startActivity(Intent.createChooser(send, "分享日志"));
            } catch (Throwable t) {
                Toast.makeText(this, "没有可分享的应用",
                        Toast.LENGTH_SHORT).show();
            }
        });
        addRow(actions, share);
        Button clear = new Button(this);
        styleButton(clear, false);
        clear.setText("清空日志");
        clear.setOnClickListener(v -> {
            // v0.0.30: clearing all logs needs confirmation.
            new AlertDialog.Builder(this)
                    .setTitle("清空日志")
                    .setMessage("确定要清空当前所有诊断日志吗？"
                            + "此操作不可恢复。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("清空", (d, w) -> {
                        prefs.edit()
                                .remove(ConfigProvider.DIAG_KEY)
                                .apply();
                        Toast.makeText(this, "日志已清空",
                                Toast.LENGTH_SHORT).show();
                        showLogPage(logFromAbout);
                    })
                    .show();
        });
        addRow(actions, clear);

        setContentView(scrollOf(root));
    }


    /** Device identity shown on the log page and in exported logs. */
    private String deviceSummary() {
        String model = Build.MODEL == null ? "未知机型" : Build.MODEL;
        String device = Build.DEVICE == null ? "未知" : Build.DEVICE;
        String release = Build.VERSION.RELEASE == null
                ? "未知" : Build.VERSION.RELEASE;
        return "机型 " + model + "（识别码 " + device + "）"
                + " · 系统 Android " + release
                + "（SDK " + Build.VERSION.SDK_INT + "）";
    }

    /**
     * Log text for copy/share (v0.1.0): header carries the module
     * version, Build.MODEL / Build.DEVICE and the system version so
     * an Issue report identifies the device; the log page tells the
     * user this header is included before they submit.
     */
    private String logExportText(String log) {
        String model = Build.MODEL == null ? "未知" : Build.MODEL;
        String device = Build.DEVICE == null ? "未知" : Build.DEVICE;
        String release = Build.VERSION.RELEASE == null
                ? "未知" : Build.VERSION.RELEASE;
        return "拟态实验室诊断日志\n"
                + "模块版本：v" + versionName() + "\n"
                + "机型识别码：" + model + " (" + device + ")\n"
                + "系统版本：Android " + release
                + " (SDK " + Build.VERSION.SDK_INT + ")\n"
                + "----\n"
                + (log == null || log.isEmpty() ? "暂无异常记录。" : log);
    }

    private void showAbout() {
        pageState = 2;
        LinearLayout root = page();

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("‹", 30, textColor, false);
        back.setPadding(0, 0, dp(14), 0);
        back.setClickable(true);
        applyRipple(back);
        back.setOnClickListener(v -> showHome());
        header.addView(back);
        header.addView(text("关于", 28, textColor, true));
        root.addView(header);

        LinearLayout info = card(root, "拟态实验室");
        addRow(info, developerRow());
        addRow(info, text("当前版本：v" + versionName() + "\n"
                + "包名：io.github.xulanchu.liquidExperiment\n"
                + "基于系统：Android 14（其他版本未检测）\n"
                + "本软件基于安卓 14 澎湃 2.0 制作，其他系统版本未经检测，"
                + "运行可能出现未知问题；"
                + "如发现问题，可在 GitHub Issue 提交反馈。\n"
                + "本软件由 Muse 协助生成。Muse 是 Meta 的个人 AI 助手。",
                15, subColor, false));
        TextView repoLink = text("项目仓库：" + REPO_URL + "  ›",
                14, accentColor, false);
        repoLink.setPadding(0, dp(6), 0, dp(4));
        repoLink.setClickable(true);
        applyRipple(repoLink);
        repoLink.setOnClickListener(v -> openUrl(REPO_URL));
        addRow(info, repoLink);
        TextView issueLink = text("问题反馈（GitHub Issue）  ›", 14, accentColor, false);
        issueLink.setPadding(0, dp(6), 0, dp(4));
        issueLink.setClickable(true);
        applyRipple(issueLink);
        issueLink.setOnClickListener(v -> openUrl(REPO_URL + "/issues"));
        addRow(info, issueLink);
        TextView changelogLink = text("更新日志  ›", 14, accentColor, false);
        changelogLink.setPadding(0, dp(6), 0, dp(4));
        changelogLink.setClickable(true);
        applyRipple(changelogLink);
        changelogLink.setOnClickListener(v -> showChangelog());
        addRow(info, changelogLink);
        buildAppearanceCard(root);
        buildDonateCard(root);

        LinearLayout update = card(root, "检查更新");
        TextView updateStatus = text("从 GitHub Releases 检查是否有新版本。",
                14, subColor, false);
        addRow(update, updateStatus);
        Switch autoUpdate = new Switch(this);
        tintSwitch(autoUpdate);
        autoUpdate.setText("启动时自动检查更新");
        autoUpdate.setTextColor(textColor);
        autoUpdate.setTextSize(16);
        autoUpdate.setChecked(prefs.getBoolean(AUTO_UPDATE_KEY, true));
        autoUpdate.setOnCheckedChangeListener((v, on) ->
                prefs.edit().putBoolean(AUTO_UPDATE_KEY, on).apply());
        addRow(update, autoUpdate);
        addRow(update, text(
                "开启后每次启动自动向 GitHub Releases 检查一次，"
                        + "有新版本才弹窗提示；关闭后仅手动检查。",
                13, subColor, false));
        Button downloadBtn = new Button(this);
        styleButton(downloadBtn, true);
        downloadBtn.setVisibility(View.GONE);
        addRow(update, downloadBtn);
        Button checkBtn = new Button(this);
        styleButton(checkBtn, false);
        checkBtn.setText("检查更新");
        checkBtn.setOnClickListener(v ->
                checkForUpdate(checkBtn, updateStatus, downloadBtn));
        addRow(update, checkBtn);

        LinearLayout license = card(root, "开源声明");
        addRow(license, text(
                "本软件采用 MIT 协议开源（与上游 pdd-LiquidGlass 一致，"
                        + "版权 © 2026 许岚初），在 GitHub 发布。"
                        + "在保留版权与许可声明的前提下，允许任何人自由使用、复制、"
                        + "修改、逆向工程、分发与再发布本软件（包括商用）；"
                        + "软件按「现状」提供，不附任何担保。"
                        + "用户自行对本软件进行破解、篡改等行为造成不可逆损坏的，"
                        + "开发者不承担责任。\n\n"
                        + "核心玻璃渲染与安装器架构改编自下列 MIT 开源项目，"
                        + "其版权与许可声明均予保留（见仓库 LICENSE / NOTICE）。\n\n"
                        + "本软件与淘宝、拼多多、微信、QQ、支付宝及 LiquidTab 作者无隶属关系；"
                        + "各应用名称与商标归其权利人所有。模块注入目标应用存在账号风控风险，"
                        + "请自行评估后使用。",
                14, subColor, false));

        LinearLayout agreement = card(root, "用户协议");
        TextView viewAgreement = text("查看用户协议与风险告知全文  ›", 15, textColor, false);
        viewAgreement.setPadding(0, dp(10), 0, dp(4));
        viewAgreement.setClickable(true);
        applyRipple(viewAgreement);
        viewAgreement.setOnClickListener(v -> showAgreement(true));
        addRow(agreement, viewAgreement);

        LinearLayout credits = card(root, "致谢与上游项目");
        addCredit(credits, "lengroo/pdd-LiquidGlass",
                "作者 lengroo · MIT 许可证\n"
                        + "关系：直接上游。本项目的核心渲染（AGSL 液态玻璃折射、液滴拖拽）"
                        + "与安装器架构源自该项目并在此基础上改编、扩展（多应用框架、"
                        + "淘宝适配、设置界面为本项目新增）。保留其版权与 MIT 声明。",
                "https://github.com/lengroo/pdd-LiquidGlass");
        addCredit(credits, "liuran001/WeChat-LiquidGlass",
                "作者 liuran001 · MIT 许可证\n"
                        + "关系：上游的源头项目。pdd-LiquidGlass 源自该项目，"
                        + "本项目经 pdd-LiquidGlass 间接承继其代码与设计，保留其版权声明。",
                "https://github.com/liuran001/WeChat-LiquidGlass");
        addCredit(credits, "支付宝适配（用户以 MiniMax M4 制作）",
                "关系：支付宝叠加层适配由用户以 MiniMax M4 制作，"
                        + "fork 自 lengroo/pdd-LiquidGlass（MIT），v0.0.20 并入本项目；"
                        + "保留其版权与 MIT 许可声明。",
                "https://github.com/lengroo/pdd-LiquidGlass");
        addCredit(credits, "小黑盒适配（用户以 MiniMax M4 制作）",
                "关系：小黑盒叠加层适配由用户以 MiniMax M4 制作，"
                        + "fork 自 lengroo/pdd-LiquidGlass（MIT），v0.0.32 并入本项目；"
                        + "保留其版权与 MIT 许可声明。",
                "https://github.com/lengroo/pdd-LiquidGlass");
        addCredit(credits, "big-dictator/LiquidTab",
                "作者 big-dictator · GPL-3.0 许可证\n"
                        + "关系：仅产品定位灵感参考（多应用液态玻璃底栏、Android 15+）。"
                        + "本项目基于 Android 14（其他版本未检测），未使用其任何代码。",
                "https://github.com/big-dictator/LiquidTab");
        addCredit(credits, "sjtt2/HeyBox-LiquidGlass",
                "作者 sjtt2 · MIT 许可证\n"
                        + "关系：上游 pdd-LiquidGlass 的灵感来源（其鸣谢所列），"
                        + "本项目经上游间接承继其设计灵感。",
                "https://github.com/sjtt2/HeyBox-LiquidGlass");
        addCredit(credits, "tiann/KernelSU",
                "作者 tiann\n"
                        + "关系：拖拽形变的速度曲线参考其 FloatingBottomBar"
                        + "（上游鸣谢所列）。",
                "https://github.com/tiann/KernelSU");
        addCredit(credits, "libxposed/api",
                "Apache-2.0 许可证\n"
                        + "关系：所用 Xposed 框架接口（API 102），模块经此注入宿主应用。",
                "https://github.com/libxposed/api");

        setContentView(scrollOf(root));
    }



    // ----------------------------------------------------------- changelog

    /** Release notes shown in-app (v0.1.0); newest first. */
    private static final String[][] CHANGELOG = {
            {"v0.1.0",
                    "首个正式发布版。\n"
                    + "· 首页与详情页不再提示是否已适配：删去红色不一致警告与"
                    + "已适配标记，只显示构建版本与当前版本。\n"
                    + "· 系统文案改为「基于安卓 14（其他版本未检测）」。\n"
                    + "· 复制/分享诊断日志时头部自动包含机型识别码与系统版本，"
                    + "日志页已明确告知。\n"
                    + "· 菜鸟构建版本回填 8.11.1207（应用商店）。\n"
                    + "· 新增更新日志页与启动自动检查更新（GitHub Releases，"
                    + "可在关于页关闭，手动检查保留）。\n"
                    + "· README 重写为发布版。已正常应用的渲染保持冻结，"
                    + "键盘、钱包零触碰与总开关保留。"},
            {"v0.0.37",
                    "菜鸟浅色带：内容延伸穿过底栏腾空条带，"
                    + "scroller/容器底边距处理，原值记录、卸载恢复。"},
            {"v0.0.36",
                    "菜鸟蓝块根因定位为全高容器实心蓝底，改浅色并由 watcher 维持。"},
            {"v0.0.35",
                    "菜鸟 backdrop/窗口底色处理与底部结构诊断；"
                    + "「适配版本」文案改「构建版本」；淘宝构建版本 10.70.1.603。"},
            {"v0.0.33 – v0.0.34",
                    "美团配置改广播通道（provider/文件均不可达）；"
                    + "菜鸟原底栏祖先链折叠。"},
            {"v0.0.32",
                    "并入小黑盒叠加层适配（1.3.405 应用商店，默认开）；"
                    + "美团隐藏开关镜像修复；菜鸟 decor 叠加。"},
            {"v0.0.30 – v0.0.31",
                    "日志入口收敛到状态卡，日志搜索与清空确认；"
                    + "美团/网易云/菜鸟多轮修复，构建版本回填美团 12.63.474、"
                    + "网易云 9.6.45。"},
            {"v0.0.25 – v0.0.29",
                    "新增网易云音乐、美团、菜鸟适配（探针结构锚定/运行时识别）；"
                    + "菜鸟摇一摇广告屏蔽开关（默认关）；美团诊断双写文件。"},
            {"v0.0.20 – v0.0.24",
                    "探针逐应用适配轮；并入支付宝叠加层（默认关）；"
                    + "单应用 Root 重启、隐藏格等细节补齐。"},
            {"v0.0.19",
                    "总开关：关闭后所有应用都不渲染、不做任何修改，"
                    + "优先级高于各应用开关。"},
            {"v0.0.18",
                    "回退优先版：淘宝/QQ 几何回早期已确认形态并冻结。"},
            {"v0.0.9 – v0.0.17",
                    "浅色风格、Root 重启作用域、赞赏支持；QQ 键盘上浮与"
                    + "药丸形态、微信「我」页入口隐藏、拼多多隐藏格多轮修复。"},
            {"v0.0.7 – v0.0.8",
                    "第一批多应用：拼多多、微信、QQ（微信/QQ 默认关）；"
                    + "诊断日志页；设置外观（深浅色/主题色）。"},
            {"v0.0.1 – v0.0.6",
                    "拟态实验室立项：通用液态玻璃框架、淘宝首个适配、"
                    + "两级设置界面、关于页与手动检查更新、应用目录。"},
    };

    private void showChangelog() {
        pageState = 7;
        LinearLayout root = page();
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("‹", 30, textColor, false);
        back.setPadding(0, 0, dp(14), 0);
        back.setClickable(true);
        applyRipple(back);
        back.setOnClickListener(v -> showAbout());
        header.addView(back);
        header.addView(text("更新日志", 28, textColor, true));
        root.addView(header);
        root.addView(text("当前版本 v" + versionName()
                + " · 基于 Android 14（其他版本未检测）",
                14, subColor, false), matchWrap(4));
        for (String[] entry : CHANGELOG) {
            LinearLayout box = card(root, entry[0]);
            addRow(box, text(entry[1], 14, subColor, false));
        }
        setContentView(scrollOf(root));
    }

    /**
     * Launch auto-check (v0.1.0): once per process, only when the
     * about-page switch is on (default). Reuses the same GitHub
     * Releases latest endpoint and version compare as the manual
     * check; silent when up to date, offline, or no release yet —
     * only a newer version pops a dialog with a download entry.
     */
    private void maybeAutoCheckUpdate() {
        if (sAutoUpdateChecked
                || !prefs.getBoolean(AUTO_UPDATE_KEY, true)) {
            return;
        }
        sAutoUpdateChecked = true;
        final String current = versionName();
        new Thread(() -> {
            try {
                byte[] bytes = httpGetBytes(RELEASES_API_URL);
                if (bytes == null) {
                    return;
                }
                JSONObject release = new JSONObject(
                        new String(bytes, StandardCharsets.UTF_8));
                String latestTag = release.optString("tag_name", "");
                if (latestTag.isEmpty()
                        || compareVersions(latestTag, current) <= 0) {
                    return;
                }
                String body = release.optString("body", "").trim();
                if (body.length() > 500) {
                    body = body.substring(0, 500) + "…";
                }
                String downloadUrl = null;
                JSONArray assets = release.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject asset = assets.optJSONObject(i);
                        if (asset != null && asset.optString("name", "")
                                .toLowerCase().endsWith(".apk")) {
                            downloadUrl = asset.optString(
                                    "browser_download_url", null);
                            break;
                        }
                    }
                }
                if (downloadUrl == null || downloadUrl.isEmpty()) {
                    downloadUrl = release.optString("html_url", REPO_URL);
                }
                final String fTag = latestTag;
                final String fBody = body;
                final String fUrl = downloadUrl;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("发现新版本 " + fTag)
                            .setMessage("当前 v" + current
                                    + (fBody.isEmpty() ? ""
                                            : "\n\n" + fBody))
                            .setNegativeButton("稍后", null)
                            .setPositiveButton("下载",
                                    (d, w) -> openUrl(fUrl))
                            .show();
                });
            } catch (Throwable ignored) {
                // Auto-check is best-effort and always silent.
            }
        }).start();
    }

    // -------------------------------------------------------------- donate

    /**
     * Donate card (v0.0.9): the developer's WeChat appreciation code,
     * bundled as res/drawable-nodpi/donate_wechat.png (same image in
     * docs/donate-wechat.png for the GitHub README). Tap opens a big
     * view where it can be saved to the gallery for scanning.
     * Entirely voluntary wording; nothing is gated behind it.
     */
    private void buildDonateCard(LinearLayout root) {
        LinearLayout box = card(root, "赞赏支持");
        addRow(box, text(
                "如果这个软件对你有帮助，欢迎自愿赞赏支持开发；"
                        + "不赞赏也完全不影响使用。点击图片可放大并保存到相册扫码。",
                14, subColor, false));
        ImageView qr = donateImageView();
        if (qr != null) {
            qr.setClickable(true);
            applyRipple(qr);
            qr.setOnClickListener(v -> showDonatePage());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    dp(220), dp(220));
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            lp.topMargin = dp(12);
            box.addView(qr, lp);
        }
    }

    private ImageView donateImageView() {
        int res = getResources().getIdentifier(
                "donate_wechat", "drawable", getPackageName());
        if (res == 0) {
            return null;
        }
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setContentDescription("微信赞赏码");
        return iv;
    }

    /** Full-page appreciation code with save-to-gallery. */
    private void showDonatePage() {
        pageState = 6;
        LinearLayout root = page();
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("‹", 30, textColor, false);
        back.setPadding(0, 0, dp(14), 0);
        back.setClickable(true);
        applyRipple(back);
        back.setOnClickListener(v -> showAbout());
        header.addView(back);
        header.addView(text("赞赏支持", 28, textColor, true));
        root.addView(header);
        TextView desc = text(
                "自愿赞赏，感谢支持。保存到相册后，用微信扫一扫从相册选取即可。",
                14, subColor, false);
        root.addView(desc, matchWrap(8));
        ImageView qr = donateImageView();
        if (qr != null) {
            int size = Math.min(dp(340),
                    getResources().getDisplayMetrics().widthPixels - dp(32));
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(size, size);
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            lp.topMargin = dp(18);
            root.addView(qr, lp);
        }
        Button save = new Button(this);
        styleButton(save, true);
        save.setText("保存赞赏码到相册");
        save.setOnClickListener(v -> saveDonateToGallery());
        root.addView(save, matchWrap(20));
        setContentView(scrollOf(root));
    }

    /** Save the bundled appreciation code into Pictures via MediaStore. */
    private void saveDonateToGallery() {
        new Thread(() -> {
            boolean ok = false;
            try {
                int res = getResources().getIdentifier(
                        "donate_wechat", "drawable", getPackageName());
                Bitmap bmp = BitmapFactory.decodeResource(getResources(), res);
                if (bmp != null) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Images.Media.DISPLAY_NAME,
                            "liquidExperiment-donate.png");
                    values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                    values.put(MediaStore.Images.Media.RELATIVE_PATH,
                            "Pictures/拟态实验室");
                    values.put(MediaStore.Images.Media.IS_PENDING, 1);
                    Uri uri = getContentResolver().insert(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            values);
                    if (uri != null) {
                        try (OutputStream out =
                                     getContentResolver().openOutputStream(uri)) {
                            ok = out != null && bmp.compress(
                                    Bitmap.CompressFormat.PNG, 100, out);
                        }
                        if (ok) {
                            values.clear();
                            values.put(MediaStore.Images.Media.IS_PENDING, 0);
                            getContentResolver().update(uri, values, null, null);
                        } else {
                            getContentResolver().delete(uri, null, null);
                        }
                    }
                }
            } catch (Throwable ignored) {
                ok = false;
            }
            final boolean fOk = ok;
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    Toast.makeText(this, fOk
                                    ? "已保存到相册（Pictures/拟态实验室）"
                                    : "保存失败，请截图保存",
                            Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    private void addCredit(LinearLayout parent, String title, String body, String url) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(6), 0, dp(6));
        box.addView(text(title, 16, textColor, true));
        TextView bodyView = text(body, 14, subColor, false);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(4);
        box.addView(bodyView, blp);
        TextView link = text(url, 13, accentColor, false);
        link.setPadding(0, dp(4), 0, dp(2));
        box.addView(link);
        box.setClickable(true);
        applyRipple(box);
        box.setOnClickListener(v -> openUrl(url));
        addRow(parent, box);
    }

    /**
     * Open a link via the system chooser so the user picks the browser
     * themselves; never forces a default browser.
     */
    private void openUrl(String url) {
        try {
            Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(Intent.createChooser(view, "选择打开方式"));
        } catch (Throwable t) {
            Toast.makeText(this, "没有可打开链接的应用", Toast.LENGTH_SHORT).show();
        }
    }

    private String versionName() {
        try {
            String v = getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
            return v != null ? v : "?";
        } catch (Throwable t) {
            return "?";
        }
    }

    /** Developer row: circular GitHub avatar + nickname + account. */
    private View developerRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));
        row.setClickable(true);
        applyRipple(row);
        row.setOnClickListener(v -> openUrl(GITHUB_PROFILE_URL));

        FrameLayout avatarBox = new FrameLayout(this);
        TextView placeholder = text("许", 22, Color.WHITE, true);
        placeholder.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Color.rgb(90, 110, 200));
        placeholder.setBackground(circle);
        avatarBox.addView(placeholder, new FrameLayout.LayoutParams(
                dp(56), dp(56)));
        ImageView avatar = new ImageView(this);
        avatar.setVisibility(View.GONE);
        avatarBox.addView(avatar, new FrameLayout.LayoutParams(dp(56), dp(56)));
        row.addView(avatarBox, new LinearLayout.LayoutParams(dp(56), dp(56)));
        loadAvatar(avatar);

        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams namesLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        namesLp.leftMargin = dp(14);
        names.addView(text("许岚初", 18, textColor, true));
        names.addView(text("GitHub @" + GITHUB_USER, 14, subColor, false));
        row.addView(names, namesLp);
        row.addView(text("›", 22, subColor, false));
        return row;
    }

    /**
     * Show the cached GitHub avatar immediately if present, then refresh
     * it in the background. Any failure keeps the initial placeholder;
     * nothing here blocks or crashes the page.
     */
    private void loadAvatar(ImageView avatar) {
        File cache = new File(getFilesDir(), AVATAR_CACHE_NAME);
        if (cache.isFile()) {
            Bitmap cached = BitmapFactory.decodeFile(cache.getAbsolutePath());
            if (cached != null) {
                avatar.setImageBitmap(makeCircular(cached));
                avatar.setVisibility(View.VISIBLE);
            }
        }
        new Thread(() -> {
            try {
                byte[] bytes = httpGetBytes(AVATAR_URL + "?size=256");
                if (bytes == null || bytes.length == 0) {
                    return;
                }
                Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (bmp == null) {
                    return;
                }
                try (FileOutputStream out = new FileOutputStream(cache)) {
                    out.write(bytes);
                } catch (Throwable ignored) {
                    // Cache write is best-effort only.
                }
                Bitmap circular = makeCircular(bmp);
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        avatar.setImageBitmap(circular);
                        avatar.setVisibility(View.VISIBLE);
                    }
                });
            } catch (Throwable ignored) {
                // Offline or GitHub unreachable: keep placeholder/cache.
            }
        }).start();
    }

    private Bitmap makeCircular(Bitmap src) {
        int size = Math.min(src.getWidth(), src.getHeight());
        if (size <= 0) {
            return src;
        }
        Bitmap square = Bitmap.createBitmap(src,
                (src.getWidth() - size) / 2, (src.getHeight() - size) / 2,
                size, size);
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        canvas.drawOval(new RectF(0, 0, size, size), paint);
        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
        canvas.drawBitmap(square, new Rect(0, 0, size, size),
                new Rect(0, 0, size, size), paint);
        return out;
    }

    /** GET with sane timeouts; null on any non-200 or network failure. */
    private byte[] httpGetBytes(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent",
                    "LiquidExperiment/" + versionName());
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            try (InputStream in = conn.getInputStream();
                 ByteArrayOutputStream buf = new ByteArrayOutputStream()) {
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0) {
                    buf.write(chunk, 0, n);
                }
                return buf.toByteArray();
            }
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * In-app update check against GitHub Releases (latest). Manual
     * entry; the launch auto-check above shares the endpoint/compare.
     * Repository not published yet / no release / offline all land in the
     * same friendly failure message; never crashes, never false-positives.
     */
    private void checkForUpdate(Button checkBtn, TextView status,
                                Button downloadBtn) {
        checkBtn.setEnabled(false);
        checkBtn.setText("检查中…");
        status.setText("正在向 GitHub 检查新版本…");
        downloadBtn.setVisibility(View.GONE);
        final String current = versionName();
        new Thread(() -> {
            String message;
            String downloadUrl = null;
            String latestTag = null;
            try {
                byte[] bytes = httpGetBytes(RELEASES_API_URL);
                if (bytes == null) {
                    throw new IllegalStateException("no response");
                }
                JSONObject release = new JSONObject(
                        new String(bytes, StandardCharsets.UTF_8));
                latestTag = release.optString("tag_name", "");
                if (latestTag.isEmpty()) {
                    throw new IllegalStateException("no tag");
                }
                if (compareVersions(latestTag, current) > 0) {
                    String body = release.optString("body", "").trim();
                    if (body.length() > 300) {
                        body = body.substring(0, 300) + "…";
                    }
                    message = "发现新版本 " + latestTag
                            + "（当前 v" + current + "）"
                            + (body.isEmpty() ? "" : "\n\n" + body);
                    JSONArray assets = release.optJSONArray("assets");
                    if (assets != null) {
                        for (int i = 0; i < assets.length(); i++) {
                            JSONObject asset = assets.optJSONObject(i);
                            if (asset != null && asset.optString("name", "")
                                    .toLowerCase().endsWith(".apk")) {
                                downloadUrl = asset.optString(
                                        "browser_download_url", null);
                                break;
                            }
                        }
                    }
                    if (downloadUrl == null || downloadUrl.isEmpty()) {
                        downloadUrl = release.optString("html_url", REPO_URL);
                    }
                } else {
                    message = "已是最新版本（当前 v" + current
                            + "，最新 " + latestTag + "）。";
                }
            } catch (Throwable t) {
                message = "暂时无法检查更新（仓库尚未发布、暂无 Release，"
                        + "或网络不可用），请稍后再试。";
                downloadUrl = null;
            }
            final String fMessage = message;
            final String fDownloadUrl = downloadUrl;
            final String fLatestTag = latestTag;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                checkBtn.setEnabled(true);
                checkBtn.setText("检查更新");
                status.setText(fMessage);
                if (fDownloadUrl != null) {
                    downloadBtn.setText("下载 " + fLatestTag);
                    downloadBtn.setVisibility(View.VISIBLE);
                    downloadBtn.setOnClickListener(v -> openUrl(fDownloadUrl));
                }
            });
        }).start();
    }

    /** Numeric dotted-version compare; leading "v" and suffixes ignored. */
    private static int compareVersions(String a, String b) {
        int[] pa = parseVersion(a);
        int[] pb = parseVersion(b);
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length ? pa[i] : 0;
            int vb = i < pb.length ? pb[i] : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static int[] parseVersion(String v) {
        if (v == null) {
            return new int[0];
        }
        String cleaned = v.trim();
        if (cleaned.startsWith("v") || cleaned.startsWith("V")) {
            cleaned = cleaned.substring(1);
        }
        String[] parts = cleaned.split("[^0-9]+");
        int[] out = new int[parts.length];
        int count = 0;
        for (String part : parts) {
            if (!part.isEmpty()) {
                try {
                    out[count++] = Integer.parseInt(part);
                } catch (NumberFormatException ignored) {
                    // Skip unparseable segments.
                }
            }
        }
        int[] trimmed = new int[count];
        System.arraycopy(out, 0, trimmed, 0, count);
        return trimmed;
    }

    // ----------------------------------------------------------- agreement

    /**
     * Agreement gate (fromAbout=false): shown on first launch and after
     * every AGREEMENT_VERSION bump; cannot be bypassed — the confirm
     * button only enables when the typed Han characters match the
     * phrase exactly and in order (punctuation/spaces ignored, so
     * 「我已确认风险，继续使用。」 passes). From About it is view-only.
     */
    /**
     * Agreement phrase check: extract the Han-character sequence from
     * the input and compare with the phrase. Punctuation, spaces and
     * other non-Han characters are ignored; missing or reordered
     * characters still fail.
     */
    private static boolean agreementPhraseMatches(String input) {
        if (input == null) {
            return false;
        }
        StringBuilder han = new StringBuilder();
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) {
                han.append(c);
            }
        }
        return AGREEMENT_PHRASE.equals(han.toString());
    }

    private void showAgreement(boolean fromAbout) {
        pageState = fromAbout ? 4 : 3;
        LinearLayout root = page();

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        if (fromAbout) {
            TextView back = text("‹", 30, textColor, false);
            back.setPadding(0, 0, dp(14), 0);
            back.setClickable(true);
            applyRipple(back);
            back.setOnClickListener(v -> showAbout());
            header.addView(back);
        }
        header.addView(text("用户协议与风险告知", 26, textColor, true));
        root.addView(header);

        LinearLayout body = card(root, "请仔细阅读");
        addRow(body, text(AGREEMENT_TEXT, 15, subColor, false));

        if (!fromAbout) {
            TextView prompt = text("如同意，请在下方输入框亲手打出：\n「"
                    + AGREEMENT_PHRASE + "」（可带标点）", 15, textColor, true);
            root.addView(prompt, matchWrap(18));
            EditText input = new EditText(this);
            input.setHint(AGREEMENT_PHRASE);
            input.setTextColor(textColor);
            input.setHintTextColor(subColor);
            input.setSingleLine(true);
            input.setBackground(rounded(cardColor, 16));
            input.setPadding(dp(16), dp(14), dp(16), dp(14));
            root.addView(input, matchWrap(8));
            Button confirm = new Button(this);
            styleButton(confirm, true);
            confirm.setText("确认并进入");
            confirm.setEnabled(false);
            confirm.setAlpha(0.4f);
            input.addTextChangedListener(new TextWatcher() {
                @Override
                public void afterTextChanged(Editable e) {
                    boolean ok = agreementPhraseMatches(e.toString());
                    confirm.setEnabled(ok);
                    confirm.setAlpha(ok ? 1f : 0.4f);
                }

                @Override
                public void beforeTextChanged(CharSequence c, int a, int b, int d) {
                }

                @Override
                public void onTextChanged(CharSequence c, int a, int b, int d) {
                }
            });
            confirm.setOnClickListener(v -> {
                if (agreementPhraseMatches(input.getText().toString())) {
                    prefs.edit().putInt(AGREEMENT_KEY, AGREEMENT_VERSION).apply();
                    showHome();
                    maybeAutoCheckUpdate();
                }
            });
            root.addView(confirm, matchWrap(14));
            TextView disagree = text("不同意请直接退出并卸载本软件。", 13, subColor, false);
            root.addView(disagree, matchWrap(10));
        }

        setContentView(scrollOf(root));
    }
}
