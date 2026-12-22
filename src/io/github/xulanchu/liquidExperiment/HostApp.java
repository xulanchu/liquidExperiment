package io.github.xulanchu.liquidExperiment;

/**
 * Everything that differs between the apps this module can dress up.
 *
 * <p>This fork dresses exactly one app — Pinduoduo — but the table stays:
 * the installer, the glass renderer and the droplet are entirely
 * app-agnostic and work off view geometry, and what is not portable is
 * finding the bar in the first place. Pinduoduo runs its resource ids
 * through AndResGuard, so an id lookup by name is worthless, and the only
 * stable handles are the UI class names collected here. (The engine
 * underneath is liuran001's, built for WeChat and QQ; their entries are
 * gone from this build, and the seams they needed went with them.)
 */
final class HostApp {

    /**
     * Pinduoduo 8.29.0 (82900); the port target of this fork.
     *
     * <p>Structurally a twin of WeChat's frame, confirmed by a runtime
     * view-tree probe on a real device rather than by decompiling alone:
     * {@code MainFrameActivity} hosts a {@code MainFrameContainerView} whose
     * children are the full-height content FrameLayout (its pages already
     * extend under the bar), a 1px hairline, and the bar itself —
     * {@code PddTabView}, a horizontal LinearLayout holding five
     * {@code TabRelativeLayout} tabs. {@code HomeActivity} also resumes in
     * some entry flows, so it is accepted as a host too; the bar-class search
     * decides.
     *
     * <p>What differs from the other two, and shapes the seams elsewhere:
     * <ul>
     *   <li>No named switch method survives obfuscation — the bar's methods
     *   are single-letter overloads — but its own tab-change listener does:
     *   {@code setOnTabChangeListener(PddTabView$g_1)}, whose interface keeps
     *   {@code onTabSelected(int)}. {@link TabBarBridge} wraps that setter
     *   instead of hooking a switch method.
     *   <li>The tab item's fields are not obfuscated. The icon is the
     *   {@code tabImageView} field of {@code TabRelativeLayout} — a plain
     *   {@code ImageView}, indistinguishable by class from the badge dot,
     *   which is why this app resolves its icons by field rather than by
     *   class-name suffix. The label is {@code tabTitleView}; the badges are
     *   {@code dotView} and {@code digitalFlagView}.
     *   <li>The bar paints no background in {@code onDraw}; its solid colour
     *   is a regular background drawable, so the generic strip applies. A
     *   skin engine can re-apply one later, so the install re-strips whenever
     *   the tab structure is refreshed.
     *   <li>PDD sizes its frame to end at the navigation bar and manages its
     *   own insets, so the window is left entirely alone: no edge-to-edge
     *   hijack, no page stretching, no scroller padding — the pages already
     *   reach the bottom.
     * </ul>
     *
     * <p>{@code currentIndexMethod} names a method the bar does not declare:
     * it has no index getter, and the selection is delivered by the listener
     * above, with the tabs' own state as the fallback the reflective lookup
     * falls through to.
     */
    /**
     * Taobao probed 2026-12-21; build version 10.70.1.603 (825, Google Play) confirmed 2026-12-22
     * (Android 14 / HyperOS 2.0, Vector, libxposed API 102).
     *
     * <p>Structure from the read-only probe: {@code Welcome} hosts
     * {@code tb_main_fragment} (FrameLayout, full content height) whose
     * children are the content {@code tbTabFragment} (stops 168px short of
     * the parent's bottom — it does NOT run under the bar, so the backdrop
     * must be stretched) and {@code TBFragmentTabHost} (196px at density
     * 3.5). Inside the tab host: a background frame
     * ({@code uik_navigation_tab_background} + 1px divider) and a
     * LinearLayout holding the stock {@code android.widget.TabWidget}
     * with five {@code NavigationTabIndicatorView} tabs
     * (首页/视频/消息/购物车/我的淘宝, content descriptions set, selected
     * state reliable). Each tab carries a {@code TUrlImageView} icon, a
     * label and a 0x0 hidden badge TextView; the home tab additionally
     * carries an HImageView overlay that must not be treated as the icon.
     *
     * <p>Selection signal: the stock TabHost API. {@code setCurrentTab(int)}
     * is hooked as the switch signal and {@code getCurrentTab()} is the
     * index getter; the per-frame selected-state watcher is the fallback.
     * The 视频 tab is hidden by the installer (user request), leaving four
     * visible tabs; all geometry in the bridge/installer already skips
     * GONE tabs.
     */
    static final HostApp TAOBAO = new HostApp(
            "com.taobao.taobao",
            "com.taobao.tao.welcome.Welcome",
            new String[]{"com.taobao.tao.TBMainActivity"},
            new String[]{
                    "com.taobao.tao.navigation.TBFragmentTabHost",
            },
            new String[]{"setCurrentTab"},
            "getCurrentTab",
            new String[0],
            new String[]{"TUrlImageView"},
            null,
            false,
            "com.taobao.",
            "taobao", true, new String[]{"10.70.1.603"});

