package io.github.xulanchu.liquidExperiment;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

/**
 * Moves the host app's bottom tab bar into a floating liquid-glass pill.
 *
 * <p>Unlike the HeyBox original this is ported from, no layout surgery on the
 * content area is needed. Both supported apps already lay the content out at
 * full screen height with the tab bar floating over it inside a FrameLayout —
 * WeChat's {@code CustomViewPager}, QQ's {@code tabcontent} — so the backdrop
 * the glass refracts is there from the start. We only reparent the bar and
 * strip the solid colour the app paints behind it.
 *
 * <p>Nothing below names a class: the bar arrives already located (see
 * {@link TabBarBridge}) and everything from there on is geometry.
 */
final class LiquidGlassInstaller {

    /**
     * Retry budget for the first layout pass after the home activity resumes.
     * Both apps build their home screen asynchronously (WeChat's
     * FirstScreenFrameLayout and blink preloading; QQ's SplashActivity, which
     * may sit on a login screen first), so the bar can show up seconds after
     * onResume. This polling is only a safety net — the primary trigger is the
     * tab-switch hook.
     */
    private static final int MAX_ATTEMPTS = 40;
    private static final long RETRY_DELAY_MS = 250L;
    /**
     * QQ long-tail budget (v0.0.9): SplashActivity can sit on splash /
     * login / skin-rebuild for well over the generic 10s window, and
     * after giving up nothing re-triggered install until the next
     * resume — one cause of QQ "sometimes works, sometimes doesn't".
     * QQ keeps retrying at 1s intervals up to ~70s total; other apps
     * keep the generic budget. Main-interface only, as always.
     */
    private static final int QQ_MAX_ATTEMPTS = 100;
    private static final long QQ_SLOW_RETRY_DELAY_MS = 1000L;
    /** Decors with a live install retry chain (dedupe per window). */
    /**
     * Bottom-region diagnostic dumps sent this process (v0.0.26:
     * up to two — one early at ~3s so the log holds evidence
     * even on a short visit, one at the end of the retry chain).
     */
    private static int sBottomDumpCount;
    private static final java.util.Set<View> sInstallChains =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    /** Scratch for on-screen positions; every use is on the UI thread. */
    private static final int[] sLoc = new int[2];
    /** Scratch for host-relative positions; every use is on the UI thread. */
    private static final int[] sPos = new int[2];
    private static boolean sKeepFailed;
    private static WeakReference<Activity> sActivityRef = new WeakReference<>(null);
    /**
     * Where the stock tab bar lived before install re-parented it into the
     * host: its original parent, index and LayoutParams. A failed install
     * hands the bar back to exactly this spot; without the original
     * LayoutParams the bar would lose its ALIGN_PARENT_BOTTOM rule and
     * stop anchoring to the bottom.
     */
    private static WeakReference<ViewGroup> sOriginalParentRef =
            new WeakReference<>(null);
    private static int sOriginalIndex = -1;
    private static ViewGroup.LayoutParams sOriginalTabLp;
    /** Stock bar padding before install zeroed the nav reserve. */
    private static int[] sOriginalTabPadding;
    private static WeakReference<LiquidGlassHostLayout> sHostRef = new WeakReference<>(null);
    private static WeakReference<View> sDropletRef = new WeakReference<>(null);
    private static WeakReference<ViewGroup> sTabRowRef = new WeakReference<>(null);
    /** NetEase mini player moved beside the pill (v0.0.28). */
    private static WeakReference<View> sMiniPlayerRef =
            new WeakReference<>(null);
    private static WeakReference<ViewGroup> sMiniPlayerParentRef =
            new WeakReference<>(null);
    private static int sMiniPlayerIndex = -1;
    private static ViewGroup.LayoutParams sMiniPlayerLp;
    /**
     * NetEase same-row layout (v0.0.29): the pill shifts left and
     * reserves a fixed slot on its right for the mini player, so
     * the player shows whole instead of being squeezed into
     * whatever a centred pill left over. Visual margins (the
     * shadow padding is compensated where margins are written):
     * 12dp screen edge, pill, 8dp gap, 168dp player (v0.0.30:
     * cover + play/playlist + ~5 chars of song title, marquee
     * when longer), 12dp edge. The pill reserve follows this
     * constant everywhere, so the pill shrinks/left-shifts and
     * its cells never overflow.
     */
    private static final float NETEASE_PLAYER_W_DP = 168f;
    private static final float NETEASE_ROW_GAP_DP = 8f;
    private static final float NETEASE_ROW_EDGE_DP = 12f;
    private static WeakReference<ViewGroup> sPagerRef = new WeakReference<>(null);
    private static int sLastIndex = -1;
    private static WeakReference<View> sTabViewRef = new WeakReference<>(null);
    private static WeakReference<View> sGlassRef = new WeakReference<>(null);
    private static DropletDragController sDrag;
    /** Identity/children fingerprint of the row the renderer is currently bound to. */
    private static int sTabStructureSignature;
    private static boolean sTabStructureRefreshPosted;
    /**
     * Uptime since which the live tab row has been unusable while the old
     * binding is dead too, or 0. Timed rather than counted in frames: with
     * nothing moving no frames come, and the wait would never run out.
     */
    private static long sTabRowEmptySinceMs;
    private static final long TAB_ROW_EMPTY_GIVE_UP_MS = 2000L;
    /** Content height established during install, before QQ's navigation reserve. */
    private static int sBarHeight;
    /**
     * v0.0.14: hard cap on sBarHeight, set at install to the install-time
     * bar height (stock bar height, extra included for PDD/Taobao) and
     * moved only by deliberate pillExtraHeightDp config changes. Field
     * report (v0.0.11 QQ): the pill grew into a giant ellipse with the
     * labels below it. The calibration height re-measure could grow the
     * bar by up to 24dp per segment, and with QQ's content bottom
     * reading below the bar on every segment the growth compounded
     * across all six segments. Nothing after install may raise the bar
     * past this cap.
     */
    private static int sBarHeightCap;
    /**
     * v0.0.22: probe/stock/content baseline height before the
     * pillExtraHeightDp tuning delta. The slider's default (12dp)
     * is the zero point — the v0.0.20/21 field-perfect heights are
     * the baseline — and only the delta from 12dp moves the pill,
     * floored so labels never leave the pill.
     */
    private static int sBaseBarHeight;
    /** v0.0.17: recent QQ bar-height samples for a stable median. */
    private static final java.util.ArrayDeque<Integer> sQqHeightSamples =
            new java.util.ArrayDeque<>();
    /** v0.0.17: last silent install() bail-out reason (diagnostics). */
    private static String sLastInstallFailReason = "none";
    /** Last measured tab-content bounds inside the bar (diagnostics). */
    private static int sContentTop = -1;
    private static int sContentBottom = -1;
    /**
     * Config values the live pill was built with, or -1 before the first
     * install. The tuning UI changes GlassConfig on the next home onResume;
     * when these differ from it, the pill is re-applied in place instead
     * of waiting for a reinstall.
     */
    private static int sAppliedBarOffsetDp = -1;
    private static int sAppliedPillExtraHeightDp = -1;
    private static int sAppliedPillSideInsetDp = -1;
    private static int sAppliedTabMinWidthDp = -1;
    /**
     * Last real navigation-bar inset seen before our edge-to-edge listener
     * strips it from the app's view tree. Kept across Activity recreation: QQ
     * rebuilds SplashActivity when its skin follows system day/night, while the
     * DecorView (and therefore the stripping listener) can survive long enough
     * for the replacement tab bar to report an inset of zero.
     */
    private static int sNavigationInset;
    /**
     * Bottom margin the pill was installed with. For Taobao this is pinned:
     * nothing after install may move the pill vertically (tab switches must
     * not re-anchor it), so the watcher restores it if anything rewrites it.
     */
    private static int sPinnedBottomMargin;
    private static boolean sPinnedBottomMarginSet;
    /**
     * Parent size the pill anchor was pinned against, plus the counter-
     * translation that cancels a transient parent-height change (tab
     * switches can flap the window height for a few frames; the pill is
     * bottom-anchored, so without compensation it jumps with the parent
     * and falls back when the height settles).
     */
    private static int sPinnedParentH;
    private static int sPinnedParentW;
    private static long sParentHChangedSinceMs;
    private static float sAnchorCompY;
    /** Last diagnostic tuple logged by {@link #pinPillAnchor} (change-only). */
    private static int sDiagParentH = -1;
    private static int sDiagHostTop = -1;
    private static int sDiagPadB = -1;
    /**
     * Taobao cart surface root (#icart_weex_root_view). v0.1.4 shrank
     * it by a bottom margin; v0.1.5 hides the cart entry instead and
     * only restores that margin if still present (see
     * maintainCartSurface). Base margin recorded for restore.
     */
    /** Widened per-tab width for Taobao's three visible tabs (v0.1.5). */
    private static int sTaobaoTabWidth;
    private static WeakReference<View> sCartRootRef = new WeakReference<>(null);
    private static int sCartRootBaseMargin;
    private static String sCartLogKey = "";
    private static boolean sNestedFeedLogged;
    /** When the pill was installed / selection last changed (uptime ms). */
    private static long sInstallMs;
    private static long sLastSelChangeMs;
    /** Cold-start geometry-stability gate state (see tryInstall). */
    private static int sGeomStableSig;
    private static int sGeomStableCount;
    /** First-screen calibration state (v0.0.10): generation guards stale
     *  delayed runs after a reinstall; count/summary feed the diag log. */
    private static int sCalibGen;
    private static int sCalibCount;
    private static int sCalibStable;
    private static String sCalibLastGeom = "";
    /** v0.0.12: pinned pill geometry. sPinnedHostWidth is the last
     *  hug-derived host width; the watcher re-asserts it if the host
     *  app rewrites the host LayoutParams (full-width dock) after
     *  install/calibration. sPinnedTabWidth is the per-tab width for
     *  Taobao/QQ, whose pill width is a fixed formula. */
    private static int sPinnedHostWidth;
    private static int sPinnedTabWidth;
    private static int sCalibCorrections;
    private static long sPillWidthFixLogMs;
    private static WeakReference<View> sCalibWatchedParent =
            new WeakReference<>(null);
    /** The app's own frosted strip and the bar's hairline, held hidden. */
    private static WeakReference<View> sBlurLayerRef = new WeakReference<>(null);
    private static WeakReference<View> sHairlineRef = new WeakReference<>(null);
    private static boolean sBlurRelit;
    /** Droplet's resting Y inside the host, before WeChat's bar offset. */
    private static float sDropletBaseY;
    /** Geometry the droplet's size and offset were last computed against. */
    private static int sDropletGeometryKey;
    private static boolean sDropletLogged;

    private LiquidGlassInstaller() {
    }

    /**
     * How long the stock bar stays hidden before it is handed back. Sized to
     * outlast the install polling above, so a slow cold start does not flash
     * the original bar a beat before the pill replaces it.
     */
    private static final long REVEAL_TIMEOUT_MS = 8000L;

    /**
     * Keeps the app's own bar invisible until the pill takes it over.
     *
     * <p>Installing cannot happen before the first layout, and the app has drawn
     * its own bar by then — which reads as a flash of the original on every cold
     * start. Hooking the bar's constructor would be the natural place to catch
     * it, but Tinker means the class our loader resolves is not the one the live
     * view comes from, so the hook never fires. Matching on the class name from
     * a pre-draw listener sidesteps that entirely, and pre-draw is the last
     * point before anything reaches the screen.
     *
     * <p>The timeout hands the bar back if the pill never arrives: a permanently
     * invisible tab bar would be far worse than a flash.
     */
    /**
     * Decors with a live hide-stock-bar pre-draw listener. scheduleInstall
     * runs on every home onResume, and without this each resume before the
     * pill lands stacked another listener walking the tree every frame.
     * Weak keys: a destroyed window drops out on its own. UI thread only.
     */
    private static final java.util.Set<View> sHideStockDecors =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    private static void hideStockBarUntilInstalled(View decor) {
        if (!sHideStockDecors.add(decor)) {
            return; // already hiding for this window
        }
        decor.getViewTreeObserver().addOnPreDrawListener(
                new ViewTreeObserver.OnPreDrawListener() {
                    private final long deadline =
                            android.os.SystemClock.uptimeMillis() + REVEAL_TIMEOUT_MS;
                    private View bar;

                    @Override
                    public boolean onPreDraw() {
                        if (bar == null || bar.getParent() == null) {
                            bar = TabBarBridge.findTabView(decor);
                        }
                        if (bar != null
                                && LiquidGlassModule.app() == HostApp.PDD
                                && TabBarBridge.hasForeignPddHost(decor, bar)) {
                            // Another module owns this bar; never fade it.
                            if (bar.getAlpha() != 1f) {
                                bar.setAlpha(1f);
                            }
                            decor.getViewTreeObserver()
                                    .removeOnPreDrawListener(this);
                            sHideStockDecors.remove(decor);
                            return true;
                        }
                        boolean installed = bar != null
                                && bar.getParent() instanceof LiquidGlassHostLayout;
                        boolean expired =
                                android.os.SystemClock.uptimeMillis() > deadline;
                        if (installed || expired) {
                            if (bar != null && !installed) {
                                bar.setAlpha(1f);
                                if (bar.getParent() instanceof ViewGroup) {
                                    showOwnBlurLayers((ViewGroup) bar.getParent());
                                }
                                LiquidGlassModule.log(android.util.Log.WARN,
                                        "pill never took over, stock bar restored");
                            }
                            decor.getViewTreeObserver().removeOnPreDrawListener(this);
                            sHideStockDecors.remove(decor);
                        } else if (bar != null && bar.getAlpha() != 0f) {
                            bar.setAlpha(0f);
                            // QQ's own frosted strip is a separate view and
                            // stays lit with the bar faded out, which reads as
                            // a grey band across the bottom for the whole cold
                            // start. It goes at the same moment the bar does.
                            if (bar.getParent() instanceof ViewGroup) {
                                hideOwnBlurLayers((ViewGroup) bar.getParent(), bar);
                            }
                        }
                        return true;
                    }
                });
    }

    /**
     * Main-interface gate: launcher whitelist, plus Meituan's
     * anchored-bar candidate (v0.0.27; its launcher class name
     * never matched in the field). Secondary pages carry no
     * anchored bar, so they still never install.
     */
    static boolean isMainActivity(HostApp app, Activity activity) {
        if (app == null || activity == null) {
            return false;
        }
        if (app.isLauncherActivity(activity.getClass().getName())) {
            return true;
        }
        return app == HostApp.MEITUAN
                && activity.getWindow() != null
                && TabBarBridge.isMeituanMainCandidate(
                        activity.getWindow().getDecorView());
    }

    static void scheduleInstall(Activity activity) {
        scheduleInstall(activity, 0);
    }

