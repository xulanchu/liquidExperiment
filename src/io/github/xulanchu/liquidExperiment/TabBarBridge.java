package io.github.xulanchu.liquidExperiment;

import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.RadioGroup;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

/**
 * Bridge to the host app's own bottom tab bar.
 *
 * <p>Both targets obfuscate resource ids (AndResGuard turns them into
 * {@code app:id/huj}), so nothing here may look an id up by name. The UI class
 * names survive obfuscation, and with them the one method the app calls on
 * every in-app page switch — exactly the signal the droplet animation needs,
 * and the trigger that installs the pill in the first place.
 *
 * <pre>
 * WeChat: class LauncherUIBottomTabView extends RelativeLayout implements t1
 *         interface t1 { int getCurIdx(); void setTo(int); ... }
 *
 * QQ:     class QQTabWidget extends android.widget.TabWidget
 *         class QQTabLayout extends TabLayout implements FrameFragment$e
 *         interface FrameFragment$e { int getCurrentTab(); void setCurrentTab(int); ... }
 * </pre>
 *
 * <p>The class names themselves live in {@link HostApp}; this class only knows
 * how to work with them.
 */
final class TabBarBridge {

    private static volatile boolean sHooked;

    private TabBarBridge() {
    }

    static void install(HostApp app, ClassLoader cl) {
        // Taobao: the stock TabHost.setCurrentTab(int) is the switch signal,
        // hooked by the generic path below (shared/inherited method, filtered
        // to the TBFragmentTabHost instance by isTabView). The selected-state
        // watcher remains the fallback if the hook never fires.
        if (app == HostApp.XIAOHEIHE) {
            // v0.0.32: stock RadioGroup bar; check(int) carries the
            // checked id, not a slot, so resolve the visible slot
            // here (merged from the user's MiniMax M4 adapter).
            installHeyboxRadioListener(cl);
            return;
        }
        if (app == HostApp.ALIPAY) {
            // Alipay's bar is a stock TabHost/TabWidget, so there is no
            // app-private switch method to hook: the launcher fragment's
            // own tab-change callback (and the framework setter behind
            // it) carry the signal.
            installAlipayTabListener(cl);
            return;
        }
        if (app.isNewProbeApp()) {
            // v0.0.25 Meituan/NetEase/Cainiao: no known switch
            // method to hook — the selected-state watcher polling
            // in the installer is the selection signal (Meituan's
            // 小团 may even leave for a separate activity; on
            // return the watcher re-reads the selected cell).
            // Cainiao additionally gets the splash shake-ad
            // sensor hook (default off, exact listener class).
            if (app == HostApp.CAINIAO) {
                CainiaoAdBlock.install();
            }
            LiquidGlassModule.log(android.util.Log.INFO,
                    app + " tab bridge: selected-state watcher polling"
                            + " (no switch method known)");
            return;
        }
        if (sHooked) {
            return;
        }
        if (app == HostApp.PDD) {
            // No named switch method survives obfuscation; the bar's own
            // tab-change listener is the selection channel (upstream).
            installPddTabListener(cl);
            sHooked = sPddSelectionSignal;
            return;
        }
        int hooked = 0;
        Set<Method> bound = new HashSet<>();
        for (String className : app.tabViewClasses) {
            Class<?> cls;
            try {
                cls = cl.loadClass(className);
            } catch (Throwable t) {
                // Expected for QQ: only one of its two bars ships enabled, and
                // which one depends on a server switch.
                LiquidGlassModule.log(android.util.Log.INFO,
                        "tab bar class absent in this build: " + className);
                continue;
            }
            for (String methodName : app.tabSwitchMethods) {
                try {
                    Method m = switchMethod(cls, methodName);
                    // An inherited method is bound on the class declaring it,
                    // so it reaches every instance of that class — for QQ's
                    // bar, every TabWidget in the process. Only the bar itself
                    // is let through then.
                    boolean shared = m.getDeclaringClass() != cls;
                    if (!bound.add(m)) {
                        continue; // a second bar class inheriting the same one
                    }
                    LiquidGlassModule.hookAfter(m, chain -> {
                        Object thiz = chain.getThisObject();
                        Object arg0 = chain.getArg(0);
                        if (thiz instanceof View && arg0 instanceof Integer
                                && (!shared || isTabView((View) thiz))) {
                            LiquidGlassInstaller.onTabChanged((View) thiz, (Integer) arg0);
                        }
                    });
                    hooked++;
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "hooked " + className + "." + methodName + "(int)"
                                    + (shared ? " via " + m.getDeclaringClass().getName() : ""));
                } catch (Throwable t) {
                    LiquidGlassModule.log(android.util.Log.WARN,
                            "no " + methodName + "(int) on " + className + ": " + t);
                }
            }
        }
        sHooked = hooked > 0;
        if (!sHooked) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "tab bar bridge unavailable for " + app + " (layout changed?);"
                            + " falling back to polling alone");
        }
    }

    /**
     * The bar's own tab-switch method, or the one it inherits if it has none.
     *
     * <p>The bar's own copy is preferred because a hook on it reaches that class
     * alone. QQ's {@code QQTabWidget} carries a pass-through override in 9.3.55
     * to 9.3.70, but the Google Play build 8.2.11 declares none and runs
     * {@code android.widget.TabWidget}'s as is. Asking for the declared method
     * only left that build with nothing hooked, so the bar was found by the
     * resume polling or not at all.
     */
    private static Method switchMethod(Class<?> cls, String name)
            throws NoSuchMethodException {
        try {
            return cls.getDeclaredMethod(name, int.class);
        } catch (NoSuchMethodException e) {
            return cls.getMethod(name, int.class);
        }
    }

    /* ---------------- Xiaoheihe (v0.0.32, user's MiniMax M4
       adapter, fork of lengroo/pdd-LiquidGlass, MIT) ---------------- */

    private static void installHeyboxRadioListener(ClassLoader cl) {
        try {
            Method check = RadioGroup.class.getDeclaredMethod(
                    "check", int.class);
            LiquidGlassModule.hookAfter(check, chain -> {
                Object thiz = chain.getThisObject();
                if (thiz instanceof ViewGroup
                        && isRadioBar((View) thiz)) {
                    LiquidGlassInstaller.onTabChanged((View) thiz,
                            radioSlot((ViewGroup) thiz));
                }
            });
            LiquidGlassModule.log(android.util.Log.INFO,
                    "hooked RadioGroup.check(int) for xiaoheihe");
        } catch (Throwable t) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "no RadioGroup.check hook: " + t);
        }
    }

    /** Plausible Xiaoheihe bar: 3-8 visible RadioButtons, lower half. */
    private static boolean isRadioBar(View v) {
        if (!(v instanceof RadioGroup)) {
            return false;
        }
        ViewGroup g = (ViewGroup) v;
        int radios = 0;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c instanceof android.widget.RadioButton
                    && c.getVisibility() == View.VISIBLE) {
                radios++;
            }
        }
        if (radios < 3 || radios > 8 || g.getHeight() <= 0) {
            return false;
        }
        int[] pos = new int[2];
        g.getLocationOnScreen(pos);
        View root = g.getRootView();
        return root == null || root.getHeight() <= 0
                || pos[1] > root.getHeight() / 2;
    }

    /** Visible slot of the checked radio tab, or -1. */
    static int radioSlot(ViewGroup group) {
        int checkedId = group instanceof RadioGroup
                ? ((RadioGroup) group).getCheckedRadioButtonId()
                : View.NO_ID;
        int slot = 0;
        int byId = -1;
        int byState = -1;
        for (int i = 0; i < group.getChildCount(); i++) {
            View c = group.getChildAt(i);
            if (c.getVisibility() == View.GONE) {
                continue;
            }
            if (checkedId != View.NO_ID && c.getId() == checkedId) {
                byId = slot;
            }
            if (c instanceof CompoundButton
                    && ((CompoundButton) c).isChecked()) {
                byState = slot;
            }
            slot++;
        }
        return byId >= 0 ? byId : byState;
    }

    /* ---------------- Alipay (v0.0.20, user's MiniMax M4 fork of
       lengroo/pdd-LiquidGlass, MIT — see NOTICE) ---------------- */

    /* ---------------- Alipay: a stock TabHost under the launcher fragment -- */

    /**
     * The fragment Alipay's home page lives in. Not obfuscated: Alipay's own
     * bundle loader addresses it by name, and it is the same class in every
     * 12.x build.
     */
    private static final String ALIPAY_FRAGMENT_CLASS =
            "com.alipay.android.launcher.TabLauncherFragment";
    /**
     * Suffix of every tab item in the launcher bar. The three concrete ones are
     * {@code HomeTabWidgetItemView}, {@code LifeTabWidgetItemView} and
     * {@code AITabWidgetItemView}; all extend
     * {@code com.alipay.android.launcher.tab.TabWidgetItemView}.
     */
    private static final String ALIPAY_TAB_ITEM_SUFFIX = "TabWidgetItemView";
    /** Depth cap for the structural scan; the launcher tree is shallow. */
    private static final int ALIPAY_SCAN_DEPTH = 24;

    private static volatile boolean sAlipayHooked;
    private static volatile boolean sAlipaySignal;
    /** Last report, so the two hooks below do not animate the same switch twice. */
    private static volatile View sAlipayLastBar;
    private static volatile int sAlipayLastIndex = -1;
    private static volatile long sAlipayLastMs;

    static boolean alipaySelectionSignalWired() {
        return sAlipaySignal;
    }

    /**
     * Hooks Alipay's tab-change signal.
     *
     * <p>Two hooks, deliberately, because they fail in different directions.
     * The fragment's {@code _onTabChanged(String)} is the app's own callback —
     * it is the TabHost's change listener, so it fires exactly once per switch,
     * but it is a private name a future version may rename.
     * {@code TabHost.setCurrentTabByTag(String)} is framework API and cannot be
     * renamed, but it is process-wide, so it is gated on the bar actually being
     * Alipay's. Whichever fires first reports; the second is deduplicated.
     */
    private static void installAlipayTabListener(ClassLoader cl) {
        if (sAlipayHooked) {
            return;
        }
        boolean hooked = false;
        try {
            Class<?> fragment = cl.loadClass(ALIPAY_FRAGMENT_CLASS);
            Method changed = null;
            try {
                changed = fragment.getDeclaredMethod("_onTabChanged", String.class);
            } catch (NoSuchMethodException ignored) {
                // Falls through to the framework hook below.
            }
            if (changed != null) {
                LiquidGlassModule.hookAfter(changed, chain ->
                        reportAlipayTab(alipayTabHost(chain.getThisObject())));
                hooked = true;
                LiquidGlassModule.log(android.util.Log.INFO,
                        "hooked " + ALIPAY_FRAGMENT_CLASS + "._onTabChanged(String)");
            }
        } catch (Throwable t) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "no " + ALIPAY_FRAGMENT_CLASS + "._onTabChanged: " + t);
        }
        try {
            Method byTag = android.widget.TabHost.class
                    .getDeclaredMethod("setCurrentTabByTag", String.class);
            LiquidGlassModule.hookAfter(byTag, chain -> {
                Object thiz = chain.getThisObject();
                if (thiz instanceof View && findAlipayBar((View) thiz) != null) {
                    reportAlipayTab((View) thiz);
                }
            });
            hooked = true;
            LiquidGlassModule.log(android.util.Log.INFO,
                    "hooked android.widget.TabHost.setCurrentTabByTag(String)");
        } catch (Throwable t) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "could not hook TabHost.setCurrentTabByTag: " + t);
        }
        sAlipayHooked = hooked;
        sAlipaySignal = hooked;
        if (!hooked) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "Alipay tab-change signal unavailable; droplet follows the"
                            + " selection watcher's per-frame polling alone");
        }
    }

    /**
     * Reports a switch to the installer, whatever the tab bar's state is by
     * then. The bar (not the TabHost) is what the overlay tracks, and the
     * index is the TabHost's own — {@code TabHost.getCurrentTab()} is already
     * updated by the time either hook runs.
     */
    private static void reportAlipayTab(View tabHost) {
        if (tabHost == null) {
            return;
        }
        try {
            ViewGroup bar = findAlipayBar(tabHost);
            if (bar == null) {
                return;
            }
            int index = tabHost instanceof android.widget.TabHost
                    ? ((android.widget.TabHost) tabHost).getCurrentTab()
                    : selectedIndex(bar);
            long now = android.os.SystemClock.uptimeMillis();
            if (bar == sAlipayLastBar && index == sAlipayLastIndex
                    && now - sAlipayLastMs < 150L) {
                return;
            }
            sAlipayLastBar = bar;
            sAlipayLastIndex = index;
            sAlipayLastMs = now;
            LiquidGlassInstaller.onTabChanged(bar, index);
        } catch (Throwable t) {
            LiquidGlassModule.logErr("could not report the Alipay tab change", t);
        }
    }

    /**
     * The fragment's {@code tabHost} field, by name. Read off the fragment
     * rather than its view: {@code _onTabChanged} runs while the fragment may
     * still be detached, and the field is set in {@code onCreateView}.
     */
    private static View alipayTabHost(Object fragment) {
        if (fragment == null) {
            return null;
        }
        for (Class<?> k = fragment.getClass(); k != null && k != Object.class;
                k = k.getSuperclass()) {
            try {
                java.lang.reflect.Field f = k.getDeclaredField("tabHost");
                f.setAccessible(true);
                Object v = f.get(fragment);
                return v instanceof View ? (View) v : null;
            } catch (NoSuchFieldException e) {
                // Keep walking up; the field is declared on the fragment itself.
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    /**
     * Alipay's bar, under whatever root is handed in.
     *
     * <p>Two handles, both stable. {@code @android:id/tabhost} (0x01020012),
     * {@code @android:id/tabs} (0x01020013) and {@code @android:id/tabcontent}
     * (0x01020011) are <em>framework</em> ids, so Alipay's resource obfuscation
     * cannot rename them — the launcher layout uses them verbatim, which is
     * visible in {@code TabLauncherFragment.__onCreateView_stub_private}'s
     * {@code findViewById} bytecode. Failing that, the item class is the
     * structural handle: a group with at least three
     * {@code *TabWidgetItemView} children is the launcher bar and nothing else.
     *
     * <p>The bar returned is the {@code TabWidget}, not the {@code TabHost}:
     * the host also owns the page FrameLayout, and reparenting it would take
     * the pages along.
     */
    static ViewGroup findAlipayBar(View root) {
        if (root == null) {
            return null;
        }
        View host = root.findViewById(android.R.id.tabhost);
        if (host != null && host != root) {
            ViewGroup bar = findAlipayRow(host, 0);
            if (bar != null) {
                return bar;
            }
        }
        return findAlipayRow(root, 0);
    }

    private static ViewGroup findAlipayRow(View v, int depth) {
        if (depth > ALIPAY_SCAN_DEPTH || !(v instanceof ViewGroup)) {
            return null;
        }
        ViewGroup g = (ViewGroup) v;
        if (looksLikeAlipayRow(g)) {
            return g;
        }
        for (int i = 0; i < g.getChildCount(); i++) {
            ViewGroup found = findAlipayRow(g.getChildAt(i), depth + 1);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /**
     * Whether this group is the launcher bar: at least {@link #MIN_TABS} visible
     * children of the launcher's own tab item class.
     *
     * <p>Deliberately not a geometry test. Alipay's bar is a stock
     * {@code TabWidget}, so its class name says nothing (every TabHost in the
     * process — including the mini-program container's — answers it), and the
     * bar is free to be short, edge-to-edge or floating when the app decides
     * to restyle it. The item class is the one thing only the launcher has.
     */
    private static boolean looksLikeAlipayRow(ViewGroup g) {
        if (g.getVisibility() != View.VISIBLE) {
            return false;
        }
        int items = 0;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) {
                continue;
            }
            Class<?> k = c.getClass();
            while (k != null && !k.getName().endsWith(ALIPAY_TAB_ITEM_SUFFIX)) {
                k = k.getSuperclass();
            }
            if (k != null) {
                items++;
            }
        }
        return items >= MIN_TABS;
    }

    /* ---------------- Pinduoduo: the bar's own tab-change listener -------- */

    /**
     * PddTabView's listener interface. The class name carries the obfuscator's
     * suffix, but the interface and its method names survive — verified in the
     * 8.29.0 dex — which makes the app's own selection channel the reliable
     * signal here: the bar's switch methods are single-letter overloads, and
     * nothing promises its tabs carry a selected state to poll.
     */
    private static final String PDD_LISTENER_CLASS =
            "com.xunmeng.pinduoduo.ui_home_activity.widget.tab.PddTabView$g_1";
    private static final String PDD_TAB_VIEW_CLASS =
            "com.xunmeng.pinduoduo.ui_home_activity.widget.tab.PddTabView";

    private static volatile boolean sPddSetterHooked;

    /**
     * Whether any PDD selection signal is wired (setter wrap or attach-time
     * hook/proxy). False after a failed install means the droplet follows
     * the selection watcher's per-frame polling alone — degraded, not
     * half-broken, and stated in the log rather than left silent.
     */
    private static volatile boolean sPddSelectionSignal;

    static boolean pddSelectionSignalWired() {
        return sPddSelectionSignal;
    }

    /** Set while our own setter call is on the stack, so it is never wrapped twice. */
    private static final ThreadLocal<Boolean> sWrappingSetter =
            new ThreadLocal<>();
    /** Listener classes whose onTabSelected already carries our notification. */
    private static final java.util.Set<Class<?>> sPddNotifyingListeners =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    /** Bar an attach-time listener notification should be credited to. */
    private static volatile java.lang.ref.WeakReference<View> sPddBarRef =
            new java.lang.ref.WeakReference<>(null);

    /**
     * Wraps every registration of the bar's tab-change listener in a proxy
     * that reports the selection to the installer and forwards to the app's
     * own listener untouched.
     *
     * <p>Wrapping the setter — rather than replacing the listener — is what
     * keeps the app whole: PDD's frame registers its own listener to do its
     * bookkeeping, and that registration must still land, with the same
     * instance receiving the same callbacks in the same order.
     */
    private static void installPddTabListener(ClassLoader cl) {
        if (sPddSetterHooked) {
            return;
        }
        try {
            Class<?> barClass = cl.loadClass(PDD_TAB_VIEW_CLASS);
            Class<?> listenerClass = cl.loadClass(PDD_LISTENER_CLASS);
            java.lang.reflect.Method setter =
                    barClass.getMethod("setOnTabChangeListener", listenerClass);
            LiquidGlassModule.hookIntercept(setter, chain -> {
                Object original = chain.getArgs().isEmpty()
                        ? null : chain.getArg(0);
                if (Boolean.TRUE.equals(sWrappingSetter.get())
                        || TabSelectionHandler.isOurs(original)) {
                    return chain.proceed();
                }
                // proceed(args) continues this very call with the listener
                // swapped for the wrapping proxy. Invoking the setter
                // reflectively instead would re-enter this hook — the first
                // on-device build did exactly that, recursing until the stack
                // gave out and taking the app's frame rate with it.
                Object wrapped = notifyingProxy(
                        listenerClass, chain.getThisObject(), original);
                return chain.proceed(new Object[]{wrapped});
            });
            sPddSetterHooked = true;
            sPddSelectionSignal = true;
            LiquidGlassModule.log(android.util.Log.INFO,
                    "wrapped PddTabView.setOnTabChangeListener for tab selections");
        } catch (Throwable t) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "could not wrap PDD's tab listener (host layout changed?): "
                            + t + "; attach-time wiring will be tried at install,"
                            + " and the selection watcher polls as a fallback");
        }
    }

    /**
     * Selection wiring for a bar that already exists, called once per install.
     *
     * <p>Three cases, in the order they can occur. The app has not registered
     * a listener yet: ours goes in (through the wrapped setter when the wrap
     * is live), and a later app registration is wrapped on its way past, so
     * the signal survives either order. The field already holds one of our
     * proxies: nothing to do. The field holds the app's own listener, put
     * there before the wrap could see it: the callback is hooked on the
     * listener's own class instead, keyed to the bar remembered here.
     *
     * <p>The field is found by its interface type, never by name: its name in
     * 8.29.0 is a single letter that only luck kept stable.
     */
    static boolean attachSelectionListener(ViewGroup tabView) {
        if (tabView == null) {
            return false;
        }
        if (LiquidGlassModule.app() == HostApp.TAOBAO) {
            // Signal = hooked TabHost.setCurrentTab(int) + selected-state
            // watcher. Just verify the index getter answers, for the log.
            try {
                Object v = tabView.getClass().getMethod("getCurrentTab")
                        .invoke(tabView);
                LiquidGlassModule.log(android.util.Log.INFO,
                        "taobao selection signal: setCurrentTab hook + watcher,"
                                + " getCurrentTab=" + v);
                return true;
            } catch (Throwable t) {
                LiquidGlassModule.log(android.util.Log.WARN,
                        "taobao getCurrentTab unavailable (" + t
                                + "); droplet follows watcher polling only");
                return false;
            }
        }
        if (LiquidGlassModule.app() == HostApp.ALIPAY) {
            // Hooked once in install(); nothing per-install to wire.
            return sAlipaySignal;
        }
        HostApp appNow = LiquidGlassModule.app();
        if (appNow != null && appNow.isNewProbeApp()) {
            // Meituan/NetEase/Cainiao: watcher polling is the
            // designed signal, not a degraded fallback.
            LiquidGlassModule.log(android.util.Log.INFO,
                    appNow + " selection signal: watcher polling");
            return true;
        }
        if (appNow != HostApp.PDD) {
            // WeChat/QQ: signal is the hooked switch method from
            // install() plus the selected-state watcher.
            return sHooked;
        }
        sPddBarRef = new java.lang.ref.WeakReference<>(tabView);
        try {
            Class<?> listenerClass = tabView.getClass().getClassLoader()
                    .loadClass(PDD_LISTENER_CLASS);
            java.lang.reflect.Field field = null;
            Object current = null;
            for (Class<?> k = tabView.getClass(); k != null && k != Object.class;
                    k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    if (f.getType() == listenerClass) {
                        field = f;
                        break;
                    }
                }
                if (field != null) {
                    break;
                }
            }
            if (field != null) {
                field.setAccessible(true);
                current = field.get(tabView);
            }
            if (current == null) {
                Object proxy = notifyingProxy(listenerClass, tabView, null);
                // Our own registration goes through the hooked setter too;
                // the guard keeps the hook from wrapping it a second time.
                sWrappingSetter.set(Boolean.TRUE);
                try {
                    tabView.getClass()
                            .getMethod("setOnTabChangeListener", listenerClass)
                            .invoke(tabView, proxy);
                } finally {
                    sWrappingSetter.remove();
                }
                sPddSelectionSignal = true;
                LiquidGlassModule.log(android.util.Log.INFO,
                        "registered the module's own PDD tab listener");
                return true;
            }
            if (TabSelectionHandler.isOurs(current)) {
                sPddSelectionSignal = true;
                return true; // ours is already in place
            }
            Class<?> listenerImpl = current.getClass();
            if (sPddNotifyingListeners.add(listenerImpl)) {
                java.lang.reflect.Method onSelected;
                try {
                    onSelected = listenerImpl.getMethod("onTabSelected", int.class);
                } catch (NoSuchMethodException e) {
                    onSelected = listenerImpl
                            .getDeclaredMethod("onTabSelected", int.class);
                }
                LiquidGlassModule.hookIntercept(onSelected, chain -> {
                    View bar = sPddBarRef.get();
                    Object arg0 = chain.getArg(0);
                    if (bar instanceof ViewGroup
                            && arg0 instanceof Integer) {
                        ViewGroup row = findTabRow((ViewGroup) bar);
                        int raw = pddRawIndex(row, (Integer) arg0);
                        if (raw != (Integer) arg0) {
                            LiquidGlassModule.log(android.util.Log.INFO,
                                    "pdd tab index remapped slot "
                                            + arg0 + " -> raw " + raw);
                            Object result = chain.proceed(
                                    new Object[]{raw});
                            LiquidGlassInstaller.onTabChanged(bar, raw);
                            return result;
                        }
                        Object result = chain.proceed();
                        LiquidGlassInstaller.onTabChanged(
                                bar, (Integer) arg0);
                        return result;
                    }
                    return chain.proceed();
                });
                LiquidGlassModule.log(android.util.Log.INFO,
                        "hooked the app's own PDD tab listener "
                                + listenerImpl.getName());
            }
            sPddSelectionSignal = true;
            return true;
        } catch (Throwable t) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "could not attach PDD's selection listener (host layout"
                            + " changed?): " + t + "; selection signal wired="
                            + sPddSelectionSignal
                            + ", droplet falls back to watcher polling");
            return sPddSelectionSignal;
        }
    }

    /**
     * A listener proxy that reports selections to the installer first, then
     * forwards every callback to {@code delegate} (the app's own listener),
     * which may be null when the module's listener is the only one.
     */
    private static Object notifyingProxy(
            Class<?> listenerClass, Object bar, Object delegate) {
        return java.lang.reflect.Proxy.newProxyInstance(
                listenerClass.getClassLoader(),
                new Class<?>[]{listenerClass},
                new TabSelectionHandler(bar, delegate));
    }

    /** The invocation handler behind {@link #notifyingProxy}. */
    private static final class TabSelectionHandler
            implements java.lang.reflect.InvocationHandler {

        private final Object bar;
        private final Object delegate;

        TabSelectionHandler(Object bar, Object delegate) {
            this.bar = bar;
            this.delegate = delegate;
        }

        /** Whether {@code o} is one of this module's listener proxies. */
        static boolean isOurs(Object o) {
            if (o == null || !java.lang.reflect.Proxy.isProxyClass(o.getClass())) {
                return false;
            }
            return java.lang.reflect.Proxy.getInvocationHandler(o)
                    instanceof TabSelectionHandler;
        }

        @Override
        public Object invoke(Object proxy, java.lang.reflect.Method method,
                Object[] mArgs) throws Throwable {
            if ("onTabSelected".equals(method.getName())
                    && mArgs != null && mArgs.length == 1
                    && mArgs[0] instanceof Integer && bar instanceof View) {
                // v0.0.18 slot -> raw remap before the app delegate.
                if (bar instanceof ViewGroup) {
                    ViewGroup row = findTabRow((ViewGroup) bar);
                    int raw = pddRawIndex(row, (Integer) mArgs[0]);
                    if (raw != (Integer) mArgs[0]) {
                        mArgs = new Object[]{raw};
                    }
                }
                try {
                    LiquidGlassInstaller.onTabChanged(
                            (View) bar, (Integer) mArgs[0]);
                } catch (Throwable ignored) {
                }
            }
            if (delegate != null) {
                try {
                    return method.invoke(delegate, mArgs);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause();
                }
            }
            if ("equals".equals(method.getName())) {
                return proxy == (mArgs == null ? null : mArgs[0]);
            }
            if ("hashCode".equals(method.getName())) {
                return System.identityHashCode(proxy);
            }
            if ("toString".equals(method.getName())) {
                return "LiquidGlassTabListenerProxy";
            }
            Class<?> rt = method.getReturnType();
            if (rt == boolean.class) {
                return false;
            }
            if (rt == int.class || rt == long.class || rt == float.class
                    || rt == double.class || rt == short.class
                    || rt == byte.class || rt == char.class) {
                return 0;
            }
            return null;
        }
    }

    /* ---------------- tab icons resolved through a field ------------------ */

    /** Tag key marking a view as its tab's icon, for field-resolved icons. */
    static final int ICON_TAG_KEY = 0x7F5A0004;

    /**
     * Whether {@code v} is a tab's icon view: by class-name suffix where the
     * app names its icon class, or by the tag {@link #tagTabIcons} leaves on
     * icons it resolved through the tab item's icon field.
     */
    static boolean isTabIcon(View v) {
        HostApp app = LiquidGlassModule.app();
        if (app == null || v == null) {
            return false;
        }
        if (app.isTabIconClass(v.getClass().getName())) {
            return true;
        }
        return Boolean.TRUE.equals(v.getTag(ICON_TAG_KEY));
    }

    /** The icon view a tab item exposes through its icon field, or null. */
    static View tabIconViaField(View tab) {
        HostApp app = LiquidGlassModule.app();
        if (app == null || tab == null) {
            return null;
        }
        if (app == HostApp.PDD) {
            // Probe v0.4.0 (8.35.0 clean segment): every PddTabView cell
            // has exactly four children — 0 label TextView, 1 the visible
            // ImageView icon, 2 a hidden ImageView, 3 a hidden
            // HomeTextView. Only child 1 is the icon; children 2/3 must
            // never be collected, cloned into the droplet, tinted or
            // have their LayoutParams locked. The tabImageView field is
            // not trusted to name child 1, so position decides.
            if (tab instanceof ViewGroup
                    && ((ViewGroup) tab).getChildCount() > 1) {
                return ((ViewGroup) tab).getChildAt(1);
            }
            return null;
        }
        if (app.iconFieldName == null) {
            return null;
        }
        for (Class<?> k = tab.getClass(); k != null && k != Object.class;
                k = k.getSuperclass()) {
            try {
                java.lang.reflect.Field f = k.getDeclaredField(app.iconFieldName);
                f.setAccessible(true);
                Object v = f.get(tab);
                return v instanceof View ? (View) v : null;
            } catch (NoSuchFieldException ignored) {
                // Try the superclass.
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    /**
     * Tags every tab's icon so the droplet can pick it out of the tab subtree
     * later. Needed where the icon is a plain framework widget — PDD's is an
     * {@code ImageView}, the same class as its badge dot, so no class test can
     * tell the two apart, but the tab item's own field can.
     */
    static void tagTabIcons(ViewGroup tabRow) {
        HostApp app = LiquidGlassModule.app();
        if (app == null || tabRow == null
                || (app != HostApp.PDD && app.iconFieldName == null)) {
            return;
        }
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View icon = tabIconViaField(tabRow.getChildAt(i));
            if (icon != null) {
                icon.setTag(ICON_TAG_KEY, Boolean.TRUE);
            }
        }
    }

    /**
     * Matches by class name rather than {@code isInstance}. Both apps ship
     * Tinker hot-patching, so the loader that resolved our hook target is not
     * necessarily the loader the live view came from — an identity check
     * silently fails there, while the name always holds.
     */
    static boolean isTabView(View v) {
        HostApp app = LiquidGlassModule.app();
        return v != null && app != null && app.isTabViewClass(v.getClass().getName());
    }

    /** Tabs a bottom bar can plausibly have. */
    private static final int MIN_TABS = 3;
    private static final int MAX_TABS = 5;
    /** A tab has to be tall enough to stack an icon over a label. */
    private static final float MIN_TAB_HEIGHT_DP = 32f;

    /**
     * Locates the tab bar, by class name first and by shape only as a fallback.
     *
     * <p>The name is what actually holds today, and it is exact. The structural
     * pass exists for the day the app renames the class: it is deliberately
     * strict rather than best-effort, because the two failure modes are not
     * comparable. Finding nothing leaves the app with its own bar and costs the
     * user a feature; latching onto the wrong row would reparent some unrelated
     * control into a floating pill and break the app.
     */
    static ViewGroup locateTabView(View root) {
        HostApp app = LiquidGlassModule.app();
        if (app == HostApp.ALIPAY) {
            ViewGroup bar = findAlipayBar(root);
            if (bar != null) {
                return bar;
            }
            return null;
        }
        if (app != null && app.isNewProbeApp()) {
            // v0.0.25: Meituan by class + label anchor; NetEase /
            // Cainiao by runtime geometry + label discovery (the
            // probe never captured their rows). No anchored bar,
            // no pill — the installer dumps the bottom region to
            // the diagnostic log and leaves the stock bar alone.
            ViewGroup cached = cachedNewBar(root);
            if (cached != null) {
                return cached;
            }
            long now = android.os.SystemClock.uptimeMillis();
            if (now - sLastNewBarSearchMs < 200L) {
                return null; // pre-draw calls must not re-walk
            }
            sLastNewBarSearchMs = now;
            // v0.0.27 direct anchors from the field dumps, no
            // generic geometry screening: NetEase id=bottomNav /
            // simple class NavigationTabLayout (the full class
            // name guessed in v0.0.26 never matched, so the
            // candidate collector never even saw the bar and
            // discovery geomReject-ed everything), Cainiao
            // id=ll_navigation_tab_layout / navigation_tab_view,
            // Meituan four anchored labels in order on any
            // container class. Discovery stays fallback only.
            ViewGroup found = findDirectBar(root, app);
            if (found != null && (found.getWidth() <= 0
                    || found.getHeight() <= 0)) {
                found = null; // anchored but not laid out; retry
            }
            if (found == null && app.isDiscoveryApp()) {
                found = discoverBottomTabRow(root, app);
            }
            if (found != null) {
                sNewBarRef = new java.lang.ref.WeakReference<>(found);
                String labels = rowLabels(found, app);
                LiquidGlassModule.log(android.util.Log.INFO,
                        app.keyPrefix + " tab bar anchored: "
                                + found.getClass().getName() + " "
                                + found.getWidth() + "x"
                                + found.getHeight()
                                + " cells=" + found.getChildCount()
                                + " labels=" + labels);
                DiagLog.report("INFO", app.keyPrefix
                        + " tab bar anchored "
                        + found.getClass().getSimpleName() + " "
                        + found.getWidth()
                        + "x" + found.getHeight() + " labels="
                        + labels);
            }
            return found;
        }
        if (app == HostApp.QQ || app == HostApp.PDD
                || app == HostApp.WECHAT) {
            // Probe v0.4.0 anchoring (v0.0.20): these three bars are
            // accepted only on their probed structure — QQ's material
            // TabLayout$e row with exactly 消息/联系人/动态， PDD's
            // PddTabView with five anchored cells, WeChat's
            // LauncherUIBottomTabView with a four-cell row. The shape
            // fallback below produced false positives on QQ's message
            // page (SingleLineTextView / SwipeMenuLayout rows) and must
            // never latch onto PDD's video-page comment bar or a Yoga
            // row when the real bar is gone, so it is not used here:
            // no anchored bar, no pill.
            java.util.List<ViewGroup> candidates =
                    new java.util.ArrayList<>();
            collectTabViewCandidates(root, candidates, 0);
            for (ViewGroup candidate : candidates) {
                if (app == HostApp.QQ && isQqProbeBar(candidate)) {
                    cacheQqGeometry(candidate);
                    return candidate;
                }
                if (app == HostApp.PDD && isPddProbeBar(candidate)) {
                    return candidate;
                }
                if (app == HostApp.WECHAT && isWeChatProbeBar(candidate)) {
                    return candidate;
                }
            }
            return null;
        }
        // Taobao geometry/behaviour is frozen (v0.0.18 baseline): its
        // locate path, shape fallback included, is unchanged.
        ViewGroup byName = findTabView(root);
        if (byName != null) {
            return byName;
        }
        ViewGroup row = findTabRowByShape(root);
        if (row == null) {
            return null;
        }
        ViewGroup host = tightestWrapper(row);
        LiquidGlassModule.log(android.util.Log.WARN,
                "tab bar class not found; matched by shape instead: "
                        + host.getClass().getName()
                        + " tabs=" + row.getChildCount());
        return host;
    }

    /** Every view whose class is one of the host's tab-bar classes. */
    private static void collectTabViewCandidates(
            View v, java.util.List<ViewGroup> out, int depth) {
        if (v == null || depth > 40 || out.size() >= 8) {
            return;
        }
        if (isTabView(v) && v instanceof ViewGroup) {
            out.add((ViewGroup) v);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectTabViewCandidates(g.getChildAt(i), out, depth + 1);
            }
        }
    }

    /**
     * QQ probe anchor (9.3.90, all pages clean): the real bar row is
     * {@code com.google.android.material.tabs.TabLayout$e} with exactly
     * three {@code TabLayout$TabView} cells labelled 消息/联系人/动态 in
     * order. Anything else — including the message page's
     * SingleLineTextView/SwipeMenuLayout lookalikes — is rejected.
     */
    private static boolean isQqProbeBar(ViewGroup tabView) {
        ViewGroup row = qqProbeRow(tabView);
        if (row == null || row.getChildCount() != 3) {
            return false;
        }
        String[] labels = {"消息", "联系人", "动态"};
        for (int i = 0; i < 3; i++) {
            View cell = row.getChildAt(i);
            if (!cell.getClass().getName().endsWith("TabLayout$TabView")
                    || !hasLabelText(cell, labels[i], 0, false)) {
                return false;
            }
        }
        return true;
    }

    /** The TabLayout$e row inside a QQ bar, or null. */
    private static ViewGroup qqProbeRow(ViewGroup tabView) {
        if (tabView == null) {
            return null;
        }
        if (isQqProbeRowClass(tabView.getClass().getName())) {
            return tabView;
        }
        for (int i = 0; i < tabView.getChildCount(); i++) {
            View c = tabView.getChildAt(i);
            if (c instanceof ViewGroup
                    && isQqProbeRowClass(c.getClass().getName())) {
                return (ViewGroup) c;
            }
        }
        return null;
    }

    private static boolean isQqProbeRowClass(String className) {
        return "com.google.android.material.tabs.TabLayout$e".equals(className)
                || className.endsWith("tabs.TabLayout$e");
    }

    /**
     * QQ geometry cached at first anchored sighting and reused across
     * the three pages （消息/联系人/动态 share one bar): the original
     * strip height (169px = 54dp on the probe device; read live, never
     * hard-coded) is the pill's inner height. Re-measuring per page is
     * what let transient layouts inflate the pill in earlier builds.
     */
    private static int sQqCachedBarHeight;

    private static void cacheQqGeometry(ViewGroup tabView) {
        ViewGroup row = qqProbeRow(tabView);
        if (row != null && row.getHeight() > 0
                && sQqCachedBarHeight != row.getHeight()) {
            sQqCachedBarHeight = row.getHeight();
            LiquidGlassModule.log(android.util.Log.INFO,
                    "qq probe geometry cached: rowH=" + row.getHeight()
                            + " rowW=" + row.getWidth()
                            + " cells=3");
        }
    }

    /** Cached QQ original strip height in px, or 0 before first sighting. */
    static int qqCachedBarHeight() {
        return sQqCachedBarHeight;
    }

    /**
     * PDD probe anchor (8.35.0 clean segment): {@code PddTabView} with
     * exactly five cells whose content descriptions are
     * 首页/多多视频/点我领券/聊天/个人中心 (the three keepers are
     * required; the two hideable middles may already be GONE). On the
     * video page the bar is replaced by a comment bar — no anchored
     * PddTabView, no pill, and no Yoga/comment row is ever accepted.
     */
    private static boolean isPddProbeBar(ViewGroup tabView) {
        if (tabView.getChildCount() != 5) {
            return false;
        }
        return pddCellAnchored(tabView.getChildAt(0), "首页")
                && pddCellAnchored(tabView.getChildAt(3), "聊天")
                && pddCellAnchored(tabView.getChildAt(4), "个人中心");
    }

    private static boolean pddCellAnchored(View cell, String label) {
        CharSequence cd = cell.getContentDescription();
        if (cd != null && label.contentEquals(cd)) {
            return true;
        }
        // Label is child 0 by probe structure; accept its exact text too.
        if (cell instanceof ViewGroup
                && ((ViewGroup) cell).getChildCount() > 0) {
            View first = ((ViewGroup) cell).getChildAt(0);
            if (first instanceof android.widget.TextView) {
                CharSequence t = ((android.widget.TextView) first).getText();
                return t != null && label.contentEquals(t);
            }
        }
        return false;
    }

    /**
     * WeChat probe anchor (8.0.80 clean segment):
     * {@code LauncherUIBottomTabView} whose row holds exactly four
     * equal cells. Vertical geometry is frozen; only the horizontal
     * cell/icon handling changed in v0.0.20.
     */
    private static boolean isWeChatProbeBar(ViewGroup tabView) {
        ViewGroup row = findTabRow(tabView);
        return row != null && row.getChildCount() == 4;
    }

    /**
     * Whether this bar passes its host's probe anchor (QQ/PDD/WeChat).
     * The tab-switch hook hands the installer a bar directly, bypassing
     * locate; install re-checks the anchor so a lookalike row can
     * never be reparented through that door either. Taobao/Alipay
     * have no probe anchor here (frozen / overlay respectively).
     */
    static boolean isProbeBar(ViewGroup tabView) {
        HostApp app = LiquidGlassModule.app();
        if (app == HostApp.QQ) {
            return isQqProbeBar(tabView);
        }
        if (app == HostApp.PDD) {
            return isPddProbeBar(tabView);
        }
        if (app == HostApp.WECHAT) {
            return isWeChatProbeBar(tabView);
        }
        if (app == HostApp.MEITUAN) {
            return isMeituanProbeBar(tabView);
        }
        if (app == HostApp.NETEASE) {
            return isNeteaseProbeBar(tabView)
                    || isDiscoveredBar(tabView, app);
        }
        if (app == HostApp.CAINIAO) {
            return isCainiaoProbeBar(tabView)
                    || isDiscoveredBar(tabView, app);
        }
        return true;
    }

    /* ----- v0.0.25 Meituan anchor + NetEase/Cainiao discovery ----- */

    /** Anchored bar cache for the v0.0.25 hosts (one per process). */
    private static java.lang.ref.WeakReference<ViewGroup> sNewBarRef =
            new java.lang.ref.WeakReference<>(null);
    private static long sLastNewBarSearchMs;

    private static ViewGroup cachedNewBar(View root) {
        ViewGroup bar = sNewBarRef.get();
        if (bar == null) {
            return null;
        }
        HostApp app = LiquidGlassModule.app();
        boolean ok = bar.isAttachedToWindow()
                && bar.getVisibility() == View.VISIBLE
                && (app == HostApp.MEITUAN
                        ? isMeituanProbeBar(bar)
                        : app == HostApp.NETEASE
                                ? isNeteaseProbeBar(bar)
                                        || isDiscoveredBar(bar, app)
                                : isCainiaoProbeBar(bar)
                                        || isDiscoveredBar(bar, app));
        if (!ok) {
            sNewBarRef = new java.lang.ref.WeakReference<>(null);
            return null;
        }
        return bar;
    }

    /**
     * Meituan probe anchor (clean): {@code PTLinearLayout} with
     * exactly four cells whose content descriptions are
     * 首页/小团/购物车/我的 in order. The class is a generic
     * container, so the label order is what makes it the bar;
     * the 首页/小团 descriptions live on inner cells, hence the
     * descendant search. Hidden duplicate inner cells (probe:
     * 首页 carries GONE copies) must not count, so only visible
     * text/descriptions match.
     */
    private static boolean isMeituanProbeBar(ViewGroup tabView) {
        if (tabView == null || tabView.getChildCount() != 4) {
            return false;
        }
        String[] labels = {"首页", "小团", "购物车", "我的"};
        for (int i = 0; i < 4; i++) {
            View cell = tabView.getChildAt(i);
            // v0.0.31: a cell WE hid （小团/购物车 switches, cart
            // hidden by default now) is GONE and carries no
            // visible text; the anchor must still recognise the
            // bar or the cached-bar check fails every tick and
            // the pill reinstalls / the hide is undone. Match
            // hidden cells by any-visibility label instead.
            boolean ok = cell.getVisibility() == View.VISIBLE
                    ? hasVisibleLabelText(cell, labels[i], 0)
                    : hasLabelText(cell, labels[i], 0, false);
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /**
     * NetEase anchor (v0.0.26, from the v0.0.25 field dump):
     * {@code NavigationTabLayout} whose visible cells carry the
     * 首页+我的 anchor descriptions (field device: exactly
     * 首页/关注/我的, 搜索/笔记 natively off — a natively
     * absent entry is fine, the pill adapts to the cells that
     * exist). Cells are 480x350 inside the 1440x189 layout:
     * taller than the bar, extending above its top, bottoms
     * near the bar's bottom. That shape is accepted here and
     * only here; the mini player (MiniBarContainer above the
     * bar) fails the class test and the player-label test, so
     * it can never be dressed up as the tab row. No window
     * geometry is read, so the check still passes after the
     * bar is reparented into the pill.
     */
    private static boolean isNeteaseProbeBar(ViewGroup tabView) {
        // v0.0.27: id entry name or simple class name, never the
        // guessed full class name; no cell geometry screening
        // (350px cells in the 189px layout are the real shape).
        if (tabView == null
                || !("bottomNav".equals(entryName(tabView))
                        || "NavigationTabLayout".equals(
                                tabView.getClass().getSimpleName()))
                || tabView.getChildCount() < 2
                || tabView.getChildCount() > 7) {
            return false;
        }
        String[] known = knownTabLabels(HostApp.NETEASE);
        java.util.List<String> labels = new java.util.ArrayList<>();
        int visible = 0;
        for (int i = 0; i < tabView.getChildCount(); i++) {
            View cell = tabView.getChildAt(i);
            if (cell.getVisibility() != View.VISIBLE) {
                continue;
            }
            if (hasVisibleLabelText(cell, "播放列表", 0)
                    || hasVisibleLabelText(cell, "播放", 0)
                    || hasVisibleLabelText(cell, "暂停", 0)) {
                return false; // player controls, not tabs
            }
            String label = cellKnownLabel(cell, known);
            if (label != null && !labels.contains(label)) {
                labels.add(label);
            }
            visible++;
        }
        return visible >= 2 && labels.size() >= 2
                && anchorsPresent(labels, HostApp.NETEASE);
    }

    /** Resource entry name of a view id, or "" when unnamed. */
    private static String entryName(View v) {
        try {
            int id = v.getId();
            if (id == View.NO_ID) {
                return "";
            }
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * Cainiao direct anchor (v0.0.27 field dump):
     * {@code ll_navigation_tab_layout} row (5 cells, cd
     * 发现/寄件券/消息/我的…) inside {@code navigation_tab_view}
     * 1440x210. The row itself is the tab view; the wrapper is
     * accepted only via its row descendant. No geometry screen.
     */
    private static boolean isCainiaoProbeBar(ViewGroup tabView) {
        if (tabView == null
                || !"ll_navigation_tab_layout".equals(
                        entryName(tabView))
                || tabView.getChildCount() < 3
                || tabView.getChildCount() > 7) {
            return false;
        }
        String[] known = knownTabLabels(HostApp.CAINIAO);
        java.util.List<String> labels = new java.util.ArrayList<>();
        int visible = 0;
        for (int i = 0; i < tabView.getChildCount(); i++) {
            View cell = tabView.getChildAt(i);
            if (cell.getVisibility() != View.VISIBLE) {
                continue;
            }
            visible++;
            String label = cellKnownLabel(cell, known);
            if (label != null && !labels.contains(label)) {
                labels.add(label);
            }
        }
        return visible >= 3 && labels.size() >= 2
                && (labels.contains("我的")
                        || labels.contains("发现")
                        || labels.contains("寄件券"));
    }

    /** Direct-anchor bar search over the whole decor (v0.0.27). */
    static ViewGroup findDirectBar(View root, HostApp app) {
        int[] budget = new int[]{30000};
        return findDirectWalk(root, app, 0, budget);
    }

    private static ViewGroup findDirectWalk(View v, HostApp app,
                                            int depth, int[] budget) {
        if (v == null || depth > 42 || budget[0]-- <= 0
                || v instanceof LiquidGlassHostLayout) {
            return null;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            boolean hit = app == HostApp.MEITUAN
                    ? isMeituanProbeBar(g)
                    : app == HostApp.NETEASE
                            ? isNeteaseProbeBar(g)
                            : app == HostApp.CAINIAO
                                    && isCainiaoProbeBar(g);
            if (hit && g.getVisibility() == View.VISIBLE) {
                return g;
            }
            for (int i = 0; i < g.getChildCount(); i++) {
                ViewGroup found = findDirectWalk(
                        g.getChildAt(i), app, depth + 1, budget);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * Meituan main-interface candidate (v0.0.27): the anchored
     * four-label bar exists in this decor. The launcher class
     * name alone produced zero log lines in the field, so the
     * bar itself is the main-frame proof; secondary pages do
     * not carry the 首页/小团/购物车/我的 row.
     */
    static boolean isMeituanMainCandidate(View root) {
        return root != null
                && findDirectBar(root, HostApp.MEITUAN) != null;
    }

    /**
     * Read-only Meituan bar presence for the resume diagnostic
     * (v0.0.26): class + label anchor only, no bottom geometry
     * (layout may not have run at resume) and none of
     * locateTabView's throttle/cache side effects, so the
     * install chain's first real locate is never starved.
     */
    static String meituanBarState(View root) {
        try {
            ViewGroup bar = findDirectBar(root, HostApp.MEITUAN);
            if (bar != null) {
                return bar.getClass().getSimpleName()
                        + " " + bar.getWidth() + "x"
                        + bar.getHeight();
            }
            return "not-found-at-resume(no anchored 4-label row)";
        } catch (Throwable t) {
            return "scan-failed:" + t.getClass().getSimpleName();
        }
    }

    /** Exact text/content-description match on visible views only. */
    private static boolean hasVisibleLabelText(View v, String text,
                                               int depth) {
        if (v == null || depth > 6
                || v.getVisibility() != View.VISIBLE) {
            return false;
        }
        CharSequence cd = v.getContentDescription();
        if (cd != null && text.contentEquals(cd)) {
            return true;
        }
        if (v instanceof android.widget.TextView) {
            CharSequence t = ((android.widget.TextView) v).getText();
            return t != null && text.contentEquals(t);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hasVisibleLabelText(g.getChildAt(i), text,
                        depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Known tab labels per discovery host, longest first. */
    private static String[] knownTabLabels(HostApp app) {
        if (app == HostApp.NETEASE) {
            return new String[]{"音乐馆", "首页", "搜索", "笔记",
                    "播客", "社区", "动态", "云村", "关注", "电台",
                    "视频", "直播", "商城", "歌单", "我的"};
        }
        return new String[]{"寄件券", "首页", "包裹", "取件", "寄件",
                "发现", "驿站", "查件", "社区", "商城", "服务",
                "消息", "订单", "快递", "我的"};
    }

    /**
     * The known tab label this cell carries, or null. Exact
     * text/description wins; a short prefix match is accepted
     * too （我的淘宝 for 我的）, longest label first so 寄件券 is
     * not read as 寄件. Visible views only, bounded depth.
     */
    private static String cellKnownLabel(View cell, String[] known) {
        java.util.List<String> texts = new java.util.ArrayList<>();
        collectVisibleTexts(cell, texts, 0);
        for (String label : known) {
            for (String t : texts) {
                if (label.equals(t)) {
                    return label;
                }
            }
        }
        for (String label : known) {
            for (String t : texts) {
                if (t.startsWith(label)
                        && t.length() <= label.length() + 3) {
                    return label;
                }
            }
        }
        return null;
    }

    private static void collectVisibleTexts(View v,
                                            java.util.List<String> out,
                                            int depth) {
        if (v == null || depth > 6 || out.size() >= 24
                || v.getVisibility() != View.VISIBLE) {
            return;
        }
        CharSequence cd = v.getContentDescription();
        if (cd != null && cd.length() > 0 && cd.length() <= 12) {
            out.add(cd.toString());
        }
        if (v instanceof android.widget.TextView) {
            CharSequence t = ((android.widget.TextView) v).getText();
            if (t != null && t.length() > 0 && t.length() <= 12) {
                out.add(t.toString());
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectVisibleTexts(g.getChildAt(i), out, depth + 1);
            }
        }
    }

    /** Comma-joined known labels of a row's cells, for logs. */
    private static String rowLabels(ViewGroup row, HostApp app) {
        if (app == HostApp.MEITUAN) {
            return "首页,小团,购物车,我的";
        }
        String[] known = knownTabLabels(app);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < row.getChildCount(); i++) {
            View cell = row.getChildAt(i);
            String label = cellKnownLabel(cell, known);
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(label != null ? label
                    : cell.getVisibility() == View.GONE
                            ? "(gone)" : "?");
        }
        return sb.toString();
    }

    /** Anchor labels that must both be present in a discovered row. */
    private static boolean anchorsPresent(java.util.List<String> labels,
                                          HostApp app) {
        boolean mine = labels.contains("我的");
        if (!mine) {
            return false;
        }
        if (app == HostApp.NETEASE) {
            return labels.contains("首页");
        }
        return labels.contains("首页") || labels.contains("包裹")
                || labels.contains("取件");
    }

    /** Whether a discovered row still passes its label anchor. */
    private static boolean isDiscoveredBar(ViewGroup row, HostApp app) {
        if (row == null || app == null
                || row.getChildCount() < 2
                || row.getChildCount() > 7) {
            return false;
        }
        String[] known = knownTabLabels(app);
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (int i = 0; i < row.getChildCount(); i++) {
            View cell = row.getChildAt(i);
            if (cell.getVisibility() == View.GONE) {
                continue;
            }
            String label = cellKnownLabel(cell, known);
            if (label != null && !labels.contains(label)) {
                labels.add(label);
            }
        }
        // Two anchored cells suffice once installed/hidden: the
        // hide switches (or the app itself) may have removed the
        // rest, and re-checking geometry on the floating pill
        // would reject our own bar.
        return labels.size() >= 2 && anchorsPresent(labels, app);
    }

    /** Bottom-band geometry shared by the Meituan anchor check. */
    private static boolean bottomGeometryOk(View root, View bar) {
        if (root == null || bar == null || root.getHeight() <= 0
                || bar.getWidth() < root.getWidth() * 0.65f
                || bar.getHeight() <= 0) {
            return false;
        }
        float density = bar.getResources().getDisplayMetrics().density;
        int[] rootLoc = new int[2];
        int[] barLoc = new int[2];
        root.getLocationInWindow(rootLoc);
        bar.getLocationInWindow(barLoc);
        int gapBelow = (rootLoc[1] + root.getHeight())
                - (barLoc[1] + bar.getHeight());
        return gapBelow >= -Math.round(density * 8f)
                && gapBelow <= Math.round(density * 64f)
                && bar.getHeight() <= Math.round(density * 110f);
    }

    /**
     * Runtime tab-row discovery for NetEase/Cainiao, whose rows
     * the probe never captured. A candidate must sit in the
     * bottom band, span most of the width, hold 3–7 direct cells
     * side by side at roughly equal width, and carry the host's
     * anchor labels （首页+我的 for NetEase, 首页/包裹/取件+我的
     * for Cainiao) among at least three known tab labels — or
     * two when the app itself hides the rest. The mini player
     * bar is rejected by class name and by its labels, never
     * dressed up as the tab row. Best score wins; no candidate
     * above the bar means no install (safe degrade).
     */
    /**
     * Why the last discovery pass found nothing (v0.0.26): the
     * v0.0.25 Cainiao field log held only a config read, with
     * no way to tell "row never laid out" from "row rejected
     * on labels". Counters below tally each rejection cause
     * during the walk; the installer writes the summary to the
     * diagnostic log at retry milestones. UI thread only.
     */
    private static volatile String sLastDiscoveryReason = "not-run";
    private static int sDiscCandidates;
    private static int sDiscGeomReject;
    private static int sDiscLabelReject;
    private static int sDiscMiniReject;
    private static String sDiscBestLabels = "";

    /** Summary of the most recent discovery pass, for diagnostics. */
    static String lastDiscoveryReason() {
        return sLastDiscoveryReason;
    }

    private static ViewGroup discoverBottomTabRow(View root,
                                                  HostApp app) {
        if (root == null || root.getWidth() <= 0
                || root.getHeight() <= 0) {
            sLastDiscoveryReason = "root-not-laid-out "
                    + (root == null ? "null"
                            : root.getWidth() + "x" + root.getHeight());
            return null;
        }
        sDiscCandidates = 0;
        sDiscGeomReject = 0;
        sDiscLabelReject = 0;
        sDiscMiniReject = 0;
        sDiscBestLabels = "";
        ViewGroup[] best = new ViewGroup[1];
        int[] bestScore = new int[]{-1};
        int[] budget = new int[]{30000};
        discoverWalk(root, root, app, 0, budget, best, bestScore);
        if (best[0] == null) {
            sLastDiscoveryReason = "no-row candidates="
                    + sDiscCandidates
                    + " geomReject=" + sDiscGeomReject
                    + " labelReject=" + sDiscLabelReject
                    + " miniReject=" + sDiscMiniReject
                    + " bestLabels=[" + sDiscBestLabels + "]"
                    + (budget[0] <= 0 ? " budget-exhausted" : "");
        } else {
            sLastDiscoveryReason = "found score=" + bestScore[0]
                    + " labels=" + rowLabels(best[0], app);
        }
        return best[0];
    }

    private static void discoverWalk(View root, View v, HostApp app,
                                     int depth, int[] budget,
                                     ViewGroup[] best, int[] bestScore) {
        if (v == null || depth > 42 || budget[0]-- <= 0
                || v.getVisibility() != View.VISIBLE
                || v instanceof LiquidGlassHostLayout) {
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int score = scoreTabRowCandidate(root, g, app);
            if (score > bestScore[0]) {
                bestScore[0] = score;
                best[0] = g;
            }
            for (int i = 0; i < g.getChildCount(); i++) {
                discoverWalk(root, g.getChildAt(i), app, depth + 1,
                        budget, best, bestScore);
            }
        }
    }

    /** Score for a candidate row, or -1 when it cannot be the bar. */
    private static int scoreTabRowCandidate(View root, ViewGroup g,
                                            HostApp app) {
        int children = g.getChildCount();
        if (children < 3 || children > 7
                || g.getWidth() < root.getWidth() * 0.65f
                || g.getHeight() <= 0) {
            return -1;
        }
        sDiscCandidates++;
        String cls = g.getClass().getName();
        if (cls.contains("Mini") || cls.contains("mini")
                || cls.contains("PlayBar") || cls.contains("PlayerBar")
                || cls.contains("Shadow")) {
            sDiscMiniReject++;
            return -1; // mini player / its shadow, never the tab row
        }
        float density = g.getResources().getDisplayMetrics().density;
        if (g.getHeight() < Math.round(density * 34f)
                || g.getHeight() > Math.round(density * 110f)
                || !bottomGeometryOk(root, g)) {
            sDiscGeomReject++;
            return -1;
        }
        int visible = 0;
        int minW = Integer.MAX_VALUE;
        int maxW = 0;
        int totalW = 0;
        int prevRight = Integer.MIN_VALUE;
        int minTop = Integer.MAX_VALUE;
        int maxTop = Integer.MIN_VALUE;
        for (int i = 0; i < children; i++) {
            View cell = g.getChildAt(i);
            if (cell.getVisibility() != View.VISIBLE) {
                continue;
            }
            // A bare full-width background/divider sharing the
            // container is chrome, not a cell.
            if (!(cell instanceof ViewGroup)
                    && cell.getWidth() >= g.getWidth() * 0.9f
                    && (cell.getHeight() >= g.getHeight() * 0.8f
                            || cell.getHeight()
                                    <= Math.round(density * 2f))) {
                continue;
            }
            if (cell.getWidth() < Math.round(density * 36f)
                    || cell.getHeight() < Math.round(density * 28f)) {
                sDiscGeomReject++;
                return -1;
            }
            // A cell taller than its row is not automatically
            // wrong: NetEase's cells are 350px inside a 189px
            // tab layout, extending above it with their bottoms
            // near the row's bottom (v0.0.25 field dump). Accept
            // that shape; reject tall cells whose bottoms land
            // nowhere near the row's bottom.
            if (cell.getHeight() > g.getHeight()
                            + Math.round(density * 16f)
                    && (cell.getBottom() < g.getHeight()
                                    - Math.round(density * 32f)
                            || cell.getBottom() > g.getHeight()
                                    + Math.round(density * 16f))) {
                sDiscGeomReject++;
                return -1;
            }
            String cellCls = cell.getClass().getName();
            if (cellCls.contains("Mini") || cellCls.contains("PlayBar")) {
                sDiscMiniReject++;
                return -1;
            }
            if (cell.getLeft() < prevRight - cell.getWidth() / 2) {
                sDiscGeomReject++;
                return -1; // cells sit side by side, in order
                        // (a raised centre button may overlap a bit)
            }
            prevRight = Math.max(prevRight, cell.getRight());
            minW = Math.min(minW, cell.getWidth());
            maxW = Math.max(maxW, cell.getWidth());
            totalW += cell.getWidth();
            minTop = Math.min(minTop, cell.getTop());
            maxTop = Math.max(maxTop, cell.getTop());
            visible++;
        }
        if (visible < 2 || minW <= 0 || maxW > minW * 1.9f
                || totalW < g.getWidth() * 0.55f
                || maxTop - minTop > Math.round(density * 28f)) {
            sDiscGeomReject++;
            return -1;
        }
        String[] known = knownTabLabels(app);
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (int i = 0; i < children; i++) {
            View cell = g.getChildAt(i);
            if (cell.getVisibility() != View.VISIBLE) {
                continue;
            }
            // Player controls masquerading as cells end the bid.
            if (hasVisibleLabelText(cell, "播放列表", 0)
                    || hasVisibleLabelText(cell, "播放", 0)
                    || hasVisibleLabelText(cell, "暂停", 0)) {
                sDiscMiniReject++;
                return -1;
            }
            String label = cellKnownLabel(cell, known);
            if (label != null && !labels.contains(label)) {
                labels.add(label);
            }
        }
        if (labels.size() > sDiscBestLabels.split(",").length
                || sDiscBestLabels.isEmpty()) {
            sDiscBestLabels = String.join(",", labels);
        }
        if (!anchorsPresent(labels, app)) {
            sDiscLabelReject++;
            return -1;
        }
        int knownNeeded = visible >= 3 ? 3 : 2;
        if (labels.size() < knownNeeded) {
            sDiscLabelReject++;
            return -1;
        }
        int score = labels.size() * 20 + visible * 2;
        // Prefer overlay parents (Frame/Relative): the pill floats
        // over the content there. A vertical LinearLayout parent
        // still works, it just cannot float over its sibling.
        android.view.ViewParent parent = g.getParent();
        if (parent instanceof android.widget.FrameLayout
                || parent instanceof android.widget.RelativeLayout) {
            score += 8;
        } else if (parent instanceof LinearLayout
                && ((LinearLayout) parent).getOrientation()
                        == LinearLayout.VERTICAL) {
            score -= 8;
        }
        if (g.getWidth() >= root.getWidth() * 0.9f) {
            score += 4;
        }
        return score;
    }

    /**
     * Diagnostic dump of the bottom region when discovery finds
     * no row: class, bounds, visibility, child count and short
     * text/description for wide views in the bottom band,
     * chunked into diagnostic-log lines. Read-only; the stock
     * bar stays exactly as the app drew it.
     */
    static void dumpBottomRegion(View root, HostApp app) {
        try {
            java.util.List<String> entries = new java.util.ArrayList<>();
            int[] budget = new int[]{20000};
            dumpWalk(root, root, 0, budget, entries);
            // v0.0.26: the header always lands, entries or not,
            // and carries the discovery rejection summary so a
            // returned log says why, not just that it failed.
            DiagLog.report("WARN", app.keyPrefix
                    + " tab row not discovered; bottom dump entries="
                    + entries.size() + " root=" + root.getWidth()
                    + "x" + root.getHeight()
                    + " reason=" + sLastDiscoveryReason);
            if (entries.isEmpty()) {
                DiagLog.report("WARN", app.keyPrefix
                        + " bottom-dump entries=0 (no wide view in"
                        + " bottom band; root="
                        + root.getWidth() + "x" + root.getHeight()
                        + " budgetLeft=" + budget[0] + ")");
                return;
            }
            StringBuilder chunk = new StringBuilder();
            int part = 0;
            for (String e : entries) {
                if (chunk.length() + e.length() > 400
                        && chunk.length() > 0) {
                    DiagLog.report("INFO", app.keyPrefix
                            + " bottom-dump " + (++part) + " " + chunk);
                    chunk.setLength(0);
                }
                chunk.append(e);
            }
            if (chunk.length() > 0) {
                DiagLog.report("INFO", app.keyPrefix
                        + " bottom-dump " + (++part) + " " + chunk);
            }
        } catch (Throwable t) {
            LiquidGlassModule.logErr("bottom dump failed", t);
        }
    }

    private static void dumpWalk(View root, View v, int depth,
                                 int[] budget,
                                 java.util.List<String> entries) {
        if (v == null || depth > 42 || budget[0]-- <= 0
                || entries.size() >= 140) {
            return;
        }
        int[] rootLoc = new int[2];
        int[] loc = new int[2];
        root.getLocationInWindow(rootLoc);
        v.getLocationInWindow(loc);
        int relTop = loc[1] - rootLoc[1];
        int relLeft = loc[0] - rootLoc[0];
        // 0.18 of the width keeps five-across cells (and their
        // labelled inner containers) in the dump, not just the
        // full-width strips (v0.0.26).
        boolean inBand = relTop + v.getHeight() > root.getHeight() * 0.7f
                && v.getWidth() >= root.getWidth() * 0.18f
                && v.getHeight() > 0
                && v.getHeight() <= root.getHeight() * 0.3f;
        if (inBand && v != root) {
            StringBuilder e = new StringBuilder();
            e.append('[').append(v.getClass().getName())
                    .append(' ').append(relLeft).append(',')
                    .append(relTop).append(' ')
                    .append(v.getWidth()).append('x')
                    .append(v.getHeight())
                    .append(" vis=").append(v.getVisibility());
            if (v instanceof ViewGroup) {
                e.append(" ch=")
                        .append(((ViewGroup) v).getChildCount());
            }
            String idName = idEntryName(v);
            if (idName != null) {
                e.append(" id=").append(truncate(idName, 32));
            }
            CharSequence cd = v.getContentDescription();
            if (cd != null && cd.length() > 0) {
                e.append(" cd=").append(truncate(cd.toString(), 16));
            }
            if (v instanceof android.widget.TextView) {
                CharSequence t =
                        ((android.widget.TextView) v).getText();
                if (t != null && t.length() > 0) {
                    e.append(" text=")
                            .append(truncate(t.toString(), 16));
                }
            }
            e.append("] ");
            entries.add(e.toString());
        }
        if (v instanceof ViewGroup
                && v.getVisibility() == View.VISIBLE) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                dumpWalk(root, g.getChildAt(i), depth + 1, budget,
                        entries);
            }
        }
    }

    /** Resource entry name of a view's id, or null (diagnostics). */
    private static String idEntryName(View v) {
        try {
            int id = v.getId();
            if (id == View.NO_ID) {
                return null;
            }
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String truncate(String s, int max) {
        String clean = s.replace('\n', ' ').replace('[', '(')
                .replace(']', ')');
        return clean.length() <= max ? clean
                : clean.substring(0, max);
    }

    /**
     * Whether another module's liquid-glass host is already in this
     * tree (PDD double-module guard, v0.0.20): the probe's early PDD
     * segment was polluted by lengroo's standalone PDD module, and two
     * pills fighting over one bar is worse than none. Checked on the
     * bar's ancestors and across the decor before installing.
     */
    static boolean hasForeignPddHost(View root, View bar) {
        for (android.view.ViewParent p = bar == null ? null : bar.getParent();
                p instanceof View; p = ((View) p).getParent()) {
            if (((View) p).getClass().getName()
                    .startsWith("io.github.lengroo.pddlg")) {
                return true;
            }
        }
        return containsClassPrefix(root, "io.github.lengroo.pddlg", 0);
    }

    private static boolean containsClassPrefix(
            View v, String prefix, int depth) {
        if (v == null || depth > 40) {
            return false;
        }
        if (v.getClass().getName().startsWith(prefix)) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (containsClassPrefix(g.getChildAt(i), prefix, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether this group is laid out the way a bottom tab row is.
     *
     * <p>Every one of these has to hold. The geometry alone would still admit a
     * toolbar or a row of action buttons, so it is the last test that decides:
     * either the children carry their own index as a tag, or exactly one of them
     * is selected. Ordinary button rows do neither.
     */
    private static boolean looksLikeTabRow(View v) {
        if (!(v instanceof ViewGroup) || v.getVisibility() != View.VISIBLE
                || v.getWidth() <= 0 || v.getHeight() <= 0) {
            return false;
        }
        ViewGroup g = (ViewGroup) v;
        View first = null;
        int prevRight = Integer.MIN_VALUE;
        int tabs = 0;
        int selected = 0;
        boolean indexTagged = true;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) {
                continue;
            }
            if (first == null) {
                first = c;
            } else if (Math.abs(c.getWidth() - first.getWidth()) > 2) {
                return false; // tabs share one width
            }
            if (c.getLeft() < prevRight) {
                return false; // side by side, in order, not overlapping
            }
            prevRight = c.getRight();
            Object tag = c.getTag();
            if (!(tag instanceof Integer) || (Integer) tag != i) {
                indexTagged = false;
            }
            if (c.isSelected()) {
                selected++;
            }
            tabs++;
        }
        if (first == null || tabs < MIN_TABS || tabs > MAX_TABS) {
            return false;
        }
        View root = v.getRootView();
        if (root == null || root.getWidth() <= 0 || root.getHeight() <= 0) {
            return false;
        }
        if (v.getWidth() < root.getWidth() * 0.6f) {
            return false; // a tab bar spans most of the screen
        }
        float density = v.getResources().getDisplayMetrics().density;
        if (first.getHeight() < MIN_TAB_HEIGHT_DP * density) {
            return false;
        }
        int[] loc = new int[2];
        int[] rootLoc = new int[2];
        v.getLocationOnScreen(loc);
        root.getLocationOnScreen(rootLoc);
        float fromBottom = (rootLoc[1] + root.getHeight()) - (loc[1] + v.getHeight());
        if (fromBottom > root.getHeight() * 0.25f) {
            return false; // and sits at the bottom of it
        }
        return indexTagged || selected == 1;
    }

    /** Lowest group on screen that passes {@link #looksLikeTabRow}. */
    private static ViewGroup findTabRowByShape(View root) {
        if (root == null || root.getVisibility() != View.VISIBLE) {
            return null;
        }
        if (root instanceof LiquidGlassHostLayout) {
            return null; // our own bar, already installed
        }
        ViewGroup best = looksLikeTabRow(root) ? (ViewGroup) root : null;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                ViewGroup found = findTabRowByShape(g.getChildAt(i));
                if (found != null && (best == null || lowerOnScreen(found, best))) {
                    best = found;
                }
            }
        }
        return best;
    }

    private static boolean lowerOnScreen(View a, View b) {
        int[] la = new int[2];
        int[] lb = new int[2];
        a.getLocationOnScreen(la);
        b.getLocationOnScreen(lb);
        return la[1] + a.getHeight() > lb[1] + b.getHeight();
    }

    /**
     * The smallest container that wraps the row, which is what gets reparented.
     *
     * <p>Stops as soon as an ancestor is taller than the row by any real margin:
     * past that it is a page, not the bar.
     */
    private static ViewGroup tightestWrapper(ViewGroup row) {
        ViewGroup best = row;
        android.view.ViewParent p = row.getParent();
        while (p instanceof ViewGroup && !(p instanceof LiquidGlassHostLayout)) {
            ViewGroup g = (ViewGroup) p;
            if (g.getHeight() > row.getHeight() * 1.6f) {
                break;
            }
            best = g;
            p = g.getParent();
        }
        return best;
    }

    /** Depth-first search for the app's tab bar under {@code root}, by class name. */
    static ViewGroup findTabView(View root) {
        HostApp app = LiquidGlassModule.app();
        if (app != null && app.isNewProbeApp()) {
            // Class alone is not enough here (PTLinearLayout is a
            // generic container; NetEase/Cainiao have no class):
            // only the anchored/discovered bar counts.
            return locateTabView(root);
        }
        if (isTabView(root)) {
            return root instanceof ViewGroup ? (ViewGroup) root : null;
        }
        if (!(root instanceof ViewGroup)) {
            return null;
        }
        ViewGroup vg = (ViewGroup) root;
        for (int i = 0; i < vg.getChildCount(); i++) {
            ViewGroup found = findTabView(vg.getChildAt(i));
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /**
     * The horizontal row holding the tabs.
     *
     * <p>WeChat builds it in code as a plain LinearLayout child of the tab view,
     * so it carries no id at all; QQ's material {@code TabLayout} keeps its tabs
     * in a {@code SlidingTabIndicator}, which is also a horizontal LinearLayout
     * child. QQ's other bar is an {@code android.widget.TabWidget}, which *is*
     * the row — it holds the tabs directly, with no wrapper in between.
     */
    static ViewGroup findTabRow(ViewGroup tabView) {
        if (tabView == null) {
            return null;
        }
        HostApp app = LiquidGlassModule.app();
        if (app == HostApp.QQ) {
            // Only the probed TabLayout$e row; no generic row guessing.
            return qqProbeRow(tabView);
        }
        if (app == HostApp.PDD) {
            // The bar is its own row, five cells or not yet populated.
            return tabView.getChildCount() == 5 ? tabView : null;
        }
        if (app != null && app.isNewProbeApp()) {
            // Meituan's PTLinearLayout and the discovered
            // NetEase/Cainiao rows hold their cells directly.
            return tabView.getChildCount() >= 2 ? tabView : null;
        }
        // Taobao nests the row two levels down:
        // TBFragmentTabHost -> LinearLayout -> android.widget.TabWidget.
        // The generic direct-child scan below cannot see it, so search the
        // subtree for the TabWidget (bounded depth) first.
        ViewGroup tabWidget = findDescendantTabWidget(tabView, 0);
        if (tabWidget != null && tabWidget.getChildCount() >= 2) {
            return tabWidget;
        }
        ViewGroup hiddenFallback = null;
        for (int i = 0; i < tabView.getChildCount(); i++) {
            View c = tabView.getChildAt(i);
            if (c instanceof LinearLayout
                    && ((LinearLayout) c).getOrientation() == LinearLayout.HORIZONTAL
                    && ((ViewGroup) c).getChildCount() >= 2
                    && (app != HostApp.WECHAT
                            || ((ViewGroup) c).getChildCount() == 4)) {
                if (c.getVisibility() == View.VISIBLE) {
                    return (ViewGroup) c;
                }
                if (hiddenFallback == null) {
                    hiddenFallback = (ViewGroup) c;
                }
            }
        }
        // No wrapper: the bar lays the tabs out itself. Covers TabWidget, and
        // shape-matched bars that were located as the row to begin with.
        if (tabView instanceof LinearLayout
                && ((LinearLayout) tabView).getOrientation() == LinearLayout.HORIZONTAL
                && tabView.getChildCount() >= 2) {
            return tabView;
        }
        if (looksLikeTabRow(tabView)) {
            return tabView;
        }
        return hiddenFallback;
    }

    /** Number of slots that actually participate in the row's layout. */
    static int tabCount(ViewGroup tabRow) {
        if (tabRow == null) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            if (tabRow.getChildAt(i).getVisibility() != View.GONE) {
                count++;
            }
        }
        return count;
    }

    /** Tab occupying a visible layout slot; GONE placeholders do not count. */
    static View tabAt(ViewGroup tabRow, int slot) {
        if (tabRow == null || slot < 0) {
            return null;
        }
        int current = 0;
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View c = tabRow.getChildAt(i);
            if (c.getVisibility() == View.GONE) {
                continue;
            }
            if (current == slot) {
                return c;
            }
            current++;
        }
        return null;
    }

    /** Raw child index of the tab at a visible slot, or -1. */
    static int rawIndexForSlot(ViewGroup tabRow, int slot) {
        if (tabRow == null || slot < 0) {
            return -1;
        }
        int current = 0;
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            if (tabRow.getChildAt(i).getVisibility() == View.GONE) {
                continue;
            }
            if (current == slot) {
                return i;
            }
            current++;
        }
        return -1;
    }

    /**
     * PDD click mapping (v0.0.18): with 视频/领券 GONE, PDD reports
     * the visible slot (chat=1, profile=2) to onTabSelected while its
     * pages are keyed by raw index (chat=3, profile=4) — droplet
     * animated, page never jumped. Remap slot -> raw when hidden tabs
     * exist; an index already at/past the visible count is a raw
     * index and passes through untouched.
     */
    static int pddRawIndex(ViewGroup tabRow, int index) {
        if (tabRow == null || index < 0) {
            return index;
        }
        int visible = tabCount(tabRow);
        if (visible >= tabRow.getChildCount() || index >= visible) {
            return index;
        }
        int raw = rawIndexForSlot(tabRow, index);
        return raw >= 0 ? raw : index;
    }

    /**
     * Clicks a tab the way the host expects: {@code performClick()} on
     * the original cell itself, in raw order. QQ's cell is the
     * {@code TabLayout$TabView} (its TabDragAnimationView child keeps
     * its own onTouch — nothing here intercepts or swallows it; a real
     * tap reaches the cell natively and only a drag release forwards
     * through here). PDD's cell carries click=true and its onTouch
     * preload, so the click goes to the cell, never to an inner
     * descendant. Hidden-cell mapping is the caller's slot->raw work;
     * the cell handed in is already the original one.
     */
    static boolean clickTab(View tab) {
        if (tab == null) {
            return false;
        }
        try {
            if (tab.performClick()) {
                return true;
            }
            HostApp app = LiquidGlassModule.app();
            if (app != null && app.isNewProbeApp()
                    && tab instanceof ViewGroup) {
                // Meituan probe: the 首页 cell container is not
                // clickable — its inner visible cell is; 小团 is
                // the reverse. Forward to the largest visible
                // clickable descendant instead of swallowing it.
                View target = largestClickableDescendant(
                        (ViewGroup) tab, 0);
                if (target != null) {
                    return target.performClick();
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static View largestClickableDescendant(ViewGroup g, int depth) {
        if (depth > 4) {
            return null;
        }
        View best = null;
        long bestArea = 0;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) {
                continue;
            }
            if (c.isClickable()) {
                long area = (long) c.getWidth() * c.getHeight();
                if (area > bestArea) {
                    bestArea = area;
                    best = c;
                }
            }
            if (c instanceof ViewGroup) {
                View inner = largestClickableDescendant(
                        (ViewGroup) c, depth + 1);
                if (inner != null) {
                    long area = (long) inner.getWidth()
                            * inner.getHeight();
                    if (area > bestArea) {
                        bestArea = area;
                        best = inner;
                    }
                }
            }
        }
        return best;
    }

    /**
     * Converts an app/logical index to the row's visible layout slot.
     *
     * <p>WeChat tags each tab with its logical index. QQ does not, so its raw
     * child position is used. Either way a GONE feature placeholder is skipped.
     */
    static int slotForIndex(ViewGroup tabRow, int index) {
        if (tabRow == null || index < 0) {
            return -1;
        }
        int slot = 0;
        int rawSlot = -1;
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View c = tabRow.getChildAt(i);
            if (c.getVisibility() == View.GONE) {
                continue;
            }
            Object tag = c.getTag();
            if (tag instanceof Integer && (Integer) tag == index) {
                return slot;
            }
            if (i == index) {
                rawSlot = slot;
            }
            slot++;
        }
        return rawSlot;
    }

    /** Lists the app-owned view classes under {@code root}, for miss diagnosis. */
    static String describeTree(View root) {
        StringBuilder sb = new StringBuilder();
        HostApp app = LiquidGlassModule.app();
        collectNames(root, sb, 0, app == null ? "" : app.uiPrefix);
        return sb.length() == 0 ? "(no host-app views)" : sb.toString();
    }

    private static void collectNames(View v, StringBuilder sb, int depth, String prefix) {
        if (v == null || depth > 30 || sb.length() > 2000) {
            return;
        }
        String n = v.getClass().getName();
        if (n.startsWith(prefix) || n.contains("TabView") || n.contains("TabWidget")) {
            sb.append(depth).append(':').append(n).append(' ');
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectNames(vg.getChildAt(i), sb, depth + 1, prefix);
            }
        }
    }

    /**
     * Index of the visually selected tab, read straight off the view state.
     *
     * <p>The switch hooks turn out not to fire on ordinary tab taps in either
     * app, so the selection has to be observed rather than intercepted. Every
     * tab root gets {@code setSelected(true/false)} on each switch, which is
     * both reliable and free to poll.
     */
    static int selectedIndex(ViewGroup tabRow) {
        if (tabRow == null) {
            return -1;
        }
        if (LiquidGlassModule.app() == HostApp.XIAOHEIHE) {
            int s = radioSlot(tabRow);
            if (s >= 0) {
                return s;
            }
        }
        if (LiquidGlassModule.app() == HostApp.PDD) {
            // Probe: selection state lives only on the label (child 0);
            // the cell root and the hidden children do not carry it.
            int slot = 0;
            for (int i = 0; i < tabRow.getChildCount(); i++) {
                View c = tabRow.getChildAt(i);
                if (c.getVisibility() == View.GONE) {
                    continue;
                }
                if (pddLabelSelected(c)) {
                    return slot;
                }
                slot++;
            }
            // Fall through to the generic read if no label claims it.
        }
        int slot = 0;
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View c = tabRow.getChildAt(i);
            if (c.getVisibility() == View.GONE) {
                continue;
            }
            if (c.isSelected()) {
                return slot;
            }
            slot++;
        }
        HostApp appNow = LiquidGlassModule.app();
        if (appNow != null && appNow.isNewProbeApp()) {
            // Meituan's 首页 cell carries GONE duplicate inner
            // cells; a hidden copy must never claim the selection.
            // Only visible descendants count for the v0.0.25 hosts.
            slot = 0;
            for (int i = 0; i < tabRow.getChildCount(); i++) {
                View c = tabRow.getChildAt(i);
                if (c.getVisibility() == View.GONE) {
                    continue;
                }
                if (hasVisibleSelectedDescendant(c, 0)) {
                    return slot;
                }
                slot++;
            }
            return -1;
        }
        // PDD does not always mark the tab root selected: the selection can
        // live on an inner view (icon or label) instead, while the root stays
        // unselected. Reading only the roots then reports "nothing selected"
        // for the whole session — which is how the droplet's accent fell
        // through to the WeChat-green fallback and every tab under it came
        // out green. A selected descendant counts as a selected tab.
        slot = 0;
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View c = tabRow.getChildAt(i);
            if (c.getVisibility() == View.GONE) {
                continue;
            }
            if (hasSelectedDescendant(c, 0)) {
                return slot;
            }
            slot++;
        }
        return -1;
    }

    /** Whether any descendant of {@code v} carries the selected state. */
    private static boolean hasSelectedDescendant(View v, int depth) {
        if (depth > 4 || !(v instanceof ViewGroup)) {
            return false;
        }
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.isSelected() || hasSelectedDescendant(c, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    /** Selected descendant, ignoring GONE/INVISIBLE copies. */
    private static boolean hasVisibleSelectedDescendant(View v,
                                                        int depth) {
        if (depth > 4 || !(v instanceof ViewGroup)) {
            return false;
        }
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) {
                continue;
            }
            if (c.isSelected()
                    || hasVisibleSelectedDescendant(c, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    /** PDD: the label (child 0) is the only selection carrier. */
    private static boolean pddLabelSelected(View tab) {
        if (tab instanceof ViewGroup
                && ((ViewGroup) tab).getChildCount() > 0) {
            return ((ViewGroup) tab).getChildAt(0).isSelected();
        }
        return tab != null && tab.isSelected();
    }

    /** A tab counts as selected if it or any of its inner views is selected. */
    static boolean isTabSelected(View tab) {
        if (tab == null) {
            return false;
        }
        HostApp app = LiquidGlassModule.app();
        if (app == HostApp.PDD) {
            return pddLabelSelected(tab);
        }
        if (app != null && app.isNewProbeApp()) {
            return tab.isSelected()
                    || hasVisibleSelectedDescendant(tab, 0);
        }
        return tab.isSelected() || hasSelectedDescendant(tab, 0);
    }

    /**
     * The selected tab, asked of the bar directly and observed if it will not say.
     *
     * <p>The getter is not something every bar has. WeChat's does. Of QQ's two,
     * only {@code QQTabLayout} answers, and by an accident worth writing down:
     * it inherits {@code getCurrentTab()} from the copy of the material
     * {@code TabLayout} QQ ships, which has been patched to carry that method —
     * the stock class has no such thing. {@code QQTabWidget}, the bar almost
     * everyone actually runs, declares nothing of the sort and inherits
     * {@code android.widget.TabWidget}, which has no getter either, so the
     * lookup always throws there.
     *
     * <p>Hence the fallback rather than a second method name: the selection is
     * already on the views themselves, put there by {@code TabWidget}'s own
     * {@code setCurrentTab}, and {@link #selectedIndex} reads it off them. It is
     * the same signal the per-frame watcher runs on, so a bar that answers
     * neither way was never going to work.
     */
    static int currentIndex(View tabView) {
        HostApp app = LiquidGlassModule.app();
        if (app == null) {
            return -1;
        }
        ViewGroup row = tabView instanceof ViewGroup
                ? findTabRow((ViewGroup) tabView) : null;
        int selected = selectedIndex(row);
        if (selected >= 0) {
            return selected;
        }
        try {
            Method m = tabView.getClass().getMethod(app.currentIndexMethod);
            Object v = m.invoke(tabView);
            if (v instanceof Integer) {
                int slot = slotForIndex(row, (Integer) v);
                if (slot >= 0) {
                    return slot;
                }
            }
        } catch (Throwable ignored) {
        }
        // 2026-11-05 PDD 8.30.0: getSelectedTab no longer exists on
        // PddTabView (or anywhere in the app) — the reflective call above
        // now throws on the new version. The per-frame selection and the
        // tab-change listener do not use it, so only this initial read is
        // affected. Fall back to the home tab: PDD launches on it, and the
        // per-frame pass corrects the droplet within a frame if the real
        // selection differs.
        if (row != null) {
            for (int i = 0; i < row.getChildCount(); i++) {
                if (row.getChildAt(i).getVisibility() != View.GONE) {
                    return 0;
                }
            }
        }
        return -1;
    }

    /** One hook per process; the instance it applies to is resolved per call. */
    private static volatile boolean sHookedPager;

    /**
     * Slot whose page the backdrop pager is actually showing, or -1 when that
     * cannot be established.
     *
     * <p>Asked reflectively because the two hosts ship different pagers —
     * WeChat's own {@code ViewPager} subclass, QQ's {@code ViewPager2} — and
     * {@code getCurrentItem()} is the one accessor both carry.
     *
     * <p>Only a row in which every child takes part in the layout is trusted. A
     * GONE tab shifts every later page by one, and following the page is not
     * worth putting the droplet on the wrong tab for.
     */
    static int pageSlot(ViewGroup pager, ViewGroup tabRow) {
        if (pager == null || tabRow == null
                || tabCount(tabRow) != tabRow.getChildCount()) {
            return -1;
        }
        int index = currentItem(pager);
        return index >= 0 && tabAt(tabRow, index) != null ? index : -1;
    }

    /** The pager's current page, or -1 when it is not a pager we can ask. */
    static int currentItem(Object pager) {
        if (pager == null) {
            return -1;
        }
        Method getter = pageGetter(pager.getClass());
        if (getter == null) {
            return -1;
        }
        try {
            Object value = getter.invoke(pager);
            if (value instanceof Integer) {
                return (Integer) value;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /** Pager class → its page getter; the callers run on every frame. */
    private static final java.util.HashMap<Class<?>, Method> sPageGetters =
            new java.util.HashMap<>();
    private static final java.util.HashSet<Class<?>> sNotAPager = new java.util.HashSet<>();

    private static Method pageGetter(Class<?> pagerClass) {
        Method cached = sPageGetters.get(pagerClass);
        if (cached != null) {
            return cached;
        }
        if (sNotAPager.contains(pagerClass)) {
            return null;
        }
        Method found = null;
        try {
            found = pagerClass.getMethod("getCurrentItem");
        } catch (Throwable ignored) {
            // A backdrop that is not a pager at all: remembered as an answer of
            // its own, so the lookup happens once rather than per frame.
        }
        if (found == null) {
            sNotAPager.add(pagerClass);
        } else {
            sPageGetters.put(pagerClass, found);
        }
        return found;
    }

    /**
     * Restores the page transition both hosts throw away on a tab tap.
     *
     * <p>Neither app animates the swap itself: the bar handler calls
     * {@code setCurrentItem(index, false)} and the pages hard-cut. Rewriting
     * that one flag to true hands the slide back to the pager, which is the
     * motion the droplet was already animating alongside.
     *
     * <p>A one-page move is the shape the hosts' own page-change handling was
     * written for — a finger can only ever drag across one boundary — so that
     * case is simply handed to the pager. Anything longer has to be earned:
     *
     * <p>WeChat hangs the ActionBar's title visibility and the tab/fragment
     * bookkeeping off {@code onPageScrolled}, keyed on the page and offset the
     * pager reports against the tab index the bar holds. A page the user is
     * merely passing over is reported with a non-zero offset, and the host
     * treats those as motion — but when a frame lands <em>exactly</em> on an
     * intermediate boundary the offset arrives as {@code 0.0f}, which the host
     * reads as "this page has settled": it moves its own selection onto that
     * page, resumes that page's fragment and marks it resumed. Two jumps in a
     * row — the reported 微信↔我 double tap, which crosses two pages each way —
     * then leave the title view at {@code View.GONE} and the top bar comes back
     * blank.
     *
     * <p>So a longer jump is only animated when the intermediate settles can be
     * held back from the app's listeners ({@link #holdIntermediateSettles}),
     * which leaves the app seeing exactly the event sequence a hard cut gives
     * it while the pages still slide. If that filter cannot be installed the
     * jump falls back to the app's own hard cut.
     *
     * <p>Hooked once and left in place: the method belongs to the app's class,
     * not to the instance, so re-hooking on every install would stack
     * redundant chains on the same executable.
     */
    static void tryHookPager(ViewGroup pager) {
        if (sHookedPager || pager == null) return;
        try {
            Class<?> cls = pager.getClass();
            Method setItemBool = null;
            while (cls != null && cls != Object.class) {
                try {
                    setItemBool = cls.getDeclaredMethod("setCurrentItem", int.class, boolean.class);
                    break;
                } catch (NoSuchMethodException ignored) {}
                cls = cls.getSuperclass();
            }
            if (setItemBool != null) {
                final Method setItemSmooth = setItemBool;
                LiquidGlassModule.hookIntercept(setItemSmooth, chain -> {
                    // Binding is per class, so every pager in the app lands
                    // here. On QQ the declaring class is AndroidX's own
                    // ViewPager2, shared with the profile card carousel and
                    // every TabLayoutMediator in the app; on WeChat it is the
                    // WxViewPager base of the home pager. Only the backdrop the
                    // glass is refracting may be rewritten — everywhere else an
                    // instant jump is what the app asked for, and turning it
                    // into a scroll animates UI this module has no business
                    // touching.
                    Object self = chain.getThisObject();
                    if (self != LiquidGlassInstaller.currentPager()) {
                        return chain.proceed();
                    }
                    Object[] args = chain.getArgs().toArray();
                    if (args.length >= 2 && args[1] instanceof Boolean
                            && (Boolean) args[1]) {
                        return chain.proceed(); // already a slide
                    }
                    if (args.length < 1 || !(args[0] instanceof Integer)) {
                        return chain.proceed();
                    }
                    int target = (Integer) args[0];
                    int current = currentItem(self);
                    if (current < 0) {
                        return chain.proceed(); // a pager we cannot ask
                    }
                    int distance = Math.abs(target - current);
                    if (distance == 0) {
                        return chain.proceed(); // the pager's own no-op
                    }
                    // This call is the live intent: whatever an earlier jump was
                    // still holding back ends here.
                    sJumpTarget = -1;
                    if (distance > 1) {
                        // Only if the host can be kept from seeing the pages the
                        // slide passes over; otherwise its own hard cut.
                        if (!(self instanceof ViewGroup)
                                || !holdIntermediateSettles((ViewGroup) self)) {
                            if (!sFilterRefused) {
                                sFilterRefused = true;
                                LiquidGlassModule.log(android.util.Log.WARN,
                                        "no page callbacks to filter on "
                                                + self.getClass().getName()
                                                + "; jumps over more than one page"
                                                + " keep the app's hard cut");
                            }
                            return chain.proceed();
                        }
                        sJumpTarget = target;
                        sJumpDeadlineMs = android.os.SystemClock.uptimeMillis()
                                + JUMP_WINDOW_MS;
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "sliding " + current + " -> " + target
                                        + " with the settled pages held back");
                    }
                    // Re-enters this same hook one level down, where smooth is
                    // now true and the branch above proceeds: that is what
                    // stops it recursing.
                    setItemSmooth.invoke(self, args[0], true);
                    return null; // swallow the original hard-cut call
                });
                sHookedPager = true;
                LiquidGlassModule.log(android.util.Log.INFO,
                        "hooked " + setItemBool.getDeclaringClass().getName()
                                + ".setCurrentItem(int, boolean) for the backdrop's"
                                + " page transition");
            } else {
                LiquidGlassModule.log(android.util.Log.WARN,
                        "no setCurrentItem(int, boolean) on " + pager.getClass()
                                + ", pages will hard-cut between tabs");
            }
        } catch (Throwable t) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "could not hook the backdrop pager: " + t);
        }
    }

    /* ---------------- long jump: hold back the intermediate settles -------- */

    /**
     * Page an in-flight rewritten scroll is heading for, or -1 when none is.
     *
     * <p>Only a jump of more than one page ever sets it. A ±1 move is the shape
     * a drag produces, and the app has always handled that event sequence, so
     * there is nothing to hold back there.
     */
    private static volatile int sJumpTarget = -1;
    /** Uptime millis after which {@link #sJumpTarget} stops being honoured. */
    private static volatile long sJumpDeadlineMs;

    /**
     * How long a rewritten scroll may keep the filter open. The pager caps its
     * own animation at 600ms and the settle that follows is a frame or two
     * behind that; this only has to outlast it, and to be short enough that an
     * interrupted slide cannot leave the filter armed.
     */
    private static final long JUMP_WINDOW_MS = 800L;

    /** Listener classes already carrying the filter. */
    private static final java.util.HashSet<Class<?>> sFilteredListeners =
            new java.util.HashSet<>();
    private static boolean sFilterLogged;
    private static boolean sFilterRefused;

    /**
     * Keeps the app's page-change listeners from being told that a page the
     * slide is merely passing over has settled.
     *
     * <p>Nothing is added to what the app sees; the filter only withholds the
     * {@code positionOffset == 0} callback for pages that are not the
     * destination — the signal the host reads as "this page settled" and acts
     * on by moving its own tab selection and resuming that page. Everything the
     * slide animates on (the non-zero offsets that drive the bar's colour
     * cross-fade) still arrives, and so does the destination's own settle, so
     * the app's bookkeeping runs exactly as it would after a hard cut while the
     * pages still slide.
     *
     * <p>Found by shape rather than by name: the listeners are whatever the
     * pager holds in a list field, or in a field that answers the page callback,
     * so no host class is named here. Anything under {@code android*} /
     * {@code androidx*} is left alone — that is dispatch plumbing shared with
     * the rest of the app, and holding a callback back there would reach UI this
     * module has no business touching.
     *
     * @return whether every listener the pager currently has is filtered, i.e.
     *     whether a long jump can be animated without the app misreading it.
     */
    private static boolean holdIntermediateSettles(ViewGroup pager) {
        java.util.ArrayList<Object> listeners = pageListeners(pager);
        if (listeners.isEmpty()) {
            return false;
        }
        boolean ready = true;
        for (int i = 0; i < listeners.size(); i++) {
            Class<?> cls = listeners.get(i).getClass();
            if (sFilteredListeners.contains(cls)) {
                continue;
            }
            Method scrolled = pageCallback(cls, "onPageScrolled",
                    int.class, float.class, int.class);
            if (scrolled == null) {
                ready = false;
                continue;
            }
            try {
                LiquidGlassModule.hookIntercept(scrolled, chain -> {
                    int target = sJumpTarget;
                    if (target >= 0) {
                        if (android.os.SystemClock.uptimeMillis() > sJumpDeadlineMs) {
                            sJumpTarget = -1;
                        } else {
                            Object[] args = chain.getArgs().toArray();
                            int page = args.length > 0 && args[0] instanceof Integer
                                    ? (Integer) args[0] : Integer.MIN_VALUE;
                            float offset = args.length > 1 && args[1] instanceof Float
                                    ? (Float) args[1] : -1f;
                            if (offset == 0f) {
                                if (page != target) {
                                    LiquidGlassModule.log(android.util.Log.INFO,
                                            "settle of page " + page
                                                    + " held back (sliding to "
                                                    + target + ")");
                                    return null; // passed over, not settled
                                }
                                sJumpTarget = -1; // arrived
                                LiquidGlassModule.log(android.util.Log.INFO,
                                        "settle of page " + page
                                                + " passed through; slide done");
                            }
                        }
                    } else if (chain.getArgs().size() > 1
                            && chain.getArg(1) instanceof Float
                            && (Float) chain.getArg(1) == 0f) {
                        // No jump of ours in flight: whatever the app is doing
                        // with this settle is its own business, but it is the
                        // one event the top bar is rebuilt from, so it is worth
                        // a line when it goes wrong on a device.
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "settle of page " + chain.getArg(0));
                    }
                    return chain.proceed();
                });
                Method stateChanged = pageCallback(cls,
                        "onPageScrollStateChanged", int.class);
                if (stateChanged != null) {
                    LiquidGlassModule.hookIntercept(stateChanged, chain -> {
                        Object[] args = chain.getArgs().toArray();
                        if (args.length > 0 && args[0] instanceof Integer) {
                            int state = (Integer) args[0];
                            LiquidGlassModule.log(android.util.Log.INFO,
                                    "scroll state " + state
                                            + (sJumpTarget >= 0
                                                    ? " (jump to " + sJumpTarget + ")"
                                                    : ""));
                            if (state == 1) {
                                // DRAGGING: a finger took over, so the jump is
                                // over and its destination will never report.
                                sJumpTarget = -1;
                            }
                        }
                        return chain.proceed();
                    });
                }
                sFilteredListeners.add(cls);
                if (!sFilterLogged) {
                    sFilterLogged = true;
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "page callbacks filtered on " + cls.getName()
                                    + "; long tab jumps will slide");
                }
            } catch (Throwable t) {
                LiquidGlassModule.logErr("could not filter page callbacks", t);
                ready = false;
            }
        }
        return ready;
    }

    /** The pager's page-change listeners, found by shape and never by name. */
    private static java.util.ArrayList<Object> pageListeners(ViewGroup pager) {
        java.util.ArrayList<Object> found = new java.util.ArrayList<>(2);
        for (Class<?> k = pager.getClass(); k != null && k != Object.class;
                k = k.getSuperclass()) {
            java.lang.reflect.Field[] fields;
            try {
                fields = k.getDeclaredFields();
            } catch (Throwable t) {
                continue;
            }
            for (java.lang.reflect.Field f : fields) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object value;
                try {
                    f.setAccessible(true);
                    value = f.get(pager);
                } catch (Throwable t) {
                    continue;
                }
                if (value instanceof java.util.List) {
                    try {
                        for (Object item : (java.util.List<?>) value) {
                            if (isPageListener(item)) {
                                found.add(item);
                            }
                        }
                    } catch (Throwable ignored) {
                        // A list the app mutates under us is not the one holding
                        // the listeners; another field will answer.
                    }
                } else if (isPageListener(value)) {
                    found.add(value);
                }
            }
        }
        return found;
    }

    private static boolean isPageListener(Object o) {
        return o != null
                && !o.getClass().getName().startsWith("android")
                && pageCallback(o.getClass(), "onPageScrolled",
                        int.class, float.class, int.class) != null;
    }

    /** The callback as declared on {@code cls} or on an app base of it. */
    private static Method pageCallback(Class<?> cls, String name, Class<?>... params) {
        for (Class<?> k = cls; k != null && k != Object.class; k = k.getSuperclass()) {
            if (k.getName().startsWith("android")) {
                return null;
            }
            try {
                return k.getDeclaredMethod(name, params);
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** Bounded DFS for an android.widget.TabWidget under {@code v}. */
    private static ViewGroup findDescendantTabWidget(View v, int depth) {
        if (v == null || depth > 4) {
            return null;
        }
        if (v instanceof android.widget.TabWidget) {
            return (ViewGroup) v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                ViewGroup found = findDescendantTabWidget(g.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /* ----- Hide configured tabs: Taobao 视频/购物车, PDD 视频/领券 ----- */

    /** Keywords already reported as not-found this process (log once). */
    private static final java.util.Set<String> sHideMissLogged =
            new java.util.HashSet<>();

    /**
     * Hideable-entry keyword for this tab under the current host, or
     * null. Taobao matches content description / label exactly
     * （视频/购物车）; Pinduoduo matches by containment （视频/领券 in
     * e.g. 多多视频/领券中心）, since its labels carry prefixes.
     */
    static String hideableTabLabel(View tab) {
        if (tab == null) {
            return null;
        }
        HostApp app = LiquidGlassModule.app();
        if (app == HostApp.TAOBAO) {
            CharSequence cd = tab.getContentDescription();
            if (cd != null && ("视频".contentEquals(cd)
                    || "购物车".contentEquals(cd))) {
                return cd.toString();
            }
            if (hasLabelText(tab, "视频", 0, false)) {
                return "视频";
            }
            if (hasLabelText(tab, "购物车", 0, false)) {
                return "购物车";
            }
            return null;
        }
        if (app == HostApp.PDD) {
            if (tabTextContains(tab, "视频")) {
                return "视频";
            }
            if (tabTextContains(tab, "领券")) {
                return "领券";
            }
            return null;
        }
        if (app == HostApp.MEITUAN) {
            // v0.0.32: a cell WE hid is GONE and carries no visible
            // text, so visible-only matching made unchecking the
            // hide switch un-restorable (label stayed null). Mirror
            // the anchor: visible cells match visible text (inner
            // GONE duplicates must not claim a label), GONE cells
            // match any-visibility text.
            boolean gone = tab.getVisibility() == View.GONE;
            if (gone ? hasLabelText(tab, "小团", 0, false)
                    : hasVisibleLabelText(tab, "小团", 0)) {
                return "小团";
            }
            if (gone ? hasLabelText(tab, "购物车", 0, false)
                    : hasVisibleLabelText(tab, "购物车", 0)) {
                return "购物车";
            }
            return null;
        }
        if (app == HostApp.NETEASE) {
            if (tabLabelExactOrPrefix(tab, "搜索")) {
                return "搜索";
            }
            if (tabLabelExactOrPrefix(tab, "笔记")) {
                return "笔记";
            }
            return null;
        }
        if (app == HostApp.CAINIAO) {
            if (tabLabelExactOrPrefix(tab, "寄件券")) {
                return "寄件券";
            }
            if (tabLabelExactOrPrefix(tab, "发现")) {
                return "发现";
            }
            return null;
        }
        return null;
    }

    /** Exact or short-prefix visible text/description match. */
    private static boolean tabLabelExactOrPrefix(View tab, String label) {
        java.util.List<String> texts = new java.util.ArrayList<>();
        collectVisibleTexts(tab, texts, 0);
        for (String t : texts) {
            if (label.equals(t) || (t.startsWith(label)
                    && t.length() <= label.length() + 3)) {
                return true;
            }
        }
        // A natively hidden cell (NetEase may hide 搜索/笔记
        // itself) carries no visible text; read its subtree
        // ignoring visibility so it counts as present-but-hidden
        // instead of a miss.
        if (tab.getVisibility() == View.GONE) {
            java.util.List<String> any = new java.util.ArrayList<>();
            collectTextsAnyVisibility(tab, any, 0);
            for (String t : any) {
                if (label.equals(t) || (t.startsWith(label)
                        && t.length() <= label.length() + 3)) {
                    return true;
                }
            }
        }
        CharSequence cd = tab.getContentDescription();
        return cd != null && label.contentEquals(cd);
    }

    private static void collectTextsAnyVisibility(
            View v, java.util.List<String> out, int depth) {
        if (v == null || depth > 6 || out.size() >= 24) {
            return;
        }
        CharSequence cd = v.getContentDescription();
        if (cd != null && cd.length() > 0 && cd.length() <= 12) {
            out.add(cd.toString());
        }
        if (v instanceof android.widget.TextView) {
            CharSequence t = ((android.widget.TextView) v).getText();
            if (t != null && t.length() > 0 && t.length() <= 12) {
                out.add(t.toString());
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectTextsAnyVisibility(g.getChildAt(i), out,
                        depth + 1);
            }
        }
    }

    /** Whether the settings say this tab's entry should be hidden. */
    static boolean isHiddenTab(View tab) {
        return isHiddenLabel(hideableTabLabel(tab));
    }

    /** Whether the settings say this hideable label should be hidden. */
    static boolean isHiddenLabel(String label) {
        HostApp app = LiquidGlassModule.app();
        if (app == HostApp.TAOBAO) {
            if ("视频".equals(label)) {
                return GlassConfig.hideVideoTab;
            }
            if ("购物车".equals(label)) {
                return GlassConfig.hideCartTab;
            }
        } else if (app == HostApp.PDD) {
            if ("视频".equals(label)) {
                return GlassConfig.hidePddVideoTab;
            }
            if ("领券".equals(label)) {
                return GlassConfig.hidePddCouponTab;
            }
        } else if (app == HostApp.MEITUAN) {
            if ("小团".equals(label)) {
                return GlassConfig.hideMeituanXiaotuanTab;
            }
            if ("购物车".equals(label)) {
                return GlassConfig.hideMeituanCartTab;
            }
        } else if (app == HostApp.NETEASE) {
            if ("搜索".equals(label)) {
                return GlassConfig.hideNeteaseSearchTab;
            }
            if ("笔记".equals(label)) {
                return GlassConfig.hideNeteaseNotesTab;
            }
        } else if (app == HostApp.CAINIAO) {
            if ("发现".equals(label)) {
                return GlassConfig.hideCainiaoDiscoverTab;
            }
            if ("寄件券".equals(label)) {
                return GlassConfig.hideCainiaoCouponTab;
            }
        }
        return false;
    }

    /** Keywords the current config wants hidden (for miss logging). */
    private static String[] wantedHiddenLabels() {
        HostApp app = LiquidGlassModule.app();
        if (app == HostApp.TAOBAO) {
            return new String[]{
                    GlassConfig.hideVideoTab ? "视频" : null,
                    GlassConfig.hideCartTab ? "购物车" : null};
        }
        if (app == HostApp.PDD) {
            return new String[]{
                    GlassConfig.hidePddVideoTab ? "视频" : null,
                    GlassConfig.hidePddCouponTab ? "领券" : null};
        }
        if (app == HostApp.MEITUAN) {
            return new String[]{
                    GlassConfig.hideMeituanXiaotuanTab ? "小团" : null,
                    GlassConfig.hideMeituanCartTab ? "购物车" : null};
        }
        if (app == HostApp.NETEASE) {
            return new String[]{
                    GlassConfig.hideNeteaseSearchTab ? "搜索" : null,
                    GlassConfig.hideNeteaseNotesTab ? "笔记" : null};
        }
        if (app == HostApp.CAINIAO) {
            return new String[]{
                    GlassConfig.hideCainiaoDiscoverTab ? "发现" : null,
                    GlassConfig.hideCainiaoCouponTab ? "寄件券" : null};
        }
        return new String[0];
    }

    private static boolean tabTextContains(View tab, String keyword) {
        CharSequence cd = tab.getContentDescription();
        if (cd != null && cd.toString().contains(keyword)) {
            return true;
        }
        return hasLabelText(tab, keyword, 0, true);
    }

    private static boolean hasLabelText(View v, String text, int depth,
                                        boolean contains) {
        // v0.0.15: depth 3 was too shallow — PDD tab labels
        // （多多视频/点我领券） sit deeper inside the tab column and
        // the hide switches matched nothing. Search to depth 10
        // and check descendant contentDescriptions too.
        if (v == null || depth > 10) {
            return false;
        }
        CharSequence cd = v.getContentDescription();
        if (cd != null && (contains
                ? cd.toString().contains(text) : text.contentEquals(cd))) {
            return true;
        }
        if (v instanceof android.widget.TextView) {
            CharSequence t = ((android.widget.TextView) v).getText();
            return t != null && (contains
                    ? t.toString().contains(text) : text.contentEquals(t));
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hasLabelText(g.getChildAt(i), text, depth + 1, contains)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Hides the configured entries (GONE): Taobao 视频/购物车 (leaving
     * 首页/消息/我的淘宝）, Pinduoduo 视频/领券 when opted in. All
     * geometry in the bridge/installer/drag controller already skips
     * GONE tabs, so pill, droplet and drag follow the visible tabs.
     * If a hidden tab is currently selected, the home tab is clicked
     * first so the app leaves that page instead of stranding the
     * droplet on a hidden slot. Unchecking a hide switch restores the
     * tab. Idempotent; safe on every structure refresh / watcher tick.
     * A wanted keyword matching no tab is logged once per process
     * (framework log + diagnostic page), never a crash.
     *
     * @return true if the row topology changed
     */
    /** Cells the v0.0.25 hosts hid themselves, label per cell. */
    private static final java.util.Map<View, String> sHiddenByUs =
            new java.util.WeakHashMap<>();

    /** Restores only cells we hid (never natively-hidden ones). */
    static void restoreHiddenByUs(ViewGroup tabRow) {
        if (tabRow == null) {
            return;
        }
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View tab = tabRow.getChildAt(i);
            if (sHiddenByUs.remove(tab) != null
                    && tab.getVisibility() == View.GONE) {
                tab.setVisibility(View.VISIBLE);
            }
        }
    }

    static boolean hideConfiguredTabs(ViewGroup tabRow) {
        HostApp app = LiquidGlassModule.app();
        if (tabRow == null || app == null
                || (app != HostApp.TAOBAO && app != HostApp.PDD
                        && !app.isNewProbeApp())) {
            return false;
        }
        boolean changed = false;
        try {
            // v0.0.16 PDD fallback: keyword search (even at depth 10)
            // still matched nothing on the user's 8.35.0 — the tab
            // labels are evidently not plain TextView text /
            // contentDescription reachable from the tab column (the
            // hide-tab dump never produced a hit). The bar's order is
            // verified from the user's screenshots （首页/多多视频/
            // 点我领券/聊天/个人中心）, so when the row has exactly
            // five tabs and the three keepers match by keyword, the
            // two middle slots are the hideable entries by position.
            // The keeper check keeps this from ever hiding a wrong
            // tab if PDD reorders the bar.
            java.util.Map<Integer, String> pddByIndex =
                    new java.util.HashMap<>();
            boolean pddKeepersMatch = app == HostApp.PDD
                    && tabRow.getChildCount() == 5
                    && tabTextContains(tabRow.getChildAt(0), "首页")
                    && tabTextContains(tabRow.getChildAt(3), "聊天")
                    && tabTextContains(tabRow.getChildAt(4), "个人中心");
            boolean pddNoKeywordAtAll = false;
            if (app == HostApp.PDD && tabRow.getChildCount() == 5
                    && !pddKeepersMatch) {
                pddNoKeywordAtAll = true;
                for (int i = 0; i < 5; i++) {
                    if (hideableTabLabel(tabRow.getChildAt(i)) != null) {
                        pddNoKeywordAtAll = false;
                        break;
                    }
                }
            }
            if (pddKeepersMatch || pddNoKeywordAtAll) {
                pddByIndex.put(1, "视频");
                pddByIndex.put(2, "领券");
            }
            java.util.Set<String> found = new java.util.HashSet<>();
            for (int i = 0; i < tabRow.getChildCount(); i++) {
                View tab = tabRow.getChildAt(i);
                String label = hideableTabLabel(tab);
                if (label == null) {
                    label = pddByIndex.get(i);
                }
                if (label != null) {
                    found.add(label);
                }
                // Settings may re-show a tab hidden by an earlier config:
                // restore it so unchecking 隐藏 in the UI takes effect.
                // v0.0.25 hosts restore only cells we hid: NetEase
                // may hide 搜索/笔记 itself, and that native state
                // is not ours to undo.
                if (label != null && !isHiddenLabel(label)
                        && tab.getVisibility() == View.GONE
                        && (!app.isNewProbeApp()
                                || sHiddenByUs.containsKey(tab))) {
                    sHiddenByUs.remove(tab);
                    tab.setVisibility(View.VISIBLE);
                    changed = true;
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "restored " + app.keyPrefix + " tab " + label
                                    + " at raw index " + i
                                    + "; visible tabs now " + tabCount(tabRow));
                    continue;
                }
                if (!isHiddenLabel(label)
                        || tab.getVisibility() == View.GONE) {
                    continue;
                }
                if (isTabSelected(tab)) {
                    // First cell that stays visible is home; for
                    // the frozen hosts that is simply slot 0.
                    View home = null;
                    for (int j = 0; j < tabRow.getChildCount(); j++) {
                        View cand = tabRow.getChildAt(j);
                        if (cand != tab
                                && cand.getVisibility() != View.GONE
                                && !isHiddenLabel(
                                        hideableTabLabel(cand))) {
                            home = cand;
                            break;
                        }
                    }
                    boolean clicked = false;
                    try {
                        clicked = home != null && home != tab
                                && clickTab(home);
                    } catch (Throwable ignored) {
                    }
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "hidden tab was selected; clicked home first="
                                    + clicked);
                }
                tab.setVisibility(View.GONE);
                if (app.isNewProbeApp()) {
                    sHiddenByUs.put(tab, label);
                }
                changed = true;
                LiquidGlassModule.log(android.util.Log.INFO,
                        "hid " + app.keyPrefix + " tab " + label
                                + " at raw index " + i
                                + "; visible tabs now " + tabCount(tabRow));
                DiagLog.report("INFO", "hide-tab " + app.keyPrefix
                        + " " + label + ": hidden at index " + i);
            }
            for (String wanted : wantedHiddenLabels()) {
                if (wanted == null) {
                    continue;
                }
                String key = app.keyPrefix + ":" + wanted;
                if (found.contains(wanted)) {
                    sHideMissLogged.remove(key);
                } else if (sHideMissLogged.add(key)) {
                    // v0.0.25: a missing entry is not an error —
                    // NetEase may hide 搜索/笔记 natively (cell
                    // absent), and the pill adapts to the cells
                    // that exist. INFO + dump, never WARN.
                    boolean soft = app.isNewProbeApp();
                    LiquidGlassModule.log(soft
                                    ? android.util.Log.INFO
                                    : android.util.Log.WARN,
                            "hide-tab keyword not found in " + app.pkg
                                    + " bar: " + wanted
                                    + (soft ? " (native-hidden/absent?)"
                                            : ""));
                    DiagLog.report(soft ? "INFO" : "WARN",
                            "hide-tab keyword not found: " + wanted
                                    + (soft
                                            ? " (native-hidden/absent,"
                                                    + " pill adapts)"
                                            : " (labels may differ"
                                                    + " in this version)"));
                    // v0.0.15: dump every tab's texts/descriptions so
                    // the returned log shows what the bar actually
                    // carries instead of another guessed keyword.
                    StringBuilder dump = new StringBuilder(
                            "hide-tab dump " + app.keyPrefix + " tabs=");
                    for (int i = 0; i < tabRow.getChildCount()
                            && dump.length() < 520; i++) {
                        View tab = tabRow.getChildAt(i);
                        dump.append('[').append(i).append(' ')
                                .append(tab.getClass().getSimpleName())
                                .append(' ').append(tab.getWidth())
                                .append('x').append(tab.getHeight())
                                .append(" vis=").append(tab.getVisibility())
                                .append(" cd=").append(
                                        tab.getContentDescription())
                                .append(" texts=");
                        collectTexts(tab, dump, new int[]{24}, 0);
                        dump.append(']');
                    }
                    DiagLog.report("INFO", dump.toString());
                }
            }
        } catch (Throwable t) {
            LiquidGlassModule.logErr("hideConfiguredTabs failed", t);
        }
        return changed;
    }


    /* ----- WeChat 我-page entry rows: 表情/小店与卡包/作品/朋友圈 ----- */

    /** Rows hidden by us, label per row, for restore on uncheck. */
    private static final java.util.Map<View, String> sWeChatHiddenRows =
            new java.util.WeakHashMap<>();
    /** Last diagnostic state per label, to report changes once. */
    private static final java.util.Map<String, String> sWeChatDiagState =
            new java.util.HashMap<>();
    /** Outcome signature last structure-dumped, to dump once each. */
    private static String sWeChatDumpSig = "";

    private static boolean weChatRowWanted(String label) {
        if ("表情".equals(label)) {
            return GlassConfig.hideWeChatEmojiRow;
        }
        if ("小店与卡包".equals(label)) {
            return GlassConfig.hideWeChatShopCardRow;
        }
        if ("作品".equals(label)) {
            return GlassConfig.hideWeChatWorksRow;
        }
        if ("朋友圈".equals(label)) {
            return GlassConfig.hideWeChatMomentsRow;
        }
        return false;
    }

    /**
     * Maintains the optional hiding of four WeChat 我-page entry rows
     * （表情/小店与卡包/作品/朋友圈， each default off, v0.0.8;
     * matching relaxed in v0.0.13 after the strict v0.0.8 filters —
     * exact text, ≥85% width, 36–110dp, anchor within 3 ancestors —
     * hid nothing on the user's WeChat 8.0.80).
     *
     * <p>Scope and boundary unchanged: only the LauncherUI decor is
     * scanned. A candidate label (text or contentDescription
     * containing the label, near-exact length) must sit in a
     * row-shaped container (≥70% decor width, 32–140dp tall, using
     * measured size when the off-screen 我 page is not laid out yet)
     * whose surrounding group (up to 6 ancestors, none taller than
     * 75% of the decor, so the whole ViewPager never qualifies)
     * contains at least one 我-page anchor （服务/收藏/设置）. That
     * keeps the 发现 page's 朋友圈 entry (its group carries
     * 视频号/看一看， no anchor) and chat-list text untouched.
     * 服务/收藏/设置 themselves are never hidden; wallet/payment
     * pages are other activities, never scanned. Unchecking
     * restores rows we hid. Every wanted label's outcome
     * (hidden / no candidate / no row container / no anchor) is
     * reported to the diagnostic log once per state change.
     */
    static void maintainWeChatMeRows(View root) {
        if (root == null || LiquidGlassModule.app() != HostApp.WECHAT) {
            return;
        }
        try {
            java.util.Iterator<java.util.Map.Entry<View, String>> it =
                    sWeChatHiddenRows.entrySet().iterator();
            while (it.hasNext()) {
                java.util.Map.Entry<View, String> e = it.next();
                if (!weChatRowWanted(e.getValue())) {
                    if (e.getKey().getVisibility() == View.GONE) {
                        e.getKey().setVisibility(View.VISIBLE);
                    }
                    it.remove();
                    sWeChatDiagState.remove(e.getValue());
                }
            }
            String[] labels = {"表情", "小店与卡包", "作品", "朋友圈"};
            boolean anyWanted = false;
            for (String label : labels) {
                anyWanted |= weChatRowWanted(label);
            }
            if (!anyWanted) {
                return;
            }
            java.util.List<View> texts = new java.util.ArrayList<>();
            java.util.List<String> textLabels = new java.util.ArrayList<>();
            collectLabelTexts(root, labels, texts, textLabels,
                    new int[]{60000}, 0);
            java.util.Map<String, String> outcome =
                    new java.util.HashMap<>();
            for (int i = 0; i < texts.size(); i++) {
                String label = textLabels.get(i);
                if (!weChatRowWanted(label)
                        || "hidden".equals(outcome.get(label))) {
                    continue;
                }
                // v0.0.15 direct path: v0.0.13's relaxed matching
                // still hid nothing on the user's WeChat, so stop
                // guessing row-shape/anchor filters. From the label
                // TextView climb to its clickable ancestor row (the
                // thing WeChat itself treats as the entry) and hide
                // that; fall back to the row-shaped container. No
                // anchor requirement — the only context guard left
                // is for 朋友圈， which also exists on the 发现 page:
                // skip candidates whose surrounding group carries
                // 发现-page entries （视频号/看一看） and no 我-page
                // anchor （服务/收藏/设置）.
                View row = clickableRowContainer(texts.get(i), root);
                if (row == null) {
                    row = meRowContainer(texts.get(i), root);
                }
                if (row == null) {
                    outcome.put(label, "no-row-container");
                    continue;
                }
                if ("朋友圈".equals(label)
                        && isDiscoveryContext(row, root)
                        && !hasMePageAnchor(row, root)) {
                    if (!outcome.containsKey(label)) {
                        outcome.put(label, "discovery-page-skip");
                    }
                    continue;
                }
                outcome.put(label, "hidden");
                if (row.getVisibility() != View.GONE) {
                    row.setVisibility(View.GONE);
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "hid wechat me-page row " + label);
                }
                sWeChatHiddenRows.put(row, label);
                // v0.0.16: hiding the row alone left its wrapper /
                // group spacing behind as a blank slot (user
                // screenshot: two empty gaps where 作品/小店与卡包
                // were). Collapse every ancestor that no longer
                // holds visible content so the rows below move up,
                // whatever combination is hidden. Collapsed
                // ancestors are recorded under the same label, so
                // unchecking restores the whole chain.
                collapseEmptyAncestors(row, root, label);
            }
            // v0.0.15: if anything wanted is still not hidden, dump
            // the candidate structure once per outcome signature so
            // the returned diagnostic log pinpoints the real layout
            // instead of another round of guessed filters.
            StringBuilder sig = new StringBuilder();
            boolean anyUnhidden = false;
            for (String label : labels) {
                if (weChatRowWanted(label)) {
                    String st = outcome.containsKey(label)
                            ? outcome.get(label) : "no-candidate-text";
                    sig.append(label).append('=').append(st).append(';');
                    anyUnhidden |= !"hidden".equals(st);
                }
            }
            if (anyUnhidden && !sig.toString().equals(sWeChatDumpSig)) {
                sWeChatDumpSig = sig.toString();
                dumpWeChatCandidates(root, labels, texts, textLabels);
            }
            for (String label : labels) {
                if (!weChatRowWanted(label)) {
                    continue;
                }
                String state = outcome.containsKey(label)
                        ? outcome.get(label) : "no-candidate-text";
                if (!state.equals(sWeChatDiagState.get(label))) {
                    sWeChatDiagState.put(label, state);
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "wechat me-row " + label + ": " + state);
                    DiagLog.report("INFO", "wechat me-row " + label
                            + ": " + state
                            + ("hidden".equals(state) ? ""
                                    : " (send this log if the row still shows)"));
                }
            }
        } catch (Throwable t) {
            LiquidGlassModule.logErr("maintainWeChatMeRows failed", t);
        }
    }

    /**
     * Collapses ancestors of a just-hidden 我-page row that no longer
     * contain any visible content (only GONE rows, dividers and
     * spacers), so the remaining rows move up instead of leaving a
     * blank slot. Stops at the first ancestor still holding visible
     * content — that one is a live group （服务/收藏/设置 neighbours
     * keep it alive) — and never touches the decor root or anything
     * taller than 75% of it. Every collapsed view is recorded under
     * the row's label for restore on uncheck.
     */
    private static void collapseEmptyAncestors(View row, View root,
                                               String label) {
        float density = row.getResources().getDisplayMetrics().density;
        int decorH = root.getHeight();
        View cur = row;
        for (int up = 0; up < 8; up++) {
            if (!(cur.getParent() instanceof ViewGroup)) {
                return;
            }
            ViewGroup parent = (ViewGroup) cur.getParent();
            if (parent == root) {
                return;
            }
            int h = Math.max(parent.getHeight(),
                    parent.getMeasuredHeight());
            if (decorH > 0 && h > decorH * 0.75) {
                return;
            }
            if (hasVisibleContent(parent, density, new int[]{4000}, 0)) {
                return;
            }
            if (parent.getVisibility() != View.GONE) {
                parent.setVisibility(View.GONE);
                LiquidGlassModule.log(android.util.Log.INFO,
                        "collapsed empty wechat me-page group for "
                                + label + ": "
                                + parent.getClass().getSimpleName()
                                + " " + parent.getWidth() + "x" + h);
            }
            sWeChatHiddenRows.put(parent, label);
            cur = parent;
        }
    }

    /**
     * Whether a subtree still draws anything real: a visible leaf
     * taller than a divider (2dp) with size. GONE subtrees, hairline
     * dividers and empty spacers do not count.
     */
    private static boolean hasVisibleContent(View v, float density,
                                             int[] budget, int depth) {
        if (v == null || depth > 16 || budget[0]-- <= 0
                || v.getVisibility() != View.VISIBLE) {
            return false;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hasVisibleContent(g.getChildAt(i), density,
                        budget, depth + 1)) {
                    return true;
                }
            }
            return false;
        }
        // v0.0.18: bare android.view.View leaves are spacers/dividers
        // (WeChat group gaps are tall grey spacer views) — counting
        // them as content kept the empty group alive as a blank slot.
        if (v.getClass() == View.class) {
            return false;
        }
        if (v instanceof android.widget.TextView
                && ((android.widget.TextView) v).getText() != null
                && ((android.widget.TextView) v).getText().length() == 0) {
            return false;
        }
        int h = Math.max(v.getHeight(), v.getMeasuredHeight());
        int w = Math.max(v.getWidth(), v.getMeasuredWidth());
        return w > 0 && h > 2 * density;
    }

    /** Near-exact label match: trimmed text/description containing
     *  the label with at most a few extra characters. */
    private static boolean labelMatches(CharSequence t, String label) {
        if (t == null) {
            return false;
        }
        String s = t.toString().trim();
        return s.contains(label) && s.length() <= label.length() + 6;
    }

    private static void collectLabelTexts(View v, String[] labels,
                                          java.util.List<View> out,
                                          java.util.List<String> outLabels,
                                          int[] budget, int depth) {
        if (v == null || depth > 32 || budget[0]-- <= 0) {
            return;
        }
        for (String label : labels) {
            boolean hit = labelMatches(v.getContentDescription(), label);
            if (!hit && v instanceof android.widget.TextView) {
                hit = labelMatches(
                        ((android.widget.TextView) v).getText(), label);
            }
            if (hit) {
                out.add(v);
                outLabels.add(label);
                break;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectLabelTexts(g.getChildAt(i), labels, out,
                        outLabels, budget, depth + 1);
            }
        }
    }

    /** Appends up to budget text/description values in a subtree. */
    private static void collectTexts(View v, StringBuilder out,
                                     int[] budget, int depth) {
        if (v == null || depth > 10 || budget[0] <= 0) {
            return;
        }
        CharSequence cd = v.getContentDescription();
        if (cd != null && cd.length() > 0 && budget[0]-- > 0) {
            out.append('<').append(cd).append('>');
        }
        if (v instanceof android.widget.TextView) {
            CharSequence t = ((android.widget.TextView) v).getText();
            if (t != null && t.length() > 0 && budget[0]-- > 0) {
                out.append('{').append(t).append('}');
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectTexts(g.getChildAt(i), out, budget, depth + 1);
            }
        }
    }

    /**
     * v0.0.15 direct row: climb from the label to the first clickable
     * ancestor that is row-sized (≥50% decor wide, 32–140dp tall,
     * not in the bottom tab strip). That clickable ancestor is the
     * entry row as WeChat itself defines it, so no anchor/shape
     * guessing is needed. Null when no clickable ancestor qualifies.
     */
    private static View clickableRowContainer(View labelView, View root) {
        float density = labelView.getResources().getDisplayMetrics().density;
        int decorW = root.getWidth();
        int decorH = root.getHeight();
        if (decorW <= 0) {
            return null;
        }
        View cur = labelView;
        for (int up = 0; up < 10; up++) {
            if (!(cur.getParent() instanceof View)) {
                break;
            }
            cur = (View) cur.getParent();
            if (cur == root) {
                break;
            }
            int w = Math.max(cur.getWidth(), cur.getMeasuredWidth());
            int h = Math.max(cur.getHeight(), cur.getMeasuredHeight());
            if (cur.isClickable()
                    && w >= decorW * 0.50
                    && h >= 32 * density && h <= 140 * density) {
                int[] loc = new int[2];
                cur.getLocationInWindow(loc);
                if (decorH > 0 && loc[1] > decorH * 0.85
                        && cur.getHeight() > 0) {
                    return null; // bottom tab strip
                }
                return cur;
            }
        }
        return null;
    }

    /**
     * Whether the candidate sits in a 发现-page group: an ancestor
     * group (≤90% decor tall) containing 视频号/看一看 entries.
     * Combined with the 我-page anchor check, this keeps the 发现
     * page's 朋友圈 entry visible while hiding the 我-page one.
     */
    private static boolean isDiscoveryContext(View row, View root) {
        int decorH = root.getHeight();
        View cur = row;
        for (int up = 0; up < 8; up++) {
            if (!(cur.getParent() instanceof View)) {
                break;
            }
            cur = (View) cur.getParent();
            int h = Math.max(cur.getHeight(), cur.getMeasuredHeight());
            if (decorH > 0 && h > decorH * 0.90) {
                break;
            }
            if (subtreeHasExactText(cur,
                    new String[]{"视频号", "看一看"},
                    new int[]{8000}, 0)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Structure dump for the diagnostic log when a wanted 我-page
     * row is still not hidden: candidate label views (near-exact
     * matches plus any text merely containing the label), their
     * class/size, clickable-ancestor chain summary, and which
     * anchor/discovery texts exist in the decor. Limited lines,
     * each under the provider's 600-char cap.
     */
    private static void dumpWeChatCandidates(
            View root, String[] labels,
            java.util.List<View> texts,
            java.util.List<String> textLabels) {
        try {
            StringBuilder head = new StringBuilder(
                    "wechat me-dump root=" + root.getWidth() + "x"
                            + root.getHeight() + " candidates="
                            + texts.size() + " anchors=");
            for (String anchor : new String[]{
                    "服务", "收藏", "设置", "视频号", "看一看"}) {
                head.append(anchor).append('=')
                        .append(subtreeHasExactText(root,
                                new String[]{anchor},
                                new int[]{20000}, 0) ? 1 : 0)
                        .append(' ');
            }
            DiagLog.report("INFO", head.toString());
            int lines = 0;
            for (int i = 0; i < texts.size() && lines < 12; i++, lines++) {
                View v = texts.get(i);
                StringBuilder sb = new StringBuilder("wechat me-dump ")
                        .append(textLabels.get(i)).append(' ')
                        .append(v.getClass().getSimpleName())
                        .append(' ').append(v.getWidth()).append('x')
                        .append(v.getHeight())
                        .append(" vis=").append(v.getVisibility())
                        .append(" text=");
                if (v instanceof android.widget.TextView) {
                    sb.append(((android.widget.TextView) v).getText());
                }
                sb.append(" cd=").append(v.getContentDescription())
                        .append(" chain=");
                View cur = v;
                for (int up = 0; up < 8
                        && cur.getParent() instanceof View; up++) {
                    cur = (View) cur.getParent();
                    sb.append(cur.getClass().getSimpleName())
                            .append(':').append(cur.getWidth())
                            .append('x').append(cur.getHeight())
                            .append(cur.isClickable() ? ":clk" : "")
                            .append('>');
                    if (sb.length() > 520) {
                        break;
                    }
                }
                DiagLog.report("INFO", sb.toString());
            }
            if (texts.isEmpty()) {
                // No near-exact candidate at all: sample any text
                // merely containing a label substring.
                StringBuilder sb = new StringBuilder(
                        "wechat me-dump substring texts=");
                collectSubstringTexts(root, labels, sb, new int[]{16}, 0);
                DiagLog.report("INFO", sb.toString());
            }
        } catch (Throwable t) {
            LiquidGlassModule.logErr("dumpWeChatCandidates failed", t);
        }
    }

    private static void collectSubstringTexts(
            View v, String[] labels, StringBuilder out,
            int[] budget, int depth) {
        if (v == null || depth > 24 || budget[0] <= 0
                || out.length() > 520) {
            return;
        }
        if (v instanceof android.widget.TextView) {
            CharSequence t = ((android.widget.TextView) v).getText();
            if (t != null) {
                for (String label : labels) {
                    if (t.toString().contains(label)) {
                        out.append('{').append(t).append('}');
                        budget[0]--;
                        break;
                    }
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectSubstringTexts(g.getChildAt(i), labels, out,
                        budget, depth + 1);
            }
        }
    }

    /**
     * Climbs from the label to the row container: the highest
     * ancestor still row-shaped (≥70% decor width, 32–140dp tall,
     * measured size accepted for not-yet-laid-out pages, not in
     * the bottom tab strip). Null when none qualifies.
     */
    private static View meRowContainer(View labelView, View root) {
        float density = labelView.getResources().getDisplayMetrics().density;
        int decorW = root.getWidth();
        int decorH = root.getHeight();
        if (decorW <= 0) {
            return null;
        }
        View row = null;
        View cur = labelView;
        for (int up = 0; up < 9; up++) {
            if (!(cur.getParent() instanceof View)) {
                break;
            }
            cur = (View) cur.getParent();
            int w = Math.max(cur.getWidth(), cur.getMeasuredWidth());
            int h = Math.max(cur.getHeight(), cur.getMeasuredHeight());
            if (w >= decorW * 0.70
                    && h >= 32 * density && h <= 140 * density) {
                int[] loc = new int[2];
                cur.getLocationInWindow(loc);
                if (decorH > 0 && loc[1] > decorH * 0.85
                        && cur.getHeight() > 0) {
                    return null; // bottom tab strip, never a me-page row
                }
                row = cur;
            } else if (row != null && h > 140 * density) {
                break;
            }
        }
        return row;
    }

    /**
     * Whether the row's surrounding group (up to 6 ancestors, each
     * no taller than 75% of the decor so the ViewPager holding
     * every page never qualifies) contains a 我-page anchor label.
     * The 发现 page's 朋友圈 group has none of 服务/收藏/设置.
     */
    private static boolean hasMePageAnchor(View row, View root) {
        int decorH = root.getHeight();
        View cur = row;
        for (int up = 0; up < 6; up++) {
            if (!(cur.getParent() instanceof View)) {
                break;
            }
            cur = (View) cur.getParent();
            int h = Math.max(cur.getHeight(), cur.getMeasuredHeight());
            if (decorH > 0 && h > decorH * 0.75) {
                break;
            }
            if (subtreeHasExactText(cur,
                    new String[]{"服务", "收藏", "设置"},
                    new int[]{8000}, 0)) {
                return true;
            }
        }
        return false;
    }

    private static boolean subtreeHasExactText(View v, String[] labels,
                                               int[] budget, int depth) {
        if (v == null || depth > 16 || budget[0]-- <= 0) {
            return false;
        }
        if (v instanceof android.widget.TextView) {
            CharSequence t = ((android.widget.TextView) v).getText();
            if (t != null) {
                for (String label : labels) {
                    if (label.contentEquals(t)) {
                        return true;
                    }
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (subtreeHasExactText(g.getChildAt(i), labels, budget,
                        depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }
}