    /**
     * Pinduoduo, restored from lengroo/pdd-LiquidGlass (MIT) in v0.0.7:
     * entry, listener seam and PDD-only installer gates as upstream
     * verified them against 8.29.0/8.30.0; re-verified on the user's
     * device 2026-12-21 against 8.35.0 (应用商店 build), which is the
     * catalog's adapted version.
     */
    static final HostApp PDD = new HostApp(
            "com.xunmeng.pinduoduo",
            "com.xunmeng.pinduoduo.ui.activity.MainFrameActivity",
            new String[]{"com.xunmeng.pinduoduo.ui.activity.HomeActivity"},
            new String[]{
                    "com.xunmeng.pinduoduo.ui_home_activity.widget.tab.PddTabView",
            },
            new String[0],
            "getSelectedTab",
            new String[0],
            new String[0],
            "tabImageView",
            false,
            "com.xunmeng.pinduoduo.",
            "pinduoduo", true, new String[]{"8.29.0", "8.30.0", "8.35.0"});

    /**
     * WeChat, restored from liuran001/WeChat-LiquidGlass (MIT) in
     * v0.0.7 (verified there against 8.0.72/8.0.77). Default OFF in
     * settings: injection into WeChat carries account-risk, so the
     * user opts in explicitly. Re-verified on the user's device
     * 2026-12-21 against 8.0.80 (Google Play build), the catalog's
     * adapted version.
     */
    static final HostApp WECHAT = new HostApp(
            "com.tencent.mm",
            "com.tencent.mm.ui.LauncherUI",
            new String[0],
            new String[]{"com.tencent.mm.ui.LauncherUIBottomTabView"},
            new String[]{"setTo"},
            "getCurIdx",
            new String[0],
            new String[]{"TabIconView"},
            null,
            false,
            "com.tencent.mm.ui.",
            "wechat", false, new String[]{"8.0.72", "8.0.77", "8.0.80"});

    /**
     * QQ, restored from liuran001/WeChat-LiquidGlass (MIT) in v0.0.7
     * (verified there against 9.2.85, rechecked 9.3.55-9.3.70; two bars
     * ship, a server switch picks). Default OFF, same account-risk
     * reasoning as WeChat. Verified on the user's device 2026-12-21
     * against 9.3.90 （应用商店 build), the catalog's adapted version
     * (an initial "not taking effect" report turned out to be the
     * enable switch left off, not an adapter failure). Main-frame
     * whitelist stays exactly SplashActivity; wallet/payment and
     * every secondary activity stay untouched.
     */
    static final HostApp QQ = new HostApp(
            "com.tencent.mobileqq",
            "com.tencent.mobileqq.activity.SplashActivity",
            new String[0],
            new String[]{
                    "com.tencent.mobileqq.widget.QQTabWidget",
                    "com.tencent.mobileqq.widget.QQTabLayout",
            },
            new String[]{"setCurrentTab"},
            "getCurrentTab",
            new String[]{"com.tencent.qui.quiblurview.QQBlurViewWrapper"},
            new String[]{"TabDragAnimationView"},
            null,
            true,
            "com.tencent.mobileqq.",
            "qq", false, new String[]{"9.2.85", "9.3.55", "9.3.60", "9.3.70", "9.3.90"});