    private static void scheduleInstall(Activity activity, int configRetry) {
        // Main-interface only, hard guard: wallet/payment and every
        // other secondary page must never be installed into or
        // modified. The resume hook already filters to the launcher
        // activity; this re-checks at the installer door so no future
        // call site can widen the surface by accident.
        HostApp app = LiquidGlassModule.app();
        if (app == null || !isMainActivity(app, activity)) {
            return;
        }
        if (!GlassConfig.masterEnabled) {
            // v0.0.19 global master switch: highest priority, above
            // every per-app switch. No install, no modification;
            // remove an already-installed pill on this resume.
            LiquidGlassModule.log(android.util.Log.INFO,
                    app + " master switch off; not installing");
            DiagLog.report("INFO", "master switch off;"
                    + " uninstalling pill if present");
            uninstallIfInstalled(activity);
            return;
        }
        if (!GlassConfig.enabled) {
            // Config-cache invalidation guard (v0.0.9): on a cold start
            // the provider read can race / fail and a default-off app
            // (QQ/WeChat) then looks disabled for that launch. Re-read
            // the config a few times before believing "disabled";
            // a genuinely disabled adapter just logs and stops.
            // Read-only re-checks on the main interface only.
            if (configRetry < 3) {
                View decor0 = activity.getWindow().getDecorView();
                decor0.postDelayed(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) {
                        return;
                    }
                    GlassConfig.load(activity);
                    if (GlassConfig.enabled) {
                        LiquidGlassModule.log(android.util.Log.INFO,
                                app + " config re-read now enabled"
                                        + " (retry " + (configRetry + 1)
                                        + "), installing");
                        DiagLog.report("INFO", "config re-read enabled"
                                + " after retry " + (configRetry + 1));
                    }
                    scheduleInstall(activity, configRetry + 1);
                }, 1000L * (configRetry + 1));
                return;
            }
            LiquidGlassModule.log(android.util.Log.INFO,
                    LiquidGlassModule.app()
                            + " adapter disabled in settings; not installing");
            DiagLog.report("INFO", "adapter disabled in settings;"
                    + " uninstalling pill if present");
            uninstallIfInstalled(activity);
            return;
        }
        if (app == HostApp.MEITUAN
                && !GlassConfig.lastLoadViaProvider
                && !GlassConfig.providerLoadedOnce()) {
            // v0.0.29: Meituan is exempt from the provider-race
            // guard below. Its process apparently cannot reach
            // ConfigProvider at all (probe injects, scope/entry/
            // process name all verified), so the guard was not
            // catching a race — it was permanently refusing to
            // install, silently, since DiagLog is provider-backed
            // too. GlassConfig has already substituted the
            // provider's own defaults (default ON); install with
            // those and say so in the dual-written diagnostic
            // file. Once the provider answers even once, this
            // branch never runs again and switches govern.
            DiagLog.report("WARN", "meituan config provider"
                    + " unreachable; installing with default config"
                    + " (default on, switches apply once the"
                    + " provider answers)");
        }
        if (app != HostApp.MEITUAN
                && !GlassConfig.lastLoadViaProvider
                && !GlassConfig.providerLoadedOnce()) {
            // v0.0.19: symmetric provider-race guard. A default-ON
            // app (Taobao/PDD) whose provider read failed falls back
            // to enabled=true, silently overriding a switch the user
            // turned OFF. Re-read a few times; if the provider never
            // answers, do not install at all — rendering without a
            // confirmed config is exactly the "switch does nothing"
            // failure (and would pollute probe captures).
            // v0.0.29: Meituan exempt (see above); all other hosts
            // keep this guard unchanged.
            if (configRetry < 3) {
                View decor1 = activity.getWindow().getDecorView();
                decor1.postDelayed(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) {
                        return;
                    }
                    GlassConfig.load(activity);
                    scheduleInstall(activity, configRetry + 1);
                }, 1000L * (configRetry + 1));
                return;
            }
            LiquidGlassModule.log(android.util.Log.WARN,
                    app + " config provider unreachable after retries;"
                            + " not installing without confirmed config");
            DiagLog.report("WARN", "config provider unreachable;"
                    + " pill not installed");
            return;
        }
        if (app.isNewProbeApp()) {
            // v0.0.26: prove the install chain was reached, so a
            // log holding only "config read" (Cainiao v0.0.25)
            // can no longer hide where it stopped. Identical
            // lines are throttled by DiagLog for 60s.
            DiagLog.report("INFO", app.keyPrefix
                    + " install chain started activity="
                    + activity.getClass().getSimpleName()
                    + " masterEnabled=" + GlassConfig.masterEnabled
                    + " enabled=" + GlassConfig.enabled
                    + " viaProvider="
                    + GlassConfig.lastLoadViaProvider);
        }
        // Kept for extendUnderNavBar: WeChat's views hand out a context that does
        // not wrap the Activity, so the window is not reachable from them.
        sActivityRef = new WeakReference<>(activity);
        View decor = activity.getWindow().getDecorView();
        if (app == HostApp.XIAOHEIHE) {
            // v0.0.32 overlay strategy (user's MiniMax M4 adapter):
            // same gates as Alipay, native RadioGroup untouched.
            decor.post(() -> HeyboxOverlay.tryInstall(activity, decor, 0));
            return;
        }
        if (app == HostApp.ALIPAY) {
            // v0.0.20 overlay strategy, reached only after the master
            // switch, per-app switch and provider-confirmation gates
            // above: the native bar keeps its own place, parent and
            // size, so there is no stock bar to hide first and nothing
            // to reparent. tryInstall re-checks the switches and the
            // launcher activity on every retry attempt.
            decor.post(() -> AlipayOverlay.tryInstall(activity, decor, 0));
            return;
        }
        if (sHostRef.get() == null) {
            hideStockBarUntilInstalled(decor);
        }
        // One retry chain per window: repeated resumes while a chain
        // is still waiting must not stack parallel chains racing to
        // install into the same decor.
        synchronized (sInstallChains) {
            if (!sInstallChains.add(decor)) {
                return;
            }
        }
        decor.post(() -> tryInstall(activity, decor, 0));
    }

    /**
     * v0.0.19: turning the per-app switch OFF must remove an already
     * installed pill on the next main-interface resume, not just stop
     * future installs. Hands the stock bar back to its original
     * parent/index/layout-params and un-hides tabs the module hid.
     * Stripped backgrounds repaint on the host's own next redraw;
     * force-stopping the host restores a pristine bar.
     */
    private static void uninstallIfInstalled(Activity activity) {
        try {
            if (LiquidGlassModule.app() == HostApp.XIAOHEIHE) {
                HeyboxOverlay.uninstall();
                DiagLog.report("INFO", "xiaoheihe overlay uninstalled"
                        + " (switch off); native bar untouched");
                return;
            }
            if (LiquidGlassModule.app() == HostApp.ALIPAY) {
                AlipayOverlay.uninstall();
                DiagLog.report("INFO", "alipay overlay uninstalled"
                        + " (switch off); native bar untouched");
                return;
            }
            LiquidGlassHostLayout host = sHostRef.get();
            View tabView = sTabViewRef.get();
            ViewGroup parent = sOriginalParentRef.get();
            if (host == null || tabView == null || parent == null
                    || host.getParent() == null) {
                return;
            }
            ViewGroup row = sTabRowRef.get();
            if (row != null) {
                HostApp appNow = LiquidGlassModule.app();
                if (appNow != null && appNow.isNewProbeApp()) {
                    // Only cells we hid; natively hidden entries
                    // (NetEase 搜索/笔记) stay as the app left them.
                    TabBarBridge.restoreHiddenByUs(row);
                } else {
                    for (int i = 0; i < row.getChildCount(); i++) {
                        View tab = row.getChildAt(i);
                        if (tab.getVisibility() == View.GONE) {
                            tab.setVisibility(View.VISIBLE);
                        }
                    }
                }
            }
            restoreNewAppChrome();
            if (LiquidGlassModule.app() == HostApp.NETEASE) {
                restoreNeteaseMiniPlayer();
            }
            restoreAfterFailedReparent(parent, tabView, host,
                    sOriginalIndex, sOriginalTabLp);
            // Hand back the chrome/padding install took away (QQ blur
            // wrapper + hairline, PDD divider, nav-reserve padding) so
            // the stock bar reads whole again without a force-stop.
            if (sOriginalTabPadding != null) {
                tabView.setPadding(sOriginalTabPadding[0],
                        sOriginalTabPadding[1], sOriginalTabPadding[2],
                        sOriginalTabPadding[3]);
            }
            showOwnBlurLayers(parent);
            View hairline = sHairlineRef.get();
            if (hairline != null) {
                hairline.setVisibility(View.VISIBLE);
                hairline.setAlpha(1f);
            }
            resetState();
            DiagLog.report("INFO", "pill uninstalled (switch off);"
                    + " stock bar restored");
        } catch (Throwable t) {
            LiquidGlassModule.logErr("pill uninstall failed", t);
        }
    }

    private static int maxAttempts() {
        // v0.0.17: PDD also gets the long tail. Field log showed
        // "install did not take over after 40 attempts" twice: the
        // 40x250ms budget expired while the takeover precondition
        // (backdrop sibling / settled tree) was still missing, and
        // the chain then gave up for that launch. Slow retries to
        // 100 attempts (~70s) match QQ's proven budget.
        HostApp app = LiquidGlassModule.app();
        // v0.0.25 hosts get the long tail too: splash/ads and
        // async tab fill can delay the anchored row.
        return app == HostApp.QQ || app == HostApp.PDD
                || (app != null && app.isNewProbeApp())
                ? QQ_MAX_ATTEMPTS : MAX_ATTEMPTS;
    }

    private static long retryDelayMs(int attempt) {
        HostApp app = LiquidGlassModule.app();
        if ((app == HostApp.QQ || app == HostApp.PDD
                || (app != null && app.isNewProbeApp()))
                && attempt >= MAX_ATTEMPTS) {
            return QQ_SLOW_RETRY_DELAY_MS;
        }
        return RETRY_DELAY_MS;
    }

    private static void endInstallChain(View decor) {
        synchronized (sInstallChains) {
            sInstallChains.remove(decor);
        }
    }

    private static void tryInstall(Activity activity, View decor, int attempt) {
        try {
            if (activity.isFinishing() || activity.isDestroyed()) {
                endInstallChain(decor);
                return;
            }
            // Only skip if the pill is live in *this* window. WeChat's process
            // outlives a swipe-away from recents, so these statics still point at
            // the destroyed Activity's host — treating that as "already installed"
            // left the relaunched LauncherUI with its stock bar.
            LiquidGlassHostLayout live = sHostRef.get();
            if (live != null && live.isAttachedToWindow()
                    && live.getRootView() == decor.getRootView()) {
                // Nothing to install, but coming back from a chat or any other
                // screen rebuilds the window state: the navigation inset is
                // applied again and the dead strip at the bottom re-opens.
                // A tuning change also lands here: GlassConfig.load() already
                // ran on this resume, so re-apply the new offset/height in
                // place instead of waiting for a reinstall.
                if (configChanged()) {
                    reapplyTunedConfig();
                }
                // v0.0.16: background re-enter repair. Coming back
                // from recents, PDD repaints its bar (own colours /
                // alpha / backgrounds) and the pill read as textless
                // until some later pass happened to fix it. Re-run
                // the cosmetic maintenance now and once more after
                // the resume layout settles.
                ViewGroup liveRow = sTabRowRef.get();
                View liveTabView = sTabViewRef.get();
                if (liveRow != null && liveTabView != null) {
                    TabBarBridge.hideConfiguredTabs(liveRow);
                    stripSolidBackgrounds(liveTabView);
                    applyUnselectedTabColours(liveRow);
                    centerPddTabContent(liveRow);
                    live.postDelayed(() -> {
                        ViewGroup row2 = sTabRowRef.get();
                        if (row2 != null && row2.isAttachedToWindow()) {
                            TabBarBridge.hideConfiguredTabs(row2);
                            applyUnselectedTabColours(row2);
                            centerPddTabContent(row2);
                        }
                    }, 350L);
                }
                reassertBottom(activity);
                endInstallChain(decor);
                return;
            }
            if (live != null) {
                resetState();
            }
            ViewGroup tabView = TabBarBridge.locateTabView(decor);
            if (tabView == null) {
                HostApp appNow = LiquidGlassModule.app();
                if (appNow != null && appNow.isDiscoveryApp()) {
                    // v0.0.26 multi-segment discovery logging:
                    // resume, ~1s, ~3s, ~10s and chain end each
                    // land one diagnostic line with the rejection
                    // summary, and the bottom dump is sent at
                    // ~3s (not only after ~10s) plus once more
                    // at chain end. Safe degrade throughout: no
                    // row, no install, stock bar untouched.
                    boolean milestone = attempt == 0 || attempt == 4
                            || attempt == 12
                            || attempt == MAX_ATTEMPTS
                            || attempt >= maxAttempts();
                    if (milestone) {
                        DiagLog.report(
                                attempt >= maxAttempts()
                                        ? "WARN" : "INFO",
                                appNow.keyPrefix
                                        + " discovery attempt="
                                        + attempt + "/"
                                        + maxAttempts()
                                        + " result=not-found reason="
                                        + TabBarBridge
                                                .lastDiscoveryReason()
                                        + " root=" + decor.getWidth()
                                        + "x" + decor.getHeight()
                                        + " activity=" + activity
                                                .getClass()
                                                .getSimpleName()
                                        + " master="
                                        + GlassConfig.masterEnabled
                                        + " enabled="
                                        + GlassConfig.enabled);
                    }
                    if ((attempt == 12
                                    || attempt >= maxAttempts())
                            && sBottomDumpCount < 2) {
                        sBottomDumpCount++;
                        TabBarBridge.dumpBottomRegion(decor, appNow);
                    }
                }
                if (attempt < maxAttempts()) {
                    decor.postDelayed(
                            () -> tryInstall(activity, decor, attempt + 1),
                            retryDelayMs(attempt));
                } else {
                    LiquidGlassModule.log(android.util.Log.WARN,
                            "tab bar not found after " + maxAttempts()
                                    + " attempts, giving up; tree="
                                    + TabBarBridge.describeTree(decor));
                    DiagLog.report("WARN", "tab bar not found after "
                            + maxAttempts() + " attempts in "
                            + activity.getClass().getSimpleName());
                    endInstallChain(decor);
                }
                return;
            }
            if (LiquidGlassModule.app() == HostApp.PDD
                    && TabBarBridge.hasForeignPddHost(decor, tabView)) {
                // Double-module guard (probe pollution segment): the
                // standalone lengroo PDD module already owns this bar.
                // Abandon rather than fight it; restore any alpha the
                // hide-stock pre-draw took and end the chain.
                tabView.setAlpha(1f);
                LiquidGlassModule.log(android.util.Log.WARN,
                        "foreign io.github.lengroo.pddlg host present;"
                                + " abandoning install (double module)");
                DiagLog.report("WARN", "pdd double-module detected"
                        + " (io.github.lengroo.pddlg); pill not installed");
                endInstallChain(decor);
                return;
            }
            // PDD builds its bar asynchronously: the PddTabView is in the
            // tree a beat before its five tabs are. Installing against the
            // still-empty bar bound the droplet and the drag controller to a
            // null row (the field tests' drag=false, healed later by the
            // structure refresh), so an empty row is a retry, not an install.
            ViewGroup earlyRow = TabBarBridge.findTabRow(tabView);
            if (earlyRow == null || TabBarBridge.tabCount(earlyRow) == 0) {
                if (attempt < maxAttempts()) {
                    decor.postDelayed(
                            () -> tryInstall(activity, decor, attempt + 1),
                            retryDelayMs(attempt));
                } else {
                    LiquidGlassModule.log(android.util.Log.WARN,
                            "tab bar present but its row never populated, giving up");
                    DiagLog.report("WARN",
                            "tab bar row never populated, giving up");
                    endInstallChain(decor);
                }
                return;
            }
            // Cold start (v0.1.3): Taobao's Welcome splash lays the bar
            // out before its icons/labels settle, and installing against
            // that transient geometry rendered the tab icons near the
            // pill's bottom for ~2s until a later pass healed it. The
            // stock bar is alpha-hidden until install, so waiting for
            // the geometry to repeat across two polls costs nothing
            // visible (the splash covers this window anyway). Cap the
            // wait so a bar that never stabilises still installs.
            // v0.0.30 Meituan: skip the geometry-stability gate.
            // Field diag (02:14) shows the chain anchored the bar
            // then never installed and never logged a failure —
            // the gate/retry loop is the only silent stretch left
            // (cells carry GONE duplicate inner cells and live
            // badges, so the fingerprint may never repeat). The
            // four-label anchor is exact; install directly.
            boolean meituanDirect = LiquidGlassModule.app()
                    == HostApp.MEITUAN;
            int geomSig = meituanDirect ? 1
                    : tabGeometrySignature(tabView, earlyRow);
            if (!meituanDirect
                    && (geomSig == 0 || geomSig != sGeomStableSig)) {
                sGeomStableSig = geomSig;
                sGeomStableCount = geomSig == 0 ? 0 : 1;
                if (attempt < 16) {
                    decor.postDelayed(
                            () -> tryInstall(activity, decor, attempt + 1),
                            RETRY_DELAY_MS);
                    return;
                }
            } else if (!meituanDirect
                    && ++sGeomStableCount < 2 && attempt < 16) {
                decor.postDelayed(
                        () -> tryInstall(activity, decor, attempt + 1),
                        RETRY_DELAY_MS);
                return;
            }
            LiquidGlassModule.log(android.util.Log.INFO,
                    "install geometry settled attempt=" + attempt
                            + " tabView=" + tabView.getWidth() + "x"
                            + tabView.getHeight() + " row="
                            + earlyRow.getWidth() + "x" + earlyRow.getHeight());
            install(tabView);
            boolean installed = tabView.getParent()
                    instanceof LiquidGlassHostLayout;
            if (!installed && attempt < maxAttempts()) {
                // v0.0.30: milestone bail reasons for the new
                // hosts — a silent 70s retry loop (Meituan field
                // diag: anchored, then nothing) must never again
                // hide where install stopped.
                HostApp bailApp = LiquidGlassModule.app();
                if (bailApp != null && bailApp.isNewProbeApp()
                        && (attempt == 0 || attempt == 4
                                || attempt == 12
                                || attempt == MAX_ATTEMPTS)) {
                    DiagLog.report("WARN", bailApp.keyPrefix
                            + " install bail attempt=" + attempt
                            + " reason=" + sLastInstallFailReason
                            + " parent=" + (tabView.getParent()
                                    == null ? "null"
                                    : tabView.getParent().getClass()
                                            .getSimpleName()));
                }
                // install() can bail silently on a transient tree
                // (no parent / no backdrop yet); that used to end the
                // chain with no pill and no retry until next resume.
                decor.postDelayed(
                        () -> tryInstall(activity, decor, attempt + 1),
                        retryDelayMs(attempt));
                return;
            }
            if (installed && LiquidGlassModule.app() == HostApp.QQ) {
                DiagLog.report("INFO", "QQ pill installed attempt="
                        + attempt);
            }
            HostApp installedApp = LiquidGlassModule.app();
            if (installed && installedApp != null
                    && installedApp.isNewProbeApp()) {
                DiagLog.report("INFO", installedApp.keyPrefix
                        + " pill installed attempt=" + attempt
                        + " bar=" + tabView.getClass()
                                .getSimpleName()
                        + " " + tabView.getWidth() + "x"
                        + tabView.getHeight());
            }
            if (!installed) {
                DiagLog.report("WARN", "install did not take over"
                        + " after " + attempt + " attempts reason="
                        + sLastInstallFailReason
                        + " tabView=" + tabView.getClass().getSimpleName()
                        + " " + tabView.getWidth() + "x"
                        + tabView.getHeight()
                        + " parent=" + (tabView.getParent() == null
                                ? "null"
                                : tabView.getParent().getClass()
                                        .getSimpleName()));
            }
            endInstallChain(decor);
        } catch (Throwable t) {
            endInstallChain(decor);
            LiquidGlassModule.logErr("install failed", t);
            DiagLog.report("ERROR", "install failed: " + t);
        }
    }

    /**
     * Fingerprint of the laid-out tab geometry, or 0 while it is not yet
     * usable (zero sizes, icons outside their tab). Two identical
     * fingerprints 250ms apart mean the bar has settled.
     */
    private static int tabGeometrySignature(ViewGroup tabView,
                                            ViewGroup tabRow) {
        try {
            if (tabView.getWidth() <= 0 || tabView.getHeight() <= 0
                    || tabRow.getWidth() <= 0 || tabRow.getHeight() <= 0) {
                return 0;
            }
            // Parent size and the bar's top count too (v0.0.10): the
            // first screen could pass the old gate while the window /
            // parent was still growing, so hug and anchor math ran
            // against a transient frame and only a tab switch (which
            // forces a structure refresh) healed the pill.
            View parent = tabView.getParent() instanceof View
                    ? (View) tabView.getParent() : null;
            if (parent == null || parent.getWidth() <= 0
                    || parent.getHeight() <= 0) {
                return 0;
            }
            int sig = tabView.getHeight() * 131 + tabRow.getHeight();
            sig = sig * 131 + parent.getWidth();
            sig = sig * 131 + parent.getHeight();
            sig = sig * 131 + tabView.getTop();
            int visible = 0;
            for (int i = 0; i < tabRow.getChildCount(); i++) {
                View tab = tabRow.getChildAt(i);
                if (tab.getVisibility() != View.VISIBLE) {
                    continue;
                }
                if (tab.getWidth() <= 0 || tab.getHeight() <= 0) {
                    return 0;
                }
                int[] b = {Integer.MAX_VALUE, 0};
                tabContentBounds(tab, tab.getHeight(), 0, b);
                if (b[0] >= b[1] || b[0] < -4
                        || b[1] > tab.getHeight() + 4) {
                    return 0;
                }
                visible++;
                sig = sig * 131 + tab.getWidth();
                sig = sig * 131 + tab.getHeight();
                sig = sig * 131 + b[0];
                sig = sig * 131 + b[1];
            }
            // QQ has exactly three cells and PDD three visible when
            // 视频/领券 are hidden; Taobao's frozen path keeps its
            // historical four-visible gate.
            HostApp appNow = LiquidGlassModule.app();
            int minVisible = appNow == HostApp.TAOBAO ? 4
                    : appNow != null && appNow.isNewProbeApp() ? 2 : 3;
            return visible >= minVisible ? sig : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * A copy of {@code src} in its own LayoutParams class, so parent-specific
     * anchoring survives the copy.
     *
     * <p>The exact-class copy constructor comes first, and it is the one that
     * matters: {@code RelativeLayout.LayoutParams} only carries its anchoring
     * rules through its own {@code (LayoutParams)} constructor, while the
     * {@code (MarginLayoutParams)} constructor — what 1.0.1 fell back to —
     * copies the margins and silently drops every rule, which is why the pill
     * stayed in the top-left corner on the second field test. Rules and
     * margins are then transferred explicitly as well, so the copy anchors
     * exactly where the original did however it was constructed.
     */
    private static ViewGroup.LayoutParams copyLayoutParams(
            ViewGroup.LayoutParams src) {
        ViewGroup.LayoutParams copy = null;
        try {
            copy = src.getClass()
                    .getConstructor(src.getClass())
                    .newInstance(src);
        } catch (Throwable ignored) {
        }
        if (copy == null) {
            try {
                copy = src.getClass()
                        .getConstructor(ViewGroup.MarginLayoutParams.class)
                        .newInstance(src);
            } catch (Throwable ignored) {
            }
        }
        if (copy == null) {
            try {
                copy = src.getClass()
                        .getConstructor(ViewGroup.LayoutParams.class)
                        .newInstance(src);
            } catch (Throwable ignored) {
            }
        }
        if (copy == null) {
            return null;
        }
        if (src instanceof android.widget.RelativeLayout.LayoutParams
                && copy instanceof android.widget.RelativeLayout.LayoutParams) {
            int[] rules = ((android.widget.RelativeLayout.LayoutParams) src)
                    .getRules();
            android.widget.RelativeLayout.LayoutParams rl =
                    (android.widget.RelativeLayout.LayoutParams) copy;
            for (int verb = 0; verb < rules.length; verb++) {
                rl.addRule(verb, rules[verb]);
            }
        }
        if (src instanceof ViewGroup.MarginLayoutParams
                && copy instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams s = (ViewGroup.MarginLayoutParams) src;
            ((ViewGroup.MarginLayoutParams) copy).setMargins(
                    s.leftMargin, s.topMargin, s.rightMargin, s.bottomMargin);
        }
        return copy;
    }

    /** Drops references to a previous Activity's views so a relaunch reinstalls. */
    private static void resetState() {
        sHostRef = new WeakReference<>(null);
        sOriginalParentRef = new WeakReference<>(null);
        sOriginalIndex = -1;
        sOriginalTabLp = null;
        sOriginalTabPadding = null;
        sTabViewRef = new WeakReference<>(null);
        sGlassRef = new WeakReference<>(null);
        sDropletRef = new WeakReference<>(null);
        sTabRowRef = new WeakReference<>(null);
        sPagerRef = new WeakReference<>(null);
        sDrag = null;
        sTabStructureSignature = 0;
        sTabStructureRefreshPosted = false;
        sTabRowEmptySinceMs = 0L;
        sBarHeight = 0;
        sBaseBarHeight = 0;
        sBarHeightCap = 0;
        sQqHeightSamples.clear();
        sAppliedBarOffsetDp = -1;
        sAppliedPillExtraHeightDp = -1;
        sAppliedPillSideInsetDp = -1;
        sAppliedTabMinWidthDp = -1;
        sBlurLayerRef = new WeakReference<>(null);
        sHairlineRef = new WeakReference<>(null);
        sNavBgRef = new WeakReference<>(null);
        sBlurRelit = false;
        sPinnedBottomMarginSet = false;
        sPinnedHostWidth = 0;
        sPinnedTabWidth = 0;
        sPinnedParentH = 0;
        sPinnedParentW = 0;
        sParentHChangedSinceMs = 0L;
        sAnchorCompY = 0f;
        sDiagParentH = -1;
        sDiagHostTop = -1;
        sDiagPadB = -1;
        restoreCartSurface();
        sCartLogKey = "";
        sBottomDumpCount = 0;
        sTaobaoTabWidth = 0;
        sInstallMs = 0L;
        sGeomStableSig = 0;
        sGeomStableCount = 0;
        sCalibGen++;
        sCalibCount = 0;
        sCalibCorrections = 0;
        sCalibStable = 0;
        sCalibLastGeom = "";
        sLastIndex = -1;
        sDropletBaseY = 0f;
        sDropletGeometryKey = 0;
        sDropletLogged = false;
        sPaddedScrollers.clear();
        sScrollerPad = 0;
        sPageBarDisagreeSinceMs = 0L;
        LiquidGlassModule.log(android.util.Log.INFO,
                "stale host from a previous Activity dropped, reinstalling");
    }

    /**
     * The pager the glass is currently refracting, or null before the first
     * install. Re-read on every use rather than captured: {@link #resetState}
     * drops it when an Activity is recreated and the next install publishes a
     * fresh instance, so a cached reference would go stale for the rest of the
     * process.
     */
    static ViewGroup currentPager() {
        return sPagerRef.get();
    }

    /** The Activity the pill is installed in, or null if none is live. */
    static Activity currentActivity() {
        return sActivityRef.get();
    }

    /**
     * v0.0.18 rollback: Taobao/QQ return to the early geometry path
     * (Taobao v0.1.5/v0.0.1 three-tab pill 1144x196; QQ v0.0.7-0.0.10
     * barH=169 in the field log). The later content-height formula,
     * hard cap, cap-raise-for-labels, median sampling and calibration
     * height re-measure chased a layout they had themselves inflated
     * (QQ labelBottom=281 under a 244 cap; Taobao barH 196 -> 280,
     * icons/labels cropped). For these two hosts the stock bar height
     * stands, host/tab heights are not pinned, and calibration never
     * rewrites height. PDD/WeChat keep the current path.
     */
    private static boolean legacyGeometry() {
        // v0.0.20: Taobao only. Its geometry is frozen at the v0.0.18
        // baseline; QQ/PDD moved to the probe-anchored path below and
        // WeChat keeps its (vertically frozen) content formula.
        return LiquidGlassModule.app() == HostApp.TAOBAO;
    }

    /**
     * Probe-anchored geometry (v0.0.20): QQ's pill inner height is the
     * original TabLayout$e strip height (cached across its three
     * pages), PDD's is the original cell height — never the full
     * 284px bar, never a content-span formula, and no extra-height
     * padding is layered on top (QQ's label bottom is anchored inside
     * the strip; padding would push it out of the pill). Heights are
     * pinned exactly so no child measure can inflate the pill.
     */
    private static boolean probeGeometry() {
        HostApp app = LiquidGlassModule.app();
        // v0.0.25 Meituan/NetEase/Cainiao join the probe path:
        // pill inner height is the original cell height, pinned
        // exactly, extra-height slider delta on top.
        return app == HostApp.QQ || app == HostApp.PDD
                || (app != null && app.isNewProbeApp());
    }

    /**
     * Hosts that size their frame to the navigation bar and
     * manage their own insets (Taobao/PDD, and the v0.0.25
     * three by the same conservative default): the window is
     * left alone — no edge-to-edge growth, no nav-bar forcing —
     * and the pill anchors to the frame's own bottom.
     */
    private static boolean ownWindowInsets() {
        HostApp app = LiquidGlassModule.app();
        return app == HostApp.TAOBAO || app == HostApp.PDD
                || (app != null && app.isNewProbeApp());
    }

    /**
     * v0.0.22 tuned pill height: baseline + (extraHeightDp - 12dp)
     * delta, floored at baseline - 4dp (QQ's label bottom sits
     * 19px above the 169px strip bottom; a full -12dp shrink would
     * crop labels) and capped at baseline + 28dp (slider max).
     * Taobao (legacy/frozen) never calls this.
     */
    private static int tunedBarHeight(int base, float density) {
        if (base <= 0) {
            return base;
        }
        int delta = Math.round(density
                * (GlassConfig.pillExtraHeightDp - 12));
        int floor = base - Math.round(density * 4f);
        int cap = base + Math.round(density * 28f);
        return Math.max(floor, Math.min(cap, base + delta));
    }

    /** Symmetric vertical padding carrying a positive height delta. */
    private static int tunedExtraPadPx(float density) {
        if (sBaseBarHeight <= 0 || sBarHeight <= sBaseBarHeight) {
            return 0;
        }
        return (sBarHeight - sBaseBarHeight) / 2;
    }

    private static void install(ViewGroup tabView) {
        if (!TabBarBridge.isProbeBar(tabView)) {
            // Hook-door defence: only the probed structure is ever
            // reparented (QQ TabLayout$e 3 cells, PDD 5 anchored
            // cells, WeChat 4-cell row).
            sLastInstallFailReason = "probe-anchor-mismatch:"
                    + tabView.getClass().getSimpleName();
            LiquidGlassModule.log(android.util.Log.WARN,
                    "install refused, probe anchor mismatch: "
                            + tabView.getClass().getName());
            return;
        }
        ViewGroup parent = tabView.getParent() instanceof ViewGroup
                ? (ViewGroup) tabView.getParent() : null;
        if (parent == null) {
            sLastInstallFailReason = "no-parent";
            return;
        }
        if (parent instanceof LiquidGlassHostLayout) {
            sLastInstallFailReason = "already-installed";
            return; // already installed
        }

        ViewGroup foundBackdrop = findBackdrop(parent, tabView);
        if (foundBackdrop == null
                && LiquidGlassModule.app() == HostApp.MEITUAN) {
            // v0.0.30: never let a missing backdrop sibling kill
            // Meituan install silently; fall back to the largest
            // visible content group in the decor that does not
            // contain the bar.
            foundBackdrop = largestContentGroup(tabView.getRootView(),
                    tabView, 0, new int[]{30000});
            if (foundBackdrop != null) {
                DiagLog.report("INFO", "meituan backdrop fallback "
                        + foundBackdrop.getClass().getSimpleName()
                        + " " + foundBackdrop.getWidth() + "x"
                        + foundBackdrop.getHeight());
            }
        }
        final ViewGroup backdrop = foundBackdrop;
        if (backdrop == null) {
            sLastInstallFailReason = "no-backdrop parent="
                    + parent.getClass().getSimpleName()
                    + " children=" + parent.getChildCount()
                    + " parentSize=" + parent.getWidth() + "x"
                    + parent.getHeight();
            LiquidGlassModule.log(android.util.Log.WARN,
                    "no backdrop sibling found, glass would refract nothing");
            return;
        }

        int index = parent.indexOfChild(tabView);
        if (index < 0) {
            sLastInstallFailReason = "bar-not-in-parent";
            return;
        }
        ViewGroup.LayoutParams originalLp = tabView.getLayoutParams();

        Context ctx = tabView.getContext();
        float density = ctx.getResources().getDisplayMetrics().density;
        int bottomOffset = Math.round(density * GlassConfig.barOffsetDp);

        int navigationInset = rememberNavigationInset(parent);

        LiquidGlassHostLayout host = new LiquidGlassHostLayout(ctx, backdrop, tabView);

        int navReserve = tabView.getPaddingBottom();
        // Read before the drop lands: the bar is still laid out at its old
        // height here, and the reserve is exactly what the pill must not keep.
        ViewGroup tabRow = TabBarBridge.findTabRow(tabView);
        // User request: no 视频/购物车 entries. Hide before any
        // height/width math so the pill and droplet are built for the
        // three visible tabs.
        TabBarBridge.hideConfiguredTabs(tabRow);
        // PDD's row *is* the bar, so the generic height math — which counts
        // the row's offset inside the bar as a top gap — reads the bar's
        // offset inside its parent (2559px) as that gap and always falls back
        // to the full 193px. The field screenshots show the result: a 47px
        // dead band across the top of the pill while the 146px tabs sit at
        // the bottom, and the droplet riding low inside it. PDD gets its own
        // height, measured off the tab content alone.
        int stockBarHeight = tabView.getHeight() - navReserve;
        // v0.0.20 probe heights: QQ = cached original strip height
        // (row height at first anchored sighting), PDD = original cell
        // height (172px on the probe device — the 284px bar is
        // 56 top + 172 cell + 56 bottom padding and the 142px content
        // span are both wrong as pill heights). Taobao = frozen stock
        // height. WeChat = its frozen content formula.
        int probeHeight = 0;
        if (LiquidGlassModule.app() == HostApp.QQ) {
            probeHeight = TabBarBridge.qqCachedBarHeight();
            if (probeHeight <= 0 && tabRow != null) {
                probeHeight = tabRow.getHeight();
            }
        } else if (LiquidGlassModule.app() == HostApp.NETEASE
                && tabRow != null) {
            // v0.0.26 field geometry: the tab layout is 189px
            // tall and its cells are 350px, extending above it.
            // The pill takes the tab layout's height, never the
            // cell height — a 350px pill would swallow the mini
            // player sitting directly above the bar.
            probeHeight = stockBarHeight;
        } else if ((LiquidGlassModule.app() == HostApp.PDD
                || (LiquidGlassModule.app() != null
                        && LiquidGlassModule.app().isNewProbeApp()))
                && tabRow != null) {
            // PDD cell height; Meituan/Cainiao likewise (Meituan
            // cells are 168px inside the 224px bar — the 56px
            // top offset is docked chrome, not pill height).
            for (int i = 0; i < tabRow.getChildCount(); i++) {
                View cell = tabRow.getChildAt(i);
                if (cell.getVisibility() == View.VISIBLE) {
                    probeHeight = Math.max(probeHeight, cell.getHeight());
                }
            }
            if (LiquidGlassModule.app() == HostApp.CAINIAO) {
                // v0.0.28: Cainiao cells are 210px including the
                // 56px navigation reserve at their bottom — that
                // reserve read as a blank band inside/under the
                // pill (field screenshot). Pill height is the
                // cell height minus the reserve (stock bar height
                // caps it the same way), never the full 210.
                int cainiaoH = probeHeight - Math.max(0, navReserve);
                if (stockBarHeight > 0) {
                    cainiaoH = Math.min(cainiaoH, stockBarHeight);
                }
                if (cainiaoH > 0) {
                    probeHeight = cainiaoH;
                }
            }
        }
        int barHeight = probeGeometry() && probeHeight > 0
                ? probeHeight
                : legacyGeometry() && stockBarHeight > 0
                        ? stockBarHeight
                        : contentBarHeight(tabRow, tabView,
                                stockBarHeight, density);
        if (probeGeometry()) {
            LiquidGlassModule.log(android.util.Log.INFO,
                    "probe bar height=" + barHeight
                            + " stock=" + stockBarHeight
                            + " navReserve=" + navReserve);
        }
        // v0.0.15 hard cap, decoupled from the install-time height:
        // v0.0.14 capped at the install height itself, which for QQ
        // was already shrunk below the label row, so the labels sat
        // outside the pill and calibration could never grow back.
        // The cap is now the stock bar height + 24dp — an absolute
        // ceiling that still makes the v0.0.11 compounding explosion
        // impossible, while leaving room for the full icon+label
        // content height. PDD/Taobao keep cap == their formula
        // height (extra height already included).
        // v0.0.22: extra-height slider delta on top of the probe /
        // content baseline (default 12dp = zero delta, field-perfect
        // heights unchanged). Cap is the tuned height exactly, so
        // calibration/watcher assertions enforce the user's height
        // instead of swallowing it. Taobao frozen: untouched.
        int baseBarHeight = barHeight;
        if (!legacyGeometry()) {
            barHeight = tunedBarHeight(baseBarHeight, density);
        }
        int barHeightCap = legacyGeometry() || probeGeometry()
                ? barHeight
                : Math.max(barHeight,
                        stockBarHeight + Math.round(density * 24f));
        // v0.0.17 (QQ field log): cap=244 while labelBottom=281, so
        // targetH could never both respect the cap and contain the
        // labels. The label floor wins: raise the cap to
        // labelBottom+rim and record it, instead of leaving the
        // labels outside the pill.
        if (!legacyGeometry() && !probeGeometry()
                && LiquidGlassModule.app() == HostApp.QQ && sLabelBottom > 0) {
            int labelFloor = sLabelBottom + Math.round(density * 4f);
            if (labelFloor > barHeightCap) {
                DiagLog.report("INFO", "QQ cap raised for labels: cap "
                        + barHeightCap + " -> " + labelFloor
                        + " labelBottom=" + sLabelBottom);
                barHeightCap = labelFloor;
            }
            if (barHeight < labelFloor) {
                barHeight = labelFloor;
            }
        }

        // KernelSU's floating bar is width(IntrinsicSize.Min) — it hugs its tabs
        // and floats centred, rather than stretching edge to edge. The width has
        // to be resolved up front and pinned: leaving the host WRAP_CONTENT makes
        // the MATCH_PARENT glass layer measure to zero and vanish.
        // The shadow is drawn inside the host's own padding — setElevation never
        // renders anything in this view tree — so the host is inflated by that
        // much and pulled back down by the same amount.
        host.setupShadow(density, isNight(ctx));
        int shadowPad = host.shadowPad();

        TabGeometrySnapshot geometry = new TabGeometrySnapshot(tabView, tabRow);
        // The host takes the bar's place, so it must take the bar's layout
        // contract too. WeChat/QQ parents are FrameLayouts and the pill is
        // gravity-anchored there. PDD's MainFrameContainerView is a
        // RelativeLayout whose bar carries ALIGN_PARENT_BOTTOM in its own
        // params — handing it FrameLayout params drops the rule, and the
        // first PDD build put the pill in the top-left corner of the screen.
        // For a non-FrameLayout parent the host therefore inherits a copy of
        // the bar's own params, anchoring rules included.
        ViewGroup.MarginLayoutParams hostLp;
        if (parent instanceof FrameLayout || originalLp == null) {
            hostLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
        } else {
            ViewGroup.LayoutParams copy = copyLayoutParams(originalLp);
            if (copy instanceof ViewGroup.MarginLayoutParams) {
                hostLp = (ViewGroup.MarginLayoutParams) copy;
                hostLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                hostLp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            } else {
                hostLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
            }
        }
        // The navigation inset only counts once the window reaches under it —
        // either because extendUnderNavBar grew it or because the app already
        // draws edge to edge. Short of that the pill's parent stops above the
        // gesture bar, and adding it again floats the pill far too high. Left
        // out here and applied below, once that is known.
        // Anchored on the parent, not the bar: the bar is about to be detached,
        // and a detached view reports no insets at all. Reading from it later
        // would silently drop the correction and let the bar sink onto the
        // gesture pill.
        HostApp appForLp = LiquidGlassModule.app();
        if (appForLp != null && appForLp.isNewProbeApp()
                && hostLp instanceof android.widget.LinearLayout
                        .LayoutParams) {
            android.widget.LinearLayout.LayoutParams llp =
                    (android.widget.LinearLayout.LayoutParams) hostLp;
            llp.weight = 0f;
            llp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        }
        hostLp.bottomMargin = bottomOffset - shadowPad;
        // v0.0.14: pin the host height exactly (bar + shadow padding)
        // instead of WRAP_CONTENT, so no child measure — QQ's tab
        // columns measure unbounded heights — can inflate the pill.
        if (barHeight > 0 && !legacyGeometry()) {
            hostLp.height = barHeight + shadowPad * 2;
        }
        LiquidGlassModule.log(android.util.Log.INFO,
                "host lp=" + hostLp.getClass().getSimpleName()
                        + (hostLp instanceof android.widget.RelativeLayout.LayoutParams
                                ? " rules=" + java.util.Arrays.toString(
                                        ((android.widget.RelativeLayout.LayoutParams) hostLp)
                                                .getRules())
                                : "")
                        + " bottomMargin=" + hostLp.bottomMargin);
        FrameLayout.LayoutParams tabLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                barHeight > 0 && !legacyGeometry()
                        ? barHeight : ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.TOP | android.view.Gravity.FILL_HORIZONTAL);

        // Remember where the stock bar came from, so a failed install
        // can hand it back to exactly this spot.
        sOriginalParentRef = new WeakReference<>(parent);
        sOriginalIndex = index;
        sOriginalTabLp = originalLp;
        sOriginalTabPadding = new int[]{tabView.getPaddingLeft(),
                tabView.getPaddingTop(), tabView.getPaddingRight(),
                tabView.getPaddingBottom()};

        // The native bar must never be left detached. All potentially failing
        // setup above runs while it still belongs to the app; this small
        // structural transaction either installs both levels or puts the bar
        // straight back at its original index.
        // v0.0.33: capture the decor BEFORE detaching the bar.
        // After parent.removeView(tabView), tabView.getRootView()
        // returns tabView itself, so the v0.0.30/32 decor-overlay
        // branch (and Cainiao's wrapper fold inside it) could
        // never run — field log parent=1440x210 proved the host
        // stayed in the wrapper and the blue strip stayed. Only
        // Cainiao moves to the decor now; Meituan already floats
        // correctly from its wrapper and stays frozen there.
        View preDetachRoot = tabView.getRootView();
        try {
            parent.removeView(tabView);
            if (LiquidGlassModule.app() == HostApp.CAINIAO
                    && preDetachRoot instanceof FrameLayout) {
                // v0.0.30: Meituan host goes to the decor
                // (FrameLayout overlay, bottom-centred) instead
                // of the bar's own parent. The bar's parent type
                // is unprobed; a vertical LinearLayout / custom
                // container there can push a fixed-height host
                // off-screen or re-layout it away, which reads
                // as "not effective" with a clean anchor log.
                // Original parent/index/params are remembered
                // above, so uninstall hands the bar back exactly.
                FrameLayout decor = (FrameLayout) preDetachRoot;
                FrameLayout.LayoutParams dlp =
                        new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                hostLp.height,
                                android.view.Gravity.BOTTOM
                                        | android.view.Gravity
                                                .CENTER_HORIZONTAL);
                dlp.bottomMargin = hostLp.bottomMargin
                        + (LiquidGlassModule.app() == HostApp.CAINIAO
                                ? Math.max(0, navigationInset) : 0);
                decor.addView(host, dlp);
                DiagLog.report("INFO", LiquidGlassModule.app().keyPrefix
                        + " host placed in decor overlay parent="
                        + parent.getClass().getSimpleName());
                if (LiquidGlassModule.app() == HostApp.CAINIAO) {
                    // v0.0.32: the blue band survived three rounds
                    // of background clearing — it is the vacated
                    // wrapper strip itself (brand-blue root/window
                    // showing through where no content renders),
                    // not a clearable drawable. Fold the wrapper
                    // away entirely: host lives in the decor now,
                    // content above expands into the strip, and
                    // uninstall restores the wrapper visibility.
                    if (sCainiaoCollapsedParent == null) {
                        sCainiaoCollapsedParent =
                                new WeakReference<>(parent);
                        sCainiaoCollapsedVisibility =
                                parent.getVisibility();
                    }
                    parent.setVisibility(View.GONE);
                    // v0.0.34: fold EVERY strip-shaped ancestor
                    // above the wrapper too. v0.0.33 folded only
                    // the NavigationView; its parent
                    // (navigation_bar_layout, 1440x211) stayed
                    // visible with the brand-blue background and
                    // reserved height — the surviving blue
                    // block. The single-child/only-strip test
                    // rejected it (divider/kin siblings). Now:
                    // walk up while the ancestor is full-width,
                    // strip-height (<=280px) and bottom-anchored,
                    // and holds no visible leaf content outside
                    // the already-folded subtree. Restore all
                    // on uninstall.
                    {
                        android.view.ViewParent gp =
                                parent.getParent();
                        for (int lvl = 0; lvl < 4
                                && gp instanceof ViewGroup; lvl++) {
                            ViewGroup g = (ViewGroup) gp;
                            if (g.getId() == android.R.id.content
                                    || g.getHeight() > 280
                                    || g.getHeight() <= 0) {
                                break;
                            }
                            boolean leafOutside = false;
                            for (int i = 0;
                                    i < g.getChildCount(); i++) {
                                View c = g.getChildAt(i);
                                if (c.getVisibility() == View.VISIBLE
                                        && hasVisibleLeafContent(
                                                c, 0)) {
                                    leafOutside = true;
                                    break;
                                }
                            }
                            if (leafOutside) {
                                break;
                            }
                            if (sCainiaoCollapsedGrand == null) {
                                sCainiaoCollapsedGrand =
                                        new WeakReference<>(g);
                                sCainiaoCollapsedGrandVisibility =
                                        g.getVisibility();
                            } else if (sCainiaoCollapsedGrand.get()
                                    != g) {
                                sCainiaoFoldedExtra.add(
                                        new Object[]{g,
                                                g.getVisibility()});
                            }
                            g.setVisibility(View.GONE);
                            DiagLog.report("INFO",
                                    "cainiao strip ancestor folded "
                                            + g.getClass()
                                                    .getSimpleName()
                                            + " id=" + idEntryName(g)
                                            + " " + g.getWidth()
                                            + "x" + g.getHeight());
                            gp = g.getParent();
                        }
                    }
                    DiagLog.report("INFO", "cainiao wrapper folded "
                            + parent.getClass().getSimpleName()
                            + " " + parent.getWidth() + "x"
                            + parent.getHeight());
                }
            } else {
                parent.addView(host, index, hostLp);
            }
            host.addView(tabView, tabLp);
        } catch (Throwable t) {
            restoreAfterFailedReparent(parent, tabView, host, index, originalLp);
            sLastInstallFailReason = "reparent-failed:" + t;
            LiquidGlassModule.logErr("could not reparent the stock tab bar", t);
            return;
        }

        try {
            dropNavReserve(tabView);
            if (probeGeometry()) {
                // No vertical padding inside the pill, ever: QQ's
                // strip is exactly the pill's inner height and its
                // label bottom is anchored within it; PDD's 56px top
                // offset + 56px bottom padding are docked-bar chrome,
                // not pill height. Zero both, plus any cell top/bottom
                // margins carrying the offset, so the cells sit at the
                // pill's own top with their original height.
                // v0.0.22: a positive extra-height delta is carried
                // as symmetric padding so the probed strip/cells
                // stay centred; zero delta keeps the v0.0.20 zero.
                int extraPad = Math.max(0,
                        (barHeight - baseBarHeight) / 2);
                // NetEase (v0.0.26) keeps its native padding and
                // cell margins: the bar is reparented at exactly
                // its stock height and its cells extend above
                // the layout by design, so the internal layout
                // that positions icon/label inside the 189px
                // band must not be rewritten.
                boolean keepNativeInsets = LiquidGlassModule.app()
                        == HostApp.NETEASE;
                if (!keepNativeInsets
                        && (tabView.getPaddingTop() != extraPad
                                || tabView.getPaddingBottom()
                                        != extraPad)) {
                    tabView.setPadding(tabView.getPaddingLeft(), extraPad,
                            tabView.getPaddingRight(), extraPad);
                }
                if (!keepNativeInsets && tabRow != null
                        && tabRow != tabView
                        && (tabRow.getPaddingTop() != 0
                                || tabRow.getPaddingBottom() != 0)) {
                    tabRow.setPadding(tabRow.getPaddingLeft(), 0,
                            tabRow.getPaddingRight(), 0);
                }
                if (LiquidGlassModule.app() == HostApp.QQ
                        && tabRow != null && tabRow != tabView) {
                    // The TabLayout$e row is the pill's inner strip:
                    // full pill width, exactly the cached strip height,
                    // no top/bottom margin carrying the docked offset.
                    ViewGroup.LayoutParams rlp = tabRow.getLayoutParams();
                    if (rlp != null) {
                        boolean changedLp = false;
                        if (rlp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                            rlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                            changedLp = true;
                        }
                        if (baseBarHeight > 0
                                && rlp.height != baseBarHeight) {
                            rlp.height = baseBarHeight;
                            changedLp = true;
                        }
                        if (rlp instanceof ViewGroup.MarginLayoutParams) {
                            ViewGroup.MarginLayoutParams mrlp =
                                    (ViewGroup.MarginLayoutParams) rlp;
                            if (mrlp.topMargin != 0
                                    || mrlp.bottomMargin != 0) {
                                mrlp.topMargin = 0;
                                mrlp.bottomMargin = 0;
                                changedLp = true;
                            }
                        }
                        if (changedLp) {
                            tabRow.setLayoutParams(rlp);
                        }
                    }
                }
                if ((LiquidGlassModule.app() == HostApp.PDD
                        || (LiquidGlassModule.app() != null
                                && LiquidGlassModule.app()
                                        .isNewProbeApp()
                                && LiquidGlassModule.app()
                                        != HostApp.NETEASE))
                        && tabRow != null) {
                    for (int i = 0; i < tabRow.getChildCount(); i++) {
                        View cell = tabRow.getChildAt(i);
                        ViewGroup.LayoutParams lp = cell.getLayoutParams();
                        if (lp instanceof ViewGroup.MarginLayoutParams) {
                            ViewGroup.MarginLayoutParams mlp =
                                    (ViewGroup.MarginLayoutParams) lp;
                            if (mlp.topMargin != 0 || mlp.bottomMargin != 0) {
                                mlp.topMargin = 0;
                                mlp.bottomMargin = 0;
                                cell.setLayoutParams(mlp);
                            }
                        }
                    }
                }
            }
            int barWidth = hugContentWidth(tabRow, density);
            if (barWidth > 0) {
                int desired = barWidth + shadowPad * 2;
                if (parent.getWidth() > 0) {
                    desired = Math.min(desired, parent.getWidth());
                }
                setHostWidthCentered(host, desired);
            }
        } catch (Throwable t) {
            try {
                geometry.restore(density);
            } catch (Throwable restoreError) {
                LiquidGlassModule.logErr("could not restore stock tab geometry",
                        restoreError);
            }
            restoreAfterFailedReparent(parent, tabView, host, index, originalLp);
            sLastInstallFailReason = "sizing-failed:" + t;
            LiquidGlassModule.logErr("could not size the floating tab bar", t);
            return;
        }

        // Safe to show again: the glass goes in below it in this same pass, so
        // the two appear together.
        tabView.setAlpha(1f);

        sHostRef = new WeakReference<>(host);
        sTabViewRef = new WeakReference<>(tabView);
        sTabRowRef = new WeakReference<>(tabRow);
        sTabStructureSignature = tabStructureSignature(tabRow);
        sTabStructureRefreshPosted = false;
        sPagerRef = new WeakReference<>(backdrop);
        sBarHeight = barHeight;
        sBaseBarHeight = baseBarHeight;
        sBarHeightCap = barHeightCap;
        sAppliedBarOffsetDp = GlassConfig.barOffsetDp;
        sAppliedPillExtraHeightDp = GlassConfig.pillExtraHeightDp;
        sAppliedPillSideInsetDp = GlassConfig.pillSideInsetDp;
        sAppliedTabMinWidthDp = GlassConfig.tabMinWidthDp;
        sLastIndex = -1;
        sInstallMs = SystemClock.uptimeMillis();

        TabBarBridge.tryHookPager(backdrop);

        // Cosmetic cleanup cannot invalidate the structural install. If an app
        // skin changes one of these details, keep the functional floating bar
        // and report the degraded effect rather than trying to tear it back out.
        try {
            hideOwnBlurLayers(parent, tabView);
            hideBlurInSubtree(tabView, 0);
            hideBarHairline(parent, tabView);
            HostApp appNow = LiquidGlassModule.app();
            if (appNow != null && appNow.isNewProbeApp()) {
                // Meituan's background strip + divider (and any
                // Cainiao/NetEase equivalents) sit beside the
                // bar; left lit they read as a docked strip
                // behind the floating pill.
                hideNewAppChrome(parent, host);
                // v0.0.29: Cainiao's wrapper ancestor white band.
                clearCainiaoBottomBand(host);
            }
            if (LiquidGlassModule.app() == HostApp.WECHAT) {
                // v0.0.18: stray line above the pill + half-clipped
                // tab icon. Clear hairline backgrounds down to the
                // tab columns and open clipping on host/bar/row so
                // no ancestor shears the icon.
                stripWeChatHairlines(tabView, 0);
                host.setClipChildren(false);
                host.setClipToPadding(false);
                if (tabView instanceof ViewGroup) {
                    ((ViewGroup) tabView).setClipChildren(false);
                    ((ViewGroup) tabView).setClipToPadding(false);
                }
                if (tabRow != null) {
                    tabRow.setClipChildren(false);
                    tabRow.setClipToPadding(false);
                }
            }
            stripSolidBackgrounds(tabView);
            disableTabWidgetStrips(tabView);
            TabBarBridge.tagTabIcons(tabRow);
            centerPddTabContent(tabRow);
        } catch (Throwable t) {
            LiquidGlassModule.logErr("could not remove all stock tab chrome", t);
        }

        boolean insetCounts = extendUnderNavBar(ctx);
        if (insetCounts) {
            hostLp.bottomMargin = bottomOffset - shadowPad + navigationInset;
            host.setLayoutParams(hostLp);
            // The first real insets dispatch can arrive either side of host
            // creation. Re-read the shared cache on the next UI turn so both
            // orders converge on the same bottom anchor.
            host.post(() -> syncHostBottomInset(host, sNavigationInset));
        }
        // Anchor is final from here: pin it so tab switches cannot move
        // the pill (see pinPillAnchor).
        sPinnedBottomMargin = hostLp.bottomMargin;
        sPinnedBottomMarginSet = true;
        sDiagParentH = -1;
        sDiagHostTop = -1;
        sDiagPadB = -1;

        // Open up clipping all the way to the content root: the droplet grows
        // past the pill while dragging, and any ancestor still clipping its
        // children would shear that overflow off.
        unclipAncestors(parent);
        attachRenderer(ctx, host, backdrop, density, tabRow);
        installSelectionWatcher(host);
        watchBottomInset(host, backdrop);
        // PDD's selection signal lives on its own tab-change listener; the
        // bridge attaches to whatever registration the bar currently holds.
        // A no-op for the other apps.
        try {
            if (!TabBarBridge.attachSelectionListener(tabView)) {
                // Deliberately no teardown: by here the bar's geometry,
                // padding and chrome have already been reworked for the
                // pill, so handing it back would restore an incomplete
                // stock bar. The selection watcher polls the visible
                // selection every frame and animates the droplet from
                // that, so a dead listener signal is degraded latency,
                // not a half-broken pill — but say so in the log.
                LiquidGlassModule.log(android.util.Log.WARN,
                        "selection signal unavailable; pill stays,"
                                + " droplet follows watcher polling only");
                DiagLog.report("WARN", "selection signal unavailable,"
                        + " droplet follows watcher polling only");
            }
        } catch (Throwable t) {
            LiquidGlassModule.logErr("could not attach the selection listener", t);
        }

        host.getViewTreeObserver().addOnGlobalLayoutListener(
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    private boolean done;

                    @Override
                    public void onGlobalLayout() {
                        if (done) {
                            return;
                        }
                        done = true;
                        host.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                        host.attach();
                        // Laid-out heights are only guaranteed here: if the
                        // install-time pass ran before the first layout, its
                        // centring measured zeros and skipped, and nothing
                        // ever re-ran it. Translation is idempotent (layout
                        // positions do not move with it), so re-running here
                        // is safe even when install already centred.
                        centerPddTabContent(tabRow);
                        syncDropletSize(TabBarBridge.currentIndex(tabView));
                        extendPagesToBottom(backdrop);
                        // The window grows a beat after the flag is set, and the
                        // pages have to be re-stretched into the room that frees.
                        host.postDelayed(() -> extendPagesToBottom(backdrop), 500L);
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "liquid glass installed: hostW=" + host.getWidth()
                                        + " hostH=" + host.getHeight()
                                        + " barH=" + tabView.getHeight()
                                        + " children=" + host.getChildCount());
                    }
                });
        scheduleFirstScreenCalibration(host, tabView, backdrop);
        if (LiquidGlassModule.app() == HostApp.NETEASE) {
            host.post(() -> pinNeteaseMiniPlayer(host));
            host.postDelayed(() -> pinNeteaseMiniPlayer(host), 600L);
        }
    }

    /**
     * NetEase mini player (v0.0.28 field screenshot: it flew to
     * the top of the screen once the bar floated). Shrink it and
     * park it on the same row as the pill, to the pill's right,
     * bottom-aligned with the pill and never covering the tab
     * cells. It is reparented to the decor (a FrameLayout) with
     * an explicit compact size; the original parent/index/params
     * are remembered for uninstall. If the side room is too
     * narrow it goes back above the pill at full width instead
     * of flying to the top. Re-asserted from the watcher, since
     * NetEase re-lays the player out on track changes.
     */
    private static void pinNeteaseMiniPlayer(
            LiquidGlassHostLayout host) {
        try {
            if (host == null || !host.isAttachedToWindow()
                    || host != sHostRef.get()) {
                return;
            }
            View decor = host.getRootView();
            if (!(decor instanceof ViewGroup)) {
                return;
            }
            View player = sMiniPlayerRef.get();
            if (player == null || !player.isAttachedToWindow()) {
                player = findNeteaseMiniPlayer(decor, 0,
                        new int[]{30000});
                if (player == null) {
                    return;
                }
                sMiniPlayerRef = new WeakReference<>(player);
            }
            if (player.getVisibility() != View.VISIBLE) {
                return;
            }
            float density = host.getResources()
                    .getDisplayMetrics().density;
            int decorW = decor.getWidth();
            int decorH = decor.getHeight();
            if (decorW <= 0 || decorH <= 0 || host.getWidth() <= 0) {
                return;
            }
            int[] hostLoc = new int[2];
            int[] decorLoc = new int[2];
            host.getLocationOnScreen(hostLoc);
            decor.getLocationOnScreen(decorLoc);
            int pillLeft = hostLoc[0] - decorLoc[0]
                    + host.shadowPad();
            int pillRight = hostLoc[0] - decorLoc[0]
                    + host.getWidth() - host.shadowPad();
            int pillBottom = hostLoc[1] - decorLoc[1]
                    + host.getHeight() - host.shadowPad();
            int gap = Math.round(density * NETEASE_ROW_GAP_DP);
            int sideRoom = decorW - pillRight - gap
                    - Math.round(density * NETEASE_ROW_EDGE_DP);
            // v0.0.29: the pill is left-shifted and width-capped
            // to reserve this slot (see setHostWidthCentered /
            // hugContentWidth), so the player gets its full
            // width instead of the centred pill's leftovers.
            // v0.0.30: 168dp leaves ~5 chars for the song title
            // beside cover/play/playlist; longer titles marquee.
            int compactW = Math.min(
                    Math.round(density * NETEASE_PLAYER_W_DP),
                    sideRoom);
            boolean sameRow = compactW >= Math.round(density * 72f);
            int targetW = sameRow ? compactW
                    : decorW - Math.round(density * 24f);
            int targetH = sameRow ? Math.max(1, sBarHeight)
                    : Math.round(density * 49f);
            int bottomMargin = sameRow
                    ? decorH - pillBottom
                    : decorH - (pillBottom - sBarHeight) + gap;
            int rightMargin = Math.round(
                    density * NETEASE_ROW_EDGE_DP);
            marqueePlayerTitles(player, 0);
            if (player.getParent() == decor
                    && player.getLayoutParams()
                            instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams cur =
                        (FrameLayout.LayoutParams)
                                player.getLayoutParams();
                if (cur.width == targetW && cur.height == targetH
                        && cur.bottomMargin == bottomMargin
                        && cur.rightMargin == rightMargin
                        && cur.gravity == (android.view.Gravity.BOTTOM
                                | android.view.Gravity.END)) {
                    return; // already parked
                }
            }
            if (sMiniPlayerParentRef.get() == null
                    && player.getParent() instanceof ViewGroup
                    && player.getParent() != decor) {
                ViewGroup orig = (ViewGroup) player.getParent();
                sMiniPlayerParentRef = new WeakReference<>(orig);
                sMiniPlayerIndex = orig.indexOfChild(player);
                sMiniPlayerLp = player.getLayoutParams();
            }
            if (player.getParent() instanceof ViewGroup) {
                ((ViewGroup) player.getParent()).removeView(player);
            }
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    targetW, targetH,
                    android.view.Gravity.BOTTOM
                            | android.view.Gravity.END);
            lp.bottomMargin = Math.max(0, bottomMargin);
            lp.rightMargin = rightMargin;
            ((ViewGroup) decor).addView(player, lp);
            player.setElevation(host.getElevation() + 1f);
            DiagLog.report("INFO", "netease mini player parked "
                    + (sameRow ? "same-row right of pill w="
                            + targetW : "above pill")
                    + " h=" + targetH
                    + " bottomMargin=" + lp.bottomMargin);
        } catch (Throwable t) {
            LiquidGlassModule.logErr("pin netease mini player", t);
        }
    }

    /**
     * v0.0.30: song title inside the parked mini player scrolls
     * (marquee) when it exceeds the ~5 chars the 168dp slot
     * shows. TextViews only; click/controls untouched.
     */
    private static void marqueePlayerTitles(View v, int depth) {
        if (v == null || depth > 8) {
            return;
        }
        if (v instanceof android.widget.TextView
                && !(v instanceof android.widget.Button)) {
            android.widget.TextView tv =
                    (android.widget.TextView) v;
            CharSequence t = tv.getText();
            if (t != null && t.length() > 0) {
                tv.setSingleLine(true);
                tv.setEllipsize(
                        android.text.TextUtils.TruncateAt.MARQUEE);
                tv.setMarqueeRepeatLimit(-1);
                tv.setSelected(true);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                marqueePlayerTitles(g.getChildAt(i), depth + 1);
            }
        }
    }

    private static View findNeteaseMiniPlayer(View v, int depth,
                                              int[] budget) {
        if (v == null || depth > 42 || budget[0]-- <= 0
                || v instanceof LiquidGlassHostLayout) {
            return null;
        }
        String cls = v.getClass().getName();
        String idName = "";
        try {
            if (v.getId() != View.NO_ID) {
                idName = v.getResources()
                        .getResourceEntryName(v.getId());
            }
        } catch (Throwable ignored) {
        }
        if ("minPlayerBarContainer".equals(idName)
                || cls.contains("MiniBarContainer")) {
            return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findNeteaseMiniPlayer(
                        g.getChildAt(i), depth + 1, budget);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void restoreNeteaseMiniPlayer() {
        try {
            View player = sMiniPlayerRef.get();
            ViewGroup orig = sMiniPlayerParentRef.get();
            if (player != null && orig != null
                    && player.getParent() != orig) {
                if (player.getParent() instanceof ViewGroup) {
                    ((ViewGroup) player.getParent())
                            .removeView(player);
                }
                int idx = Math.max(0, Math.min(sMiniPlayerIndex,
                        orig.getChildCount()));
                if (sMiniPlayerLp != null) {
                    orig.addView(player, idx, sMiniPlayerLp);
                } else {
                    orig.addView(player, idx);
                }
            }
        } catch (Throwable t) {
            LiquidGlassModule.logErr("restore netease mini player", t);
        }
        sMiniPlayerRef = new WeakReference<>(null);
        sMiniPlayerParentRef = new WeakReference<>(null);
        sMiniPlayerIndex = -1;
        sMiniPlayerLp = null;
    }

    /**
     * First-screen calibration (v0.0.10). Field report: on the home
     * screen the pill often was not floating at all until the user
     * switched tabs once, which forced a structure refresh / re-hug.
     * Root cause: install-time hug/height/anchor math can run against
     * a still-settling first layout (async tab fill, window growth,
     * late navigation inset); if hug returned 0 the host stayed
     * MATCH_PARENT (docked, full-width), and nothing re-ran the math
     * afterwards — the structure signature deliberately ignores
     * geometry, so a settled layout alone never triggered a refresh.
     *
     * <p>Fix: re-run the same geometry math a few times over the
     * first ~1.5s (next frame, 300ms, 800ms, 1.5s) plus on parent
     * size changes inside that window. Every write is diff-gated
     * (width/height changes <=4px ignored, identical margins skipped)
     * so a pill that was already right is untouched and tab switches
     * do not jump; no window flags are touched. Main-interface host
     * only — this runs solely on the already-installed pill.
     */
    private static void scheduleFirstScreenCalibration(
            LiquidGlassHostLayout host, ViewGroup tabView,
            ViewGroup backdrop) {
        final int gen = ++sCalibGen;
        sCalibCount = 0;
        sCalibStable = 0;
        sCalibLastGeom = "";
        long[] delays = {0L, 300L, 800L, 1500L, 2200L, 3000L};
        for (int i = 0; i < delays.length; i++) {
            final boolean last = i == delays.length - 1;
            if (delays[i] == 0L) {
                host.post(() -> calibrateFirstScreen(
                        host, tabView, backdrop, gen, last));
            } else {
                host.postDelayed(() -> calibrateFirstScreen(
                        host, tabView, backdrop, gen, last), delays[i]);
            }
        }
        // Parent size changes inside the calibration window (window
        // growth, inset landing) re-run one pass immediately instead
        // of waiting for the next scheduled tick. Gated to ~4s after
        // install so later layout churn never re-hugs mid-use.
        View parent = host.getParent() instanceof View
                ? (View) host.getParent() : null;
        if (parent != null && sCalibWatchedParent.get() != parent) {
            sCalibWatchedParent = new WeakReference<>(parent);
            parent.addOnLayoutChangeListener(
                    (v, l, t, r, b, ol, ot, or2, ob) -> {
                        if (Math.abs((r - l) - (or2 - ol)) <= 4
                                && Math.abs((b - t) - (ob - ot)) <= 4) {
                            return;
                        }
                        if (sInstallMs <= 0
                                || SystemClock.uptimeMillis() - sInstallMs
                                        > 5000L) {
                            return;
                        }
                        host.post(() -> calibrateFirstScreen(
                                host, tabView, backdrop, gen, false));
                    });
        }
        // v0.0.12: also watch the host itself. If a layout pass lands
        // the host at a width other than its pinned LayoutParams width
        // (parent rules stretching it full-width, host app rewriting
        // params), re-run calibration immediately instead of waiting
        // for the next tick — or a tab switch.
        host.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or2, ob) -> {
                    if (gen != sCalibGen || sInstallMs <= 0
                            || SystemClock.uptimeMillis() - sInstallMs
                                    > 5000L) {
                        return;
                    }
                    ViewGroup.LayoutParams lp = host.getLayoutParams();
                    if (lp != null && lp.width > 0
                            && Math.abs((r - l) - lp.width) > 4) {
                        host.post(() -> calibrateFirstScreen(
                                host, tabView, backdrop, gen, false));
                    }
                });
    }

    private static void calibrateFirstScreen(
            LiquidGlassHostLayout host, ViewGroup tabView,
            ViewGroup backdrop, int gen, boolean last) {
        try {
            if (gen != sCalibGen || host != sHostRef.get()
                    || tabView.getParent() != host) {
                return;
            }
            ViewGroup tabRow = TabBarBridge.findTabRow(tabView);
            if (!host.isAttachedToWindow() || tabRow == null
                    || TabBarBridge.tabCount(tabRow) == 0) {
                // v0.0.10 flaw: an early tick that found the host not
                // yet attached / row not yet populated simply returned,
                // silently consuming that calibration segment; if the
                // row filled after the last tick, nothing ever re-ran
                // and only a tab switch healed the pill. Retry inside
                // the calibration window instead.
                if (sInstallMs > 0
                        && SystemClock.uptimeMillis() - sInstallMs < 5000L) {
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "first-screen calibration deferred:"
                                    + " attached=" + host.isAttachedToWindow()
                                    + " row=" + (tabRow == null ? "null"
                                            : TabBarBridge.tabCount(tabRow)));
                    host.postDelayed(() -> calibrateFirstScreen(
                            host, tabView, backdrop, gen, last), 400L);
                }
                return;
            }
            sCalibCount++;
            float density = host.getResources()
                    .getDisplayMetrics().density;
            TabBarBridge.hideConfiguredTabs(tabRow);
            stripSolidBackgrounds(tabView);
            centerPddTabContent(tabRow);
            maintainWeChatIconCentering(tabRow);
            dropNavReserve(tabView);
            boolean changed = false;

            // Width: the docked-full-width first screen is a host that
            // never got its hug width (hug returned 0 at install).
            int barWidth = hugContentWidth(tabRow, density);
            if (barWidth <= 0 && GlassConfig.tabMinWidthDp > 0) {
                // Leaves not laid out yet (hug read 0): fall back to the
                // pinned formula tabMinWidth x visible tabs + padding
                // rather than leaving the host MATCH_PARENT docked.
                int visible = 0;
                for (int i = 0; i < tabRow.getChildCount(); i++) {
                    if (tabRow.getChildAt(i).getVisibility() != View.GONE) {
                        visible++;
                    }
                }
                if (visible > 0) {
                    barWidth = Math.round(density
                                    * GlassConfig.tabMinWidthDp) * visible
                            + Math.round(density * 4f) * 2;
                }
            }
            int desiredWidth = -1;
            boolean widthCorrected = false;
            if (barWidth > 0) {
                int desired = barWidth + host.shadowPad() * 2;
                if (host.getParent() instanceof View
                        && ((View) host.getParent()).getWidth() > 0) {
                    desired = Math.min(desired,
                            ((View) host.getParent()).getWidth());
                }
                desiredWidth = desired;
                ViewGroup.LayoutParams lp = host.getLayoutParams();
                int lpBefore = lp == null ? -1 : lp.width;
                int actualBefore = host.getWidth();
                // v0.0.12 force: exact-width assertion, no >4px diff
                // gate. The gate let a near-full-width host (or one
                // whose lp was right but whose laid-out width was
                // stretched by parent rules) pass as "already correct".
                if (lp == null || lp.width != desired
                        || (actualBefore > 0
                                && Math.abs(actualBefore - desired) > 4)) {
                    setHostWidthCentered(host, desired);
                    host.requestLayout();
                    changed = true;
                    widthCorrected = true;
                    sCalibCorrections++;
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "first-screen width forced: lp " + lpBefore
                                    + " actual " + actualBefore
                                    + " -> target " + desired);
                    // Verify after the layout pass; if the parent still
                    // stretches the host, re-assert once and say so.
                    final int target = desired;
                    host.post(() -> {
                        if (gen == sCalibGen
                                && host == sHostRef.get()
                                && host.getWidth() > 0
                                && Math.abs(host.getWidth() - target) > 4) {
                            setHostWidthCentered(host, target);
                            host.requestLayout();
                            DiagLog.report("WARN",
                                    "pill width still " + host.getWidth()
                                            + " vs target " + target
                                            + " after calibration");
                        }
                    });
                }
            }

            // Height: recompute off settled content; >4px diff only,
            // and never past the install-time cap (v0.0.14).
            // v0.0.18 rollback: calibration never rewrites Taobao/QQ
            // height (width/anchor calibration still runs).
            // v0.0.20: QQ/PDD heights are the probed original strip /
            // cell height, pinned at install; calibration never
            // re-measures them from content. WeChat keeps its formula.
            int newBarHeight = legacyGeometry() || probeGeometry() ? -1
                    : recalibratedBarHeight(tabRow, tabView, density);
            if (!legacyGeometry() && !probeGeometry()
                    && LiquidGlassModule.app() == HostApp.QQ
                    && newBarHeight > 0) {
                // barH drifted 169->280->244 across segments in the
                // field log; a median of recent samples stops one
                // transient measurement from resizing the pill.
                newBarHeight = stableQqHeight(newBarHeight);
                int labelFloor = sLabelBottom > 0
                        ? sLabelBottom + Math.round(density * 4f) : 0;
                if (labelFloor > sBarHeightCap) {
                    DiagLog.report("INFO",
                            "QQ cap raised for labels: cap "
                                    + sBarHeightCap + " -> " + labelFloor
                                    + " labelBottom=" + sLabelBottom);
                    sBarHeightCap = labelFloor;
                }
                if (labelFloor > 0) {
                    newBarHeight = Math.max(newBarHeight, labelFloor);
                }
            }
            if (newBarHeight > 0 && !legacyGeometry()
                    && !probeGeometry()) {
                // WeChat recalibration measures the baseline; the
                // extra-height delta rides on top (v0.0.22).
                sBaseBarHeight = newBarHeight;
                newBarHeight = tunedBarHeight(newBarHeight, density);
                sBarHeightCap = Math.max(sBarHeightCap, newBarHeight);
            }
            if (newBarHeight > 0 && sBarHeightCap > 0) {
                newBarHeight = Math.min(newBarHeight, sBarHeightCap);
            }
            if (newBarHeight > 0 && sBarHeight > 0
                    && Math.abs(newBarHeight - sBarHeight) > 4) {
                sBarHeight = newBarHeight;
                ViewGroup.LayoutParams tabLp = tabView.getLayoutParams();
                if (tabLp != null && tabLp.height != sBarHeight) {
                    tabLp.height = sBarHeight;
                    tabView.setLayoutParams(tabLp);
                }
                if (LiquidGlassModule.app() == HostApp.PDD) {
                    // Probe geometry: only the tuned extra-height
                    // padding (0 at default) inside the pill.
                    int extraPad = tunedExtraPadPx(density);
                    if (tabView.getPaddingTop() != extraPad
                            || tabView.getPaddingBottom() != extraPad) {
                        tabView.setPadding(tabView.getPaddingLeft(),
                                extraPad, tabView.getPaddingRight(),
                                extraPad);
                    }
                }
                changed = true;
            }

            // v0.0.14 exact height assertion, mirroring the width one:
            // the tab bar and the host must sit at exactly sBarHeight
            // (+ shadow padding). Anything taller — compounded
            // calibration growth, a host-app rewrite, an unbounded
            // child measure — is forced back and reported.
            boolean heightCorrected = false;
            if (sBarHeight > 0 && !legacyGeometry()) {
                if (sBarHeightCap > 0 && sBarHeight > sBarHeightCap) {
                    sBarHeight = sBarHeightCap;
                }
                int targetHostH = sBarHeight + host.shadowPad() * 2;
                ViewGroup.LayoutParams tabLpNow = tabView.getLayoutParams();
                ViewGroup.LayoutParams hostLpNow2 = host.getLayoutParams();
                if ((tabLpNow != null && tabLpNow.height != sBarHeight)
                        || (hostLpNow2 != null
                                && hostLpNow2.height != targetHostH)
                        || (host.getHeight() > 0
                                && Math.abs(host.getHeight() - targetHostH) > 4)) {
                    if (tabLpNow != null && tabLpNow.height != sBarHeight) {
                        tabLpNow.height = sBarHeight;
                        tabView.setLayoutParams(tabLpNow);
                    }
                    if (hostLpNow2 != null
                            && hostLpNow2.height != targetHostH) {
                        hostLpNow2.height = targetHostH;
                        host.setLayoutParams(hostLpNow2);
                    }
                    host.requestLayout();
                    changed = true;
                    heightCorrected = true;
                    sCalibCorrections++;
                    DiagLog.report("WARN",
                            "pill height forced: hostH=" + host.getHeight()
                                    + " targetH=" + targetHostH
                                    + " barH=" + sBarHeight
                                    + " cap=" + sBarHeightCap);
                }
            }

            // Bottom anchor: navigation inset may land after install.
            int desiredMargin = Math.round(density * GlassConfig.barOffsetDp)
                    - host.shadowPad()
                    + ((LiquidGlassModule.app() == HostApp.WECHAT
                            || LiquidGlassModule.app() == HostApp.QQ)
                            ? Math.max(0, sNavigationInset) : 0);
            ViewGroup.LayoutParams raw = host.getLayoutParams();
            if (raw instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp =
                        (ViewGroup.MarginLayoutParams) raw;
                if (mlp.bottomMargin != desiredMargin) {
                    mlp.bottomMargin = desiredMargin;
                    host.setLayoutParams(mlp);
                    sPinnedBottomMargin = desiredMargin;
                    sPinnedBottomMarginSet = true;
                    changed = true;
                }
            }

            if (backdrop != null) {
                extendPagesToBottom(backdrop);
            }
            syncDropletSize(TabBarBridge.currentIndex(tabView));
            if (changed) {
                host.requestLayout();
            }

            View parent = host.getParent() instanceof View
                    ? (View) host.getParent() : null;
            ViewGroup.LayoutParams lpNow = host.getLayoutParams();
            String geom = "hostW=" + (lpNow == null ? -1 : lpNow.width)
                    + " actualW=" + host.getWidth()
                    + " targetW=" + desiredWidth
                    + " corrected=" + widthCorrected
                    + " hostH=" + host.getHeight()
                    + " targetH=" + (sBarHeight > 0
                            ? sBarHeight + host.shadowPad() * 2 : -1)
                    + " heightCorrected=" + heightCorrected
                    + " barH=" + sBarHeight
                    + " content=" + sContentTop + ".." + sContentBottom
                    + " contentH=" + (sContentBottom > sContentTop
                            ? sContentBottom - sContentTop : -1)
                    + " labelBottom=" + sLabelBottom
                    + " cap=" + sBarHeightCap
                    + " margin=" + desiredMargin
                    + " parent=" + (parent == null ? "?"
                            : parent.getWidth() + "x" + parent.getHeight())
                    + " row=" + tabRow.getWidth() + "x"
                            + tabRow.getHeight();
            if (geom.equals(sCalibLastGeom)) {
                sCalibStable++;
            } else {
                sCalibStable = 0;
                sCalibLastGeom = geom;
            }
            LiquidGlassModule.log(android.util.Log.INFO,
                    "first-screen calibration #" + sCalibCount
                            + " changed=" + changed + " " + geom);
            if (last) {
                DiagLog.report("INFO", "first-screen calibration x"
                        + sCalibCount + " corrections="
                        + sCalibCorrections + " " + geom
                        + " stable=" + sCalibStable);
            }
        } catch (Throwable t) {
            LiquidGlassModule.logErr("first-screen calibration failed", t);
        }
    }

    /**
     * Bar height re-measured on settled content for calibration.
     * PDD/Taobao reuse their content formula (extra height included).
     * WeChat/QQ only shrink a dead band, or grow when content is
     * actually clipped by the install-time height — never chase a
     * transient inset-inflated symmetric height upward.
     */
    /** Median of the last few QQ bar-height samples (v0.0.17). */
    private static int stableQqHeight(int sample) {
        if (sample <= 0) {
            return sample;
        }
        sQqHeightSamples.addLast(sample);
        while (sQqHeightSamples.size() > 7) {
            sQqHeightSamples.removeFirst();
        }
        int[] vals = new int[sQqHeightSamples.size()];
        int i = 0;
        for (int v : sQqHeightSamples) {
            vals[i++] = v;
        }
        java.util.Arrays.sort(vals);
        return vals[vals.length / 2];
    }

    private static int recalibratedBarHeight(
            ViewGroup tabRow, ViewGroup tabView, float density) {
        if (probeGeometry()) {
            // QQ/PDD: install-time probed height stands; calibration
            // asserts it exactly instead of re-measuring content.
            return -1;
        }
        if (sBarHeight <= 0) {
            return -1;
        }
        // v0.0.15: absolute content formula, same as install. The
        // v0.0.14 shrink-only / capped-growth logic could shrink the
        // bar below the label row and then never grow back (cap ==
        // install height), leaving QQ labels outside the pill. An
        // absolute desired height recomputed from settled bounds
        // cannot compound across segments, and the hard cap
        // (stock + 24dp) bounds it regardless.
        int[] bounds = contentBounds(tabRow, tabView);
        if (bounds == null) {
            return -1;
        }
        return desiredContentBarHeight(bounds, density, sBarHeightCap);
    }

    /** Restores the app-owned bar if the two-level reparent cannot complete. */
    private static void restoreAfterFailedReparent(
            ViewGroup parent, View tabView, LiquidGlassHostLayout host,
            int index, ViewGroup.LayoutParams originalLp) {
        try {
            if (tabView.getParent() instanceof ViewGroup
                    && tabView.getParent() != parent) {
                ((ViewGroup) tabView.getParent()).removeView(tabView);
            }
            if (host.getParent() instanceof ViewGroup) {
                ((ViewGroup) host.getParent()).removeView(host);
            }
            if (tabView.getParent() == null) {
                int safeIndex = Math.max(0, Math.min(index, parent.getChildCount()));
                if (originalLp != null) {
                    parent.addView(tabView, safeIndex, originalLp);
                } else {
                    parent.addView(tabView, safeIndex);
                }
            }
            tabView.setAlpha(1f);
        } catch (Throwable restoreError) {
            LiquidGlassModule.logErr("could not restore the stock tab bar", restoreError);
        }
    }

    /** Reversible geometry touched while turning equal-width tabs into a pill. */
    private static final class TabGeometrySnapshot {
        private final View mTabView;
        private final int[] mTabPadding = new int[4];
        private final ViewGroup mRow;
        private final int[] mRowPadding = new int[4];
        private final View[] mTabs;
        private final int[] mWidths;
        private final float[] mWeights;
        private final boolean[] mHadLayoutParams;

        TabGeometrySnapshot(View tabView, ViewGroup row) {
            mTabView = tabView;
            mTabPadding[0] = tabView.getPaddingLeft();
            mTabPadding[1] = tabView.getPaddingTop();
            mTabPadding[2] = tabView.getPaddingRight();
            mTabPadding[3] = tabView.getPaddingBottom();
            mRow = row;
            int count = row == null ? 0 : row.getChildCount();
            mTabs = new View[count];
            mWidths = new int[count];
            mWeights = new float[count];
            mHadLayoutParams = new boolean[count];
            if (row == null) {
                return;
            }
            mRowPadding[0] = row.getPaddingLeft();
            mRowPadding[1] = row.getPaddingTop();
            mRowPadding[2] = row.getPaddingRight();
            mRowPadding[3] = row.getPaddingBottom();
            for (int i = 0; i < count; i++) {
                View tab = row.getChildAt(i);
                mTabs[i] = tab;
                ViewGroup.LayoutParams lp = tab.getLayoutParams();
                if (lp == null) {
                    continue;
                }
                mHadLayoutParams[i] = true;
                mWidths[i] = lp.width;
                mWeights[i] = lp instanceof android.widget.LinearLayout.LayoutParams
                        ? ((android.widget.LinearLayout.LayoutParams) lp).weight : 0f;
            }
        }

        void restore(float density) {
            mTabView.setPadding(mTabPadding[0], mTabPadding[1],
                    mTabPadding[2], mTabPadding[3]);
            if (mRow == null) {
                return;
            }
            mRow.setPadding(mRowPadding[0], mRowPadding[1],
                    mRowPadding[2], mRowPadding[3]);
            for (int i = 0; i < mTabs.length; i++) {
                if (!mHadLayoutParams[i]) {
                    continue;
                }
                View tab = mTabs[i];
                ViewGroup.LayoutParams lp = tab.getLayoutParams();
                if (lp == null) {
                    continue;
                }
                lp.width = mWidths[i];
                if (lp instanceof android.widget.LinearLayout.LayoutParams) {
                    ((android.widget.LinearLayout.LayoutParams) lp).weight = mWeights[i];
                }
                tab.setLayoutParams(lp);
            }
        }
    }

    private static final int EXTEND_TAG_KEY = 0x7F5A0001;

    /**
     * Lets every page's content run to the bottom of the screen, so the list
     * keeps rendering behind and below the floating pill.
     *
     * <p>WeChat sizes each page to stop where the docked bar used to start. Once
     * the bar floats, that band would otherwise show bare page background. The
     * content is stretched to the full height and the scrolling views get bottom
     * padding, so rows scroll through underneath the pill and the last one can
     * still clear it.
     *
     * <p>WeChat re-applies its own LayoutParams on later layout passes (that is
     * why the Contacts page kept snapping back), so each container also gets a
     * layout listener that re-stretches it whenever that happens.
     */
    private static void extendPagesToBottom(ViewGroup pager) {
        if (pager == null) {
            return;
        }
        // Taobao takes the generic path below: stretch the backdrop
        // (tbTabFragment, which stops 168px short of the parent bottom)
        // and its pages to the parent's full height, then pad scrollers
        // by bottomReserve so the last row can scroll clear of the pill
        // while still rendering through it (clipToPadding=false).
        if (LiquidGlassModule.app() == HostApp.PDD) { // PDD feed expand
            // Expand the feed to fill the black strip below the pill.
            // PDD's pages are NOT full height — the backdrop is 2464px on
            // a 2800px parent, so the feed can never reach the strip below
            // the pill no matter how its padding is cleared. Stretch the
            // backdrop, the CustomViewPager and its pages to the parent's
            // full height first; only then can the scroller pass below fill
            // the strip. Clearing the scrollers' bottom padding to 0 lets
            // rows lay out all the way to the parent's bottom, so the strip
            // shows product rows instead of the window background. The last
            // row then sits partly under the pill (visible through the
            // glass) instead of scrolling fully clear. The nav strip below
            // the parent is outside the feed and stays black — only the
            // band inside the parent fills. This runs on install and on
            // every tab change (the watcher posts extendPagesToBottom when
            // sel changes), so new pages get it too.
            stretchPddContentToBottom(pager);
            padScrollersBottom(pager, 0, 0);
            if (!sFeedExpandLogged) {
                sFeedExpandLogged = true;
                LiquidGlassModule.log(android.util.Log.INFO,
                        "pdd feed expand: scrollers padded to 0");
            }
            return;
        }
        // The pager itself first. A page can only be stretched as far as its
        // container reaches, and WeChat sizes the pager to stop where the docked
        // bar used to start. Left short, the band the bar vacated shows the root
        // layout's own background instead of the page — the pale strip that
        // appears under the floating pill. Its parent is the FrameLayout the bar
        // was pulled out of, so this is a plain margin/height fix with no
        // positioning rules to undo.
        ViewGroup pagerParent = pager.getParent() instanceof ViewGroup
                ? (ViewGroup) pager.getParent() : null;
        HostApp appNow = LiquidGlassModule.app();
        if (appNow != null && appNow.isNewProbeApp()
                && appNow != HostApp.CAINIAO
                && pagerParent instanceof android.widget.LinearLayout
                && ((android.widget.LinearLayout) pagerParent)
                        .getOrientation()
                        == android.widget.LinearLayout.VERTICAL) {
            // Row discovered inside a vertical flow: content
            // already ends above the pill; stretching it to the
            // parent height would push the pill out of flow.
            return;
        }
        if (pagerParent != null) {
            stretchToBottom(pager, pagerParent.getHeight());
        }
        int target = pager.getHeight();
        for (int i = 0; i < pager.getChildCount(); i++) {
            View page = pager.getChildAt(i);
            if (page instanceof ViewGroup) {
                // And the page itself, for the same reason: WeChat sizes each
                // page to stop where the docked bar started, and a child can
                // only be stretched as far as the page it sits in. Left as it
                // is, the band the bar vacated shows the DecorView's own
                // background through the pager — the strip under the pill.
                dropBottomFrost(page);
                stretchToBottom(page, target);
                extendOnePage((ViewGroup) page, target);
            }
        }
    }

    /**
     * Switches off the frosted band WeChat paints along the bottom of a page.
     *
     * <p>New in 8.0.72: every page is a {@code FrostedContentView} which blurs a
     * strip of its own content the height of the docked tab bar, so the bar
     * reads as frosted glass over the page behind it. Once the bar floats, that
     * strip has nothing sitting on it any more and shows up on its own — a band
     * across the bottom of the screen, lighter than the page, running the full
     * width under the pill. It is painted in {@code dispatchDraw} rather than by
     * a child view, which is why it never shows up in a view-tree dump.
     *
     * <p>Only the bottom band is dropped. The same view frosts a strip under the
     * status bar, and that one still sits behind a real bar — it is WeChat's own
     * look and none of our business.
     *
     * <p>Re-applied every frame rather than once, because setting it is not
     * final: the setter only writes the field, and WeChat re-applies the whole
     * frosted configuration (its {@code a(boolean, int, float)}) on theme and
     * layout changes, which puts the band straight back. Running on the same
     * pre-draw pass as {@link #keepNavBarClear()} means the value is right for
     * the frame about to be drawn, whenever it was last clobbered.
     *
     * <p>Resolved by method name rather than by type: the class is WeChat's own
     * and absent from QQ and from every WeChat before 8.0.72, which land on the
     * NoSuchMethod path once and are never probed again.
     */
    private static void dropBottomFrostAll() {
        if (ownWindowInsets()) {
            return; // no frosted band exists in Taobao/PDD pages
        }
        ViewGroup pager = sPagerRef.get();
        if (pager == null) {
            return;
        }
        for (int i = 0; i < pager.getChildCount(); i++) {
            dropBottomFrost(pager.getChildAt(i));
        }
    }

    /** Per-page-class cache for WeChat's optional frosted-band API. */
    private static final java.util.HashMap<Class<?>, Method[]> sFrostMethods =
            new java.util.HashMap<>();
    private static final java.util.HashSet<Class<?>> sNoFrostClasses =
            new java.util.HashSet<>();
    private static boolean sFrostLogged;

    private static void dropBottomFrost(View page) {
        Class<?> pageClass = page.getClass();
        Method[] methods = sFrostMethods.get(pageClass);
        if (methods == null && !sNoFrostClasses.contains(pageClass)) {
            try {
                methods = new Method[]{
                        pageClass.getMethod("getBottomBlurAreaHeight"),
                        pageClass.getMethod("setBottomBlurAreaHeight", int.class),
                };
                sFrostMethods.put(pageClass, methods);
            } catch (NoSuchMethodException e) {
                sNoFrostClasses.add(pageClass);
            } catch (Throwable t) {
                sNoFrostClasses.add(pageClass);
                LiquidGlassModule.logErr("frosted band lookup", t);
            }
        }
        if (methods == null) {
            return;
        }
        try {
            Object h = methods[0].invoke(page);
            if (!(h instanceof Integer) || (Integer) h == 0) {
                return;
            }
            methods[1].invoke(page, 0);
            if (!sFrostLogged) {
                sFrostLogged = true;
                LiquidGlassModule.log(android.util.Log.INFO,
                        "dropping the pages' " + h + "px frosted bottom band");
            }
        } catch (Throwable ignored) {
            // Per-frame path: a broken page must not spam the log.
        }
    }

    /**
     * @param targetHeight height the page is being stretched to. Passed in
     *     rather than read off the page because the stretch above only takes
     *     effect on the next layout pass, so the page still reports the old,
     *     short height on this one.
     */
    private static void extendOnePage(ViewGroup pg, int targetHeight) {
        int pageHeight = Math.max(pg.getHeight(), targetHeight);
        if (pageHeight <= 0) {
            return;
        }
        // Some pages (Contacts) reserve the bar's height as padding on the page
        // itself rather than as a child margin, which caps the content at 2434
        // no matter what its LayoutParams say. Drop it and let the scrollers
        // carry the inset instead.
        if (pg.getPaddingBottom() > 0) {
            pg.setClipToPadding(false);
            pg.setPadding(pg.getPaddingLeft(), pg.getPaddingTop(),
                    pg.getPaddingRight(), 0);
        }
        for (int i = 0; i < pg.getChildCount(); i++) {
            View c = pg.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE
                    || c.getHeight() < pageHeight / 2) {
                continue;
            }
            stretchToBottom(c, pageHeight);
            if (!isCartRoot(c)) {
                keepStretchedToBottom(c);
            }
        }
        padScrollersBottom(pg, bottomReserve(pg), 0);
    }

    /** Breathing room between the last row and the pill once it is scrolled clear. */
    private static final float LAST_ROW_GAP_DP = 8f;

    /**
     * Room the floating bar takes up at the bottom of the screen.
     *
     * <p>Measured off the pill rather than assembled from the constants that
     * position it, so it stays right whatever the bar height, the float offset
     * or the navigation inset turn out to be.
     */
    private static int bottomReserve(View anchor) {
        LiquidGlassHostLayout host = sHostRef.get();
        if (host == null || host.getHeight() <= 0) {
            return 0;
        }
        // Unscaled: the pill grows while held and eases in on reveal, and a
        // stretch that ran mid-way through either used to hand the lists a
        // padding they had to relayout for, twice.
        ViewGeom.unscaledScreenPos(host, sLoc);
        // Undo the offset followBarOffset applies while the bar slides away.
        float pillTop = sLoc[1] - host.getTranslationY() + host.getPaddingTop();
        // Measure to the host parent's bottom (the frame the pill floats
        // in), not the DecorView's: the decor includes the 56px gesture
        // strip below that frame, which inflated every scroller's pad.
        // No cart extra either (v0.1.3): a global reserve shared by all
        // pages leaked into 我的 as a blank band; the lifted checkout
        // bar may cover the cart list's last row until scrolled, which
        // is the lesser evil.
        View frame = host.getParent() instanceof View
                ? (View) host.getParent() : host.getRootView();
        if (frame == null || frame.getHeight() <= 0) {
            return 0;
        }
        frame.getLocationOnScreen(sLoc);
        float density = anchor.getResources().getDisplayMetrics().density;
        float reserve = (sLoc[1] + frame.getHeight()) - pillTop
                + LAST_ROW_GAP_DP * density;
        return reserve > 0f ? Math.round(reserve) : 0;
    }

    private static void stretchToBottom(View c, int pageHeight) {
        if (pageHeight <= 0 || isCartRoot(c)) {
            // Cart surface root is exempt (v0.1.4/v0.1.5): at native
            // full height there is nothing to stretch, and resizing
            // the Unicorn surface on tab switches bounces the page.
            return;
        }
        int gap = pageHeight - c.getBottom();
        if (gap <= 8) {
            return; // already reaches the bottom
        }
        ViewGroup.LayoutParams lp = c.getLayoutParams();
        if (!(lp instanceof ViewGroup.MarginLayoutParams)) {
            return;
        }
        ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
        boolean changed = false;
        if (mlp.bottomMargin != 0) {
            mlp.bottomMargin = 0;
            changed = true;
        }
        if (mlp.height >= 0) {
            mlp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            changed = true;
        }
        if (changed) {
            c.setLayoutParams(mlp);
        }
    }

    /** Re-applies a bottom stretch when the host page restores its docked size. */
    private static void keepStretchedToBottom(View c) {
        if (Boolean.TRUE.equals(c.getTag(EXTEND_TAG_KEY))) {
            return;
        }
        c.setTag(EXTEND_TAG_KEY, Boolean.TRUE);
        c.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            ViewGroup parent = v.getParent() instanceof ViewGroup
                    ? (ViewGroup) v.getParent() : null;
            if (parent == null) {
                return;
            }
            dropParentBottomReserve(parent, v);
            ViewGroup grand = parent.getParent() instanceof ViewGroup
                    ? (ViewGroup) parent.getParent() : null;
            if (grand != null) {
                stretchToBottom(parent, grand.getHeight());
            }
            stretchToBottom(v, Math.max(parent.getHeight(),
                    grand == null ? 0 : grand.getHeight()));
        });
    }

    /**
     * Removes a docked-bar reserve expressed as padding on the scroller's parent.
     *
     * <p>QQ's Dynamic page uses a full-height {@code QZoneBaseBlockContainer}
     * with 152px bottom padding, so its MATCH_PARENT feed stops at 2628px inside
     * a 2780px page. The feed gets its own scroll padding below, therefore this
     * outer reserve must be dropped just like page-level bottom padding.
     */
    private static void dropParentBottomReserve(ViewGroup parent, View child) {
        int gap = parent.getHeight() - child.getBottom();
        int reserve = parent.getPaddingBottom();
        ViewGroup pager = sPagerRef.get();
        int pageHeight = pager == null ? parent.getHeight() : pager.getHeight();
        if (child.getTop() > 8 || gap <= 8 || reserve <= 0
                || Math.abs(parent.getHeight() - pageHeight) > 8
                || (sBarHeight > 0 && Math.abs(gap - sBarHeight) > 8)
                || Math.abs(reserve - gap) > 8) {
            return;
        }
        int remaining = Math.max(0, reserve - gap);
        parent.setClipToPadding(false);
        parent.setPadding(parent.getPaddingLeft(), parent.getPaddingTop(),
                parent.getPaddingRight(), remaining);
    }

    /**
     * Room the scrollers were last padded with, and the scrollers themselves.
     *
     * <p>Kept so the per-frame path can re-assert padding and clipping without
     * walking the tree again: the apps restore their own view state on layout
     * passes of their own, and a scroller that has quietly gone back to
     * {@code clipToPadding=true} paints its padding band as an opaque strip —
     * the white block that appears over the content partway through a scroll.
     */
    private static final java.util.ArrayList<WeakReference<ViewGroup>> sPaddedScrollers =
            new java.util.ArrayList<>();
    private static int sScrollerPad;
    private static boolean sFeedExpandLogged;
    private static boolean sFeed2Logged;
    private static boolean sFeed4Logged;
    private static boolean sPddOffscreenLogged;
    private static int sPddExpandFrame;
    /** Frame counter for the throttled unselected-tab colour re-apply. */
    private static int sTabColourFrame;
    private static final int MAX_TRACKED_SCROLLERS = 64;

    /**
     * Back-to-top button lift (PDD home feed).
     *
     * <p>PDD shows a floating 回顶部 button once the home feed is scrolled down. In stock PDD it
     * sits just above the native bar — exactly where our pill floats — so without a lift it ends
     * up hidden behind the pill. The per-frame path finds the button, remembers its resting
     * translation, and raises it just enough that its bottom clears the pill top.
     *
     * <p>The lift is computed from the button's UNTRANSLATED bottom: deriving it from the drawn
     * position instead would flip the translation back to rest on the next frame and make the
     * button oscillate. When the button leaves the screen or is detached, its translation is
     * restored and the reference dropped.
     */
    private static WeakReference<View> sBackTopRef = new WeakReference<>(null);
    private static float sBackTopBaseTranslationY;
    private static boolean sBackTopHasBase;
    private static long sBackTopLastProbeMs;
    private static boolean sBackTopLogged;
    private static final long BACK_TOP_PROBE_MS = 120L;
    private static final int BACK_TOP_MIN_DP = 34;
    private static final int BACK_TOP_MAX_DP = 112;
    private static final int BACK_TOP_GAP_DP = 8;
    private static final int BACK_TOP_MAX_DEPTH = 14;
    private static final int BACK_TOP_MAX_NODES = 1200;

    /**
     * Padding-fight surrender state per view: {rewriteCount, windowStartMs,
     * surrendered}. Taobao re-applies its own bottom reserve on layout
     * passes; us rewriting it back every pre-draw and the app restoring
     * it on the layout that rewrite triggers is a flap loop — entering
     * the cart page bounced the whole screen (v0.1.2). After a few
     * rewrites in a short window we accept the app's value for that
     * view instead of fighting forever.
     */
    private static final java.util.WeakHashMap<View, long[]> sPadFights =
            new java.util.WeakHashMap<>();

    private static boolean padFightSurrendered(View v) {
        long[] st = sPadFights.get(v);
        return st != null && st[2] != 0;
    }

    /** Records one padding rewrite; returns false once surrendered. */
    private static boolean notePadRewrite(View v, String what) {
        long now = SystemClock.uptimeMillis();
        long[] st = sPadFights.get(v);
        if (st == null) {
            st = new long[]{0, now, 0};
            sPadFights.put(v, st);
        }
        if (st[2] != 0) {
            return false;
        }
        if (now - st[1] > 3000L) {
            st[0] = 0;
            st[1] = now;
        }
        if (++st[0] > 4) {
            st[2] = 1;
            LiquidGlassModule.log(android.util.Log.INFO,
                    "pad fight surrendered (" + what + ") "
                            + v.getClass().getName());
            return false;
        }
        return true;
    }

    /** Re-asserts the scroll padding and the clipping flag on every frame. */
    private static void maintainScrollerPadding() {
        // A 0 pad is a real target now (PDD's feed expand),
        // not "no pad known yet". Only skip when nothing is tracked at all.
        if (sPaddedScrollers.isEmpty()) {
            return;
        }
        int pad = sScrollerPad;
        for (int i = 0; i < sPaddedScrollers.size(); i++) {
            ViewGroup v = sPaddedScrollers.get(i).get();
            if (v == null) {
                continue;
            }
            if (padFightSurrendered(v)) {
                continue;
            }
            if (v.getClipToPadding()) {
                v.setClipToPadding(false);
            }
            if (v.getPaddingBottom() != pad
                    && notePadRewrite(v, "scroller")) {
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(),
                        v.getPaddingRight(), pad);
            }
            // A MATCH_PARENT list only reaches the parent's bottom if the
            // parent has no bottom reserve of its own. PDD puts the
            // reserve back on the page on layout passes, so keep the
            // tracked scroller's parent clear of it too, every frame.
            if (LiquidGlassModule.app() == HostApp.PDD
                    || LiquidGlassModule.app() == HostApp.TAOBAO) {
                android.view.ViewParent parent = v.getParent();
                if (parent instanceof ViewGroup) {
                    ViewGroup pv = (ViewGroup) parent;
                    if (pv.getClipToPadding()) {
                        pv.setClipToPadding(false);
                    }
                    if (pv.getPaddingBottom() != 0
                            && !padFightSurrendered(pv)
                            && notePadRewrite(pv, "scroller parent")) {
                        pv.setPadding(pv.getPaddingLeft(), pv.getPaddingTop(),
                                pv.getPaddingRight(), 0);
                    }
                }
            }
        }
    }

    private static void trackPaddedScroller(ViewGroup scroller) {
        for (int i = 0; i < sPaddedScrollers.size(); i++) {
            if (sPaddedScrollers.get(i).get() == scroller) {
                return;
            }
        }
        if (sPaddedScrollers.size() >= MAX_TRACKED_SCROLLERS) {
            sPaddedScrollers.remove(0);
        }
        sPaddedScrollers.add(new WeakReference<>(scroller));
    }

    private static void untrackPaddedScroller(ViewGroup scroller) {
        for (int i = sPaddedScrollers.size() - 1; i >= 0; i--) {
            if (sPaddedScrollers.get(i).get() == scroller) {
                sPaddedScrollers.remove(i);
            }
        }
    }

    /**
     * True when a scroller wraps a large inner feed scroller (我的：
     * MTPtrRecyclerView > … > NestedScrollRecyclerView 2711px tall,
     * full width). Small nested lists / carousels do not count.
     */
    private static boolean hasNestedFeedScroller(ViewGroup outer) {
        return hasNestedFeedScroller(outer, outer, 0, new int[1]);
    }

    private static boolean hasNestedFeedScroller(View v, ViewGroup outer,
                                                 int depth, int[] nodes) {
        if (v == null || depth > 8 || nodes[0]++ > 500) {
            return false;
        }
        if (v != outer && isScroller(v) && !isViewPagerRecycler(v)
                && v.getHeight() >= outer.getHeight() / 2
                && v.getWidth() >= outer.getWidth() * 4 / 5) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hasNestedFeedScroller(g.getChildAt(i), outer,
                        depth + 1, nodes)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Lifts PDD's floating back-to-top button above the pill; no-op on other hosts. */
    private static void liftBackToTopButton(LiquidGlassHostLayout host) {
        // Disabled for Taobao v0.1: which floating button (if any) sits
        // under the pill is unverified, and lifting the wrong view is
        // worse than leaving it. Revisit after on-device feedback.
        if (true) {
            return;
        }
        if (host == null || !host.isAttachedToWindow() || host.getWidth() <= 0) {
            return;
        }
        View target = sBackTopRef.get();
        if (target == null || !target.isAttachedToWindow() || !target.isShown()) {
            if (target != null) {
                restoreBackTop(target);
                sBackTopRef = new WeakReference<>(null);
            }
            long now = SystemClock.uptimeMillis();
            if (now - sBackTopLastProbeMs < BACK_TOP_PROBE_MS) {
                return;
            }
            sBackTopLastProbeMs = now;
            View root = host.getRootView();
            if (!(root instanceof ViewGroup)) {
                return;
            }
            float density = host.getResources().getDisplayMetrics().density;
            host.getLocationOnScreen(sLoc);
            int pillTop = sLoc[1];
            target = findBackToTopButton((ViewGroup) root, density, pillTop, root.getWidth());
            if (target == null) {
                return;
            }
            sBackTopRef = new WeakReference<>(target);
            sBackTopHasBase = false;
            if (!sBackTopLogged) {
                sBackTopLogged = true;
                LiquidGlassModule.log(android.util.Log.INFO,
                        "pdd back-to-top found: " + target.getClass().getName()
                                + " " + target.getWidth() + "x" + target.getHeight());
            }
        }
        if (!sBackTopHasBase) {
            sBackTopBaseTranslationY = target.getTranslationY();
            sBackTopHasBase = true;
        }
        float density = host.getResources().getDisplayMetrics().density;
        host.getLocationOnScreen(sLoc);
        int desiredBottom = sLoc[1] - Math.round(BACK_TOP_GAP_DP * density);
        target.getLocationOnScreen(sLoc);
        int drawnBottom = sLoc[1] + target.getHeight();
        // Untranslated bottom: the drawn position already includes our lift.
        int naturalBottom = drawnBottom
                - Math.round(target.getTranslationY() - sBackTopBaseTranslationY);
        float lift = Math.max(0, naturalBottom - desiredBottom);
        target.setTranslationY(sBackTopBaseTranslationY - lift);
    }

    private static void restoreBackTop(View target) {
        if (target == null || !sBackTopHasBase) {
            return;
        }
        try {
            target.setTranslationY(sBackTopBaseTranslationY);
        } catch (Throwable ignored) {
        }
        sBackTopHasBase = false;
    }

    /**
     * Finds PDD's floating back-to-top button under {@code root}.
     *
     * <p>First pass matches the button's own label/id ("回顶部", "顶部", "to_top", "back_top",
     * "backtop") and uses the clickable ancestor that carries the touch target. Only if nothing
     * is labelled, a second pass accepts a small square clickable view in the bottom-right that
     * would overlap the pill. The walk is bounded (depth and node caps) so the probe stays
     * cheap enough for the UI thread.
     */
    private static View findBackToTopButton(ViewGroup root, float density, int pillTop,
            int rootWidth) {
        int minPx = Math.round(BACK_TOP_MIN_DP * density);
        int maxPx = Math.round(BACK_TOP_MAX_DP * density);
        int[] count = new int[1];
        View labelled = findBackToTopButton(root, 0, minPx, maxPx, pillTop, rootWidth, count,
                false);
        if (labelled != null) {
            return labelled;
        }
        count[0] = 0;
        return findBackToTopButton(root, 0, minPx, maxPx, pillTop, rootWidth, count, true);
    }

    private static View findBackToTopButton(ViewGroup group, int depth, int minPx, int maxPx,
            int pillTop, int rootWidth, int[] count, boolean fallback) {
        if (group == null || depth > BACK_TOP_MAX_DEPTH || count[0] > BACK_TOP_MAX_NODES) {
            return null;
        }
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child == null || !child.isShown()) {
                continue;
            }
            count[0]++;
            if (count[0] > BACK_TOP_MAX_NODES) {
                return null;
            }
            if (child == sHostRef.get() || child == sTabViewRef.get()) {
                continue;
            }
            if (!fallback) {
                View hit = backTopTargetFrom(child, minPx, maxPx);
                if (hit != null) {
                    return hit;
                }
            } else if (child.isClickable() && child.getWidth() >= minPx
                    && child.getWidth() <= maxPx && child.getHeight() >= minPx
                    && child.getHeight() <= maxPx) {
                child.getLocationOnScreen(sLoc);
                int centerX = sLoc[0] + child.getWidth() / 2;
                int bottom = sLoc[1] + child.getHeight();
                if (centerX >= rootWidth * 0.72f && bottom > pillTop
                        && Math.abs(child.getWidth() - child.getHeight()) <= maxPx / 2) {
                    return child;
                }
            }
            if (child instanceof ViewGroup) {
                View found = findBackToTopButton((ViewGroup) child, depth + 1, minPx, maxPx,
                        pillTop, rootWidth, count, fallback);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** Returns the clickable sized ancestor of a back-to-top-labelled view, or null. */
    private static View backTopTargetFrom(View view, int minPx, int maxPx) {
        if (!matchesBackTopLabel(view)) {
            return null;
        }
        View current = view;
        for (int i = 0; i < 5 && current != null; i++) {
            if (current.isClickable() && current.getWidth() >= minPx
                    && current.getWidth() <= maxPx && current.getHeight() >= minPx
                    && current.getHeight() <= maxPx) {
                return current;
            }
            android.view.ViewParent parent = current.getParent();
            current = (parent instanceof View) ? (View) parent : null;
        }
        return null;
    }

    private static boolean matchesBackTopLabel(View view) {
        CharSequence label = null;
        if (view instanceof TextView) {
            label = ((TextView) view).getText();
        }
        if (label == null || label.length() == 0) {
            label = view.getContentDescription();
        }
        if (label != null) {
            String text = label.toString();
            if (text.contains("回顶部") || text.contains("顶部")) {
                return true;
            }
        }
        String idName = null;
        try {
            if (view.getId() != View.NO_ID) {
                idName = view.getResources().getResourceEntryName(view.getId());
            }
        } catch (Throwable ignored) {
        }
        if (idName != null) {
            String lower = idName.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("back_top") || lower.contains("backtop")
                    || lower.contains("to_top")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Stretches PDD's content to the parent's full height. The backdrop
     * (content FrameLayout) is 2464px on a 2800px parent — it ends 336px
     * above the parent's bottom, so the feed can never reach the strip
     * below the pill no matter how its padding is cleared. Stretch the
     * backdrop, then the CustomViewPager and its pages, so the feed can
     * extend into the strip.
     */
    private static void stretchPddContentToBottom(ViewGroup pager) {
        if (pager == null) {
            return;
        }
        ViewGroup pagerParent = pager.getParent() instanceof ViewGroup
                ? (ViewGroup) pager.getParent() : null;
        if (pagerParent == null || pagerParent.getHeight() <= 0) {
            return;
        }
        int parentHeight = pagerParent.getHeight();
        stretchToBottom(pager, parentHeight);
        ViewGroup viewPager = findPddViewPager(pager);
        if (viewPager != null) {
            int pageTarget = parentHeight - viewPager.getTop();
            stretchToBottom(viewPager, parentHeight);
            for (int i = 0; i < viewPager.getChildCount(); i++) {
                View page = viewPager.getChildAt(i);
                if (page instanceof ViewGroup) {
                    stretchToBottom(page, pageTarget);
                    // The page is full height now, but the feed container
                    // inside it may still be short, so the items end above
                    // the strip even though the page reaches it. Stretch
                    // each page's direct children to the page's full
                    // height too.
                    for (int j = 0; j < ((ViewGroup) page).getChildCount(); j++) {
                        View inner = ((ViewGroup) page).getChildAt(j);
                        if (inner instanceof ViewGroup) {
                            stretchToBottom(inner, pageTarget);
                        }
                    }
                    // Stretch the feed scroller itself to the full page
                    // target. It already fills the short page, so a
                    // plain "fill the parent" pass would skip it — it
                    // must be stretched to the target height, or the strip
                    // (below the scroller) stays black on every tab switch.
                    stretchScrollerInPage((ViewGroup) page, pageTarget);
                }
            }
            // Keep every tab's page alive so a switch never has to create
            // a short page on demand. The ViewPager only keeps current
            // ± 1 pages by default, so jumping home (0) → chat (3) creates
            // the chat page fresh (short) and the strip flashes black
            // until a later pass stretches it. With an offscreen limit of
            // 4 all 5 pages are children from install, pre-stretched, and
            // a switch shows an already-full page. Reflection:
            // CustomViewPager may not expose the method directly.
            if (!sPddOffscreenLogged) {
                sPddOffscreenLogged = true;
                try {
                    java.lang.reflect.Method m = null;
                    Class<?> c = viewPager.getClass();
                    while (c != null && m == null) {
                        try {
                            m = c.getDeclaredMethod(
                                    "setOffscreenPageLimit", int.class);
                        } catch (NoSuchMethodException e) {
                            c = c.getSuperclass();
                        }
                    }
                    if (m != null) {
                        m.setAccessible(true);
                        m.invoke(viewPager, 4);
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "pdd offscreen: set to 4 on "
                                + viewPager.getClass().getSimpleName());
                    } else {
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "pdd offscreen: method NOT FOUND on "
                                + viewPager.getClass().getSimpleName());
                    }
                } catch (Exception e) {
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "pdd offscreen: FAILED " + e);
                    // Offscreen limit unavailable — the stretch + 5-frame
                    // re-run still apply; only the pre-creation benefit is lost.
                }
            }
        }
        if (!sFeed4Logged) {
            sFeed4Logged = true;
            LiquidGlassModule.log(android.util.Log.INFO,
                    "pdd stretch: parentH=" + parentHeight
                    + " pagerH=" + pager.getHeight()
                    + " viewPager=" + (viewPager == null ? "null"
                    : viewPager.getClass().getSimpleName()
                    + " h=" + viewPager.getHeight()
                    + " top=" + viewPager.getTop()));
        }
    }

    /** Walks a page's subtree for its feed scroller and stretches it to
     * the page's full target height. Stretches the scroller if one is
     * found, otherwise the LARGEST ViewGroup in the page (the feed
     * container, whatever its class). The home feed scroller
     * (HomeScrollSpeedOptProductListView) gets an explicit pixel height:
     * MATCH_PARENT does not stick for it because its ancestors are
     * WRAP_CONTENT, so PDD re-measures it back to a shorter height every
     * layout. Other tabs' scrollers/containers keep MATCH_PARENT —
     * forcing them to a pixel height makes the profile feed vanish. */
    private static void stretchScrollerInPage(ViewGroup page, int pageTarget) {
        java.util.ArrayDeque<ViewGroup> queue = new java.util.ArrayDeque<>();
        queue.add(page);
        int seen = 0;
        ViewGroup largest = null;
        int largestH = -1;
        while (!queue.isEmpty() && seen < 100) {
            ViewGroup g = queue.poll();
            seen++;
            if (g != page) {
                if (isScroller(g)) {
                    // Explicit height only for the home feed scroller.
                    // Other tabs' scrollers/containers keep MATCH_PARENT —
                    // forcing them to a pixel height makes the profile
                    // feed vanish.
                    if (("com.xunmeng.pinduoduo.app_default_home.widget"
                            + ".HomeScrollSpeedOptProductListView")
                            .equals(g.getClass().getName())) {
                        setExplicitHeight(g, pageTarget);
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "pdd home scroller: "
                                + g.getClass().getSimpleName()
                                + " h=" + g.getHeight()
                                + " -> " + pageTarget);
                    } else {
                        stretchToBottom(g, pageTarget);
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "pdd scroller: "
                                + g.getClass().getSimpleName()
                                + " h=" + g.getHeight()
                                + " -> " + pageTarget);
                    }
                    return;
                }
                if (g.getHeight() > largestH) {
                    largestH = g.getHeight();
                    largest = g;
                }
            }
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c instanceof ViewGroup) {
                    queue.add((ViewGroup) c);
                }
            }
        }
        if (largest != null && largestH > 0) {
            stretchToBottom(largest, pageTarget);
            LiquidGlassModule.log(android.util.Log.INFO,
                    "pdd largest: "
                    + largest.getClass().getSimpleName()
                    + " h=" + largestH + " -> " + pageTarget);
        }
    }

    /** Forces a view to an explicit pixel height (plus bottomMargin 0),
     * instead of MATCH_PARENT which WRAP_CONTENT ancestors ignore on
     * re-measure. Used only for the home feed scroller. */
    private static void setExplicitHeight(View v, int heightPx) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp == null) {
            return;
        }
        boolean changed = false;
        if (lp.height != heightPx) {
            lp.height = heightPx;
            changed = true;
        }
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp =
                    (ViewGroup.MarginLayoutParams) lp;
            if (mlp.bottomMargin != 0) {
                mlp.bottomMargin = 0;
                changed = true;
            }
        }
        if (changed) {
            v.setLayoutParams(lp);
        }
    }

    /** Bounded breadth-first walk for the CustomViewPager in the subtree. */
    private static ViewGroup findPddViewPager(ViewGroup root) {
        java.util.ArrayDeque<ViewGroup> queue = new java.util.ArrayDeque<>();
        queue.add(root);
        int seen = 0;
        while (!queue.isEmpty() && seen < 200) {
            ViewGroup g = queue.poll();
            seen++;
            if (g.getClass().getName().contains("ViewPager")) {
                return g;
            }
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c instanceof ViewGroup) {
                    queue.add((ViewGroup) c);
                }
            }
        }
        return null;
    }

    /**
     * Gives every scrolling view in the subtree room to scroll its last row clear
     * of the floating pill, with {@code clipToPadding=false} so rows still render
     * through the padded band — i.e. behind and below the pill.
     */
    private static void padScrollersBottom(ViewGroup root, int pad, int depth) {
        // Depth 24, not 12 (v0.1.3): Taobao's 我的 feed scroller sits
        // deeper than 12 under DinamicX containers; never reached, it
        // kept the app's own docked-bar padding with clipToPadding on,
        // which showed as a blank band above the pill. Short subtrees
        // are pruned below so the deeper walk stays cheap.
        if (depth > 24) {
            return;
        }
        for (int i = 0; i < root.getChildCount(); i++) {
            View c = root.getChildAt(i);
            if (isCartRoot(c)) {
                continue; // Unicorn surface: no native scrollers inside
            }
            // ViewPager2 is backed by a RecyclerView, but that RecyclerView is
            // only the horizontal page host. Treating it as the page scroller
            // stops the walk here and leaves QQ's real BounceScrollView several
            // levels below untouched. Pass through pager RecyclerViews and pad
            // the first actual scrolling container inside each page instead.
            if (isViewPagerRecycler(c)) {
                padScrollersBottom((ViewGroup) c, pad, depth + 1);
            } else if (isScroller(c)
                    && c.getHeight() >= root.getHeight() / 3) {
                // Only full-page scrollers: padding a horizontal
                // carousel or a short nested list with the pill reserve
                // blanks its bottom for nothing.
                ViewGroup sv = (ViewGroup) c;
                if (LiquidGlassModule.app() == HostApp.TAOBAO
                        && hasNestedFeedScroller(sv)) {
                    // 我的 page (probe v0.2): outer MTPtrRecyclerView
                    // [1440x3144] wraps a fixed-height inner feed
                    // NestedScrollRecyclerView [1440x2711]. Padding
                    // the outer (308 = bottomReserve, exactly) only
                    // extends its scroll range into an empty padding
                    // band — scroll down a little and the feed ends
                    // in a blank strip. Undo our outer pad, untrack
                    // it, and pad the inner feed instead so its last
                    // row clears the pill and rows render through.
                    if (pad > 0 && sv.getPaddingBottom() == pad) {
                        sv.setClipToPadding(false);
                        sv.setPadding(sv.getPaddingLeft(),
                                sv.getPaddingTop(), sv.getPaddingRight(), 0);
                    }
                    untrackPaddedScroller(sv);
                    if (!sNestedFeedLogged) {
                        sNestedFeedLogged = true;
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "nested feed: outer "
                                + sv.getClass().getSimpleName()
                                + " unpadded, inner feed padded " + pad);
                    }
                    padScrollersBottom(sv, pad, depth + 1);
                    continue;
                }
                // QQ's Dynamic page nests its real feed RecyclerView several
                // containers below the page root and still measures it to the
                // old docked bar. Its parent owns that reserve as bottom padding,
                // so remove it before stretching the feed itself. Only touch a
                // top-anchored scroller; title-offset lists keep their origin.
                int parentHeight = root.getHeight();
                if (LiquidGlassModule.app() == HostApp.PDD
                        || LiquidGlassModule.app() == HostApp.TAOBAO) {
                    // PDD's feed starts below the search bar (top > 8), so
                    // the top-anchored guard above would skip the stretch
                    // and the list would stay short. For PDD drop the
                    // parent's bottom reserve outright and stretch the list
                    // to the parent's bottom whatever its top (the top
                    // stays where it is; only the bottom extends).
                    if (root.getPaddingBottom() > 0) {
                        root.setClipToPadding(false);
                        root.setPadding(root.getPaddingLeft(),
                                root.getPaddingTop(), root.getPaddingRight(), 0);
                    }
                    if (parentHeight > 0
                            && parentHeight - c.getBottom() > 8) {
                        stretchToBottom(c, parentHeight);
                        if (!sFeed2Logged) {
                            sFeed2Logged = true;
                            LiquidGlassModule.log(android.util.Log.INFO,
                                    "pdd expand: stretched "
                                    + c.getClass().getSimpleName()
                                    + " top=" + c.getTop()
                                    + " bottom=" + c.getBottom()
                                    + " parentH=" + parentHeight);
                        }
                    }
                } else if (c.getTop() <= 8
                        && parentHeight - c.getBottom() > 8) {
                    dropParentBottomReserve(root, c);
                    stretchToBottom(c, parentHeight);
                    keepStretchedToBottom(c);
                }
                // clipToPadding is re-asserted even when the amount already
                // matches: WeChat turns it back on, and with it on the padded
                // band goes blank instead of showing rows through the glass.
                if (sv.getClipToPadding()) {
                    sv.setClipToPadding(false);
                }
                // Ancestors clipping to their padding would still blank
                // the padded band even with the scroller itself open.
                for (android.view.ViewParent ap = sv.getParent();
                        ap instanceof ViewGroup;
                        ap = ap.getParent()) {
                    ViewGroup ag = (ViewGroup) ap;
                    if (ag.getClipToPadding()) {
                        ag.setClipToPadding(false);
                    }
                    if (ag == sPagerRef.get()) {
                        break;
                    }
                }
                if (sv.getPaddingBottom() != pad
                        && !padFightSurrendered(sv)) {
                    sv.setPadding(sv.getPaddingLeft(), sv.getPaddingTop(),
                            sv.getPaddingRight(), pad);
                }
                // Track even when pad is 0 (PDD's feed expand). A 0 pad
                // still needs the per-frame re-assert or PDD puts its
                // bottom reserve back on a layout pass.
                if (pad >= 0) {
                    sScrollerPad = pad;
                    trackPaddedScroller(sv);
                }
            } else if (c instanceof ViewGroup
                    && c.getVisibility() == View.VISIBLE
                    && (depth < 2 || c.getHeight() >= root.getHeight() / 4
                            || c.getHeight() == 0)) {
                // Prune short subtrees (feed cards, headers): a
                // full-page scroller cannot live inside one.
                padScrollersBottom((ViewGroup) c, pad, depth + 1);
            }
        }
    }

    /** The RecyclerView used internally by ViewPager2 scrolls between pages. */
    private static boolean isViewPagerRecycler(View v) {
        if (!(v instanceof ViewGroup)) {
            return false;
        }
        for (Class<?> k = v.getClass(); k != null; k = k.getSuperclass()) {
            if ("androidx.viewpager2.widget.ViewPager2$RecyclerViewImpl"
                    .equals(k.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Recognises scrolling containers without compile-time access to androidx,
     * walking the superclass chain so WeChat's own subclasses match too.
     */
    private static boolean isScroller(View v) {
        if (!(v instanceof ViewGroup)) {
            return false;
        }
        if (v instanceof android.widget.ScrollView
                || v instanceof android.widget.AbsListView) {
            return true;
        }
        for (Class<?> k = v.getClass(); k != null; k = k.getSuperclass()) {
            String n = k.getName();
            if ("androidx.recyclerview.widget.RecyclerView".equals(n)
                    || "androidx.core.widget.NestedScrollView".equals(n)) {
                return true;
            }
        }
        return false;
    }

    /** Lets the droplet's overflow escape every ancestor up to the content view. */
    private static void unclipAncestors(ViewGroup from) {
        ViewGroup v = from;
        for (int i = 0; i < 12 && v != null; i++) {
            v.setClipChildren(false);
            v.setClipToPadding(false);
            if (v.getId() == android.R.id.content) {
                return;
            }
            android.view.ViewParent p = v.getParent();
            v = p instanceof ViewGroup ? (ViewGroup) p : null;
        }
    }

    /** Finds the app-owned icon view inside one tab. */
    private static View findTabIcon(View v) {
        // Field first where the app exposes one: PDD's icon is a plain
        // ImageView that no class test can single out, but the tab item's own
        // tabImageView field names it exactly.
        View viaField = TabBarBridge.tabIconViaField(v);
        if (viaField != null) {
            return viaField;
        }
        HostApp app = LiquidGlassModule.app();
        if (app != null && app.isTabIconClass(v.getClass().getName())) {
            return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findTabIcon(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * Width of the widest visible leaf inside a tab column.
     *
     * <p>Measuring the column with an UNSPECIFIED spec is not dependable on its
     * own. WeChat's tab is a RelativeLayout wrapping a chain of MATCH_PARENT
     * children, and a MATCH_PARENT child under an unspecified parent resolves to
     * an UNSPECIFIED spec of size zero — so what comes back is whatever that
     * chain collapses to rather than the label's own width, and the pill ends up
     * hugging a value several times too small. The row is already laid out by the
     * time this runs and its leaves — the icon and the label — carry their real
     * widths, so they are read straight off instead.
     *
     * <p>Only visible leaves count: the unread badge and the red dot sit at
     * INVISIBLE rather than GONE, so they are still laid out, and they are wide
     * enough to stretch the column if allowed to.
     */
    private static int leafContentWidth(View v) {
        if (v.getVisibility() != View.VISIBLE) {
            return 0;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int widest = 0;
            for (int i = 0; i < g.getChildCount(); i++) {
                widest = Math.max(widest, leafContentWidth(g.getChildAt(i)));
            }
            return widest;
        }
        // A MATCH_PARENT leaf is only ever as wide as the column it was handed,
        // so it says nothing about what is drawn inside it. QQ's icon is one —
        // it fills the whole 305px column while the glyph in it is about 55px —
        // and counting it would size every column to the screen quarter it
        // already had, which is the opposite of hugging the content.
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null && lp.width == ViewGroup.LayoutParams.MATCH_PARENT) {
            return 0;
        }
        if (v.getClass().getName().endsWith("TabDragAnimationView")) {
            // QQ probe: the icon view fills the whole cell (self-drawn
            // glyph, padding inside); its laid-out width is the cell
            // width, not content, and counting it hugs the pill to
            // nearly full screen. The label leaf sizes the cell.
            return 0;
        }
        return v.getWidth();
    }

    /**
     * Replaces the app's equal-weight tab columns with fixed, content-sized ones.
     *
     * <p>Both apps give each tab {@code LinearLayout.LayoutParams(0, h, weight=1)}
     * — WeChat in its own layout, QQ by way of {@code TabWidget.addView} — which
     * only makes sense when the bar spans the screen. For a floating pill the
     * width has to come from the content instead, mirroring KernelSU, where the
     * row is {@code IntrinsicSize.Min} and every tab shares the widest column's
     * width.
     */
    /**
     * Sets the host to a fixed width and centres it horizontally.
     *
     * <p>The width comes from hugContentWidth (the content-hugging width).
     * Centring is explicit: a fixed-width child in a RelativeLayout with
     * only side margins is left-aligned, not centred — the margins shift
     * it instead of narrowing it, which is why the margin approach put
     * the pill off to one side. A FrameLayout parent centres through the
     * gravity already on its params.
     *
     * <p>v0.0.29 NetEase exception: the pill shifts LEFT instead of
     * centring, reserving the mini player's same-row slot on its
     * right (edge + gap + player + edge). Width is capped to what
     * remains of the parent after that reserve (hugContentWidth
     * already caps the cells the same way, so icons shrink with
     * their cells rather than overflowing), and the left margin
     * compensates the shadow padding so the VISUAL pill edge sits
     * at the row edge margin. Every re-hug/calibration/width
     * re-assert funnels through here, so the left shift holds.
     * All other hosts keep the centred behaviour byte for byte.
     */
    private static void setHostWidthCentered(LiquidGlassHostLayout host, int widthPx) {
        boolean netease = LiquidGlassModule.app() == HostApp.NETEASE;
        float density = host.getResources()
                .getDisplayMetrics().density;
        if (netease && widthPx > 0
                && host.getParent() instanceof View
                && ((View) host.getParent()).getWidth() > 0) {
            int parentW = ((View) host.getParent()).getWidth();
            int reserve = Math.round(density
                    * (NETEASE_ROW_EDGE_DP * 2 + NETEASE_ROW_GAP_DP
                            + NETEASE_PLAYER_W_DP));
            // Visual pill width = host width - 2*shadowPad; the
            // reserve is visual, so the host may exceed it by the
            // shadow padding on both sides.
            int maxHostW = parentW - reserve + host.shadowPad() * 2;
            if (maxHostW > 0 && widthPx > maxHostW) {
                widthPx = maxHostW;
            }
        }
        if (widthPx > 0) {
            sPinnedHostWidth = widthPx;
        }
        ViewGroup.LayoutParams lp = host.getLayoutParams();
        if (lp == null) {
            return;
        }
        int wantGravity = netease ? android.view.Gravity.LEFT
                : android.view.Gravity.CENTER_HORIZONTAL;
        boolean changed = false;
        if (lp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
            int g = flp.gravity;
            // A FILL_HORIZONTAL gravity stretches the host across the
            // parent regardless of lp.width — a docked first screen
            // with a "correct" width on paper.
            if ((g & android.view.Gravity.HORIZONTAL_GRAVITY_MASK)
                    == android.view.Gravity.FILL_HORIZONTAL
                    || (netease && (g
                            & android.view.Gravity
                                    .HORIZONTAL_GRAVITY_MASK)
                            != android.view.Gravity.LEFT)) {
                flp.gravity = (g & ~android.view.Gravity.HORIZONTAL_GRAVITY_MASK)
                        | wantGravity;
                changed = true;
            }
        }
        if (lp instanceof android.widget.LinearLayout.LayoutParams) {
            android.widget.LinearLayout.LayoutParams llp =
                    (android.widget.LinearLayout.LayoutParams) lp;
            if (llp.gravity != wantGravity) {
                llp.gravity = wantGravity;
                changed = true;
            }
        }
        if (netease && lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp =
                    (ViewGroup.MarginLayoutParams) lp;
            int wantLeft = Math.round(density * NETEASE_ROW_EDGE_DP)
                    - host.shadowPad();
            if (mlp.leftMargin != wantLeft) {
                mlp.leftMargin = wantLeft;
                changed = true;
            }
            if (mlp.rightMargin != 0) {
                mlp.rightMargin = 0;
                changed = true;
            }
            // ConstraintLayout parents anchor by constraints, not
            // gravity: bias 0 pins the fixed-width host to the
            // start constraint so the left margin decides.
            if (lp.getClass().getName().contains("ConstraintLayout")) {
                try {
                    java.lang.reflect.Field bias = lp.getClass()
                            .getField("horizontalBias");
                    if (bias.getFloat(lp) != 0f) {
                        bias.setFloat(lp, 0f);
                        changed = true;
                    }
                } catch (Throwable ignored) {
                    // Gravity/margin route already applied.
                }
            }
        }
        if (lp.width != widthPx) {
            lp.width = widthPx;
            changed = true;
        }
        if (lp instanceof android.widget.RelativeLayout.LayoutParams) {
            android.widget.RelativeLayout.LayoutParams rlp =
                    (android.widget.RelativeLayout.LayoutParams) lp;
            int[] rules = rlp.getRules();
            if (netease) {
                if (rules[android.widget.RelativeLayout
                        .CENTER_HORIZONTAL] != 0) {
                    rlp.removeRule(android.widget.RelativeLayout
                            .CENTER_HORIZONTAL);
                    changed = true;
                }
                if (rules[android.widget.RelativeLayout
                        .ALIGN_PARENT_LEFT] == 0) {
                    rlp.addRule(android.widget.RelativeLayout
                            .ALIGN_PARENT_LEFT);
                    changed = true;
                }
                if (rules[android.widget.RelativeLayout
                        .ALIGN_PARENT_RIGHT] != 0) {
                    rlp.removeRule(android.widget.RelativeLayout
                            .ALIGN_PARENT_RIGHT);
                    changed = true;
                }
                if (rules[android.widget.RelativeLayout
                        .ALIGN_PARENT_START] != 0) {
                    rlp.removeRule(android.widget.RelativeLayout
                            .ALIGN_PARENT_START);
                    changed = true;
                }
                if (rules[android.widget.RelativeLayout
                        .ALIGN_PARENT_END] != 0) {
                    rlp.removeRule(android.widget.RelativeLayout
                            .ALIGN_PARENT_END);
                    changed = true;
                }
            } else {
                if (rules[android.widget.RelativeLayout.CENTER_HORIZONTAL] == 0) {
                    rlp.addRule(android.widget.RelativeLayout.CENTER_HORIZONTAL);
                    changed = true;
                }
                // A left/right anchor fights the centring rule; the bar is
                // full-width so it carries none, but drop them if they appear.
                if (rules[android.widget.RelativeLayout.ALIGN_PARENT_LEFT] != 0) {
                    rlp.removeRule(android.widget.RelativeLayout.ALIGN_PARENT_LEFT);
                    changed = true;
                }
                if (rules[android.widget.RelativeLayout.ALIGN_PARENT_RIGHT] != 0) {
                    rlp.removeRule(android.widget.RelativeLayout.ALIGN_PARENT_RIGHT);
                    changed = true;
                }
                // START/END anchors stretch exactly like LEFT/RIGHT; the
                // v0.0.10 code only dropped LEFT/RIGHT, so a host carrying
                // both START and END rules stayed full-width whatever
                // lp.width said.
                if (rules[android.widget.RelativeLayout.ALIGN_PARENT_START] != 0) {
                    rlp.removeRule(android.widget.RelativeLayout.ALIGN_PARENT_START);
                    changed = true;
                }
                if (rules[android.widget.RelativeLayout.ALIGN_PARENT_END] != 0) {
                    rlp.removeRule(android.widget.RelativeLayout.ALIGN_PARENT_END);
                    changed = true;
                }
            }
        }
        if (changed) {
            host.setLayoutParams(lp);
        }
    }

    private static int hugContentWidth(ViewGroup tabRow, float density) {
        if (tabRow == null || tabRow.getChildCount() == 0) {
            return 0;
        }
        int childCount = tabRow.getChildCount();
        int count = 0;
        int unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        int measured = 0;
        int leaf = 0;
        int slot = 0;
        for (int i = 0; i < childCount; i++) {
            View tab = tabRow.getChildAt(i);
            if (tab.getVisibility() == View.GONE) {
                continue;
            }
            count++;
            // v0.0.14: never measure height unbounded. QQ's tab
            // columns are RelativeLayouts with MATCH_PARENT children;
            // an UNSPECIFIED height measure is undefined there (the
            // width already read 737px for a 305px column) and the
            // inflated measured height fed the pill-height explosion.
            // Only the width is wanted here.
            int heightSpec = tab.getHeight() > 0
                    ? View.MeasureSpec.makeMeasureSpec(tab.getHeight(),
                            View.MeasureSpec.EXACTLY)
                    : unspecified;
            tab.measure(unspecified, heightSpec);
            measured = Math.max(measured, tab.getMeasuredWidth());
            leaf = Math.max(leaf, leafContentWidth(tab));
            slot = Math.max(slot, tab.getWidth());
        }
        if (count == 0) {
            return 0;
        }
        // An unbounded measure that comes back wider than the column the tab is
        // already laid out in has not measured content at all — it has fallen
        // over. QQ reads 737px for a 305px column, because measuring a
        // MATCH_PARENT child against UNSPECIFIED is undefined and its
        // RelativeLayout answers with something unrelated. WeChat's 105px for
        // the same 305px column is a real content width and is kept.
        if (LiquidGlassModule.app() == HostApp.QQ) {
            // QQ TabView's unbounded measure answers for the whole
            // material column, not the label; hug off the label leaf.
            measured = 0;
        }
        if (slot > 0 && measured > slot) {
            LiquidGlassModule.log(android.util.Log.INFO,
                    "unbounded measure returned " + measured + " for a " + slot
                            + "px column; using the leaf width instead");
            measured = 0;
        }
        // Whichever reads wider. Each can come back short on its own — the
        // measure when the layout will not measure unbounded, the leaves when
        // the widest thing in the tab sizes itself to the column — so the
        // maximum is the one that holds.
        int widest = Math.max(measured, leaf);
        if (widest <= 0) {
            return 0;
        }
        // WeChat's labels are narrower than KernelSU's, so hugging them exactly
        // gives a cramped 46%-wide bar. Matching KernelSU's proportions means
        // giving each column the same generous breathing room it uses (~32dp per
        // side), then capping so the pill still clears the screen edges.
        int pad = Math.round(density * 4f);
        int tabWidth = widest + Math.round(density * 32f);
        // Taobao v0.1.5: only three visible tabs （首页/消息/我的淘宝）.
        // At the four-tab column width (~279px on the probe device) the
        // pill would shrink to ~860px and read stubby, so widen each
        // column to at least 103dp (~361px at density 3.5): total
        // 3*361 + 2*14 = 1111px, close to the four-tab 1144px. Icons
        // and labels stay centred by the tab's own layout; droplet and
        // drag geometry read the laid-out tab bounds, so they follow.
        if (GlassConfig.tabMinWidthDp > 0) {
            // v0.0.1: minimum column width is user-tunable (Taobao default
            // 103dp, the v0.1.5 three-tab widening). The cap below
            // still shrinks columns to fit when 4-5 tabs are shown.
            // v0.0.14: QQ reverted to the v0.0.10 natural-width form
            // (user direction). The v0.0.11 84dp default + v0.0.12
            // pinned-exact-width formula coincided with the pill
            // height explosion; QQ now hugs content like WeChat,
            // with tabMinWidthDp as a plain minimum (default 0).
            tabWidth = Math.max(tabWidth,
                    Math.round(density * GlassConfig.tabMinWidthDp));
        }
        int screen = tabRow.getResources().getDisplayMetrics().widthPixels;
        int maxTotal = screen - Math.round(density * 24f);
        // The side inset narrows the pill, so the tabs get that much less
        // room. Without this the tabs keep their full-width size and
        // overflow the narrower pill, sticking out past its edges — the
        // margin approach cannot fix that, because hugContentWidth pins
        // each tab to a fixed width (weight 0) here.
        // v0.0.22: the old absolute cap (screen - 24dp - 2*sideInset)
        // swallowed the sliders: at the 30dp default WeChat's width
        // was already capped, so widening tabMinWidth or shrinking
        // the side inset moved nothing. Non-Taobao now treats the
        // 30dp default as the zero point (field-perfect widths
        // unchanged) and applies only the delta, below; the hard
        // cap is the screen edge minus shadow padding. Taobao
        // (frozen) keeps the old formula exactly.
        if (LiquidGlassModule.app() == HostApp.TAOBAO) {
            int sideInsetPx = Math.round(density
                    * GlassConfig.pillSideInsetDp);
            maxTotal -= sideInsetPx * 2;
            if (tabWidth * count + pad * 2 > maxTotal) {
                tabWidth = (maxTotal - pad * 2) / count;
            }
        } else {
            int hardCap = maxTotal - Math.round(density * 28f);
            if (LiquidGlassModule.app() == HostApp.NETEASE) {
                // v0.0.29: reserve the mini player's same-row
                // slot (edge + gap + player + edge) so the
                // left-shifted pill never starves it; cells
                // shrink to fit (weight or pinned alike) instead
                // of overflowing the narrower pill.
                int reserve = Math.round(density
                        * (NETEASE_ROW_EDGE_DP * 2
                                + NETEASE_ROW_GAP_DP
                                + NETEASE_PLAYER_W_DP));
                hardCap = Math.min(hardCap, screen - reserve);
            }
            if (tabWidth * count + pad * 2 > hardCap) {
                tabWidth = Math.max(0, (hardCap - pad * 2) / count);
            }
        }
        // v0.0.20 probe cell widths: QQ/PDD/WeChat cells keep their
        // original lp width=0, weight=1 and divide the pill's inner
        // width equally, shrinking with the capsule. Pinning a fixed
        // cell width (the old hug) left the last cell wider than the
        // pill's right edge — WeChat's 「我」 icon, centred in an
        // over-wide cell, was sheared in half by the pill edge, and
        // QQ/PDD cells could overflow the same way. Only Taobao
        // (frozen) keeps pinned cell widths. The pill total above is
        // unchanged, so the capsule size itself does not move.
        boolean weightCells = LiquidGlassModule.app() != HostApp.TAOBAO;
        for (int i = 0; i < childCount; i++) {
            View tab = tabRow.getChildAt(i);
            if (tab.getVisibility() == View.GONE) {
                continue;
            }
            ViewGroup.LayoutParams lp = tab.getLayoutParams();
            if (lp == null) {
                continue;
            }
            // Skip the write when nothing would change: setLayoutParams
            // forces a layout pass, and re-asserting identical widths on
            // every structure refresh is pure churn under the pill.
            boolean lpChanged;
            if (weightCells
                    && lp instanceof android.widget.LinearLayout.LayoutParams) {
                android.widget.LinearLayout.LayoutParams llp =
                        (android.widget.LinearLayout.LayoutParams) lp;
                lpChanged = lp.width != 0 || llp.weight != 1f;
                lp.width = 0;
                llp.weight = 1f;
            } else {
                lpChanged = lp.width != tabWidth;
                lp.width = tabWidth;
                if (lp instanceof android.widget.LinearLayout.LayoutParams) {
                    android.widget.LinearLayout.LayoutParams llp =
                            (android.widget.LinearLayout.LayoutParams) lp;
                    if (llp.weight != 0f) {
                        llp.weight = 0f;
                        lpChanged = true;
                    }
                }
            }
            if (lpChanged) {
                tab.setLayoutParams(lp);
            }
        }
        // Horizontal inset only. Vertical padding is the caller's: PDD
        // carries its extra pill height as symmetric top/bottom padding,
        // and zeroing it here would put the tabs back against one edge.
        // Diff-gated: setPadding with identical values still churns
        // layout on some OEM builds, and the watcher re-hugs on redraw.
        if (tabRow.getPaddingLeft() != pad
                || tabRow.getPaddingRight() != pad) {
            tabRow.setPadding(pad, tabRow.getPaddingTop(),
                    pad, tabRow.getPaddingBottom());
        }
        if (LiquidGlassModule.app() == HostApp.TAOBAO) {
            sTaobaoTabWidth = tabWidth;
        }
        if (LiquidGlassModule.app() == HostApp.TAOBAO) {
            sPinnedTabWidth = tabWidth;
        }
        // QQ/PDD/WeChat: no pinned tab width (weight cells, above).
        int total = tabWidth * count + pad * 2;
        if (LiquidGlassModule.app() != HostApp.TAOBAO) {
            // v0.0.22 side-inset delta from the 30dp default: larger
            // inset narrows the pill, smaller widens it (weight
            // cells divide whatever total results), so the slider
            // moves the pill in both directions from default.
            int sideDelta = Math.round(density
                    * (GlassConfig.pillSideInsetDp - 30));
            int hardCap = screen - Math.round(density * 24f)
                    - Math.round(density * 28f);
            if (LiquidGlassModule.app() == HostApp.NETEASE) {
                // v0.0.29: the side-inset slider must not widen
                // the pill back into the player's reserved slot.
                int reserve = Math.round(density
                        * (NETEASE_ROW_EDGE_DP * 2
                                + NETEASE_ROW_GAP_DP
                                + NETEASE_PLAYER_W_DP));
                hardCap = Math.min(hardCap, screen - reserve);
            }
            int minTotal = count * Math.round(density * 40f);
            total = Math.max(minTotal,
                    Math.min(hardCap, total - sideDelta * 2));
        }
        LiquidGlassModule.log(android.util.Log.INFO,
                "tab row hugged: content=" + widest
                        + " (measured=" + measured + " leaf=" + leaf + ")"
                        + " tabWidth=" + tabWidth
                        + " total=" + total + " screen=" + screen);
        return total;
    }

    /**
     * Keeps the glass and shadow travelling with WeChat's own bar.
     *
     * <p>WeChat slides the bar out of the way with {@code translationY} — that is
     * how it gets out of the way for the mini-program panel — and fades it with
     * alpha. Since only the bar itself was reparented into the host, those
     * properties would otherwise move the tabs while the glass and its shadow
     * stayed put. Mirroring them onto our own layers keeps the pill whole, and
     * reading rather than overwriting them leaves WeChat's animator alone.
     */
    /**
     * How much further than WeChat the bar has to travel to leave the screen,
     * as a fraction of WeChat's own travel. Zero once the pill already clears.
     */
    private static float hideShortfall(LiquidGlassHostLayout host, View tabView) {
        float travel = tabView.getHeight();
        if (travel <= 0f) {
            return 0f;
        }
        host.getLocationOnScreen(sLoc);
        // Undo the offset this very method applied, so the reference stays put.
        float pillTop = sLoc[1] - host.getTranslationY() + host.getPaddingTop();
        View root = host.getRootView();
        root.getLocationOnScreen(sLoc);
        float need = sLoc[1] + root.getHeight() - pillTop;
        return Math.max(0f, need / travel - 1f);
    }

    private static void followBarOffset(LiquidGlassHostLayout host) {
        View tabView = sTabViewRef.get();
        if (tabView == null) {
            return;
        }
        // Both apps repaint the bar's own background when the theme changes —
        // QQ through its skin engine, which hands the bar a fresh opaque
        // drawable and would bury the glass under it. Nothing announces that,
        // so it is re-checked here; the common case is a null field read.
        if (tabView.getBackground() != null) {
            stripSolidBackgrounds(tabView);
        }
        if (ownWindowInsets()) {
            // PDD animates its bar's translationY while the feed scrolls —
            // full-height excursions, back and forth (the 1.0.3 diagnostics:
            // barTy flapping 0 ↔ 193 while the host never moved). Docked,
            // that is the app's own elasticity; inside a floating pill it
            // reads as the bar falling out of the glass. The pill is a fixed
            // navigation surface, so inside it the bar's position and
            // opacity belong to the host: pin both, every frame.
            if (tabView.getTranslationY() != 0f) {
                tabView.setTranslationY(0f);
            }
            if (tabView.getAlpha() != 1f) {
                tabView.setAlpha(1f);
            }
        }
        float ty = tabView.getTranslationY();
        float alpha = tabView.getAlpha();
        boolean gone = tabView.getVisibility() != View.VISIBLE;

        // WeChat slides its bar down by exactly its own height, which was enough
        // to clear the bottom of the screen when the bar sat flush against it.
        // The pill floats above that, so the same travel leaves a slice of it
        // still showing when WeChat gives up and hides the bar outright — it
        // vanishes mid-slide. The shortfall is added to the host rather than to
        // the glass: the tab icons are carried by WeChat's own translation, and
        // moving the glass alone would slide it out from under them.
        // Only worth computing while the bar is actually moving.
        if (ownWindowInsets()) {
            // Held at zero for PDD while its bar's scroll-linked translations
            // exist (proven by the 1.0.3 field test): the shortfall scaling
            // below exists for WeChat's deliberate full-height hide, and on
            // the 1.0.2 field test the whole pill visibly bobbed over the
            // feed while scrolling. The glass and droplet still mirror the
            // bar's own translation, so a genuine hide still reads; only the
            // host's extra travel is frozen out. The only Y allowed is
            // pinPillAnchor's counter-translation cancelling a transient
            // parent-height flap on tab switch.
            host.setTranslationY(sAnchorCompY);
        } else {
            host.setTranslationY(ty == 0f ? 0f : hideShortfall(host, tabView) * ty);
        }

        View glass = sGlassRef.get();
        if (glass != null && glass.getTranslationY() != ty) {
            glass.setTranslationY(ty);
        }
        View droplet = sDropletRef.get();
        if (droplet != null) {
            droplet.setTranslationY(sDropletBaseY + ty);
            droplet.setAlpha(gone ? 0f : alpha);
        }
        if (glass != null) {
            glass.setAlpha(gone ? 0f : alpha);
        }
        host.setShadowOffsetY(gone ? Float.MAX_VALUE : ty, alpha);
    }

    /** Puts a layer back to GONE if the app re-showed it; reports once. */
    private static void holdHidden(View v, boolean report) {
        if (v == null || v.getVisibility() == View.GONE) {
            return;
        }
        v.setVisibility(View.GONE);
        if (report && !sBlurRelit) {
            sBlurRelit = true;
            LiquidGlassModule.log(android.util.Log.INFO,
                    "the app re-lit its own blur layer; holding it hidden");
        }
    }

    /**
     * Keeps QQ's docked-bar chrome hidden even when a skin refresh replaces it.
     *
     * <p>Day/night switches can build the replacement blur wrapper as GONE and
     * make it visible only after our install pass. Remembering only the layer
     * that happened to be visible during install therefore loses the new
     * wrapper. Re-scan the small sibling list before every draw so both a
     * re-shown instance and a replacement instance are caught before rendering.
     */
    private static void holdOwnBarChromeHidden(LiquidGlassHostLayout host) {
        HostApp app = LiquidGlassModule.app();
        if (app != null && app.hiddenSiblings.length > 0
                && host.getParent() instanceof ViewGroup) {
            // Probe: QQBlurViewWrapper (1440x225) is a background layer,
            // not part of the pill height, and may sit beside an
            // ancestor of the bar rather than the bar itself — scan the
            // ancestor chain's children, not one parent only.
            ViewGroup level = (ViewGroup) host.getParent();
            for (int depth = 0; depth < 4 && level != null; depth++) {
                for (int i = 0; i < level.getChildCount(); i++) {
                    View c = level.getChildAt(i);
                    if (c != host
                            && app.isHiddenSibling(c.getClass().getName())) {
                        sBlurLayerRef = new WeakReference<>(c);
                        holdHidden(c, true);
                    }
                }
                level = level.getParent() instanceof ViewGroup
                        ? (ViewGroup) level.getParent() : null;
            }
        } else {
            holdHidden(sBlurLayerRef.get(), true);
        }
        View tabViewNow = sTabViewRef.get();
        if (tabViewNow != null) {
            hideBlurInSubtree(tabViewNow, 0);
        }
        HostApp appNow = LiquidGlassModule.app();
        if (appNow != null && appNow.isNewProbeApp()
                && host.getParent() instanceof ViewGroup) {
            hideNewAppChrome((ViewGroup) host.getParent(), host);
            // v0.0.29: hold Cainiao's wrapper band transparent
            // even if the host repaints it (no-op for others).
            clearCainiaoBottomBand(host);
        }
        View hairline = sHairlineRef.get();
        if (hairline != null) {
            if (app == HostApp.PDD || app == HostApp.TAOBAO) {
                // Divider stays present (back-press branch) but invisible.
                if (hairline.getAlpha() != 0f) {
                    hairline.setAlpha(0f);
                }
            } else {
                holdHidden(hairline, false);
            }
        }
    }

    /**
     * Tracks the selected tab and the visible pager page once per frame.
     *
     * <p>Both have to be polled rather than hooked: {@code setTo(int)} does not
     * fire on tab taps, and the pager scrolls between fixed child offsets instead
     * of restacking them, so nothing notifies us when the page under the glass
     * changes.
     */
    /**
     * Holds the navigation bar transparent.
     *
     * <p>WeChat's chat screen opens inside LauncherUI and paints the navigation
     * bar opaque on its way in, then leaves it that way — which puts a solid
     * strip back over the content the pill floats above. Nothing tells us when
     * that happens (no Activity change, no relayout), so it is simply checked
     * whenever the bar draws; the read is a field access and the write only
     * happens when WeChat has actually changed it.
     */
    private static WeakReference<View> sNavBgRef = new WeakReference<>(null);
    private static int sNavBgId = -1;

    /** The DecorView's navigation-bar backdrop, looked up by its framework id. */
    private static View navBarBackground(View decor) {
        View v = sNavBgRef.get();
        if (v != null && v.getParent() != null
                && v.getRootView() == decor.getRootView()) {
            return v;
        }
        if (sNavBgId == -1) {
            sNavBgId = decor.getResources().getIdentifier(
                    "navigationBarBackground", "id", "android");
        }
        if (sNavBgId == 0) {
            return null;
        }
        v = decor.findViewById(sNavBgId);
        sNavBgRef = new WeakReference<>(v);
        return v;
    }

    /**
     * Keeps the navigation bar from covering the content.
     *
     * <p>WeChat's chat screen opens inside LauncherUI — no Activity change, no
     * window focus change — and paints the navigation bar opaque on its way in,
     * leaving it that way on the way out. That is the strip that reappears at
     * the bottom: the system bar drawn over content that already reaches the
     * edge, not a layout gap.
     *
     * <p>Setting the colour back is no use here. On HyperOS the value reads
     * straight back as WeChat's, so the write never lands. The bar's backdrop is
     * an ordinary View inside the DecorView though, and hiding that is entirely
     * ours to do — and it holds, because the DecorView has to run a draw pass to
     * show it again, and this runs first in every one of them.
     */
    private static void keepNavBarClear() {
        if (ownWindowInsets()) {
            // Taobao sizes its frame to end above the navigation strip and
            // manages its own window flags per tab page (the same reason
            // extendUnderNavBar is disabled for it). Forcing
            // LAYOUT_HIDE_NAVIGATION here every frame fights that: the
            // window grows under the gesture bar, the next tab switch
            // re-applies Taobao's own flags and the parent shrinks back
            // (3144 <-> 3200 on the field device), so the bottom-anchored
            // pill visibly jumps up and settles again on every switch
            // (v0.1.0 field report). Leave Taobao's window alone; the pill
            // anchors to the frame's own bottom, where the stock bar sat.
            return;
        }
        Activity a = sActivityRef.get();
        HostApp app = LiquidGlassModule.app();
        if (a == null || app == null || !isMainActivity(app, a)) {
            return; // main-interface window only, never a secondary page
        }
        View decor = a.getWindow().getDecorView();
        if (imeVisible(decor)) {
            // Keyboard up (chat inside the main window): do not force
            // window flags or hide system-bar views — QQ/WeChat move
            // their input bar with the IME and our per-frame forcing
            // fought that, leaving the input box under the keyboard
            // (v0.0.11 field report).
            return;
        }
        View navBg = navBarBackground(decor);
        if (navBg != null && navBg.getVisibility() != View.GONE) {
            navBg.setVisibility(View.GONE);
        }
        // Checked separately: losing this flag shrinks the window back above the
        // gesture bar, which is a real gap rather than something drawn over.
        int vis = decor.getSystemUiVisibility();
        if ((vis & View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION) == 0) {
            decor.setSystemUiVisibility(
                    vis | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    /**
     * Cheap fingerprint of the row topology and title layout mode.
     *
     * <p>Measured geometry is deliberately excluded because it changes on every
     * layout. LayoutParams identity and the equal-weight bit are retained: QQ's
     * Material bar can reuse the same TabViews while replacing their content or
     * restoring {@code width=0, weight=1}, and either transition must re-hug the
     * existing row.
     */
    private static int tabStructureSignature(ViewGroup tabRow) {
        if (tabRow == null) {
            return 0;
        }
        int signature = System.identityHashCode(tabRow);
        signature = signature * 31 + tabRow.getVisibility();
        signature = signature * 31 + tabRow.getChildCount();
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View tab = tabRow.getChildAt(i);
            signature = signature * 31 + System.identityHashCode(tab);
            signature = signature * 31 + tab.getVisibility();
            if (LiquidGlassModule.app() == HostApp.TAOBAO) {
                // Taobao toggles inner children on every tab switch (the
                // home tab's 猜你喜欢 overlay, badge TextViews) and the
                // TabWidget may hand out fresh LayoutParams. Counting
                // those made every switch look like a topology change and
                // triggered a full re-hug + relayout of the pill — part
                // of the v0.1.0 "bar jumps on switch" report. For Taobao
                // only the row/tab identity and tab visibility (the
                // hidden 视频 tab) count as structure.
                continue;
            }
            ViewGroup.LayoutParams lp = tab.getLayoutParams();
            signature = signature * 31 + System.identityHashCode(lp);
            boolean equalWeight = lp != null && lp.width == 0;
            if (lp instanceof android.widget.LinearLayout.LayoutParams) {
                equalWeight |= ((android.widget.LinearLayout.LayoutParams) lp).weight != 0f;
            }
            signature = signature * 31 + (equalWeight ? 1 : 0);
            if (tab instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) tab;
                signature = signature * 31 + group.getChildCount();
                for (int j = 0; j < group.getChildCount(); j++) {
                    View child = group.getChildAt(j);
                    signature = signature * 31 + System.identityHashCode(child);
                    signature = signature * 31 + child.getVisibility();
                }
            }
        }
        return signature;
    }

    /**
     * Watches QQ's runtime-configurable tabs without measuring on every frame.
     *
     * <p>The actual repair is posted out of pre-draw: it changes LayoutParams and
     * must be allowed to trigger a clean layout pass. Returning {@code true}
     * tells the selection watcher to wait until the new row is rebound.
     */
    private static boolean scheduleTabStructureRefreshIfNeeded(
            LiquidGlassHostLayout host) {
        View tabView = sTabViewRef.get();
        if (!(tabView instanceof ViewGroup)) {
            return false;
        }
        ViewGroup current = TabBarBridge.findTabRow((ViewGroup) tabView);
        if (current == null || current.getVisibility() != View.VISIBLE
                || TabBarBridge.tabCount(current) == 0) {
            // QQ briefly detaches/empties Material's indicator while applying
            // the setting. Keep the old binding untouched and retry next frame
            // — but not indefinitely: a row that never comes back would
            // otherwise hold this method's `true` forever, and with it the
            // selection watcher and the droplet.
            ViewGroup bound = sTabRowRef.get();
            boolean boundUsable = bound != null && bound.isAttachedToWindow()
                    && bound.getVisibility() == View.VISIBLE
                    && TabBarBridge.tabCount(bound) > 0;
            if (boundUsable) {
                sTabRowEmptySinceMs = 0L;
                return true;
            }
            long now = android.os.SystemClock.uptimeMillis();
            if (sTabRowEmptySinceMs == 0L) {
                sTabRowEmptySinceMs = now;
            }
            return now - sTabRowEmptySinceMs < TAB_ROW_EMPTY_GIVE_UP_MS;
        }
        sTabRowEmptySinceMs = 0L;
        if (sTabStructureRefreshPosted) {
            return true;
        }
        int signature = tabStructureSignature(current);
        if (current == sTabRowRef.get() && signature == sTabStructureSignature) {
            return false;
        }
        sTabStructureRefreshPosted = true;
        host.post(() -> refreshTabStructure(host));
        return true;
    }

    /** Re-hugs and rebinds a bottom bar after its tab topology changes. */
    private static void refreshTabStructure(LiquidGlassHostLayout host) {
        try {
            if (host != sHostRef.get() || host.getParent() == null) {
                return;
            }
            View tabView = sTabViewRef.get();
            if (!(tabView instanceof ViewGroup)) {
                return;
            }
            ViewGroup tabRow = TabBarBridge.findTabRow((ViewGroup) tabView);
            if (tabRow == null || tabRow.getVisibility() != View.VISIBLE
                    || TabBarBridge.tabCount(tabRow) == 0) {
                return;
            }

            // Newly created Material TabViews bring QQ's own backgrounds and
            // equal-weight widths and docked height back with them. Apply the
            // same treatment as the initial install, then resize the already-live
            // host around the row.
            TabBarBridge.hideConfiguredTabs(tabRow);
            stripSolidBackgrounds(tabView);
            TabBarBridge.tagTabIcons(tabRow);
            centerPddTabContent(tabRow);
            maintainWeChatIconCentering(tabRow);
            disableTabWidgetStrips(tabView);
            dropNavReserve(tabView);
            ViewGroup.LayoutParams tabLp = tabView.getLayoutParams();
            if (!legacyGeometry() && tabLp != null && sBarHeight > 0
                    && tabLp.height != sBarHeight) {
                tabLp.height = sBarHeight;
                tabView.setLayoutParams(tabLp);
            }
            float density = host.getResources().getDisplayMetrics().density;
            int barWidth = hugContentWidth(tabRow, density);
            if (barWidth <= 0) {
                return; // not laid out yet; leave the old signature so we retry
            }
            int desired = barWidth + host.shadowPad() * 2;
            if (host.getParent() instanceof View
                    && ((View) host.getParent()).getWidth() > 0) {
                desired = Math.min(desired,
                        ((View) host.getParent()).getWidth());
            }
            // Ignore sub-4px re-hug differences: applying them relayouts
            // the whole pill for a change nobody can see, and a refresh
            // landing mid tab-switch reads as the bar jumping.
            ViewGroup.LayoutParams hostLpNow = host.getLayoutParams();
            if (hostLpNow == null
                    || Math.abs(hostLpNow.width - desired) > 4) {
                setHostWidthCentered(host, desired);
            }

            sTabRowRef = new WeakReference<>(tabRow);
            sTabStructureSignature = tabStructureSignature(tabRow);
            View droplet = sDropletRef.get();
            if (droplet instanceof DropletPanel) {
                ((DropletPanel) droplet).setTabRow(tabRow);
            }
            if (sDrag != null) {
                sDrag.setTabRow(tabRow);
            } else if (droplet instanceof DropletPanel
                    && sGlassRef.get() instanceof LiquidGlassPanel) {
                // Self-heal: a drag controller that never got created at
                // install time is created here instead of staying missing.
                sDrag = new DropletDragController(
                        (DropletPanel) droplet, tabRow, density);
                sDrag.setPill((LiquidGlassPanel) sGlassRef.get());
                sDrag.setHost(host);
                host.setDragHandler(sDrag);
                LiquidGlassModule.log(android.util.Log.INFO,
                        "drag controller attached on structure refresh");
            }

            // The next pre-draw runs after the requested layout and snaps the
            // droplet to the selected tab using the new geometry.
            sLastIndex = -1;
            tabRow.requestLayout();
            tabView.requestLayout();
            host.requestLayout();
            LiquidGlassModule.log(android.util.Log.INFO,
                    "tab structure rebound: row=" + tabRow.getClass().getName()
                            + " children=" + tabRow.getChildCount()
                            + " hostWidth=" + host.getWidth()
                            + " barHeight=" + sBarHeight);
        } catch (Throwable t) {
            LiquidGlassModule.logErr("tab structure refresh failed", t);
        } finally {
            sTabStructureRefreshPosted = false;
        }
    }

    /**
     * QQ's skin refresh restores the docked bar's navigation padding without
     * rebuilding the tab row. Topology fingerprints deliberately ignore
     * geometry, so hold this small invariant separately on the pre-draw path.
     */
    private static boolean restoreBarContentHeight(LiquidGlassHostLayout host) {
        View tabView = sTabViewRef.get();
        if (tabView == null) {
            return false;
        }
        boolean changed = dropNavReserve(tabView) > 0;
        if (probeGeometry()) {
            // v0.0.22: keep the symmetric extra-height padding (0 at
            // the default slider value), not a forced zero that
            // would swallow a tuned height on the next frame.
            float density = tabView.getResources()
                    .getDisplayMetrics().density;
            int extraPad = tunedExtraPadPx(density);
            if (tabView.getPaddingTop() != extraPad
                    || tabView.getPaddingBottom() != extraPad) {
                tabView.setPadding(tabView.getPaddingLeft(), extraPad,
                        tabView.getPaddingRight(), extraPad);
                changed = true;
            }
        }
        if (legacyGeometry()) {
            // Taobao frozen: never pin its tab/host height.
            if (changed) {
                tabView.requestLayout();
                host.requestLayout();
            }
            return changed;
        }
        if (sBarHeightCap > 0 && sBarHeight > sBarHeightCap) {
            sBarHeight = sBarHeightCap;
            changed = true;
        }
        ViewGroup.LayoutParams lp = tabView.getLayoutParams();
        if (lp != null && sBarHeight > 0 && lp.height != sBarHeight) {
            lp.height = sBarHeight;
            tabView.setLayoutParams(lp);
            changed = true;
        }
        // v0.0.14: host height pinned exactly, same as install.
        ViewGroup.LayoutParams hostLp = host.getLayoutParams();
        if (hostLp != null && sBarHeight > 0) {
            int targetHostH = sBarHeight + host.shadowPad() * 2;
            if (hostLp.height != targetHostH) {
                hostLp.height = targetHostH;
                host.setLayoutParams(hostLp);
                changed = true;
            }
        }
        if (changed) {
            tabView.requestLayout();
            host.requestLayout();
            LiquidGlassModule.log(android.util.Log.INFO,
                    "bar content height restored after host relayout: "
                            + sBarHeight);
        }
        return changed;
    }

    /** True when the tuning UI changed a value since the pill was installed. */
    private static boolean configChanged() {
        return sAppliedBarOffsetDp != -1
                && (GlassConfig.barOffsetDp != sAppliedBarOffsetDp
                        || GlassConfig.pillExtraHeightDp != sAppliedPillExtraHeightDp
                        || GlassConfig.pillSideInsetDp != sAppliedPillSideInsetDp
                        || GlassConfig.tabMinWidthDp != sAppliedTabMinWidthDp);
    }

    /**
     * Re-applies barOffsetDp / pillExtraHeightDp / pillSideInsetDp to a live
     * pill after the user changes them in the About tuning UI. Runs on the
     * already-installed path of tryInstall, right after GlassConfig.load()
     * refreshed the values on home onResume — no reinstall, no force-stop.
     *
     * <p>The pill height is linear in the extra height (barHeight is the
     * measured tab content plus the extra), so the height moves by the
     * pixel delta between the old and new extra; the tabs are then
     * re-centred in the new height the same way install does. The
     * per-frame restoreBarContentHeight enforces the new sBarHeight from
     * here on. The bottom offset is set directly on the host's
     * MarginLayoutParams (see the note in step 1). The side inset narrows
     * the pill through a re-hug: hugContentWidth reserves the inset from
     * the room the tabs may use, so the tabs shrink to fit, and the host
     * is re-centred on its new width — side margins on a fixed-width
     * child only shift it, and the tabs keep their fixed widths.
     */
    private static void reapplyTunedConfig() {
        LiquidGlassHostLayout host = sHostRef.get();
        View tabView = sTabViewRef.get();
        if (host == null || tabView == null || !host.isAttachedToWindow()) {
            return;
        }
        Context ctx = tabView.getContext();
        float density = ctx.getResources().getDisplayMetrics().density;
        // 1. barOffsetDp -> host bottom margin. Do NOT use
        // syncHostBottomInset here: it only handles FrameLayout.LayoutParams,
        // and PDD's parent is a RelativeLayout, so the host carries
        // RelativeLayout.LayoutParams and that call is a no-op — which is
        // why the offset only moved after a restart. Set the margin
        // directly, with the same formula install uses for PDD
        // (bottomOffset - shadowPad, no navigation inset: PDD manages its
        // own insets and extendUnderNavBar is false for it).
        int bottomOffset = Math.round(density * GlassConfig.barOffsetDp);
        // v0.0.22: match install/calibration — WeChat/QQ margins
        // include the navigation inset. Omitting it here made the
        // offset slider jump the pill down by the inset and the
        // anchor pin then held the wrong margin.
        int margin = bottomOffset - host.shadowPad()
                + ((LiquidGlassModule.app() == HostApp.WECHAT
                        || LiquidGlassModule.app() == HostApp.QQ)
                        ? Math.max(0, sNavigationInset) : 0);
        ViewGroup.LayoutParams raw = host.getLayoutParams();
        if (raw instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) raw;
            if (mlp.bottomMargin != margin) {
                mlp.bottomMargin = margin;
                host.setLayoutParams(mlp);
                host.requestLayout();
            }
            // A deliberate config change re-pins the anchor.
            sPinnedBottomMargin = margin;
            sPinnedBottomMarginSet = true;
        }
        // 2. pillExtraHeightDp -> pill height. v0.0.22: this was
        // gated to !legacy && !probe, i.e. only WeChat — QQ/PDD
        // (probe) and Taobao (legacy) sliders did nothing at all.
        // Now every non-Taobao host recomputes the tuned height
        // from its stored baseline (default 12dp = zero delta,
        // floored so labels stay inside); Taobao stays frozen.
        if (!legacyGeometry() && sBaseBarHeight > 0) {
            int newBarHeight = tunedBarHeight(sBaseBarHeight, density);
            if (newBarHeight > 0 && newBarHeight != sBarHeight) {
                sBarHeight = newBarHeight;
                sBarHeightCap = Math.max(sBarHeightCap, newBarHeight);
                if (probeGeometry()) {
                    int extraPad = tunedExtraPadPx(density);
                    tabView.setPadding(tabView.getPaddingLeft(),
                            extraPad, tabView.getPaddingRight(),
                            extraPad);
                }
                restoreBarContentHeight(host);
            }
        }
        // 3. pillSideInsetDp -> narrower pill. Re-hug: hugContentWidth
        // now reserves the side inset from the room the tabs may use, so
        // the tabs shrink to fit the narrower pill instead of overflowing
        // it, and the host is re-centred on its new width. The droplet is
        // re-placed by the per-frame maintainDropletGeometry once the tab
        // width changes (see there).
        ViewGroup tabRowSide = sTabRowRef.get();
        if (tabRowSide != null) {
            int barWidthSide = hugContentWidth(tabRowSide, density);
            if (barWidthSide > 0) {
                int desiredSide = barWidthSide + host.shadowPad() * 2;
                if (host.getParent() instanceof View
                        && ((View) host.getParent()).getWidth() > 0) {
                    desiredSide = Math.min(desiredSide,
                            ((View) host.getParent()).getWidth());
                }
                setHostWidthCentered(host, desiredSide);
                host.requestLayout();
            }
        }
        sAppliedBarOffsetDp = GlassConfig.barOffsetDp;
        sAppliedPillExtraHeightDp = GlassConfig.pillExtraHeightDp;
        sAppliedPillSideInsetDp = GlassConfig.pillSideInsetDp;
        sAppliedTabMinWidthDp = GlassConfig.tabMinWidthDp;
        LiquidGlassModule.log(android.util.Log.INFO,
                "tuned config re-applied: tabMinWidthDp="
                        + GlassConfig.tabMinWidthDp
                        + " barOffsetDp=" + GlassConfig.barOffsetDp
                        + " pillExtraHeightDp=" + GlassConfig.pillExtraHeightDp
                        + " pillSideInsetDp=" + GlassConfig.pillSideInsetDp
                        + " barHeight=" + sBarHeight
                        + " baseBarHeight=" + sBaseBarHeight);
        DiagLog.report("INFO", "tuned config re-applied"
                + " tabMinWidthDp=" + GlassConfig.tabMinWidthDp
                + " barOffsetDp=" + GlassConfig.barOffsetDp
                + " pillExtraHeightDp=" + GlassConfig.pillExtraHeightDp
                + " pillSideInsetDp=" + GlassConfig.pillSideInsetDp
                + " barHeight=" + sBarHeight);
    }

    /**
     * Re-applies the widened three-tab column width if Taobao redraws
     * the bar back to stock widths (skin/async fill). The structure
     * signature deliberately ignores LayoutParams, so a width-only
     * reset would otherwise stick. No-op (no measure, no relayout)
     * while every visible tab already carries the pinned width.
     */
    private static void maintainTaobaoTabWidth(
            LiquidGlassHostLayout host, ViewGroup tabRow) {
        if (LiquidGlassModule.app() != HostApp.TAOBAO || host == null
                || tabRow == null || sTaobaoTabWidth <= 0) {
            return;
        }
        boolean drifted = false;
        int visible = 0;
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View tab = tabRow.getChildAt(i);
            if (tab.getVisibility() == View.GONE) {
                continue;
            }
            visible++;
            ViewGroup.LayoutParams lp = tab.getLayoutParams();
            if (lp == null || lp.width != sTaobaoTabWidth
                    || (lp instanceof android.widget.LinearLayout.LayoutParams
                            && ((android.widget.LinearLayout.LayoutParams) lp)
                                    .weight != 0f)) {
                drifted = true;
            }
        }
        if (!drifted || visible == 0) {
            return;
        }
        float density = host.getResources().getDisplayMetrics().density;
        int barWidth = hugContentWidth(tabRow, density);
        if (barWidth <= 0) {
            return;
        }
        int desired = barWidth + host.shadowPad() * 2;
        if (host.getParent() instanceof View
                && ((View) host.getParent()).getWidth() > 0) {
            desired = Math.min(desired, ((View) host.getParent()).getWidth());
        }
        ViewGroup.LayoutParams hostLp = host.getLayoutParams();
        if (hostLp == null || Math.abs(hostLp.width - desired) > 4) {
            setHostWidthCentered(host, desired);
        }
        LiquidGlassModule.log(android.util.Log.INFO,
                "taobao three-tab width re-applied: tabWidth="
                        + sTaobaoTabWidth + " total=" + barWidth);
    }

    /**
     * v0.0.12: re-asserts the pinned host width if the host app (or a
     * parent layout pass) rewrote it after install — the docked
     * full-width first screen that only a tab switch used to heal.
     * Cheap no-op while lp and laid-out width already match.
     */
    private static void maintainPillWidth(LiquidGlassHostLayout host) {
        if (host == null || sPinnedHostWidth <= 0) {
            return;
        }
        int target = sPinnedHostWidth;
        if (host.getParent() instanceof View
                && ((View) host.getParent()).getWidth() > 0) {
            target = Math.min(target,
                    ((View) host.getParent()).getWidth());
        }
        ViewGroup.LayoutParams lp = host.getLayoutParams();
        boolean lpWrong = lp == null || lp.width != target;
        boolean actualWrong = host.getWidth() > 0
                && Math.abs(host.getWidth() - target) > 4;
        if (!lpWrong && !actualWrong) {
            return;
        }
        setHostWidthCentered(host, target);
        host.requestLayout();
        long now = SystemClock.uptimeMillis();
        if (now - sPillWidthFixLogMs > 5000L) {
            sPillWidthFixLogMs = now;
            LiquidGlassModule.log(android.util.Log.INFO,
                    "pill width re-asserted: lp="
                            + (lp == null ? -1 : lp.width)
                            + " actual=" + host.getWidth()
                            + " target=" + target);
        }
    }

    /**
     * v0.0.20: QQ/PDD/WeChat cells must stay lp width=0, weight=1 so
     * they divide the pill equally and shrink with it. If the host
     * redraws the bar back to fixed cell widths (skin/async fill),
     * re-apply the weight form and re-hug the host width. No-op while
     * every visible cell already carries it.
     */
    private static void maintainWeightTabCells(
            LiquidGlassHostLayout host, ViewGroup tabRow) {
        HostApp app = LiquidGlassModule.app();
        if (app == null || app == HostApp.TAOBAO || host == null
                || tabRow == null) {
            return;
        }
        boolean drifted = false;
        int visible = 0;
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View tab = tabRow.getChildAt(i);
            if (tab.getVisibility() == View.GONE) {
                continue;
            }
            visible++;
            ViewGroup.LayoutParams lp = tab.getLayoutParams();
            if (lp instanceof android.widget.LinearLayout.LayoutParams
                    && (lp.width != 0
                            || ((android.widget.LinearLayout.LayoutParams) lp)
                                    .weight != 1f)) {
                drifted = true;
            }
        }
        if (!drifted || visible == 0) {
            return;
        }
        float density = host.getResources().getDisplayMetrics().density;
        int barWidth = hugContentWidth(tabRow, density);
        if (barWidth <= 0) {
            return;
        }
        int desired = barWidth + host.shadowPad() * 2;
        if (host.getParent() instanceof View
                && ((View) host.getParent()).getWidth() > 0) {
            desired = Math.min(desired, ((View) host.getParent()).getWidth());
        }
        ViewGroup.LayoutParams hostLp = host.getLayoutParams();
        if (hostLp == null || Math.abs(hostLp.width - desired) > 4) {
            setHostWidthCentered(host, desired);
        }
        host.requestLayout();
        LiquidGlassModule.log(android.util.Log.INFO,
                app.keyPrefix + " weight tab cells re-applied: visible="
                        + visible + " total=" + barWidth);
    }

    /**
     * Holds the Taobao pill's vertical anchor exactly where install put it
     * and logs (change-only) the values that could move it: parent height,
     * host top, bar bottom padding. If the pill still jumps on a tab
     * switch, this log shows which input moved and by how much.
     */
    private static void pinPillAnchor(LiquidGlassHostLayout host) {
        if (LiquidGlassModule.app() != HostApp.TAOBAO
                || !sPinnedBottomMarginSet) {
            return;
        }
        ViewGroup.LayoutParams raw = host.getLayoutParams();
        if (raw instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp =
                    (ViewGroup.MarginLayoutParams) raw;
            if (mlp.bottomMargin != sPinnedBottomMargin) {
                LiquidGlassModule.log(android.util.Log.INFO,
                        "pill bottomMargin rewritten " + mlp.bottomMargin
                                + " -> pinned " + sPinnedBottomMargin);
                mlp.bottomMargin = sPinnedBottomMargin;
                host.setLayoutParams(mlp);
            }
        }
        int parentH = host.getParent() instanceof View
                ? ((View) host.getParent()).getHeight() : -1;
        int parentW = host.getParent() instanceof View
                ? ((View) host.getParent()).getWidth() : -1;
        // Counter-translate transient parent-height flaps so the pill
        // stays at its pinned screen position; a height that persists
        // (keyboard, split-screen) or arrives with a width change
        // (rotation) is accepted as the new anchor instead.
        if (parentH > 0 && parentW > 0) {
            long now = android.os.SystemClock.uptimeMillis();
            if (sPinnedParentH == 0 || parentW != sPinnedParentW) {
                sPinnedParentH = parentH;
                sPinnedParentW = parentW;
                sParentHChangedSinceMs = 0L;
                sAnchorCompY = 0f;
            } else if (parentH != sPinnedParentH) {
                if (sParentHChangedSinceMs == 0L) {
                    sParentHChangedSinceMs = now;
                }
                if (now - sParentHChangedSinceMs > 800L) {
                    sPinnedParentH = parentH;
                    sParentHChangedSinceMs = 0L;
                    sAnchorCompY = 0f;
                } else {
                    sAnchorCompY = (float) (sPinnedParentH - parentH);
                }
            } else {
                sParentHChangedSinceMs = 0L;
                sAnchorCompY = 0f;
            }
        }
        View tabView = sTabViewRef.get();
        int padB = tabView == null ? -1 : tabView.getPaddingBottom();
        int hostTop = host.getTop();
        if (parentH != sDiagParentH || hostTop != sDiagHostTop
                || padB != sDiagPadB) {
            LiquidGlassModule.log(android.util.Log.INFO,
                    "pill anchor diag: parentH=" + parentH
                            + " hostTop=" + hostTop
                            + " hostH=" + host.getHeight()
                            + " bottomMargin=" + sPinnedBottomMargin
                            + " navInset=" + sNavigationInset
                            + " barPadB=" + padB
                            + " compY=" + sAnchorCompY
                            + " sel=" + sLastIndex);
            sDiagParentH = parentH;
            sDiagHostTop = hostTop;
            sDiagPadB = padB;
        }
        if (host.getTranslationY() != sAnchorCompY) {
            host.setTranslationY(sAnchorCompY);
        }
    }

    /* -------- Taobao cart surface: shrink reverted (v0.1.5) -------- */

    /**
     * Probe v0.2 (tbprobe2, 2026-12-21) settled the cart page: it is a
     * Weex/Unicorn surface — tbTabFragment > FrameLayout >
     * FrameLayout#icart_weex_root_view [0,0 1440x3144] > UnicornView >
     * UnicornSurfaceView. The checkout bar （全选/合计/结算） is drawn
     * inside the surface; there is no native View for it.
     *
     * <p>v0.1.4 shrank the surface root with a bottom margin equal to
     * bottomReserve so the checkout bar cleared the pill. On device it
     * worked but left a large blank band under the cart, which the
     * user called ugly; the cart is reachable from elsewhere and
     * rarely used, so v0.1.5 hides the 购物车 entry instead (three
     * visible tabs) and no longer shrinks the surface. This pass only
     * restores the margin if our v0.1.4 shrink is still present (same
     * process after a reinstall, or a root we tracked), so opening the
     * cart from another entry shows it full-height with no blank band.
     * A margin that is neither the recorded base nor our shrink value
     * is left alone — it would be Taobao's own.
     *
     * <p>The extend/pad exemptions for this root stay: they are
     * harmless at native full height (nothing to stretch, no native
     * scrollers inside the surface) and keep extendPagesToBottom from
     * resizing the Unicorn surface on tab switches.
     */
    private static void maintainCartSurface(LiquidGlassHostLayout host) {
        if (LiquidGlassModule.app() != HostApp.TAOBAO || host == null) {
            return;
        }
        try {
            View root = sCartRootRef.get();
            if (root == null || !root.isAttachedToWindow()) {
                ViewGroup pager = sPagerRef.get();
                if (pager == null) {
                    return;
                }
                View found = findCartRoot(pager, 0, new int[1]);
                if (found == null) {
                    return; // cart fragment not created yet
                }
                if (found != root) {
                    root = found;
                    sCartRootRef = new WeakReference<>(root);
                    int shrink = bottomReserve(host);
                    int cur = bottomMarginOf(root);
                    // A margin already equal to our v0.1.4 shrink can
                    // only be ours (probe: native mB=0); base is 0 then.
                    sCartRootBaseMargin = (shrink > 0 && cur == shrink)
                            ? 0 : cur;
                    sCartLogKey = "";
                }
            }
            ViewGroup.LayoutParams lp = root.getLayoutParams();
            if (!(lp instanceof ViewGroup.MarginLayoutParams)) {
                return;
            }
            ViewGroup.MarginLayoutParams mlp =
                    (ViewGroup.MarginLayoutParams) lp;
            int shrink = bottomReserve(host);
            if (mlp.bottomMargin != sCartRootBaseMargin
                    && shrink > 0 && mlp.bottomMargin == shrink) {
                mlp.bottomMargin = sCartRootBaseMargin;
                root.setLayoutParams(mlp);
                cartLogOnce("cart surface margin restored id="
                        + "icart_weex_root_view bottomMargin="
                        + sCartRootBaseMargin + " (v0.1.5: cart entry"
                        + " hidden, shrink reverted)");
            }
        } catch (Throwable t) {
            cartLogOnce("cart surface restore failed: " + t);
        }
    }

    private static int bottomMarginOf(View v) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        return lp instanceof ViewGroup.MarginLayoutParams
                ? ((ViewGroup.MarginLayoutParams) lp).bottomMargin : 0;
    }

    /** Bounded search for the cart surface root under the backdrop. */
    private static View findCartRoot(View v, int depth, int[] nodes) {
        // Shallow only: probe puts the root at pager > page > root.
        // This runs every pre-draw until found, so it must stay cheap
        // on the home page's huge tree.
        if (v == null || depth > 3 || nodes[0]++ > 500) {
            return null;
        }
        if (isCartRoot(v)) {
            return v;
        }
        if (v instanceof ViewGroup && v != sHostRef.get()
                && v != sTabViewRef.get()) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findCartRoot(g.getChildAt(i), depth + 1, nodes);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static boolean isCartRoot(View v) {
        return v != null && "icart_weex_root_view".equals(idEntryName(v));
    }

    /** Restores the cart root's original margin (resetState only). */
    private static void restoreCartSurface() {
        View root = sCartRootRef.get();
        if (root != null) {
            try {
                ViewGroup.LayoutParams lp = root.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp =
                            (ViewGroup.MarginLayoutParams) lp;
                    if (mlp.bottomMargin != sCartRootBaseMargin) {
                        mlp.bottomMargin = sCartRootBaseMargin;
                        root.setLayoutParams(mlp);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        sCartRootRef = new WeakReference<>(null);
        sCartRootBaseMargin = 0;
    }

    private static void cartLogOnce(String msg) {
        if (!msg.equals(sCartLogKey)) {
            sCartLogKey = msg;
            LiquidGlassModule.log(android.util.Log.INFO, msg);
        }
    }

    private static String idEntryName(View v) {
        int id = v.getId();
        if (id == View.NO_ID) {
            return null;
        }
        try {
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            return null;
        }
    }


    /**
     * PDD video page (probe): {@code PddTabView} disappears and a
     * comment bar takes its place. The pill must disappear with it —
     * never latch onto the comment/Yoga row, and never sit invisible
     * over the comment bar eating its taps. INVISIBLE (not GONE) so
     * sibling layout does not shift; an invisible host takes no touch.
     * When the anchored bar is back inside the host, the pill returns.
     */
    private static void maintainPddBarPresence(LiquidGlassHostLayout host) {
        if (LiquidGlassModule.app() != HostApp.PDD) {
            return;
        }
        View tabView = sTabViewRef.get();
        boolean present = tabView != null
                && tabView.getParent() == host
                && tabView.isAttachedToWindow()
                && tabView.getVisibility() == View.VISIBLE;
        int want = present ? View.VISIBLE : View.INVISIBLE;
        if (host.getVisibility() != want) {
            host.setVisibility(want);
            LiquidGlassModule.log(android.util.Log.INFO,
                    "pdd bar " + (present ? "present, pill shown"
                            : "absent (video/comment page), pill hidden"));
        }
    }

    /**
     * WeChat icon centring (probe 8.0.80): four equal cells, icon
     * 92px on the probe device centred in its 360px cell at offset
     * 134. The 「我」 icon lost its right half because fixed cell
     * widths overflowed the capsule's right edge. Cells are weight
     * cells now (see hugContentWidth); this additionally pins the
     * icon's left offset to {@code (cellWidth - iconWidth) / 2}
     * computed live — never the probed 134/360 constants — via
     * translationX only. Vertical geometry is frozen and untouched;
     * clip flags are not used to mask the problem.
     */
    private static void maintainWeChatIconCentering(ViewGroup tabRow) {
        if (LiquidGlassModule.app() != HostApp.WECHAT || tabRow == null) {
            return;
        }
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View tab = tabRow.getChildAt(i);
            if (tab.getVisibility() != View.VISIBLE
                    || tab.getWidth() <= 0) {
                continue;
            }
            View icon = findTabIcon(tab);
            if (icon == null || icon.getWidth() <= 0
                    || icon.getWidth() >= tab.getWidth()) {
                continue;
            }
            // Icon's laid-out left relative to the tab, translations
            // excluded, walking the real offset chain.
            int layoutLeft = 0;
            View cur = icon;
            while (cur != null && cur != tab) {
                layoutLeft += cur.getLeft();
                cur = cur.getParent() instanceof View
                        ? (View) cur.getParent() : null;
            }
            if (cur != tab) {
                continue;
            }
            float desired = (tab.getWidth() - icon.getWidth()) * 0.5f;
            float want = desired - layoutLeft;
            if (Math.abs(icon.getTranslationX() - want) > 1f) {
                icon.setTranslationX(want);
            }
        }
    }

    private static void installSelectionWatcher(LiquidGlassHostLayout host) {
        host.getViewTreeObserver().addOnPreDrawListener(() -> {
            if (host != sHostRef.get() || !host.isAttachedToWindow()) {
                return true;
            }
            // First, and on its own: anything below must not be able to stop the
            // navigation bar being held clear.
            try {
                keepNavBarClear();
                dropBottomFrostAll();
                holdOwnBarChromeHidden(host);
            } catch (Throwable t) {
                // Once only: this sits on a per-frame path.
                if (!sKeepFailed) {
                    sKeepFailed = true;
                    LiquidGlassModule.logErr("keepNavBarClear failed", t);
                }
            }
            try {
                maintainPddBarPresence(host);
                pinPillAnchor(host);
                if (restoreBarContentHeight(host)) {
                    return true;
                }
                followBarOffset(host);
                if (scheduleTabStructureRefreshIfNeeded(host)) {
                    return true;
                }
                // Kept honest per frame: both apps undo parts of the page
                // surgery on layout passes of their own, and a scroller that
                // has gone back to clipping its padding paints an opaque band
                // over the content it is scrolling.
                maintainScrollerPadding();
                // PDD's floating back-to-top button sits where the pill floats;
                // lift it above the pill so it stays visible and tappable.
                liftBackToTopButton(host);
                // The feed RecyclerView may be created after install (PDD
                // loads it asynchronously), so re-run the whole PDD expand
                // (stretch + pad) every 5th frame (~80ms) until it is
                // found, and so PDD cannot put the short pages back on a
                // layout pass either. After the first successful pass the
                // setters are no-ops.
                if (LiquidGlassModule.app() == HostApp.PDD) { // 5-frame rerun
                    ViewGroup pgr = sPagerRef.get();
                    if (pgr != null) {
                        if (++sPddExpandFrame % 5 == 0) {
                            extendPagesToBottom(pgr);
                        }
                    }
                }
                sPageExtent.request();
                maintainDropletGeometry();
                ViewGroup tabRow = sTabRowRef.get();
                // v0.1.5: no cart shrink; only restore the v0.1.4
                // margin if it is somehow still applied.
                maintainCartSurface(host);
                // Cold start: icon bounds keep settling for a second or
                // two after install (async tab fill / image load).
                // Re-centre on a short throttle during that window so
                // a stale shift does not sit wrong until the 30-frame
                // pass; writes are diff-gated in centerPddTabContent.
                if (sInstallMs > 0
                        && SystemClock.uptimeMillis() - sInstallMs < 3000L
                        && sTabColourFrame % 10 == 0) {
                    centerPddTabContent(tabRow);
                }
                // Unselected tabs read grey from the app; recolour them to
                // the theme colour (black in light mode, white in dark) on
                // a slow throttle, since the app re-applies its own grey
                // whenever it changes the selection. The tab-content
                // centring rides the same throttle: a badge that only
                // appears after install (unread count arriving late) never
                // got the centring translation, so it sat low against the
                // already-shifted icon. Re-running here catches it.
                if (++sTabColourFrame % 30 == 0) {
                    // Taobao may rebuild/repaint the bar (skin, async tab
                    // fill): keep 视频/购物车 hidden, the widened three-tab
                    // geometry applied, and the stock chrome stripped. A
                    // re-shown hidden tab changes the structure signature,
                    // so the refresh path re-hugs for three tabs.
                    TabBarBridge.hideConfiguredTabs(tabRow);
                    TabBarBridge.maintainWeChatMeRows(host.getRootView());
                    maintainTaobaoTabWidth(host, tabRow);
                    maintainWeightTabCells(host, tabRow);
                    maintainWeChatIconCentering(tabRow);
                    maintainPillWidth(host);
                    View tv = sTabViewRef.get();
                    if (tv != null) {
                        stripSolidBackgrounds(tv);
                    }
                    applyUnselectedTabColours(tabRow);
                    centerPddTabContent(tabRow);
                    if (LiquidGlassModule.app()
                            == HostApp.NETEASE) {
                        // v0.0.29: hold the left shift (diff-gated
                        // inside) before parking the player, so a
                        // host relayout that re-centres the pill
                        // cannot squeeze the player back out.
                        if (sPinnedHostWidth > 0) {
                            setHostWidthCentered(host,
                                    sPinnedHostWidth);
                        }
                        pinNeteaseMiniPlayer(host);
                    }
                }
                int sel = visibleTabSelection(tabRow);
                if (sel >= 0 && sel != sLastIndex) {
                    boolean first = sLastIndex < 0;
                    sLastIndex = sel;
                    sLastSelChangeMs = SystemClock.uptimeMillis();
                    // v0.0.15: clear any stock white background the
                    // switch just repainted, this frame (see
                    // scheduleChromeStrip).
                    View tvSel = sTabViewRef.get();
                    if (tvSel != null) {
                        scheduleChromeStrip(host, tvSel);
                    }
                    syncDropletSize(sel);
                    applyUnselectedTabColours(tabRow);
                    if (sDrag != null) {
                        // KernelSU animates programmatic switches the same way as
                        // drags: press, travel, release.
                        sDrag.animateToIndex(sel, first);
                    }
                    ViewGroup pgr = sPagerRef.get();
                    if (pgr != null) {
                        // Delayed + coalesced (v0.1.3): extending in
                        // the same beat as Taobao's own tab-switch
                        // layout made entering the cart page bounce
                        // full-screen, top most visibly. Let the
                        // switch settle first; the stretch is
                        // idempotent once geometry is stable.
                        pgr.removeCallbacks(sExtendAfterSwitch);
                        pgr.postDelayed(sExtendAfterSwitch, 350L);
                    }
                }
            } catch (Throwable ignored) {
            }
            return true;
        });
    }

    /**
     * How long a page/bar disagreement has to last before the page is believed:
     * long enough that the ordinary lag between a page scroll and the bar's own
     * selection never reaches it.
     */
    private static final long PAGE_BAR_SETTLE_MS = 250L;
    /** Uptime at which the current disagreement began, or 0 while they agree. */
    private static long sPageBarDisagreeSinceMs;
    private static boolean sPageWonLogged;
    /** Draws the frame that settles a disagreement, in case nothing else would. */
    private static final Runnable sPageBarSettle = () -> {
        LiquidGlassHostLayout host = sHostRef.get();
        if (host != null && sPageBarDisagreeSinceMs != 0L) {
            host.invalidate();
        }
    };

    /**
     * Selected slot, with the page actually on screen given the last word.
     *
     * <p>Both apps occasionally leave the bar behind the pager. The reported
     * case is WeChat's wallet: coming back from it the pager is on the chat
     * list while the tab views still hold 我, so a droplet that only ever reads
     * the bar highlights a page nobody is looking at (#9). The page wins, but
     * only once the disagreement has held for a while, so a bar that is merely
     * a step behind still drives the animation.
     *
     * <p>Timed on the clock, not counted in frames: frames stop coming once the
     * screen settles, and the wallet case settles right there.
     */
    private static int visibleTabSelection(ViewGroup tabRow) {
        int selected = TabBarBridge.selectedIndex(tabRow);
        int page = TabBarBridge.pageSlot(sPagerRef.get(), tabRow);
        LiquidGlassHostLayout host = sHostRef.get();
        if (page < 0 || page == selected) {
            if (sPageBarDisagreeSinceMs != 0L && host != null) {
                host.removeCallbacks(sPageBarSettle);
            }
            sPageBarDisagreeSinceMs = 0L;
            return selected;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (sPageBarDisagreeSinceMs == 0L) {
            sPageBarDisagreeSinceMs = now;
            if (host != null) {
                host.postDelayed(sPageBarSettle, PAGE_BAR_SETTLE_MS + 16L);
            }
            return selected;
        }
        if (now - sPageBarDisagreeSinceMs < PAGE_BAR_SETTLE_MS) {
            return selected;
        }
        if (!sPageWonLogged) {
            sPageWonLogged = true;
            LiquidGlassModule.log(android.util.Log.INFO,
                    "bar still reports tab " + selected + " while page " + page
                            + " is on screen; following the page");
        }
        return page;
    }

    /**
     * Recolours the unselected tabs' icon and label to the theme colour —
     * black in light mode, white in dark mode — instead of the app's own
     * grey. The selected tab is left alone so it keeps the app's accent
     * colour.
     *
     * <p>PDD re-applies its own grey whenever it changes the selection, so
     * this runs on every selection change and again on a slow throttle as
     * a safety net. The icon is an ImageView, recoloured with a SRC_IN
     * filter; the label is the tab's TextView (the unread badge is a
     * TextView too, but it carries a background, so the background test
     * keeps it out — the same test DropletPanel uses to read the label
     * colour).
     */
    private static void applyUnselectedTabColours(ViewGroup tabRow) {
        if (tabRow == null || !tabRow.isAttachedToWindow()) {
            return;
        }
        // v0.0.16: PDD/Taobao run a light bar even when the system
        // uiMode reports night (HyperOS dark mode does not darken
        // their main UI), so follow-system painted every unselected
        // icon/label white on the light glass — after a background
        // re-enter only the selected tab (left alone) stayed
        // visible and the rest read as "text disappeared". For
        // these two hosts follow-system means light; the explicit
        // 深色 setting (themeMode 2) still forces white.
        boolean dark = GlassConfig.isDarkTheme(tabRow.getContext());
        if (ownWindowInsets() && GlassConfig.themeMode == 0) {
            // Light main UI even under a dark system uiMode
            // (PDD/Taobao lesson; v0.0.25 hosts likewise).
            dark = false;
        }
        // v0.0.18: PDD unselected icons came out solid black under the
        // SRC_IN black filter (user screenshot: chat/profile icons
        // black). PDD keeps its own icon colours (filter cleared);
        // only the label gets a neutral grey in light mode.
        HostApp appNow = LiquidGlassModule.app();
        boolean pdd = appNow == HostApp.PDD;
        // v0.0.25 hosts keep native icon colours like PDD (their
        // icons may be self-drawn or multicolour); only the
        // label takes the neutral colour.
        boolean keepIconColour = pdd
                || (appNow != null && appNow.isNewProbeApp()
                        && appNow != HostApp.CAINIAO);
        // v0.0.28: Cainiao's native icons are pale grey (selected
        // near-white) and unreadable on the light glass (field
        // screenshot). Recolour: unselected dark grey, selected
        // Cainiao blue; labels likewise dark.
        // v0.0.29: deepen again (field screenshot still faint):
        // unselected near-black, selected a deeper blue, labels
        // to match — including the selected label, which the
        // generic path left at Cainiao's own pale colour. The
        // v0.0.28 tint also never reached the icon at all:
        // Cainiao has no icon field/class suffix, so findTabIcon
        // returned null; findCainiaoTabIcon below resolves the
        // cell's real ImageView instead.
        boolean cainiao = appNow == HostApp.CAINIAO && !dark;
        int colour = dark ? 0xFFFFFFFF
                : cainiao ? 0xFF111111
                : keepIconColour ? 0xFF666666 : 0xFF000000;
        int cainiaoSelected = 0xFF0057D9;
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View tab = tabRow.getChildAt(i);
            if (tab.getVisibility() == View.VISIBLE
                    && tab.getAlpha() != 1f) {
                tab.setAlpha(1f);
            }
            boolean selected = TabBarBridge.isTabSelected(tab);
            View icon = cainiao ? findCainiaoTabIcon(tab)
                    : findTabIcon(tab);
            if (icon instanceof android.widget.ImageView) {
                android.widget.ImageView iv = (android.widget.ImageView) icon;
                if (cainiao) {
                    iv.setColorFilter(
                            selected ? cainiaoSelected : colour,
                            android.graphics.PorterDuff.Mode.SRC_IN);
                } else if (selected || keepIconColour) {
                    iv.clearColorFilter();
                } else {
                    iv.setColorFilter(colour,
                            android.graphics.PorterDuff.Mode.SRC_IN);
                }
            }
            // PDD label is child 0 by probe structure (child 3 is a
            // hidden HomeTextView that must never be tinted/read).
            android.widget.TextView label = pdd
                    && tab instanceof ViewGroup
                    && ((ViewGroup) tab).getChildCount() > 0
                    && ((ViewGroup) tab).getChildAt(0)
                            instanceof android.widget.TextView
                    ? (android.widget.TextView) ((ViewGroup) tab)
                            .getChildAt(0)
                    : findTabLabel(tab, 0);
            if (label != null) {
                if (label.getAlpha() != 1f) {
                    label.setAlpha(1f);
                }
                if (cainiao) {
                    // Selected label deepens with its icon; the
                    // generic path left it at the host's pale
                    // selected colour (v0.0.29).
                    label.setTextColor(
                            selected ? cainiaoSelected : colour);
                } else if (!selected) {
                    label.setTextColor(colour);
                }
            }
        }
    }

    /**
     * Cainiao's tab icon (v0.0.29): the cell exposes no icon field
     * and its icon class matches no known suffix, so the generic
     * {@link #findTabIcon} returns null and the v0.0.28 recolour
     * silently did nothing. Resolve it structurally instead: the
     * largest visible ImageView in the cell that is plausibly an
     * icon — at least 14dp on a side (the unread dot/badge is
     * smaller and must keep its own colour), at most 64dp, and
     * not wildly non-square. A GONE selected/unselected twin is
     * skipped by the visibility test; the watcher re-runs this on
     * every selection change, so whichever twin is showing gets
     * tinted.
     */
    private static View findCainiaoTabIcon(View tab) {
        float density = tab.getResources()
                .getDisplayMetrics().density;
        int minPx = Math.round(density * 14f);
        int maxPx = Math.round(density * 64f);
        View[] best = new View[1];
        int[] bestArea = new int[1];
        collectCainiaoIcon(tab, 0, minPx, maxPx, best, bestArea);
        return best[0];
    }

    private static void collectCainiaoIcon(View v, int depth,
                                           int minPx, int maxPx,
                                           View[] best, int[] bestArea) {
        if (v == null || depth > 8
                || v.getVisibility() != View.VISIBLE) {
            return;
        }
        if (v instanceof android.widget.ImageView) {
            int w = v.getWidth();
            int h = v.getHeight();
            if (w >= minPx && h >= minPx
                    && w <= maxPx && h <= maxPx
                    && w <= h * 2 && h <= w * 2
                    && w * h > bestArea[0]) {
                best[0] = v;
                bestArea[0] = w * h;
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectCainiaoIcon(g.getChildAt(i), depth + 1,
                        minPx, maxPx, best, bestArea);
            }
        }
    }

    /** The tab's label TextView: non-empty text, no background (excludes the unread badge). */
    private static android.widget.TextView findTabLabel(View v, int depth) {
        if (depth > 10 || v == null || v.getVisibility() != View.VISIBLE) {
            return null;
        }
        if (v instanceof android.widget.TextView) {
            android.widget.TextView tv = (android.widget.TextView) v;
            if (tv.getBackground() == null && tv.getText() != null
                    && tv.getText().length() > 0) {
                return tv;
            }
            return null;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.widget.TextView found = findTabLabel(g.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * Re-runs the page stretch on a slow timer, asked for from every frame.
     *
     * <p>The apps re-apply their own page metrics whenever they relayout, and
     * they do it silently — no layout change on any view we listen to. When
     * that happens the pages stop short again and the band the bar vacated
     * shows the window's own background: the white strip under the pill, and
     * the grey-and-white patchwork at the end of a scrolled list (#6).
     *
     * <p>Cheap by construction: every step inside {@link #extendPagesToBottom}
     * bails out on its own when its gap is already closed, so a run costs a
     * short walk of the pages down to their scrollers — until something really
     * did move, and then it is repaired within half a second instead of at the
     * next tab switch. The last run lands after the frames stop, which is
     * exactly when a relayout that put the gap back has just finished drawing.
     */
    private static final Runnable sExtendAfterSwitch = () -> {
        ViewGroup pager = sPagerRef.get();
        if (pager != null && pager.isAttachedToWindow()) {
            extendPagesToBottom(pager);
        }
    };

    private static final ClockThrottle sPageExtent = new ClockThrottle(500L, () -> {
        // Never extend in the immediate wake of a tab switch: that is
        // when Taobao is still laying the new page out, and our stretch
        // landing mid-layout read as a full-screen bounce (cart page,
        // v0.1.2). The delayed after-switch run covers the repair.
        if (SystemClock.uptimeMillis() - sLastSelChangeMs < 700L) {
            return;
        }
        ViewGroup pager = sPagerRef.get();
        if (pager != null && pager.isAttachedToWindow()) {
            extendPagesToBottom(pager);
        }
    });

    /**
     * The sibling the glass refracts. WeChat puts the pager and the tab bar under
     * the same parent, so the backdrop is whichever sibling is not the bar itself
     * and actually covers the screen.
     */
    /** Largest visible group not containing {@code exclude}. */
    private static ViewGroup largestContentGroup(View v,
            View exclude, int depth, int[] budget) {
        if (v == null || depth > 42 || budget[0]-- <= 0
                || v == exclude
                || v instanceof LiquidGlassHostLayout
                || v.getVisibility() != View.VISIBLE) {
            return null;
        }
        ViewGroup best = null;
        long bestArea = 0;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            boolean containsExclude = false;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c == exclude) {
                    containsExclude = true;
                }
                ViewGroup cand = largestContentGroup(c, exclude,
                        depth + 1, budget);
                if (cand != null) {
                    long area = (long) cand.getWidth()
                            * cand.getHeight();
                    if (area > bestArea) {
                        bestArea = area;
                        best = cand;
                    }
                }
            }
            if (!containsExclude && g.getWidth() > 0
                    && g.getHeight() > 0) {
                long area = (long) g.getWidth() * g.getHeight();
                if (area > bestArea) {
                    best = g;
                }
            }
        }
        return best;
    }

    private static ViewGroup findBackdrop(ViewGroup parent, View tabView) {
        HostApp app = LiquidGlassModule.app();
        // v0.0.17: search siblings at each ancestor level, not only
        // the bar's own parent. PDD field log: install never took
        // over in 40 attempts; if the bar sits one wrapper deeper
        // than the content sibling in this build, the old
        // single-level search found no backdrop and bailed silently
        // every time. A candidate must not contain the bar (that
        // would refract the pill itself).
        ViewGroup level = parent;
        View exclude = tabView;
        for (int depth = 0; depth < 4 && level != null; depth++) {
            ViewGroup best = null;
            int bestArea = 0;
            for (int i = 0; i < level.getChildCount(); i++) {
                View c = level.getChildAt(i);
                if (c == exclude || !(c instanceof ViewGroup)
                        || c.getVisibility() != View.VISIBLE
                        || (app != null && app.isHiddenSibling(
                                c.getClass().getName()))) {
                    continue;
                }
                // NetEase (v0.0.26): the mini player sits directly
                // above the tab layout and is a wide ViewGroup —
                // it must never become the backdrop the glass
                // refracts (nor be stretched as a page). Only
                // the real content sibling counts; if none is
                // found the search climbs to the next ancestor.
                if (app == HostApp.NETEASE) {
                    String cls = c.getClass().getName();
                    if (cls.contains("MiniBar")
                            || cls.contains("MiniPlayer")
                            || cls.contains("PlayBar")
                            || cls.contains("PlayerBar")) {
                        continue;
                    }
                }
                int area = c.getWidth() * c.getHeight();
                if (area > bestArea) {
                    bestArea = area;
                    best = (ViewGroup) c;
                }
            }
            if (best != null && bestArea > 0) {
                return best;
            }
            exclude = level;
            level = level.getParent() instanceof ViewGroup
                    ? (ViewGroup) level.getParent() : null;
        }
        return null;
    }

    /**
     * WeChat paints the bar's opaque colour on the inner LinearLayout
     * ({@code E.setBackgroundColor(...)}). Only flat colour fills are removed —
     * anything else (badge shapes, ripples) is left alone.
     */
    private static void stripSolidBackgrounds(View v) {
        if (LiquidGlassModule.app() == HostApp.TAOBAO) {
            stripTaobaoChrome(v, 0);
            return;
        }
        HostApp appNow = LiquidGlassModule.app();
        if (appNow != null && appNow.isNewProbeApp()) {
            stripNewAppChrome(v, 0);
            return;
        }
        // The bar and its row are drawn by the glass now, so clear their
        // backgrounds outright rather than only flat fills: WeChat paints the
        // bar's hairline top divider through a non-ColorDrawable background, and
        // leaving it in draws a stray line across the top of the pill that stops
        // short at the row's padding edge.
        if (v.getBackground() != null) {
            v.setBackground(null);
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            // Down to the tab columns themselves: each carries a top hairline,
            // and the four of them line up into a divider spanning the row's
            // content box (214..1006 px) right across the pill's top edge.
            // Their children keep theirs (badges, icon states) — stop here.
            // PDD's hierarchy is one level flatter than WeChat's
            // (PddTabView -> TabRelativeLayout -> icon/label/badge), so a
            // further descent would clear the unread badge's red pill
            // background (digitalFlagView) and the red dot (dotView): the
            // badge then shows bare white digits, and findTabLabel starts
            // mistaking the badge for the label. That is the 2026-11-10
            // "badge sometimes disappears" report.
            for (int i = 0; i < vg.getChildCount(); i++) {
                View c = vg.getChildAt(i);
                if (c.getBackground() != null) {
                    c.setBackground(null);
                }
            }
        }
    }

    /**
     * WeChat hairlines (v0.0.18): the line above the pill is a thin
     * divider background inside the bar (bar/row/tab-column top edge),
     * not the parent-level sibling hideBarHairline looks for. Clear
     * backgrounds on the bar, its row and the tab columns, and hide
     * any bare thin divider view inside the bar. Leaves (icon/label/
     * badge) keep theirs.
     */
    private static void stripWeChatHairlines(View v, int depth) {
        if (v == null || depth > 4) {
            return;
        }
        if (v.getBackground() != null) {
            v.setBackground(null);
        }
        if (!(v instanceof ViewGroup)) {
            return;
        }
        ViewGroup g = (ViewGroup) v;
        float density = v.getResources().getDisplayMetrics().density;
        int maxThickness = Math.max(2, Math.round(density * 1.5f));
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (!(c instanceof ViewGroup)
                    && c.getHeight() > 0 && c.getHeight() <= maxThickness
                    && c.getWidth() >= g.getWidth() * 0.5f) {
                c.setAlpha(0f);
                continue;
            }
            if (depth < 2) {
                stripWeChatHairlines(c, depth + 1);
            } else if (c.getBackground() != null
                    && !(c instanceof android.widget.TextView)
                    && !(c instanceof android.widget.ImageView)) {
                c.setBackground(null);
            }
        }
    }

    /**
     * Hides the app's own frosted layer behind the bar.
     *
     * <p>QQ ships one: a 54dp {@code QQBlurViewWrapper} pinned to the bottom of
     * the same FrameLayout, drawn between the page and the tab bar. It is the
     * app's answer to the same problem this module solves, and the two do not
     * compose — left visible it covers the page the glass is meant to refract,
     * so the pill would show a blur of a blur. WeChat has no equivalent and the
     * list is simply empty there.
     */
    private static void hideOwnBlurLayers(ViewGroup parent, View tabView) {
        HostApp app = LiquidGlassModule.app();
        if (app == null || app.hiddenSiblings.length == 0) {
            return;
        }
        // Ancestor scan (probe): the wrapper is a background layer
        // beside the bar's container, not necessarily the bar itself.
        ViewGroup level = parent;
        for (int depth = 0; depth < 4 && level != null; depth++) {
            for (int i = 0; i < level.getChildCount(); i++) {
                View c = level.getChildAt(i);
                if (c != tabView && !(c instanceof LiquidGlassHostLayout)
                        && app.isHiddenSibling(c.getClass().getName())) {
                    sBlurLayerRef = new WeakReference<>(c);
                    if (c.getVisibility() != View.GONE) {
                        c.setVisibility(View.GONE);
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "hid the app's own blur layer: "
                                        + c.getClass().getName()
                                        + " " + c.getWidth() + "x"
                                        + c.getHeight());
                    }
                }
            }
            level = level.getParent() instanceof ViewGroup
                    ? (ViewGroup) level.getParent() : null;
        }
    }

    /** Hides a blur wrapper nested inside the bar itself, if any. */
    private static void hideBlurInSubtree(View v, int depth) {
        HostApp app = LiquidGlassModule.app();
        if (app == null || app.hiddenSiblings.length == 0
                || v == null || depth > 4) {
            return;
        }
        if (depth > 0 && app.isHiddenSibling(v.getClass().getName())) {
            sBlurLayerRef = new WeakReference<>(v);
            if (v.getVisibility() != View.GONE) {
                v.setVisibility(View.GONE);
                LiquidGlassModule.log(android.util.Log.INFO,
                        "hid nested blur layer: " + v.getClass().getName());
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                hideBlurInSubtree(g.getChildAt(i), depth + 1);
            }
        }
    }

    /**
     * Puts the app's blur layer back, for the path where the pill never
     * arrived or the switch went off. Only ever undoes
     * {@link #hideOwnBlurLayers}, which is why the restored state is
     * unconditionally VISIBLE: nothing else is touched.
     */
    private static void showOwnBlurLayers(ViewGroup parent) {
        HostApp app = LiquidGlassModule.app();
        if (app == null || app.hiddenSiblings.length == 0) {
            return;
        }
        ViewGroup level = parent;
        for (int depth = 0; depth < 4 && level != null; depth++) {
            for (int i = 0; i < level.getChildCount(); i++) {
                View c = level.getChildAt(i);
                if (c.getVisibility() == View.GONE
                        && app.isHiddenSibling(c.getClass().getName())) {
                    c.setVisibility(View.VISIBLE);
                }
            }
            level = level.getParent() instanceof ViewGroup
                    ? (ViewGroup) level.getParent() : null;
        }
    }

    /** Chrome siblings hidden for v0.0.25 hosts, original alpha each. */
    private static final java.util.Map<View, Float> sNewChromeHidden =
            new java.util.WeakHashMap<>();

    /**
     * Cainiao bottom-band backgrounds cleared to transparent
     * (v0.0.29), original drawable each, restored on uninstall.
     */
    private static final java.util.Map<View,
            android.graphics.drawable.Drawable> sCainiaoClearedBg =
            new java.util.WeakHashMap<>();

    /** Cainiao wrapper folded in v0.0.32, restored on uninstall. */
    private static WeakReference<ViewGroup> sCainiaoCollapsedParent;
    private static int sCainiaoCollapsedVisibility = View.VISIBLE;
    private static WeakReference<ViewGroup> sCainiaoCollapsedGrand;
    private static int sCainiaoCollapsedGrandVisibility = View.VISIBLE;
    /** v0.0.34 extra folded Cainiao strip ancestors {view, vis}. */
    private static final java.util.List<Object[]> sCainiaoFoldedExtra =
            new java.util.ArrayList<>();
    /** v0.0.36 Cainiao home_page_container (blue layer) cache. */
    private static WeakReference<View> sCainiaoHomeContainerRef;
    /** v0.0.37 Cainiao content views extended into the strip:
     *  view -> {lpHeight, bottomMargin, paddingBottom, clip}. */
    private static final java.util.Map<View, Object[]>
            sCainiaoExtendedOrig = new java.util.WeakHashMap<>();
    private static long sCainiaoExtendLastMs;

    /**
     * Hides docked-bar chrome sitting beside a v0.0.25 bar:
     * Meituan's full-width background strip (1440x168) and 1px
     * divider, and any NetEase/Cainiao equivalents. Bare views
     * only (never a container that could hold content), nearly
     * full parent width, no taller than the pill band, vertically
     * overlapping the pill, with a background or drawn content.
     * The system navigation-bar backdrop is explicitly spared.
     * Alpha (not GONE) keeps sibling layout untouched; original
     * alpha is restored on uninstall.
     */
    private static void hideNewAppChrome(ViewGroup parent, View anchor) {
        try {
            float density = parent.getResources()
                    .getDisplayMetrics().density;
            int[] anchorLoc = new int[2];
            anchor.getLocationInWindow(anchorLoc);
            int anchorTop = anchorLoc[1];
            int anchorBottom = anchorTop + anchor.getHeight();
            boolean cainiao = LiquidGlassModule.app()
                    == HostApp.CAINIAO;
            // v0.0.29 Cainiao: the pure-white band sits BELOW the
            // pill, past the 28dp overlap slack, and its strip may
            // be a container (the navigation_tab_view wrapper's
            // kin), which the bare-view rule skipped. Cainiao
            // gets a wider slack and pure-background containers
            // (no visible text/icon descendant) count as strips;
            // other hosts keep the original rule exactly.
            int slack = Math.round(density * (cainiao ? 72f : 28f));
            ViewGroup level = parent;
            for (int depth = 0; depth < 3 && level != null; depth++) {
                for (int i = 0; i < level.getChildCount(); i++) {
                    View c = level.getChildAt(i);
                    if (c == anchor
                            || (c instanceof ViewGroup
                                    && !(cainiao
                                            && !hasVisibleLeafContent(
                                                    c, 0)))
                            || c instanceof LiquidGlassHostLayout
                            || c.getVisibility() != View.VISIBLE
                            || sNewChromeHidden.containsKey(c)) {
                        continue;
                    }
                    if ("navigationBarBackground".equals(idEntryName(c))) {
                        continue;
                    }
                    if (c.getWidth() < level.getWidth() * 0.9f
                            || c.getHeight() <= 0
                            || c.getHeight() > Math.round(density * 110f)
                            || (c.getBackground() == null
                                    && !(c instanceof
                                            android.widget.ImageView))) {
                        continue;
                    }
                    int[] loc = new int[2];
                    c.getLocationInWindow(loc);
                    boolean overlaps = loc[1] < anchorBottom + slack
                            && loc[1] + c.getHeight()
                                    > anchorTop - slack;
                    if (!overlaps || !nearScreenBottom(c)) {
                        continue;
                    }
                    sNewChromeHidden.put(c, c.getAlpha());
                    c.setAlpha(0f);
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "hid docked chrome sibling "
                                    + c.getClass().getSimpleName()
                                    + " " + c.getWidth() + "x"
                                    + c.getHeight());
                }
                level = level.getParent() instanceof ViewGroup
                        ? (ViewGroup) level.getParent() : null;
            }
        } catch (Throwable t) {
            LiquidGlassModule.logErr("hideNewAppChrome failed", t);
        }
    }

    /** Restores chrome siblings hidden by {@link #hideNewAppChrome}. */
    private static void restoreNewAppChrome() {
        for (java.util.Map.Entry<View, Float> e
                : sNewChromeHidden.entrySet()) {
            try {
                e.getKey().setAlpha(e.getValue());
            } catch (Throwable ignored) {
            }
        }
        sNewChromeHidden.clear();
        for (java.util.Map.Entry<View,
                android.graphics.drawable.Drawable> e
                : sCainiaoClearedBg.entrySet()) {
            try {
                e.getKey().setBackground(e.getValue());
            } catch (Throwable ignored) {
            }
        }
        sCainiaoClearedBg.clear();
        if (sCainiaoCollapsedParent != null) {
            ViewGroup collapsed = sCainiaoCollapsedParent.get();
            if (collapsed != null) {
                collapsed.setVisibility(sCainiaoCollapsedVisibility);
            }
            sCainiaoCollapsedParent = null;
        }
        if (sCainiaoCollapsedGrand != null) {
            ViewGroup collapsed = sCainiaoCollapsedGrand.get();
            if (collapsed != null) {
                collapsed.setVisibility(
                        sCainiaoCollapsedGrandVisibility);
            }
            sCainiaoCollapsedGrand = null;
        }
        for (Object[] e : sCainiaoFoldedExtra) {
            try {
                ((View) e[0]).setVisibility((Integer) e[1]);
            } catch (Throwable ignored) {
            }
        }
        sCainiaoFoldedExtra.clear();
        for (java.util.Map.Entry<View, Object[]> e
                : sCainiaoExtendedOrig.entrySet()) {
            try {
                View v = e.getKey();
                Object[] o = e.getValue();
                ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    lp.height = (Integer) o[0];
                    ((ViewGroup.MarginLayoutParams) lp).bottomMargin =
                            (Integer) o[1];
                    v.setLayoutParams(lp);
                }
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(),
                        v.getPaddingRight(), (Integer) o[2]);
                if (v instanceof ViewGroup) {
                    ((ViewGroup) v).setClipToPadding((Boolean) o[3]);
                }
            } catch (Throwable ignored) {
            }
        }
        sCainiaoExtendedOrig.clear();
        sCainiaoExtendLastMs = 0;
        sCainiaoHomeContainerRef = null;
        sCainiaoDumped = false;
        if (sCainiaoBackdropOrig != null) {
            try {
                View b = (View) sCainiaoBackdropOrig[0];
                ViewGroup.LayoutParams lp = b.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    lp.height = (Integer) sCainiaoBackdropOrig[1];
                    ((ViewGroup.MarginLayoutParams) lp).bottomMargin =
                            (Integer) sCainiaoBackdropOrig[2];
                    float w = (Float) sCainiaoBackdropOrig[3];
                    if (w >= 0 && lp instanceof android.widget
                            .LinearLayout.LayoutParams) {
                        ((android.widget.LinearLayout.LayoutParams) lp)
                                .weight = w;
                    }
                    b.setLayoutParams(lp);
                }
                b.setPadding(b.getPaddingLeft(), b.getPaddingTop(),
                        b.getPaddingRight(),
                        (Integer) sCainiaoBackdropOrig[4]);
            } catch (Throwable ignored) {
            }
            sCainiaoBackdropOrig = null;
        }
    }

    /**
     * Whether a container holds any visible leaf content (text or
     * a laid-out image). A wide bottom container without any is a
     * pure background strip, safe to hide (Cainiao, v0.0.29).
     */
    private static boolean hasVisibleLeafContent(View v, int depth) {
        if (v == null || depth > 6
                || v.getVisibility() != View.VISIBLE) {
            return false;
        }
        if (v instanceof android.widget.TextView) {
            CharSequence t = ((android.widget.TextView) v).getText();
            return t != null && t.length() > 0;
        }
        if (v instanceof android.widget.ImageView) {
            return v.getWidth() > 0 && v.getHeight() > 0;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hasVisibleLeafContent(g.getChildAt(i),
                        depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Cainiao pure-white band below the pill (v0.0.29 field
     * screenshot). The anchored row lives inside a
     * {@code navigation_tab_view} wrapper (1440x210 in the field
     * dump); install reparents the row into the pill host inside
     * that wrapper, so the wrapper's own white background stayed
     * behind as a full-width band under/around the floating
     * pill — stripNewAppChrome only clears inside the bar, and
     * hideNewAppChrome only hides siblings, never an ancestor.
     * Clear the background of every bottom-band-shaped ancestor
     * of the host (nearly full width, no taller than 140dp, near
     * the screen bottom) so the page behind shows through; a
     * full-height page container is never touched. Originals are
     * remembered for uninstall, and the watcher re-asserts this
     * per frame in case Cainiao repaints the wrapper.
     */
    /** Alpha-hide Cainiao's tinted navigation background. */
    private static void hideCainiaoNavBackground(ViewGroup g,
            int depth, int[] budget) {
        if (g == null || depth > 42 || budget[0]-- <= 0) {
            return;
        }
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if ("navigationBarBackground".equals(idEntryName(c))
                    && c.getAlpha() != 0f
                    && !sNewChromeHidden.containsKey(c)) {
                sNewChromeHidden.put(c, c.getAlpha());
                c.setAlpha(0f);
                LiquidGlassModule.log(android.util.Log.INFO,
                        "cainiao navigation background hidden");
            }
            if (c instanceof ViewGroup
                    && !(c instanceof LiquidGlassHostLayout)) {
                hideCainiaoNavBackground((ViewGroup) c,
                        depth + 1, budget);
            }
        }
    }

    /** Solid blue-dominant colour background (Cainiao brand). */
    private static boolean isSolidBlue(
            android.graphics.drawable.Drawable d) {
        if (!(d instanceof android.graphics.drawable.ColorDrawable)) {
            return false;
        }
        int c = ((android.graphics.drawable.ColorDrawable) d)
                .getColor();
        int r = android.graphics.Color.red(c);
        int g = android.graphics.Color.green(c);
        int b = android.graphics.Color.blue(c);
        return android.graphics.Color.alpha(c) > 0
                && b > r + 30 && b >= g;
    }

    /**
     * v0.0.31 Cainiao: alpha-hide full-width bottom strips whose
     * background is solid brand blue and which hold no visible
     * leaf content (never the pill host or its descendants).
     * Restored on uninstall via sNewChromeHidden.
     */
    private static void sweepCainiaoBlueStrips(ViewGroup g,
            View host, int depth, int[] budget) {
        if (g == null || depth > 42 || budget[0]-- <= 0) {
            return;
        }
        float density = g.getResources().getDisplayMetrics().density;
        int rootW = g.getRootView() == null ? 0
                : g.getRootView().getWidth();
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c == host || c instanceof LiquidGlassHostLayout) {
                continue;
            }
            if (c.getVisibility() == View.VISIBLE
                    && !sNewChromeHidden.containsKey(c)
                    && isSolidBlue(c.getBackground())
                    && rootW > 0 && c.getWidth() >= rootW * 0.9f
                    && c.getHeight() > 0
                    && c.getHeight() <= Math.round(density * 320f)
                    && nearScreenBottom(c)) {
                sNewChromeHidden.put(c, c.getAlpha());
                c.setAlpha(0f);
                LiquidGlassModule.log(android.util.Log.INFO,
                        "cainiao blue strip hidden "
                                + c.getClass().getSimpleName()
                                + " " + c.getWidth() + "x"
                                + c.getHeight());
                continue;
            }
            if (c instanceof ViewGroup) {
                sweepCainiaoBlueStrips((ViewGroup) c, host,
                        depth + 1, budget);
            }
        }
    }

    /** Finds Cainiao's home_page_container by id entry name. */
    private static View findCainiaoHomeContainer(ViewGroup g,
            View host, int depth, int[] budget) {
        if (g == null || depth > 42 || budget[0]-- <= 0) {
            return null;
        }
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c == host || c instanceof LiquidGlassHostLayout) {
                continue;
            }
            if ("home_page_container".equals(idEntryName(c))) {
                return c;
            }
            if (c instanceof ViewGroup) {
                View found = findCainiaoHomeContainer(
                        (ViewGroup) c, host, depth + 1, budget);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * v0.0.36: the surviving blue layer is home_page_container
     * itself (field bottom-dump: full-height 1440x3144,
     * bg #FF6DB7FF, navigation_bar_layout already folded
     * vis=8). It is a content-side container, not an ancestor
     * of the decor-overlay pill host, so every ancestor/strip
     * sweep missed it; only the vacated bottom strip exposes
     * it. Recolour its solid-blue background to the content
     * tone (recommend_view_root #FFF0F3F7 in the same dump)
     * on the main interface only; children/content untouched,
     * original restored on uninstall via sCainiaoClearedBg,
     * watcher re-asserts if Cainiao repaints it blue.
     */
    private static void clearCainiaoHomeContainerBg(
            LiquidGlassHostLayout host) {
        Activity act = sActivityRef.get();
        if (act == null || !isMainActivity(HostApp.CAINIAO, act)) {
            return;
        }
        View container = sCainiaoHomeContainerRef == null ? null
                : sCainiaoHomeContainerRef.get();
        if (container == null || !container.isAttachedToWindow()
                || !"home_page_container".equals(
                        idEntryName(container))) {
            View root = host.getRootView();
            container = root instanceof ViewGroup
                    ? findCainiaoHomeContainer((ViewGroup) root,
                            host, 0, new int[]{30000})
                    : null;
            sCainiaoHomeContainerRef = container == null ? null
                    : new WeakReference<>(container);
        }
        if (container == null
                || !isSolidBlue(container.getBackground())) {
            return;
        }
        int orig = ((android.graphics.drawable.ColorDrawable)
                container.getBackground()).getColor();
        if (!sCainiaoClearedBg.containsKey(container)) {
            sCainiaoClearedBg.put(container,
                    container.getBackground());
        }
        container.setBackgroundColor(0xFFF0F3F7);
        DiagLog.report("INFO",
                "cainiao home_page_container blue cleared bg=#"
                        + String.format("%08X", orig) + " "
                        + container.getWidth() + "x"
                        + container.getHeight());
    }

    private static void clearCainiaoBottomBand(
            LiquidGlassHostLayout host) {
        if (LiquidGlassModule.app() != HostApp.CAINIAO
                || host == null) {
            return;
        }
        try {
            // v0.0.33: keep the folded wrapper folded if Cainiao
            // re-shows it on a page rebuild.
            if (sCainiaoCollapsedParent != null) {
                ViewGroup cp = sCainiaoCollapsedParent.get();
                if (cp != null
                        && cp.getVisibility() != View.GONE) {
                    cp.setVisibility(View.GONE);
                }
            }
            if (sCainiaoCollapsedGrand != null) {
                ViewGroup cg = sCainiaoCollapsedGrand.get();
                if (cg != null
                        && cg.getVisibility() != View.GONE) {
                    cg.setVisibility(View.GONE);
                }
            }
            for (Object[] e : sCainiaoFoldedExtra) {
                try {
                    View v = (View) e[0];
                    if (v.getVisibility() != View.GONE) {
                        v.setVisibility(View.GONE);
                    }
                } catch (Throwable ignored) {
                }
            }
            // v0.0.36: blue layer named by bottom-dump.
            clearCainiaoHomeContainerBg(host);
            float density = host.getResources()
                    .getDisplayMetrics().density;
            // v0.0.30: the remaining band is BLUE (field
            // screenshot), full width below the pill — the
            // wrapper chain / system navigation background
            // tinted brand-blue. Widen: deeper ancestors,
            // taller cap, solid-colour backgrounds, and the
            // navigationBarBackground view itself (alpha 0,
            // restored on uninstall via sNewChromeHidden).
            int maxBandH = Math.round(density * 200f);
            View rootView = host.getRootView();
            if (rootView instanceof ViewGroup) {
                hideCainiaoNavBackground((ViewGroup) rootView, 0,
                        new int[]{30000});
            }
            // v0.0.31: the band is STILL blue full-width below
            // the pill. The remaining blue must live on a taller
            // ancestor (past the 200dp cap), a sibling strip, or
            // the window navigation colour. Deep-dig, Cainiao
            // only: clear any ancestor whose background is a
            // solid blue-dominant colour at ANY height (page
            // content covers it above the pill; originals are
            // restored on uninstall), sweep the decor for
            // full-width bottom blue strips with no leaf
            // content, and force the navigation-bar colour
            // transparent on the main window.
            try {
                Activity act = sActivityRef.get();
                if (act != null && isMainActivity(
                        HostApp.CAINIAO, act)) {
                    act.getWindow().setNavigationBarColor(
                            android.graphics.Color.TRANSPARENT);
                    act.getWindow().setNavigationBarContrastEnforced(false);
                    // v0.0.32: blue may be the window/root
                    // background showing through the vacated
                    // strip (not a ColorDrawable, so colour
                    // tests missed it). Clear both; the page
                    // content paints its own background above.
                    // v0.0.35: null window background let the
                    // brand-blue theme show through the vacated
                    // strip; paint window+decor white instead.
                    act.getWindow().setBackgroundDrawable(
                            new android.graphics.drawable.ColorDrawable(
                                    android.graphics.Color.WHITE));
                    View decorBg = act.getWindow().getDecorView();
                    if (decorBg != null
                            && (decorBg.getBackground() == null
                                    || isSolidBlue(
                                            decorBg.getBackground()))) {
                        decorBg.setBackgroundColor(
                                android.graphics.Color.WHITE);
                    }
                }
            } catch (Throwable ignored) {
            }
            if (rootView instanceof ViewGroup) {
                sweepCainiaoBlueStrips((ViewGroup) rootView, host,
                        0, new int[]{30000});
            }
            View root = host.getRootView();
            int rootW = root == null ? 0 : root.getWidth();
            android.view.ViewParent p = host.getParent();
            for (int depth = 0; depth < 12 && p instanceof View;
                    depth++) {
                View v = (View) p;
                if (v.getBackground() != null
                        && v.getHeight() > 0
                        && (v.getHeight() <= maxBandH
                                || isSolidBlue(v.getBackground()))
                        && (rootW <= 0
                                || v.getWidth() >= rootW * 0.9f)
                        && nearScreenBottom(v)
                        && v.getId() != android.R.id.content) {
                    if (!sCainiaoClearedBg.containsKey(v)) {
                        sCainiaoClearedBg.put(v, v.getBackground());
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "cainiao bottom band cleared: "
                                        + v.getClass().getSimpleName()
                                        + " " + v.getWidth() + "x"
                                        + v.getHeight());
                    }
                    v.setBackground(null);
                }
                p = v.getParent();
            }
            stretchCainiaoBackdrop(host);
            extendCainiaoContent(host);
            dumpCainiaoBottomOnce(host);
        } catch (Throwable t) {
            LiquidGlassModule.logErr(
                    "clearCainiaoBottomBand failed", t);
        }
    }

    private static boolean sCainiaoDumped;
    private static Object[] sCainiaoBackdropOrig;

    /**
     * v0.0.37: v0.0.36 recoloured home_page_container, so the
     * blue block became a light band — the content itself still
     * stops at the vacated strip top (2933 in the field dump,
     * exactly navigation_bar_layout's top). Stretching the
     * backdrop was not enough: it was already full height
     * (1440x3144); the reserve lives inside, as scroller bottom
     * padding with clipToPadding on and/or containers ending at
     * the strip top. Walk home_page_container (throttled, this
     * runs from the per-frame watcher): scrollers get
     * clipToPadding=false + pill reserve padding so rows render
     * through the band; known content containers lose bottom
     * margin/padding; any full-width container ending at the
     * strip top is extended to the root bottom. Originals are
     * recorded once and restored on uninstall.
     */
    private static void extendCainiaoContent(
            LiquidGlassHostLayout host) {
        long now = SystemClock.uptimeMillis();
        if (now - sCainiaoExtendLastMs < 2000) {
            return;
        }
        sCainiaoExtendLastMs = now;
        Activity act = sActivityRef.get();
        if (act == null || !isMainActivity(HostApp.CAINIAO, act)) {
            return;
        }
        View container = sCainiaoHomeContainerRef == null ? null
                : sCainiaoHomeContainerRef.get();
        View root = host.getRootView();
        if (container == null || !container.isAttachedToWindow()) {
            container = root instanceof ViewGroup
                    ? findCainiaoHomeContainer((ViewGroup) root,
                            host, 0, new int[]{30000})
                    : null;
            sCainiaoHomeContainerRef = container == null ? null
                    : new WeakReference<>(container);
        }
        if (!(container instanceof ViewGroup) || root == null
                || root.getHeight() <= 0) {
            return;
        }
        int reserve = bottomReserve(host);
        if (reserve <= 0) {
            reserve = Math.round(host.getResources()
                    .getDisplayMetrics().density * 88f);
        }
        int[] rootLoc = new int[2];
        root.getLocationOnScreen(rootLoc);
        extendCainiaoContentWalk((ViewGroup) container, host,
                root.getWidth(), root.getHeight(), rootLoc[1],
                reserve, 0, new int[]{30000});
    }

    private static void extendCainiaoContentWalk(ViewGroup g,
            View host, int rootW, int rootH, int rootTop,
            int reserve, int depth, int[] budget) {
        if (depth > 42 || budget[0]-- <= 0) {
            return;
        }
        int stripTop = rootH - 211;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c == host || c instanceof LiquidGlassHostLayout
                    || c.getVisibility() != View.VISIBLE) {
                continue;
            }
            if (c instanceof ViewGroup) {
                ViewGroup cg = (ViewGroup) c;
                boolean parentIsScroller = isScroller(g);
                if (!parentIsScroller
                        && c.getWidth() >= rootW * 0.9f
                        && c.getHeight() >= 250) {
                    int[] loc = new int[2];
                    c.getLocationOnScreen(loc);
                    int top = loc[1] - rootTop;
                    int bottom = top + c.getHeight();
                    String id = idEntryName(c);
                    boolean known = "recommend_view_root".equals(id)
                            || "home_package_ptr".equals(id)
                            || "home_package_list_view".equals(id)
                            || "rl_recommend_list_view".equals(id)
                            || "fl_viewpager_container".equals(id)
                            || "home_footer_viewpager".equals(id)
                            || "fl_recommend_root_view".equals(id)
                            || "above_tab_container".equals(id);
                    boolean scroller = isScroller(c);
                    boolean endsAtStrip = bottom >= stripTop - 16
                            && bottom <= stripTop + 16;
                    if (scroller || known || endsAtStrip) {
                        extendCainiaoOne(cg, id, top, bottom, rootH,
                                reserve, scroller);
                    }
                }
                extendCainiaoContentWalk(cg, host, rootW, rootH,
                        rootTop, reserve, depth + 1, budget);
            }
        }
    }

    private static void extendCainiaoOne(ViewGroup c, String id,
            int top, int bottom, int rootH, int reserve,
            boolean scroller) {
        ViewGroup.LayoutParams lp = c.getLayoutParams();
        if (!(lp instanceof ViewGroup.MarginLayoutParams)) {
            return;
        }
        ViewGroup.MarginLayoutParams mlp =
                (ViewGroup.MarginLayoutParams) lp;
        boolean first = !sCainiaoExtendedOrig.containsKey(c);
        if (first) {
            sCainiaoExtendedOrig.put(c, new Object[]{lp.height,
                    mlp.bottomMargin, c.getPaddingBottom(),
                    c.getClipToPadding()});
        }
        int gap = rootH - bottom;
        boolean changed = false;
        if (mlp.bottomMargin != 0) {
            mlp.bottomMargin = 0;
            changed = true;
        }
        if (gap > 8) {
            if (lp.height >= 0) {
                lp.height += gap;
            } else {
                mlp.bottomMargin -= gap;
            }
            changed = true;
        }
        if (changed) {
            c.setLayoutParams(lp);
        }
        int wantPad = scroller ? reserve : 0;
        if (c.getClipToPadding()) {
            c.setClipToPadding(false);
            changed = true;
        }
        if (c.getPaddingBottom() != wantPad) {
            c.setPadding(c.getPaddingLeft(), c.getPaddingTop(),
                    c.getPaddingRight(), wantPad);
            changed = true;
        }
        if (first || changed) {
            DiagLog.report("INFO", "cainiao content extend "
                    + c.getClass().getSimpleName() + " id=" + id
                    + " rect=" + top + ".." + bottom
                    + " rootH=" + rootH + " gap=" + gap
                    + " lpH=" + lp.height
                    + " bottomMargin=" + mlp.bottomMargin
                    + " padB=" + c.getPaddingBottom()
                    + " clip=" + c.getClipToPadding()
                    + " scroller=" + scroller);
        }
    }

    /**
     * v0.0.35: folding the strip ancestors was not enough — the
     * content (backdrop) still stops above the vacated strip, so
     * the blue root/window shows. Stretch the backdrop into the
     * strip: in a vertical LinearLayout give it weight 1 /
     * height 0 and zero bottom margin; otherwise zero its bottom
     * margin and match parent height. Originals restored on
     * uninstall via restoreNewAppChrome.
     */
    private static void stretchCainiaoBackdrop(
            LiquidGlassHostLayout host) {
        ViewGroup backdrop = sPagerRef.get();
        if (backdrop == null || backdrop.getParent() == null) {
            return;
        }
        ViewGroup.LayoutParams lp = backdrop.getLayoutParams();
        if (!(lp instanceof ViewGroup.MarginLayoutParams)) {
            return;
        }
        ViewGroup.MarginLayoutParams mlp =
                (ViewGroup.MarginLayoutParams) lp;
        boolean verticalFlow = backdrop.getParent()
                instanceof android.widget.LinearLayout
                && ((android.widget.LinearLayout)
                        backdrop.getParent()).getOrientation()
                        == android.widget.LinearLayout.VERTICAL;
        boolean changed = false;
        if (sCainiaoBackdropOrig == null) {
            float w = lp instanceof android.widget.LinearLayout
                    .LayoutParams
                    ? ((android.widget.LinearLayout.LayoutParams) lp)
                            .weight : -1f;
            sCainiaoBackdropOrig = new Object[]{backdrop, lp.height,
                    mlp.bottomMargin, w, backdrop.getPaddingBottom()};
            DiagLog.report("INFO", "cainiao backdrop stretch parent="
                    + backdrop.getParent().getClass().getSimpleName()
                    + " verticalFlow=" + verticalFlow
                    + " backdrop=" + backdrop.getWidth() + "x"
                    + backdrop.getHeight() + " lpH=" + lp.height
                    + " bottomMargin=" + mlp.bottomMargin);
        }
        if (mlp.bottomMargin != 0) {
            mlp.bottomMargin = 0;
            changed = true;
        }
        if (verticalFlow && lp instanceof android.widget
                .LinearLayout.LayoutParams) {
            android.widget.LinearLayout.LayoutParams llp =
                    (android.widget.LinearLayout.LayoutParams) lp;
            if (llp.weight != 1f || llp.height != 0) {
                llp.weight = 1f;
                llp.height = 0;
                changed = true;
            }
        } else if (!verticalFlow
                && lp.height != ViewGroup.LayoutParams.MATCH_PARENT
                && lp.height > 0) {
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            changed = true;
        }
        if (backdrop.getPaddingBottom() > 0) {
            backdrop.setClipToPadding(false);
            backdrop.setPadding(backdrop.getPaddingLeft(),
                    backdrop.getPaddingTop(),
                    backdrop.getPaddingRight(), 0);
        }
        if (changed) {
            backdrop.setLayoutParams(lp);
        }
    }

    /**
     * v0.0.35 probe-style bottom dump (once per install, delayed
     * so layout settles): every full-width view intersecting the
     * bottom 340px with class/id/rect/vis/alpha/background, so
     * the surviving blue layer can be named from the log.
     */
    private static void dumpCainiaoBottomOnce(
            LiquidGlassHostLayout host) {
        if (sCainiaoDumped) {
            return;
        }
        sCainiaoDumped = true;
        host.postDelayed(() -> {
            try {
                View root = host.getRootView();
                if (!(root instanceof ViewGroup)) {
                    return;
                }
                StringBuilder sb = new StringBuilder();
                dumpCainiaoBottom((ViewGroup) root, root, sb,
                        new int[]{4000}, 0);
                String[] lines = sb.toString().split("\n");
                for (int i = 0; i < lines.length; i += 6) {
                    StringBuilder chunk = new StringBuilder(
                            "cainiao bottom-dump ");
                    for (int j = i; j < Math.min(i + 6,
                            lines.length); j++) {
                        chunk.append(lines[j]).append(" | ");
                    }
                    DiagLog.report("INFO", chunk.toString());
                }
            } catch (Throwable ignored) {
            }
        }, 1500L);
    }

    private static void dumpCainiaoBottom(ViewGroup g, View root,
            StringBuilder sb, int[] budget, int depth) {
        if (budget[0]-- <= 0 || depth > 42) {
            return;
        }
        int[] loc = new int[2];
        int[] rootLoc = new int[2];
        root.getLocationOnScreen(rootLoc);
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            c.getLocationOnScreen(loc);
            int top = loc[1] - rootLoc[1];
            int bottom = top + c.getHeight();
            if (c.getWidth() >= root.getWidth() * 0.9f
                    && bottom > root.getHeight() - 340
                    && top < root.getHeight()) {
                android.graphics.drawable.Drawable bg =
                        c.getBackground();
                String bgDesc = bg == null ? "null"
                        : bg.getClass().getSimpleName()
                                + (bg instanceof android.graphics
                                        .drawable.ColorDrawable
                                        ? String.format("#%08X",
                                                ((android.graphics
                                                        .drawable
                                                        .ColorDrawable) bg)
                                                        .getColor())
                                        : "");
                sb.append(c.getClass().getSimpleName())
                        .append(" id=").append(idEntryName(c))
                        .append(" [").append(top).append("..")
                        .append(bottom).append(" ")
                        .append(c.getWidth()).append("x")
                        .append(c.getHeight()).append("]")
                        .append(" vis=").append(c.getVisibility())
                        .append(" a=").append(c.getAlpha())
                        .append(" bg=").append(bgDesc)
                        .append("\n");
            }
            if (c instanceof ViewGroup
                    && !(c instanceof LiquidGlassHostLayout)) {
                dumpCainiaoBottom((ViewGroup) c, root, sb,
                        budget, depth + 1);
            }
        }
    }

    /**
     * Clears stock backgrounds inside a v0.0.25 bar down to the
     * inner clickable cell (Meituan's 首页/小团 descriptions and
     * selected backgrounds live one level below the cell
     * container). Text/Image leaves keep theirs (badges, icons).
     */
    private static void stripNewAppChrome(View v, int depth) {
        if (v == null || depth > 3) {
            return;
        }
        if (!(v instanceof android.widget.TextView)
                && !(v instanceof android.widget.ImageView)
                && v.getBackground() != null) {
            v.setBackground(null);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                stripNewAppChrome(g.getChildAt(i), depth + 1);
            }
        }
    }

    /**
     * Hides the hairline the app rules across the top of its docked bar.
     *
     * <p>QQ draws it as a sibling of the bar — a 1px full-width View with a flat
     * colour — so clearing backgrounds inside the bar never reaches it, and once
     * the bar floats away it is left behind as a line straight across the page.
     * Matched on shape, not class: it is a bare {@code android.view.View}, a name
     * far too common to go by. One pixel tall and nearly the full width is not
     * something else in this layout.
     */
    private static void hideBarHairline(ViewGroup parent, View tabView) {
        float density = parent.getResources().getDisplayMetrics().density;
        int maxThickness = Math.max(2, Math.round(density * 1.5f));
        HostApp app = LiquidGlassModule.app();
        // QQ's separator ([0,2974 1440x1] on the probe device, directly
        // above the strip) and PDD's divider (y=2971, above the cells)
        // may sit beside an ancestor of the bar; scan up the chain for
        // those two. Taobao/WeChat keep the single-parent scan.
        int levels = app == HostApp.QQ || app == HostApp.PDD ? 4 : 1;
        ViewGroup level = parent;
        for (int depth = 0; depth < levels && level != null; depth++) {
            for (int i = 0; i < level.getChildCount(); i++) {
                View c = level.getChildAt(i);
                if (c == tabView || c instanceof LiquidGlassHostLayout
                        || c.getVisibility() != View.VISIBLE
                        || c instanceof ViewGroup) {
                    continue;
                }
                if (c.getHeight() > 0 && c.getHeight() <= maxThickness
                        && c.getWidth() >= level.getWidth() * 0.9f
                        && c.getBackground() != null
                        && nearScreenBottom(c)) {
                    // 2026-11-05 home-back fix: PDD's exit branch needs
                    // this divider present at back-press time, so for
                    // PDD (and frozen Taobao) it is made fully
                    // transparent instead of GONE, leaving no stray
                    // line and a working back key. It is tracked so
                    // uninstall can restore its alpha.
                    if (app == HostApp.PDD || app == HostApp.TAOBAO) {
                        if (c.getAlpha() != 0f) {
                            c.setAlpha(0f);
                            LiquidGlassModule.log(android.util.Log.INFO,
                                    "hairline transparent, "
                                            + c.getHeight() + "px");
                        }
                        sHairlineRef = new WeakReference<>(c);
                    } else {
                        c.setVisibility(View.GONE);
                        sHairlineRef = new WeakReference<>(c);
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "hid the bar's " + c.getHeight()
                                        + "px hairline");
                    }
                }
            }
            level = level.getParent() instanceof ViewGroup
                    ? (ViewGroup) level.getParent() : null;
        }
    }

    /** Whether a thin view sits in the bottom band where bars live. */
    private static boolean nearScreenBottom(View c) {
        View root = c.getRootView();
        if (root == null || root.getHeight() <= 0) {
            return true;
        }
        int[] loc = new int[2];
        int[] rootLoc = new int[2];
        c.getLocationOnScreen(loc);
        root.getLocationOnScreen(rootLoc);
        return loc[1] - rootLoc[1] > root.getHeight() * 0.7f;
    }

    /**
     * Turns off the divider strips {@code android.widget.TabWidget} draws itself.
     *
     * <p>QQ's bar is a TabWidget subclass, and the strips are painted in
     * {@code dispatchDraw} rather than through the background — clearing the
     * background does not touch them, and they would run right across the pill.
     */
    private static void disableTabWidgetStrips(View tabView) {
        if (tabView instanceof android.widget.TabWidget) {
            android.widget.TabWidget tw = (android.widget.TabWidget) tabView;
            tw.setStripEnabled(false);
            tw.setDividerDrawable(null);
        }
        // Taobao: the TabWidget is nested inside TBFragmentTabHost.
        if (tabView instanceof ViewGroup) {
            ViewGroup row = TabBarBridge.findTabRow((ViewGroup) tabView);
            if (row instanceof android.widget.TabWidget) {
                android.widget.TabWidget tw = (android.widget.TabWidget) row;
                tw.setStripEnabled(false);
                tw.setDividerDrawable(null);
            }
        }
    }

    /**
     * Clears Taobao's stock bar chrome: tab-host background, the
     * uik_navigation_tab_background frame and its 1px divider, the inner
     * LinearLayout/TabWidget backgrounds and each indicator's own
     * background. Stops at the indicator tabs — their children (icon,
     * label, badge, home overlay) keep theirs.
     */
    private static void stripTaobaoChrome(View v, int depth) {
        if (v == null || depth > 6) {
            return;
        }
        if (v.getBackground() != null) {
            v.setBackground(null);
        }
        if ("com.taobao.tao.navigation.NavigationTabIndicatorView"
                .equals(v.getClass().getName())) {
            return; // do not descend into a tab
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                stripTaobaoChrome(g.getChildAt(i), depth + 1);
            }
        }
    }

    /**
     * Drops the room the bar holds at its bottom for the navigation bar.
     *
     * <p>A docked bar has to keep its tabs clear of the gesture pill, and QQ
     * does it with bottom padding — 60px here, exactly the navigation inset.
     * Floating puts the pill above that area to begin with, so the reserve
     * survives only as a band of empty glass under the tabs, as tall as the
     * inset. It has to go before the bar's height is read, since that height
     * is what the pill is built to.
     *
     * <p>WeChat reserves nothing (its bar measures 162px with no padding at
     * all), so this is a no-op there.
     *
     * @return the padding removed, which the caller owes the pill's height
     */
    /**
     * Bar height that leaves the same gap above and below the tabs' content.
     *
     * <p>The bar's own height is not trustworthy under edge-to-edge. On some
     * devices 8.0.72 sizes the bar to cover the navigation inset without putting
     * it anywhere {@link #dropNavReserve} can find it, so the bar measures some
     * 20dp taller than what it actually draws. The pill inherits that as a band
     * of dead space along its bottom edge: the tabs sit against the top with a
     * gap underneath — measured at +72px and +53px on the two devices in
     * issue #1, against −3px on a third whose reserve is a single pixel and
     * which therefore cannot reproduce it at all.
     *
     * <p>So it is measured off the content instead. Whatever gap the bar leaves
     * above its icons is the one it means to have; mirroring that below gives
     * the height the bar would have had without the inset, no matter which route
     * the inset took to get in.
     *
     * <p>Only ever shrinks the bar. If the content cannot be located, or the
     * symmetric height would be taller than what the bar reports, the bar's own
     * height stands.
     */
    /**
     * Tab-content bounds (icon+label leaves) relative to the bar's own
     * top, walking the real offset chain tab -> ... -> bar. The old
     * math used only tabRow.getTop() + tab.getTop(), which misses any
     * intermediate container offset and under-read the content top —
     * one route to a bar height that cut the label row off.
     *
     * @return {top, bottom} or null when nothing measurable
     */
    private static int[] contentBounds(ViewGroup tabRow, ViewGroup tabView) {
        if (tabRow == null || tabView == null) {
            return null;
        }
        int rowOffset = 0;
        View cur = tabRow;
        while (cur != null && cur != tabView) {
            rowOffset += cur.getTop();
            cur = cur.getParent() instanceof View
                    ? (View) cur.getParent() : null;
        }
        if (cur != tabView) {
            rowOffset = tabRow.getTop();
        }
        int top = Integer.MAX_VALUE;
        int bottom = 0;
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View tab = tabRow.getChildAt(i);
            if (tab.getVisibility() != View.VISIBLE) {
                continue;
            }
            int[] b = {Integer.MAX_VALUE, 0};
            leafBounds(tab, 0, b);
            if (b[0] < b[1]) {
                int base = rowOffset + tab.getTop();
                top = Math.min(top, base + b[0]);
                bottom = Math.max(bottom, base + b[1]);
            }
        }
        if (top == Integer.MAX_VALUE || bottom <= top) {
            return null;
        }
        // v0.0.16: QQ labels still sat below the pill after the
        // v0.0.15 content formula, so the leaf-offset chain is
        // evidently under-reading the label row there (label drawn
        // past its column's laid-out bounds / offset chain missing
        // a link). Measure the label TextViews directly in window
        // coordinates against the bar's window top and take the
        // larger bottom — the pill height is then defined by the
        // label's real bottom edge, whatever the layout math says.
        int[] labelBounds = labelBoundsInBar(tabRow, tabView);
        if (labelBounds != null) {
            top = Math.min(top, labelBounds[0]);
            bottom = Math.max(bottom, labelBounds[1]);
            sLabelBottom = labelBounds[1];
        }
        sContentTop = top;
        sContentBottom = bottom;
        return new int[]{top, bottom};
    }

    /** Last measured label bottom relative to the bar top (diag). */
    private static int sLabelBottom = -1;

    /**
     * Icon/label TextView bounds relative to the bar's top, from
     * window coordinates (includes translations and any overflow
     * past the tab column). Null when nothing is laid out yet.
     */
    private static int[] labelBoundsInBar(ViewGroup tabRow,
                                          ViewGroup tabView) {
        try {
            int[] barLoc = new int[2];
            tabView.getLocationInWindow(barLoc);
            if (tabView.getHeight() <= 0) {
                return null;
            }
            int top = Integer.MAX_VALUE;
            int bottom = 0;
            for (int i = 0; i < tabRow.getChildCount(); i++) {
                View tab = tabRow.getChildAt(i);
                if (tab.getVisibility() != View.VISIBLE) {
                    continue;
                }
                int[] b = {Integer.MAX_VALUE, 0};
                labelLeafBounds(tab, barLoc[1], b, 0);
                if (b[0] < b[1]) {
                    top = Math.min(top, b[0]);
                    bottom = Math.max(bottom, b[1]);
                }
            }
            return bottom > top && top != Integer.MAX_VALUE
                    ? new int[]{top, bottom} : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void labelLeafBounds(View v, int barWindowTop,
                                        int[] out, int depth) {
        if (v == null || depth > 10
                || v.getVisibility() != View.VISIBLE) {
            return;
        }
        if (v instanceof android.widget.TextView) {
            android.widget.TextView tv = (android.widget.TextView) v;
            if (tv.getText() == null || tv.getText().length() == 0
                    || tv.getHeight() <= 0) {
                return;
            }
            int[] loc = new int[2];
            tv.getLocationInWindow(loc);
            int relTop = loc[1] - barWindowTop;
            out[0] = Math.min(out[0], relTop);
            out[1] = Math.max(out[1], relTop + tv.getHeight());
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                labelLeafBounds(g.getChildAt(i), barWindowTop, out,
                        depth + 1);
            }
        }
    }

    /**
     * Desired bar height from content bounds: content bottom plus the
     * same gap the bar leaves above the content (at least a 4dp rim),
     * so icon AND label always sit inside the pill. Absolute formula
     * — recomputing it can never compound the way the old per-segment
     * +24dp growth did. Clamped to the hard cap when one is set.
     */
    private static int desiredContentBarHeight(
            int[] bounds, float density, int hardCap) {
        int rim = Math.round(density * 4f);
        int desired = bounds[1] + Math.max(bounds[0], rim);
        int floor = bounds[1] + rim;
        if (LiquidGlassModule.app() == HostApp.QQ) {
            // v0.0.17: label floor wins over the cap (cap is raised
            // to match at install/calibration and logged there).
            return Math.max(desired, floor);
        }
        if (hardCap > 0) {
            desired = Math.min(desired, hardCap);
        }
        return Math.max(desired, Math.min(floor,
                hardCap > 0 ? hardCap : Integer.MAX_VALUE));
    }

    private static int contentBarHeight(ViewGroup tabRow, ViewGroup tabView,
                                        int fallback, float density) {
        if (tabRow == null || fallback <= 0) {
            return fallback;
        }
        int[] bounds = contentBounds(tabRow, tabView);
        if (bounds == null) {
            return fallback;
        }
        int hardCap = fallback + Math.round(density * 24f);
        int desired = desiredContentBarHeight(bounds, density, hardCap);
        LiquidGlassModule.log(android.util.Log.INFO,
                "bar height: content " + bounds[0] + ".." + bounds[1]
                        + " -> " + desired + " (bar reports " + fallback
                        + ", cap " + hardCap + ")");
        return desired > 0 ? desired : fallback;
    }

    /**
     * Centres each tab's icon-and-label stack inside its own column.
     *
     * <p>Centring the tab <em>column</em> in the pill is not enough: PDD's
     * content sits low inside the column itself (the stack's centre is
     * below the column's centre), so even a perfectly centred column reads
     * as icons riding low in the glass. The shift is measured per tab off
     * the visible content leaves and applied as a translation to the tab's
     * own children, so the real tab and the droplet's redrawn copy of it
     * move together, while the tab box (and therefore the droplet's
     * position) does not move at all.
     *
     * <p>1.0.8's version of this measured with the generic leaf bounds,
     * which count a full-height layer — the tab's click consumer, which
     * spans the whole column — as content. That layer alone spans
     * 0..tabHeight, so the measurement always came back "already centred"
     * and nothing moved. Here full-height leaves are excluded from the
     * measurement, and only the click consumer itself (resolved through
     * its field) is excluded from the translation, so a full-height
     * content container still moves with its icon and label.
     */
    private static void centerPddTabContent(ViewGroup tabRow) {
        // v0.0.20 probe: PDD's pill inner height is the original cell
        // height and the icon/label stack already sits where the app
        // put it inside that cell. The old content-centring translation
        // (measured off a 142px content span) only moved the stack out
        // of its probed position, so it is retired: clear any stale
        // translation and leave children 0/1 exactly as laid out.
        // Children 2/3 (hidden) are never touched.
        if (LiquidGlassModule.app() != HostApp.PDD || tabRow == null) {
            return;
        }
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View tab = tabRow.getChildAt(i);
            if (!(tab instanceof ViewGroup)) {
                continue;
            }
            ViewGroup g = (ViewGroup) tab;
            for (int j = 0; j < Math.min(2, g.getChildCount()); j++) {
                View c = g.getChildAt(j);
                if (c.getTranslationY() != 0f) {
                    c.setTranslationY(0f);
                }
            }
        }
    }

    /**
     * Vertical span of a tab's real content, relative to the tab's top.
     * Like {@link #leafBounds} but ignoring full-height leaves: a layer
     * spanning the whole column (background, click consumer) is not
     * content, and letting it into the span centres nothing.
     */
    private static void tabContentBounds(View v, int tabHeight, int offset,
                                         int[] out) {
        if (v.getVisibility() != View.VISIBLE) {
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                tabContentBounds(c, tabHeight, offset + c.getTop(), out);
            }
            return;
        }
        if (v.getWidth() <= 0 || v.getHeight() <= 0
                || v.getHeight() >= tabHeight) {
            return;
        }
        out[0] = Math.min(out[0], offset);
        out[1] = Math.max(out[1], offset + v.getHeight());
    }

    /** A view a tab item exposes through a named field, or null. */
    private static View fieldView(View tab, String fieldName) {
        if (tab == null) {
            return null;
        }
        for (Class<?> k = tab.getClass(); k != null && k != Object.class;
                k = k.getSuperclass()) {
            try {
                java.lang.reflect.Field f = k.getDeclaredField(fieldName);
                f.setAccessible(true);
                Object v = f.get(tab);
                return v instanceof View ? (View) v : null;
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    /** Vertical extent of a tab's drawn content, relative to the tab column. */
    private static void leafBounds(View v, int offset, int[] out) {
        if (v.getVisibility() != View.VISIBLE) {
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                leafBounds(c, offset + c.getTop(), out);
            }
            return;
        }
        if (v.getWidth() <= 0 || v.getHeight() <= 0) {
            return;
        }
        out[0] = Math.min(out[0], offset);
        out[1] = Math.max(out[1], offset + v.getHeight());
    }

    private static int dropNavReserve(View tabView) {
        int reserve = tabView.getPaddingBottom();
        if (reserve <= 0) {
            return 0;
        }
        tabView.setPadding(tabView.getPaddingLeft(), tabView.getPaddingTop(),
                tabView.getPaddingRight(), 0);
        LiquidGlassModule.log(android.util.Log.INFO,
                "dropped the bar's " + reserve + "px navigation reserve");
        return reserve;
    }

    private static final int EDGE_TAG_KEY = 0x7F5A0002;

    /**
     * Lets the pages draw under the gesture bar.
     *
     * <p>WeChat's window stops at the navigation bar, so once the tab bar is
     * lifted off the bottom there is a dead strip below it that nothing ever
     * paints. Asking for the hide-navigation layout grows the window to the
     * whole screen; the navigation inset is then stripped on its way down the
     * tree, because otherwise WeChat's own containers just pad the same gap
     * straight back in.
     *
     * @return whether the window was actually grown
     */
    private static boolean extendUnderNavBar(Context ctx) {
        if (Build.VERSION.SDK_INT < 30) {
            return false;
        }
        if (ownWindowInsets()) {
            // PDD/Taobao size their frame to end at the navigation bar and manages
            // its own insets (its content area is the window minus the nav
            // strip, exactly). Stripping the inset from its tree would move
            // its hybrid pages; the pill anchors to the frame's own bottom
            // instead, where the stock bar sat.
            return false;
        }
        try {
            Activity activity = activityOf(ctx);
            if (activity == null) {
                activity = sActivityRef.get();
            }
            if (activity == null) {
                LiquidGlassModule.log(android.util.Log.WARN,
                        "no Activity for the window, bottom strip stays blank");
                return false;
            }
            android.view.Window w = activity.getWindow();
            View decor = w.getDecorView();
            boolean first = !Boolean.TRUE.equals(decor.getTag(EDGE_TAG_KEY));

            w.setNavigationBarColor(android.graphics.Color.TRANSPARENT);
            w.setNavigationBarContrastEnforced(false);
            android.view.WindowInsetsController ctrl = w.getInsetsController();
            if (ctrl != null) {
                // The gesture pill now sits on WeChat's own content rather than
                // on a system background, so it has to contrast with that.
                int light = android.view.WindowInsetsController
                        .APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(isNight(ctx) ? 0 : light, light);
            }
            decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            if (first) {
                decor.setTag(EDGE_TAG_KEY, Boolean.TRUE);
                // Chain, never replace: QQ/WeChat may keep their own
                // decor insets listener to lift the chat input bar
                // above the keyboard. Replacing it (pre-v0.0.11) left
                // QQ's input box under the IME. The previous listener
                // is read reflectively; if that fails we still pass
                // IME insets through untouched below.
                final View.OnApplyWindowInsetsListener previous =
                        previousInsetsListener(decor);
                decor.setOnApplyWindowInsetsListener((v, insets) -> {
                    int inset = rememberNavigationInset(insets);
                    LiquidGlassHostLayout host = sHostRef.get();
                    if (host != null
                            && host.getRootView() == v.getRootView()) {
                        syncHostBottomInset(host, inset);
                    }
                    if (imeBottom(insets) > 0) {
                        // Keyboard visible: hand the host the original
                        // insets exactly as the system sent them.
                        return previous != null
                                ? previous.onApplyWindowInsets(v, insets)
                                : v.onApplyWindowInsets(insets);
                    }
                    WindowInsets stripped = new WindowInsets.Builder(insets)
                            .setInsets(WindowInsets.Type.navigationBars(),
                                    android.graphics.Insets.NONE)
                            .setInsets(WindowInsets.Type.ime(),
                                    insets.getInsets(WindowInsets.Type.ime()))
                            .build();
                    return previous != null
                            ? previous.onApplyWindowInsets(v, stripped)
                            : v.onApplyWindowInsets(stripped);
                });
                LiquidGlassModule.log(android.util.Log.INFO,
                        "window extended under the navigation bar, inset="
                                + navInset(decor));
            }
            decor.requestApplyInsets();
            return true;
        } catch (Throwable t) {
            LiquidGlassModule.logErr("could not extend under the nav bar", t);
            return false;
        }
    }

    /**
     * Keeps the bottom strip filled without guessing at timings.
     *
     * <p>Coming back from a chat re-runs WeChat's own window setup, and it does
     * so on its own schedule — a delayed one-shot after resume sometimes lands
     * before WeChat has finished handing the navigation inset back. Watching the
     * pager's layout and the window's focus catches it whenever it happens.
     */
    private static void watchBottomInset(LiquidGlassHostLayout host, ViewGroup backdrop) {
        backdrop.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            extendPagesToBottom(backdrop);
            // Catches the transition frame itself rather than waiting for the
            // bar's next draw, so the strip never flashes on the way back.
            keepNavBarClear();
        });
        host.getViewTreeObserver().addOnWindowFocusChangeListener(hasFocus -> {
            if (!hasFocus) {
                return;
            }
            Activity a = sActivityRef.get();
            if (a != null) {
                reassertBottom(a);
            }
        });
    }

    /**
     * Re-applies the edge-to-edge window state and re-stretches the pages.
     *
     * <p>Runs on every resume of an already-installed window. WeChat restores
     * its own system-ui flags when a secondary screen closes, which hands the
     * navigation inset straight back to its containers.
     */
    private static void reassertBottom(Activity activity) {
        if (imeVisible(activity.getWindow().getDecorView())) {
            return; // keyboard up: leave window/insets to the host
        }
        if (!extendUnderNavBar(activity)) {
            return;
        }
        ViewGroup pager = sPagerRef.get();
        if (pager == null) {
            return;
        }
        pager.post(() -> extendPagesToBottom(pager));
        // The insets land a frame or two after the window is re-shown, and the
        // pages can only be stretched once the room is actually there.
        pager.postDelayed(() -> extendPagesToBottom(pager), 400L);
    }



    /**
     * Stops WeChat repainting the navigation bar over the content.
     *
     * <p>The chat screen opens inside LauncherUI — no Activity change, no window
     * focus change — and on its way in it paints the navigation bar opaque,
     * leaving it that way on the way out. That is the strip that reappears at
     * the bottom: not a layout gap, the system bar itself drawn over content
     * that already reaches the edge.
     *
     * <p>Correcting it after the fact is not enough. There is nothing to react
     * to, and a per-frame check only runs while something is being drawn — once
     * the list settles, no frames, no correction. So the call itself is
     * swallowed for this one window instead.
     */

    /** IME (keyboard) bottom inset, 0 when hidden. */
    private static int imeBottom(WindowInsets insets) {
        if (insets == null || Build.VERSION.SDK_INT < 30) {
            return 0;
        }
        try {
            return insets.getInsets(WindowInsets.Type.ime()).bottom;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static boolean imeVisible(View anchor) {
        try {
            return anchor != null
                    && imeBottom(anchor.getRootWindowInsets()) > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Host's own decor insets listener, if any (reflective, best-effort). */
    private static View.OnApplyWindowInsetsListener previousInsetsListener(
            View decor) {
        try {
            java.lang.reflect.Field infoField =
                    View.class.getDeclaredField("mListenerInfo");
            infoField.setAccessible(true);
            Object info = infoField.get(decor);
            if (info == null) {
                return null;
            }
            java.lang.reflect.Field listenerField = info.getClass()
                    .getDeclaredField("mOnApplyWindowInsetsListener");
            listenerField.setAccessible(true);
            Object listener = listenerField.get(info);
            if (listener instanceof View.OnApplyWindowInsetsListener) {
                LiquidGlassModule.log(android.util.Log.INFO,
                        "chaining host decor insets listener "
                                + listener.getClass().getName());
                return (View.OnApplyWindowInsetsListener) listener;
            }
        } catch (Throwable t) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "host insets listener not readable, IME pass-through only: "
                            + t);
        }
        return null;
    }

    private static Activity activityOf(Context ctx) {
        while (ctx instanceof android.content.ContextWrapper) {
            if (ctx instanceof Activity) {
                return (Activity) ctx;
            }
            ctx = ((android.content.ContextWrapper) ctx).getBaseContext();
        }
        return null;
    }

    private static int navInset(View anchor) {
        try {
            WindowInsets insets = anchor.getRootWindowInsets();
            return insets == null ? 0 : navigationInset(insets);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Returns the last non-zero system inset once our listener has stripped it. */
    private static int rememberNavigationInset(View anchor) {
        int inset = navInset(anchor);
        if (inset > 0) {
            sNavigationInset = inset;
        }
        return inset > 0 ? inset : sNavigationInset;
    }

    private static int rememberNavigationInset(WindowInsets insets) {
        int inset = navigationInset(insets);
        // Theme recreation sends a transient zero-inset dispatch before the
        // real navigation-bar frame. Do not let that one frame pull an already
        // anchored pill down; the following non-zero dispatch refreshes the
        // cache normally. A process that genuinely starts at zero still keeps
        // zero until it sees a real bar.
        if (inset > 0 || sNavigationInset == 0) {
            sNavigationInset = inset;
        }
        return inset > 0 ? inset : sNavigationInset;
    }

    private static int navigationInset(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 30) {
            return insets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.navigationBars()).bottom;
        }
        return insets.getSystemWindowInsetBottom();
    }

    /** Keeps an already-installed pill anchored when system insets change. */
    private static void syncHostBottomInset(LiquidGlassHostLayout host, int inset) {
        ViewGroup.LayoutParams raw = host.getLayoutParams();
        if (!(raw instanceof FrameLayout.LayoutParams)) {
            return;
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
        float density = host.getResources().getDisplayMetrics().density;
        int desired = Math.round(density * GlassConfig.barOffsetDp)
                - host.shadowPad() + Math.max(0, inset);
        if (lp.bottomMargin == desired) {
            return;
        }
        lp.bottomMargin = desired;
        host.setLayoutParams(lp);
        LiquidGlassModule.log(android.util.Log.INFO,
                "pill bottom anchor refreshed: inset=" + inset
                        + " margin=" + desired);
    }

    /* ---------------- renderer ---------------- */

    private static boolean isNight(Context ctx) {
        return (ctx.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    private static void attachRenderer(Context ctx, LiquidGlassHostLayout host,
                                       ViewGroup backdrop, float density,
                                       ViewGroup tabRowArg) {
        // RenderNode capture and RenderEffect blur are Android 12; below that
        // the host's own software frost is all there is.
        if (Build.VERSION.SDK_INT < LiquidGlassPanel.MIN_SDK) {
            LiquidGlassModule.log(android.util.Log.INFO,
                    "SDK < " + LiquidGlassPanel.MIN_SDK
                            + ", staying on the legacy frost path");
            return;
        }
        try {
            boolean night = isNight(ctx);

            // The glass surface is a direct port of KernelSU's effect stack,
            // see LiquidGlassPanel.
            final LiquidGlassPanel glass =
                    new LiquidGlassPanel(ctx, backdrop, density, night);
            // v0.0.14: QQ glass strength boost (v0.0.12, 1.25x)
            // reverted with the rest of the QQ geometry changes;
            // QQ renders at the v0.0.10 strength again.
            host.addView(glass, 0, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));

            // The droplet goes on top of the tabs, not under them: it refracts a
            // separately drawn, enlarged copy of the tab row, and that refracted
            // copy is what should be visible inside it — same as KernelSU.
            // The row arrives as an argument, not through the weak ref: on the
            // first PDD field test the ref read back null here for no reason
            // the code could explain, and the drag controller silently never
            // existed. A local the caller is holding cannot do that.
            final DropletPanel droplet = new DropletPanel(
                    ctx, backdrop,
                    tabRowArg != null ? tabRowArg : sTabRowRef.get(),
                    density, night);
            droplet.setVisibility(View.INVISIBLE);
            // The droplet is the pill the user sees and taps. Make it consume
            // touches so a tap on it (in particular on its magnified edge)
            // does not fall through to the tab below — which would re-select
            // the current tab and drive the feed — or to the content behind
            // the bar. The drag handler still gets first refusal via the
            // host's onInterceptTouchEvent, so drags are unaffected: a drag
            // is claimed there and the droplet is cancelled.
            droplet.setClickable(true);
            host.addView(droplet, new FrameLayout.LayoutParams(0, 0,
                    android.view.Gravity.TOP | android.view.Gravity.START));
            droplet.setPill(glass);
            sDropletRef = new WeakReference<>(droplet);
            // The droplet scales past the pill's bounds while held (78/56). Both
            // flags matter: FrameLayout defaults clipToPadding to true, and the
            // host carries 14dp of shadow padding — that alone was shearing off
            // exactly the overflow we wanted to show.
            host.setClipChildren(false);
            host.setClipToPadding(false);
            sGlassRef = new WeakReference<>(glass);

            host.setGlassTuner(new LiquidGlassHostLayout.GlassTuner() {
                @Override
                public void onSize(int w, int h, float cornerRadius) {
                    glass.invalidate();
                }

                @Override
                public void onTheme(boolean dark) {
                    glass.setTheme(dark);
                    droplet.setTheme(dark);
                }
            });

            ViewGroup tabRow = tabRowArg != null ? tabRowArg : sTabRowRef.get();
            if (tabRow != null) {
                sDrag = new DropletDragController(droplet, tabRow, density);
                sDrag.setPill(glass);
                sDrag.setHost(host);
                host.setDragHandler(sDrag);
            }

            LiquidGlassModule.log(android.util.Log.INFO,
                    "renderer=KernelSU-style glass (saturation+blur"
                            + (glass.hasLens() ? "+SDF refraction)" : ", no lens)")
                            + " drag=" + (tabRow != null));
        } catch (Throwable t) {
            LiquidGlassModule.logErr("glass renderer unavailable", t);
        }
    }


    /* ---------------- droplet ---------------- */

    /** Resolves hook/getter indices to the row's current visible layout slot. */
    private static int resolveTabSlot(int appIndex) {
        ViewGroup tabRow = sTabRowRef.get();
        int selected = TabBarBridge.selectedIndex(tabRow);
        return selected >= 0 ? selected : TabBarBridge.slotForIndex(tabRow, appIndex);
    }

    /**
     * Called from the tab-switch hook on every in-app page switch — WeChat's
     * {@code setTo(int)}, QQ's {@code setCurrentTab(int)}.
     *
     * <p>This doubles as the install trigger: both apps call it once during
     * startup to select the initial tab, and by then the bar is guaranteed to
     * exist — which the decor-view polling cannot guarantee.
     */
    static void onTabChanged(View tabView, int index) {
        if (LiquidGlassModule.app() == HostApp.XIAOHEIHE) {
            if (!GlassConfig.masterEnabled || !GlassConfig.enabled
                    || (!GlassConfig.lastLoadViaProvider
                            && !GlassConfig.providerLoadedOnce())) {
                return;
            }
            Activity activity = sActivityRef.get();
            if (activity != null && !activity.isFinishing()
                    && !activity.isDestroyed()
                    && HostApp.XIAOHEIHE.isLauncherActivity(
                            activity.getClass().getName())
                    && activity.getWindow() != null) {
                View decor = activity.getWindow().getDecorView();
                decor.post(() -> HeyboxOverlay.onTabChanged(
                        activity, decor, tabView, index));
            }
            return;
        }
        if (LiquidGlassModule.app() == HostApp.ALIPAY) {
            // Overlay only, and only with confirmed config on the
            // launcher activity: master switch, per-app switch and a
            // provider-answered config all gate it, exactly as
            // scheduleInstall does. Wallet/payment/secondary pages
            // never reach the overlay.
            if (!GlassConfig.masterEnabled || !GlassConfig.enabled
                    || (!GlassConfig.lastLoadViaProvider
                            && !GlassConfig.providerLoadedOnce())) {
                return;
            }
            Activity activity = sActivityRef.get();
            if (activity != null && !activity.isFinishing()
                    && !activity.isDestroyed()
                    && HostApp.ALIPAY.isLauncherActivity(
                            activity.getClass().getName())
                    && activity.getWindow() != null) {
                View decor = activity.getWindow().getDecorView();
                decor.post(() -> AlipayOverlay.onTabChanged(
                        activity, decor, tabView, index));
            }
            return;
        }
        LiquidGlassHostLayout host = sHostRef.get();
        if (host != null && !host.isAttachedToWindow()) {
            resetState();
            host = null;
        }
        if (host == null || host.getParent() == null || tabView.getParent() != host) {
            // Not ours (yet). Either the first call of this process, or a fresh
            // LauncherUI instance after the old one was destroyed.
            if (tabView instanceof ViewGroup && tabView.getParent() != null) {
                tabView.post(() -> {
                    try {
                        install((ViewGroup) tabView);
                        syncDropletSize(resolveTabSlot(index));
                    } catch (Throwable t) {
                        LiquidGlassModule.logErr("install from setTo failed", t);
                    }
                });
            }
            return;
        }
        LiquidGlassHostLayout installedHost = host;
        // v0.0.15: Taobao repaints its stock white bar / selected-tab
        // background on every page switch; the only re-strip was the
        // 30-frame watcher, so a white block flashed inside the pill
        // for up to ~0.5s. Re-strip on the next frame and again
        // shortly after, covering the app's own post-switch repaint.
        scheduleChromeStrip(installedHost, tabView);
        installedHost.post(() -> {
            if (scheduleTabStructureRefreshIfNeeded(installedHost)) {
                return;
            }
            int slot = resolveTabSlot(index);
            if (slot < 0) {
                return;
            }
            syncDropletSize(slot);
            if (sDrag != null) {
                sDrag.animateToIndex(slot, false);
            }
        });
    }

    /**
     * Re-strips stock bar chrome immediately and on two short delays
     * after a tab switch, so a host repaint of its white bar /
     * selected-tab background (Taobao white block, v0.0.15) is
     * cleared within a frame or two instead of at the next 30-frame
     * watcher tick. Geometry is untouched: no re-hug, no anchor
     * change, so tab switches still do not jump.
     */
    private static void scheduleChromeStrip(
            LiquidGlassHostLayout host, View tabView) {
        Runnable strip = () -> {
            try {
                if (host == sHostRef.get() && tabView.getParent() == host) {
                    stripSolidBackgrounds(tabView);
                    if (LiquidGlassModule.app() == HostApp.WECHAT) {
                        stripWeChatHairlines(tabView, 0);
                    }
                    disableTabWidgetStrips(tabView);
                    host.invalidate();
                }
            } catch (Throwable t) {
                LiquidGlassModule.logErr("chrome strip after tab switch failed", t);
            }
        };
        host.post(strip);
        host.postDelayed(strip, 32L);
        host.postDelayed(strip, 96L);
    }

    /**
     * Sizes and vertically places the droplet for the given tab. Horizontal
     * position and all motion belong to {@link DropletDragController}'s springs.
     *
     * <p>Everything is measured against the host, whose children start at its
     * shadow padding. Reading one level of {@code getTop()} only works while
     * the tab row sits <em>inside</em> the bar; QQ's row <em>is</em> the bar, so
     * the same expression counted that padding twice and dropped the droplet
     * 14dp below — and, through the drag controller's twin expression, 14dp
     * right of — the tab it belongs to, visibly outside the pill. Walking the
     * parents and subtracting the padding is correct for both shapes.
     */
    private static void syncDropletSize(int index) {
        try {
            View droplet = sDropletRef.get();
            ViewGroup tabRow = sTabRowRef.get();
            LiquidGlassHostLayout host = sHostRef.get();
            if (droplet == null || tabRow == null || host == null || index < 0) {
                return;
            }
            View tab = TabBarBridge.tabAt(tabRow, index);
            if (tab == null || tab.getWidth() == 0) {
                return;
            }
            // The pill's inner box. Everything outside it is our own shadow
            // padding, which the droplet must neither include nor overhang.
            int pillTop = host.getPaddingTop();
            int pillBottom = host.getHeight() - host.getPaddingBottom();
            if (pillBottom <= pillTop || !ViewGeom.positionIn(tab, host, sPos)) {
                return;
            }
            float density = host.getResources().getDisplayMetrics().density;
            // 2026-11-10 "too short" (Diane: 太矮了; log: droplet 199x158,
            // pill 42..224, tabH 146, content 19..134 shifted up 19px):
            // the droplet is sized to the PILL's inner height so it fills
            // the pill like upstream's (ratio ~0.78), with only a 2dp rim
            // each side so it reads taller than the 4dp rim did. The
            // content-height sizing tried at 14:19 went the wrong way
            // (115px content -> ~93px droplet, far too short) and is
            // reverted here. Anchored on the pill (centred), matching
            // upstream's placement; the content's extraUp lift is a
            // separate alignment matter, not this height fix.
            int inset = Math.round(density * 2f);
            int w = tab.getWidth();
            int pillInner = pillBottom - pillTop;
            int h = pillInner - inset * 2;
            if (w <= 0 || h <= 0) {
                return;
            }
            int top = pillTop + inset;
            if (top + h > pillBottom) {
                top = pillBottom - h;
            }
            if (top < pillTop) {
                top = pillTop;
            }
            ViewGroup.LayoutParams lp = droplet.getLayoutParams();
            if (lp.width != w || lp.height != h) {
                lp.width = w;
                lp.height = h;
                droplet.setLayoutParams(lp);
            }
            sDropletBaseY = top - pillTop;
            droplet.setTranslationY(sDropletBaseY);
            droplet.setVisibility(View.VISIBLE);
            sDropletGeometryKey = dropletGeometryKey(host, tab);
            if (!sDropletLogged) {
                sDropletLogged = true;
                LiquidGlassModule.log(android.util.Log.INFO,
                        "droplet placed: tab=" + sPos[0] + "," + sPos[1]
                                + " size=" + w + "x" + h
                                + " pill=" + pillTop + ".." + pillBottom
                                + " pillInner=" + pillInner
                                + " hostPad=" + host.getPaddingLeft()
                                + "," + host.getPaddingTop()
                                + " tabH=" + tab.getHeight());
            }
        } catch (Throwable t) {
            LiquidGlassModule.logErr("droplet sizing failed", t);
        }
    }

    /** Fingerprint of the bar geometry the droplet was last sized against. */
    private static int dropletGeometryKey(LiquidGlassHostLayout host, View tab) {
        int key = tab.getWidth();
        key = key * 131 + tab.getHeight();
        key = key * 131 + sPos[1];
        key = key * 131 + host.getHeight();
        return key;
    }

    /**
     * Re-places the droplet when the bar's own geometry moved under it.
     *
     * <p>Both apps rebuild parts of the bar on their own schedule — QQ restores
     * its docked tab heights, WeChat re-applies page metrics — and none of that
     * announces itself as a selection change. Without this the droplet keeps a
     * size and offset measured against the old bar until the next tab switch,
     * which is exactly the "glass sitting outside the bar" state.
     */
    private static void maintainDropletGeometry() {
        if (sLastIndex < 0 || sDropletRef.get() == null) {
            return;
        }
        ViewGroup tabRow = sTabRowRef.get();
        LiquidGlassHostLayout host = sHostRef.get();
        if (tabRow == null || host == null) {
            return;
        }
        View tab = TabBarBridge.tabAt(tabRow, sLastIndex);
        if (tab == null || !ViewGeom.positionIn(tab, host, sPos)) {
            return;
        }
        if (dropletGeometryKey(host, tab) == sDropletGeometryKey) {
            return;
        }
        syncDropletSize(sLastIndex);
        // The droplet's translationX is measured against the old tab
        // positions, so a width change (a narrower pill, narrower tabs)
        // leaves it parked over the wrong tab until the next switch.
        // Snap it to the current tab now that the new layout has landed
        // (this runs on pre-draw, after layout). Ignored mid-drag.
        if (sDrag != null) {
            sDrag.animateToIndex(sLastIndex, true);
        }
    }
}
