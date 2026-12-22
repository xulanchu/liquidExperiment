package io.github.xulanchu.liquidExperiment;

import android.app.Activity;
import android.app.Instrumentation;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

import java.lang.reflect.Method;

public class LiquidGlassModule extends XposedModule {

    static final String TAG = "LiquidGlass";

    /** The app this process belongs to; null until onModuleLoaded resolves it. */
    private static volatile HostApp sApp;

    private static volatile int sResumeHits;
    private static volatile boolean sHostVersionLogged;
    private static volatile LiquidGlassModule sSelf;
    private static volatile String sFramework = "";
    private static volatile long sLastHeartbeatAt;
    /** QQ diagnostic lines already reported (activity|enabled|bar). */
    private static final java.util.Set<String> sQqDiagSeen =
            new java.util.HashSet<>();

    public LiquidGlassModule() {
        super();
        sSelf = this;
    }

    static HostApp app() {
        return sApp;
    }

    /** Hooks an executable, running fn AFTER the original and ignoring its result. */
    static void hookAfter(java.lang.reflect.Executable ex, AfterCallback fn) {
        LiquidGlassModule self = sSelf;
        if (self == null) {
            throw new IllegalStateException("module instance not attached yet");
        }
        self.hook(ex)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object result = chain.proceed();
                    try {
                        fn.after(chain);
                    } catch (Throwable t) {
                        logErr("after-hook failed", t);
                    }
                    return result;
                });
    }

    /**
     * Hooks an executable, handing the callback the whole call chain so it can
     * rewrite arguments, substitute a result, or drop the call outright.
     *
     * <p>PROTECTIVE like {@link #hookAfter}: a throw out of the callback must
     * never surface in the host's own frame. The chain here wraps app calls
     * that legitimately throw — ViewPager2 rejects setCurrentItem mid
     * fake-drag — and reflection would repackage that as an
     * InvocationTargetException the app has no catch for.
     */
    static void hookIntercept(java.lang.reflect.Executable ex, InterceptCallback fn) {
        LiquidGlassModule self = sSelf;
        if (self == null) {
            throw new IllegalStateException("module instance not attached yet");
        }
        self.hook(ex)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept(fn::intercept);
    }

    interface InterceptCallback {
        Object intercept(XposedInterface.Chain chain) throws Throwable;
    }

    interface AfterCallback {
        void after(XposedInterface.Chain chain) throws Throwable;
    }

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        String proc = param.getProcessName();
        try {
            sFramework = getFrameworkName() + " " + getFrameworkVersion();
        } catch (Throwable ignored) {
        }
        log(android.util.Log.INFO, "onModuleLoaded process=" + proc
                + " api=" + getApiVersion()
                + " framework=" + getFrameworkName() + " " + getFrameworkVersion());
        // Both targets are heavily multi-process (:push, :tools, :MSF,
        // :appbrandX, ...). The home screen lives in the main process only,
        // whose name is the package name; everything else detaches.
        HostApp app = HostApp.forProcess(proc);
        if (app == null) {
            log(android.util.Log.INFO, "not a main process we dress up, detach");
            detach();
            return;
        }
        sApp = app;
        if (app == HostApp.CAINIAO) {
            // v0.0.25: the splash shake-ad SDK registers its sensor
            // listener during AdsActivity, long before the home
            // frame's onResume loads the config. Load it at
            // Application onCreate so the ad-block switch (default
            // off) is already known when registration happens.
            // Read-only config load; no view is touched here.
            try {
                Method callAppOnCreate = Instrumentation.class.getMethod(
                        "callApplicationOnCreate",
                        android.app.Application.class);
                hook(callAppOnCreate)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            try {
                                Object arg0 = chain.getArg(0);
                                if (arg0 instanceof android.content.Context) {
                                    android.content.Context ctx =
                                            (android.content.Context) arg0;
                                    DiagLog.attach(ctx, app);
                                    GlassConfig.load(ctx);
                                    log(android.util.Log.INFO,
                                            "cainiao early config loaded:"
                                                    + " adBlock="
                                                    + GlassConfig
                                                            .cainiaoAdBlockEnabled
                                                    + " master="
                                                    + GlassConfig.masterEnabled
                                                    + " viaProvider="
                                                    + GlassConfig
                                                            .lastLoadViaProvider);
                                }
                            } catch (Throwable t) {
                                logErr("cainiao early config load failed", t);
                            }
                            return result;
                        });
            } catch (Throwable t) {
                logErr("cainiao early config hook failed", t);
            }
        }
        try {
            Method callOnResume = Instrumentation.class.getMethod(
                    "callActivityOnResume", Activity.class);
            hook(callOnResume)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            Object arg0 = chain.getArg(0);
                            if (arg0 instanceof Activity) {
                                Activity activity = (Activity) arg0;
                                String name = arg0.getClass().getName();
                                if (app == HostApp.QQ) {
                                    reportQqDiagnostic(activity, app, proc);
                                }
                                if (app.isNewProbeApp()) {
                                    reportNewAppDiagnostic(
                                            activity, app, proc);
                                }
                                // v0.0.27 Meituan: launcher class
                                // name alone never fired in the
                                // field (zero log lines); the
                                // anchored bottom bar in the decor
                                // is the main-interface proof.
                                boolean isMain = app.isLauncherActivity(name)
                                        || (app == HostApp.MEITUAN
                                                && activity.getWindow() != null
                                                && TabBarBridge
                                                        .isMeituanMainCandidate(
                                                                activity.getWindow()
                                                                        .getDecorView()));
                                if (app == HostApp.MEITUAN) {
                                    // v0.0.34 broadcast config
                                    // channel (provider and file
                                    // both unreachable in-process).
                                    MeituanConfigChannel
                                            .ensureRegistered(activity);
                                    if (isMain) {
                                        MeituanConfigChannel
                                                .requestConfig(activity);
                                    }
                                }
                                if (isMain) {
                                    logHostVersionOnce(activity, app);
                                    DiagLog.attach(activity, app);
                                    GlassConfig.load(activity);
                                    reportHeartbeat(activity, app);
                                    sResumeHits++;
                                    if (sResumeHits <= 3 || sResumeHits % 20 == 0) {
                                        log(android.util.Log.INFO,
                                                "home activity onResume #" + sResumeHits);
                                    }
                                    LiquidGlassInstaller.scheduleInstall(activity);
                                }
                            }
                        } catch (Throwable t) {
                            logErr("resume hook error", t);
                        }
                        return result;
                    });
            log(android.util.Log.INFO, "hooked Instrumentation.callActivityOnResume for "
                    + app + " (" + app.launcherActivity + ")");
        } catch (Throwable t) {
            logErr("install resume hook failed", t);
        }
        if (app == HostApp.XIAOHEIHE) {
            // v0.0.32 swipe-select: only this process pays for
            // the touch entry hook. Controller null / not ours
            // proceeds untouched; a rewritten event replaces it.
            try {
                Method dispatch = Activity.class.getMethod(
                        "dispatchTouchEvent",
                        android.view.MotionEvent.class);
                hook(dispatch)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            SwipeSelectController controller =
                                    SwipeSelectController.active();
                            if (controller == null
                                    || !controller.owns(
                                            chain.getThisObject())) {
                                return chain.proceed();
                            }
                            Object arg0 = chain.getArg(0);
                            if (!(arg0 instanceof
                                    android.view.MotionEvent)) {
                                return chain.proceed();
                            }
                            android.view.MotionEvent rewritten =
                                    controller.rewrite(
                                            (android.view.MotionEvent)
                                                    arg0);
                            return rewritten == null
                                    ? chain.proceed()
                                    : chain.proceed(
                                            new Object[]{rewritten});
                        });
                log(android.util.Log.INFO,
                        "hooked Activity.dispatchTouchEvent"
                                + " for xiaoheihe swipe-select");
            } catch (Throwable t) {
                logErr("swipe touch hook failed", t);
            }
        }
    }

    /**
     * QQ injection diagnostics (v0.0.8): kept as a read-only aid
     * (QQ 9.3.90 verified working once its switch was on), so every
     * distinct QQ activity resume reports one read-only
     * line to the settings diagnostic page — process, activity class,
     * whether it matches the main-frame whitelist, the enable-switch
     * state, and whether a known tab-bar class is present in the
     * decor tree. This runs regardless of the switch and of install
     * success, so the log page proves whether injection arrived at
     * all. Strictly read-only: it never modifies any view, and
     * wallet/payment/secondary pages are only named, never touched;
     * installation stays gated to whitelisted main-frame activities.
     */
    private static void reportQqDiagnostic(Activity activity, HostApp app,
                                           String proc) {
        try {
            DiagLog.attach(activity, app);
            GlassConfig.load(activity);
            String name = activity.getClass().getName();
            boolean mainFrame = app.isLauncherActivity(name);
            String bar = "not-scanned";
            if (mainFrame) {
                android.view.ViewGroup tabView = TabBarBridge.locateTabView(
                        activity.getWindow().getDecorView());
                bar = tabView == null ? "not-found"
                        : tabView.getClass().getName();
            }
            String key = name + "|" + GlassConfig.enabled + "|" + bar;
            synchronized (sQqDiagSeen) {
                if (!sQqDiagSeen.add(key)) {
                    return;
                }
            }
            DiagLog.report("INFO", "QQ diag process=" + proc
                    + " activity=" + name
                    + " mainFrame=" + mainFrame
                    + " enabled=" + GlassConfig.enabled
                    + " tabBar=" + bar);
        } catch (Throwable t) {
            logErr("QQ diagnostic failed", t);
        }
    }

    /**
     * Meituan/Cainiao injection diagnostics (v0.0.26). The
     * v0.0.25 field log held no Meituan line at all and only a
     * config read for Cainiao, so neither "injection never
     * arrived" nor "main-activity name mismatch" could be told
     * apart from a discovery failure. Every Activity resume in
     * these two processes now writes one read-only diagnostic
     * line — process, activity class, main-interface verdict,
     * master/per-app switch state, provider confirmation, and
     * (Meituan main interface only) whether the anchored bar
     * is present at resume. Identical lines are throttled by
     * DiagLog for 60s. Strictly read-only: secondary pages are
     * only named, never touched; installation stays gated to
     * the whitelisted main activity. If a future log still
     * holds zero Meituan lines, injection is not reaching the
     * process at all (Vector scope not ticked for the new
     * entry, or the app was not force-stopped after enabling)
     * — scope.list, the ConfigProvider whitelist and the
     * package dispatch were all re-verified present in code.
     */
    private static void reportNewAppDiagnostic(Activity activity,
                                               HostApp app,
                                               String proc) {
        try {
            DiagLog.attach(activity, app);
            GlassConfig.load(activity);
            String name = activity.getClass().getName();
            boolean isMain = app.isLauncherActivity(name)
                    || (app == HostApp.MEITUAN
                            && activity.getWindow() != null
                            && TabBarBridge.isMeituanMainCandidate(
                                    activity.getWindow()
                                            .getDecorView()));
            String bar = "not-scanned";
            if (app == HostApp.MEITUAN) {
                bar = TabBarBridge.meituanBarState(
                        activity.getWindow().getDecorView());
            } else if (isMain && activity.getWindow() != null) {
                android.view.ViewGroup direct = TabBarBridge.findDirectBar(
                        activity.getWindow().getDecorView(), app);
                bar = direct == null ? "direct-not-found"
                        : direct.getClass().getSimpleName() + " "
                                + direct.getWidth() + "x"
                                + direct.getHeight();
            }
            DiagLog.report("INFO", app.keyPrefix + " diag process="
                    + proc
                    + " activity=" + name
                    + " isMain=" + isMain
                    + " masterEnabled=" + GlassConfig.masterEnabled
                    + " enabled=" + GlassConfig.enabled
                    + " viaProvider="
                    + GlassConfig.lastLoadViaProvider
                    + " bar=" + bar);
        } catch (Throwable t) {
            logErr(app.keyPrefix + " diagnostic failed", t);
        }
    }

    /**
     * Reports the injection heartbeat to the settings app (throttled to
     * once a minute): host package + time + framework. The home page
     * shows it as the Xposed enable status, since the settings app has
     * no direct way to read framework state.
     */
    private static void reportHeartbeat(Activity activity, HostApp app) {
        long now = System.currentTimeMillis();
        if (now - sLastHeartbeatAt < 60_000L) {
            return;
        }
        sLastHeartbeatAt = now;
        try {
            android.content.ContentValues values =
                    new android.content.ContentValues();
            values.put("heartbeatPkg", app.pkg);
            values.put("heartbeatAt", now);
            values.put("heartbeatFramework", sFramework);
            activity.getContentResolver().update(
                    GlassConfig.CONFIG_URI, values, null, null);
        } catch (Throwable t) {
            logErr("heartbeat report failed", t);
        }
    }

    /**
     * Logs the host version once per process. The bridge hardcodes host
     * class/field/listener names verified on the versions in
     * {@link HostApp#isTestedVersion}; anything else is flagged untested
     * in the log but keeps running — the names may still match, and the
     * selection watcher covers a dead listener signal either way.
     */
    private static void logHostVersionOnce(Activity activity, HostApp app) {
        if (sHostVersionLogged) {
            return;
        }
        sHostVersionLogged = true;
        try {
            android.content.pm.PackageInfo info = activity.getPackageManager()
                    .getPackageInfo(app.pkg, 0);
            long code = android.os.Build.VERSION.SDK_INT >= 28
                    ? info.getLongVersionCode() : info.versionCode;
            if (HostApp.isTestedVersion(app, info.versionName)) {
                log(android.util.Log.INFO, "host " + app.pkg + " version="
                        + info.versionName + " (" + code + "), tested");
            } else {
                log(android.util.Log.WARN, "host " + app.pkg + " version="
                        + info.versionName + " (" + code + ") is NOT in the"
                        + " tested set; hardcoded host names"
                        + " may not match, continuing anyway");
            }
        } catch (Throwable t) {
            logErr("could not read host version", t);
        }
    }

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        HostApp app = HostApp.forPackage(param.getPackageName());
        if (app == null || !param.isFirstPackage()) {
            return;
        }
        sApp = app;
        log(android.util.Log.INFO, "target package loaded: " + app
                + " classLoader=" + param.getDefaultClassLoader());
        // The tab bar bridge needs the app's own classes, so it can only be
        // wired once the app class loader exists.
        TabBarBridge.install(app, param.getDefaultClassLoader());
    }

    /**
     * Logs through the framework channel, not logcat: LSPosed's exported
     * module log is what actually reaches a bug report, and plain
     * {@code android.util.Log} lines never land in it (the first PDD field
     * test proved that the hard way — its install trail was invisible).
     */
    static void log(int prio, String msg) {
        LiquidGlassModule self = sSelf;
        if (self != null) {
            try {
                self.log(prio, TAG, msg);
                return;
            } catch (Throwable ignored) {
            }
        }
        android.util.Log.println(prio, TAG, msg);
    }

    static void logErr(String msg, Throwable t) {
        LiquidGlassModule self = sSelf;
        if (self != null) {
            try {
                self.log(android.util.Log.ERROR, TAG, msg, t);
                return;
            } catch (Throwable ignored) {
            }
        }
        android.util.Log.e(TAG, msg, t);
    }
}