    /**
     * Alipay, merged in v0.0.20 from the user's own adapter (written
     * with MiniMax M4 as a fork of lengroo/pdd-LiquidGlass, MIT;
     * attribution in NOTICE). Unlike the four hosts above it is NOT
     * reparented: {@code FragmentTabHost} re-measures and re-lays out
     * its bar on every pass, so the glass is a zero-height overlay
     * sibling laid out by hand onto the native row's measured rect
     * (see {@link AlipayOverlay}); the native bar's parent, position,
     * size and LayoutParams are never touched. The bar is a stock
     * {@code android.widget.TabWidget}, so the class name below is only
     * a hint — {@link TabBarBridge} gates it on the launcher's own
     * {@code *TabWidgetItemView} children before accepting one. The
     * icon is the item's {@code mImageView} field. Default OFF:
     * injection into a payment app carries account risk, so the user
     * opts in explicitly; wallet/payment and every secondary activity
     * stay untouched (launcher activity only).
     */
    static final HostApp ALIPAY = new HostApp(
            "com.eg.android.AlipayGphone",
            "com.eg.android.AlipayGphone.AlipayLogin",
            new String[0],
            new String[]{"android.widget.TabWidget"},
            new String[0],
            "",
            new String[0],
            new String[0],
            "mImageView",
            true,
            "com.alipay.",
            "alipay", false, new String[]{"12.12.66.8000"});

    /**
     * Meituan, probe v0.5.0 (clean): the real bar is a
     * {@code PTLinearLayout} (1440x224 on the probe device) whose
     * four weight=1 cells are 168px tall — 首页 (inner clickable
     * cell), 小团 (clickable container, may open the separate
     * AiSmallTuanActivity), 购物车, 我的, each anchored by its
     * content description. A full-width background strip and a 1px
     * divider sit beside it. No switch method is known; the
     * selected-state watcher is the signal. Build version
     * 12.63.474 (Google Play).
     */
    static final HostApp MEITUAN = new HostApp(
            "com.sankuai.meituan",
            "com.meituan.android.pt.homepage.activity.MainActivity",
            new String[0],
            new String[]{"com.sankuai.ptview.view.PTLinearLayout"},
            new String[0],
            "",
            new String[0],
            new String[0],
            null,
            false,
            "com.meituan.",
            "meituan", true, new String[]{"12.63.474"});

    /**
     * NetEase Cloud Music. Probe v0.5.0 only caught the mini
     * player; the v0.0.25 field diagnostic dump then named the
     * real bar: {@code NavigationTabLayout} 1440x189 holding
     * three 480x350 cells （首页/关注/我的 on inner
     * ConstraintLayout content descriptions — 搜索/笔记 already
     * natively off), with {@code MiniBarContainer} 1440x172
     * directly above it. The cells are taller than the bar and
     * extend above its top, which is exactly what the generic
     * discovery geometry rejected in v0.0.25 ("tab row not
     * discovered"). v0.0.26 anchors on the class name plus the
     * cell descriptions, takes the pill height from the tab
     * layout itself (189px on the field device, read live),
     * never accepts the mini player, and keeps runtime
     * discovery only as a fallback. Build version 9.6.45
     * （应用商店）.
     */
    static final HostApp NETEASE = new HostApp(
            "com.netease.cloudmusic",
            "com.netease.cloudmusic.activity.MainActivity",
            new String[0],
            new String[]{
                    "com.netease.cloudmusic.theme.ui.NavigationTabLayout",
            },
            new String[0],
            "",
            new String[0],
            new String[0],
            null,
            false,
            "com.netease.cloudmusic.",
            "netease", true, new String[]{"9.6.45"});

    /**
     * Cainiao, probe v0.5.0 (clean): Welcome/Ads are splash; the
     * home frame is {@code HomePageActivity}. The probe caught
     * only the {@code navigation_tab_view_divider} hairline above
     * the tab row, not the row itself, so like NetEase the row is
     * discovered at runtime by geometry plus labels
     * （发现/寄件券…), with safe no-install + diagnostic dump on
     * a miss. The splash shake-ad sensor listener class found by
     * the probe is handled in {@link CainiaoAdBlock} (default
     * off). Build version 8.11.1207 （应用商店）, filled in v0.1.0.
     */
    static final HostApp CAINIAO = new HostApp(
            "com.cainiao.wireless",
            "com.cainiao.wireless.homepage.view.activity.HomePageActivity",
            new String[0],
            new String[0],
            new String[0],
            "",
            new String[0],
            new String[0],
            null,
            false,
            "com.cainiao.",
            "cainiao", true, new String[]{"8.11.1207"});

    /**
     * Xiaoheihe （小黑盒）, merged in v0.0.32 from the user's own
     * adapter (MiniMax M4, fork of lengroo/pdd-LiquidGlass, MIT;
     * attribution in NOTICE). Overlay route like Alipay: the bar
     * is a stock {@code RadioGroup} ({@code id/rg_main}, five
     * RadioButtons, rb_3 usually GONE) and is never reparented
     * or re-laid-out; the glass is a sibling laid out by hand
     * onto its measured rect (see {@link HeyboxOverlay}).
     * Build version 1.3.405 （应用商店）.
     */
    static final HostApp XIAOHEIHE = new HostApp(
            "com.max.xiaoheihe",
            "com.max.xiaoheihe.MainActivity",
            new String[0],
            new String[]{"android.widget.RadioGroup"},
            new String[0],
            "",
            new String[0],
            new String[0],
            null,
            false,
            "com.max.xiaoheihe.",
            "xiaoheihe", true, new String[]{"1.3.405"});

    private static final HostApp[] ALL = {TAOBAO, PDD, WECHAT, QQ, ALIPAY,
            MEITUAN, NETEASE, CAINIAO, XIAOHEIHE};

    /** v0.0.25 hosts: probe/discovery-anchored, geometry pinned. */
    boolean isNewProbeApp() {
        return this == MEITUAN || this == NETEASE || this == CAINIAO;
    }

    /**
     * Hosts that may need runtime row discovery: Cainiao always,
     * NetEase only as a fallback behind its class anchor (and
     * for the diagnostic dump when neither route finds a row).
     */
    boolean isDiscoveryApp() {
        return this == NETEASE || this == CAINIAO;
    }

    /**
     * Host versions the hardcoded class/field/listener names above were
     * verified against on a real device. A version outside this list is
     * logged as untested but never disables the module: the names may well
     * still match, and a warning in the log beats a silently dead pill
     * when a bug report comes in from a newer host build.
     */
    /** Whether {@code versionName} is a version verified for {@code app}. */
    static boolean isTestedVersion(HostApp app, String versionName) {
        if (app == null || versionName == null) {
            return false;
        }
        for (String tested : app.testedVersions) {
            if (tested.equals(versionName)) {
                return true;
            }
        }
        return false;
    }

    /** Package name, which is also the name of the process the home screen lives in. */
    final String pkg;
    /** Activity hosting the tab bar; the only one worth reacting to. */
    final String launcherActivity;
    /** Further activities that may host the same frame in other entry flows. */
    final String[] extraLauncherActivities;
    /** Tab bar view classes, most likely first. */
    final String[] tabViewClasses;
    /** Methods called on the bar for every page switch, hooked as install triggers. */
    final String[] tabSwitchMethods;
    /**
     * Zero-arg method on the bar returning the selected index, if it has one.
     * A bar that does not is read through its tabs' selected state instead, so
     * this is an optimisation rather than a requirement.
     */
    final String currentIndexMethod;
    /** Sibling views to hide, so nothing is left between the glass and the page. */
    final String[] hiddenSiblings;
    /**
     * Class-name suffixes of the tab icon views.
     *
     * <p>Matched by suffix because neither app's icon class survives
     * obfuscation with its package intact. The droplet needs to know them:
     * the icon takes the accent tint along with the label, while everything
     * else in a tab (unread bubbles, red dots) keeps the colour it painted
     * itself. WeChat's icon is a custom view whose name ends in TabIconView;
     * QQ's is TabDragAnimationView, which is a bare {@code View} subclass and
     * would otherwise be mistaken for a badge.
     */
    final String[] iconClassSuffixes;
    /**
     * Field on the tab item holding its icon view, for apps whose icon class
     * is a plain framework widget that a suffix cannot single out; null when
     * the class suffixes above are the route.
     */
    final String iconFieldName;
    /**
     * Whether the tab labels' own colour beats the activity uiMode when
     * deciding light or dark.
     *
     * <p>WeChat resolves day/night through standard {@code values-night}
     * qualifiers, so its uiMode is authoritative and the label probe is only
     * logged as a cross-check. QQ ships a skin engine with a night mode of its
     * own that the uiMode does not track — a user can run QQ dark on a light
     * system — so there the labels are what the glass has to match.
     */
    final boolean preferTextColorProbe;
    /** Package prefix used to summarise the view tree when the bar is not found. */
    final String uiPrefix;
    /** Settings key prefix: enable key is {@code <keyPrefix>Enabled}. */
    final String keyPrefix;
    /** Enable-switch default (WeChat/QQ default off: account risk). */
    final boolean defaultEnabled;
    /** Host versions the hardcoded names were verified against upstream. */
    final String[] testedVersions;

    private HostApp(String pkg, String launcherActivity,
                    String[] extraLauncherActivities, String[] tabViewClasses,
                    String[] tabSwitchMethods, String currentIndexMethod,
                    String[] hiddenSiblings, String[] iconClassSuffixes,
                    String iconFieldName,
                    boolean preferTextColorProbe, String uiPrefix,
                    String keyPrefix, boolean defaultEnabled,
                    String[] testedVersions) {
        this.pkg = pkg;
        this.launcherActivity = launcherActivity;
        this.extraLauncherActivities = extraLauncherActivities;
        this.tabViewClasses = tabViewClasses;
        this.tabSwitchMethods = tabSwitchMethods;
        this.currentIndexMethod = currentIndexMethod;
        this.hiddenSiblings = hiddenSiblings;
        this.iconClassSuffixes = iconClassSuffixes;
        this.iconFieldName = iconFieldName;
        this.preferTextColorProbe = preferTextColorProbe;
        this.uiPrefix = uiPrefix;
        this.keyPrefix = keyPrefix;
        this.defaultEnabled = defaultEnabled;
        this.testedVersions = testedVersions;
    }

    /**
     * The app this process belongs to, or null for one we do not dress up.
     *
     * <p>Matched on the exact process name rather than the package: both apps
     * are heavily multi-process ({@code :push}, {@code :tools}, {@code :MSF},
     * {@code :appbrandX}), and the home screen only ever lives in the main
     * process, which is named after the package.
     */
    static HostApp forProcess(String processName) {
        for (HostApp app : ALL) {
            if (app.pkg.equals(processName)) {
                return app;
            }
        }
        return null;
    }

    /** The app owning {@code packageName}, or null. */
    static HostApp forPackage(String packageName) {
        for (HostApp app : ALL) {
            if (app.pkg.equals(packageName)) {
                return app;
            }
        }
        return null;
    }

    /** Whether {@code className} is an activity that hosts this app's frame. */
    boolean isLauncherActivity(String className) {
        if (launcherActivity.equals(className)) {
            return true;
        }
        for (String extra : extraLauncherActivities) {
            if (extra.equals(className)) {
                return true;
            }
        }
        return false;
    }

    boolean isTabViewClass(String className) {
        for (String c : tabViewClasses) {
            if (c.equals(className)) {
                return true;
            }
        }
        return false;
    }

    boolean isHiddenSibling(String className) {
        for (String c : hiddenSiblings) {
            if (c.equals(className)) {
                return true;
            }
        }
        return false;
    }

    boolean isTabIconClass(String className) {
        for (String suffix : iconClassSuffixes) {
            if (className.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String toString() {
        return pkg;
    }
}
