package io.github.xulanchu.liquidExperiment;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RecordingCanvas;
import android.graphics.Shader;
import android.graphics.PixelFormat;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.MotionEvent;
import android.view.ViewParent;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Alipay's tab bar as a pure overlay.
 *
 * <p>Provenance (v0.0.20): this adapter was written by the user with
 * MiniMax M4 as a fork of lengroo/pdd-LiquidGlass (MIT); it is merged
 * here with its copyright/license attribution retained (see NOTICE).
 * Only the overlay was taken — the fork's tree-dump diagnostics, file
 * log and standalone settings activity were not carried over; the two
 * helpers the overlay actually needs ({@link #isTabItem} and
 * {@link #globalWindowViews}) are inlined below.
 *
 * <p>The reparent strategy (the one PDD, WeChat and QQ get) cannot work here:
 * {@code FragmentTabHost} re-measures and re-lays out its bar on every pass, so
 * every LayoutParams this module wrote was overwritten before the frame was
 * drawn. On 12.12.66.8000 that left a 40px empty pill floating above untouched
 * icons — the module's own view in one place, the app's icons in another.
 *
 * <p>So nothing about the native bar is touched: not its parent, not its
 * position, not its size, not a single LayoutParams. A zero-height overlay is
 * inserted as a sibling immediately <em>before</em> the icon row, and its two
 * children — the glass panel and the selection indicator — are measured and laid
 * out by hand onto the row's <em>measured</em> rectangle. Everything the glass
 * needs comes from the tree at runtime:
 *
 * <ul>
 *   <li>the pill rectangle is the icon row's real screen rect, re-read every
 *       frame, never a formula;</li>
 *   <li>the indicator rectangle is the selected {@code TabWidgetItemView}'s real
 *       rect plus a small padding, animated with springs;</li>
 *   <li>the backdrop is the page container, so the bar's own children are never
 *       recorded into the glass; the capture is shifted up by the pill height so
 *       it samples the page strip directly above the bar;</li>
 *   <li>if the glass ends up more than {@link #MAX_DEVIATION_PX} away from the
 *       native bar, it is hidden rather than drawn in the wrong place, and if no
 *       rectangle can be measured at all a static blurred mask is used instead —
 *       still without changing a single layout parameter of the app's.</li>
 * </ul>
 */
final class AlipayOverlay {

    /** Beyond this the glass is not drawn: a pill in the wrong place is worse than none. */
    private static final int MAX_DEVIATION_PX = 4;

    private static final int MAX_ATTEMPTS = 40;
    private static final long RETRY_DELAY_MS = 250L;
    private static final long LOG_INTERVAL_MS = 1500L;
    /** Frames with no measurable row before the static mask takes over. */
    private static final int DEGENERATE_FRAMES_BEFORE_MASK = 90;
    /** How deep the whole tree is searched for the icon row. */
    private static final int MAX_SCAN_DEPTH = 40;

    private static WeakReference<Host> sHostRef = new WeakReference<>(null);
    private static WeakReference<View> sMaskRef = new WeakReference<>(null);

    private AlipayOverlay() {
    }

    // ---------------------------------------------------------------- install

    static void tryInstall(Activity activity, View decor, int attempt) {
        try {
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            // v0.0.20: every retry re-checks the switches and that the
            // launcher activity is still the foreground one. Turning the
            // master/per-app switch off mid-chain stops the chain (the
            // resume path uninstalls a live overlay); a secondary page
            // (wallet/payment included) is never installed into.
            if (!GlassConfig.masterEnabled || !GlassConfig.enabled) {
                return;
            }
            HostApp app = LiquidGlassModule.app();
            if (app == null
                    || !app.isLauncherActivity(activity.getClass().getName())) {
                return;
            }
            Host live = sHostRef.get();
            if (live != null && live.isAttachedToWindow()
                    && live.getRootView() == decor.getRootView()) {
                live.refresh(); // still ours; re-assert this frame
                return;
            }
            if (live != null) {
                live.tearDown();
                sHostRef = new WeakReference<>(null);
            }
            View row = findIconRow(decor);
            if (row == null) {
                if (attempt < MAX_ATTEMPTS) {
                    decor.postDelayed(
                            () -> tryInstall(activity, decor, attempt + 1),
                            RETRY_DELAY_MS);
                } else {
                    LiquidGlassModule.log(android.util.Log.WARN,
                            "no icon row found after " + MAX_ATTEMPTS
                                    + " attempts, overlay not installed");
                }
                return;
            }
            install(activity, decor, row);
        } catch (Throwable t) {
            LiquidGlassModule.logErr("overlay install failed", t);
        }
    }

    static void install(Activity activity, View decor, View row) {
        ViewGroup parent = row.getParent() instanceof ViewGroup
                ? (ViewGroup) row.getParent() : null;
        if (parent == null) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "icon row has no parent, overlay not installed");
            return;
        }
        ViewGroup pages = findPages(decor, row);
        if (pages == null) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "no page container found, overlay not installed");
            return;
        }
        Host host = new Host(activity, row, parent, pages);
        // Immediately before the row: below the icons, above any background
        // sibling the app paints in the same container.
        int index = Math.max(0, parent.indexOfChild(row));
        parent.addView(host, index, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0));
        sHostRef = new WeakReference<>(host);
        host.attach();
        LiquidGlassModule.log(android.util.Log.INFO,
                "overlay installed (no reparent, no layout params touched): row="
                        + row.getClass().getName() + " parent=" + parent.getClass().getName()
                        + " pages=" + pages.getClass().getName()
                        + " rowSize=" + row.getWidth() + "x" + row.getHeight());
    }

    /** Called from the tab-switch hook; the per-frame refresh does the real work. */
    static void onTabChanged(Activity activity, View decor, View bar, int index) {
        Host host = sHostRef.get();
        if (host != null && host.isAttachedToWindow()) {
            host.refresh();
            return;
        }
        tryInstall(activity, decor, 0);
    }

    // --------------------------------------------------------------- locating

    /**
     * The group that actually holds the visible tab icons, searched across
     * every window the process owns — not just the home activity's decor. If
     * Alipay ever puts the bar in a popup or a second window, this finds it
     * there and the overlay follows.
     *
     * <p>Two shapes are handled: the items being direct children of one group
     * (Alipay's {@code TabWidget}), and each item sitting in a wrapper of its
     * own, where the row is the items' lowest common ancestor instead.
     */
    static View findIconRow(View decor) {
        List<View> items = new ArrayList<>();
        for (View root : globalWindowViews()) {
            collectItems(root, 0, items);
        }
        if (items.size() < 2 && decor != null) {
            items.clear();
            collectItems(decor.getRootView(), 0, items);
        }
        if (items.size() < 2) {
            return null;
        }
        // Preferred: a parent shared by at least two on-screen items.
        View best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < items.size(); i++) {
            ViewParent parent = items.get(i).getParent();
            if (!(parent instanceof ViewGroup)) {
                continue;
            }
            int score = sharedParentScore((ViewGroup) parent, items);
            if (score > bestScore) {
                bestScore = score;
                best = (View) parent;
            }
        }
        if (best != null && bestScore >= 2) {
            return best;
        }
        // Wrapped items: fall back to the lowest common ancestor of the
        // on-screen ones.
        View lca = items.get(0);
        for (int i = 1; i < items.size(); i++) {
            lca = lowestCommonAncestor(lca, items.get(i));
        }
        return lca instanceof ViewGroup ? lca : null;
    }

    private static void collectItems(View v, int depth, List<View> out) {
        if (depth > MAX_SCAN_DEPTH || !(v instanceof ViewGroup)) {
            return;
        }
        if (isTabItem(v) && v.getVisibility() == View.VISIBLE
                && v.getWidth() > 0 && v.getHeight() > 0) {
            out.add(v);
            return;
        }
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            collectItems(g.getChildAt(i), depth + 1, out);
        }
    }

    /** How many collected items this group parents directly, on-screen first. */
    private static int sharedParentScore(ViewGroup parent, List<View> items) {
        int direct = 0;
        int onScreen = 0;
        Rect visible = new Rect();
        for (int i = 0; i < items.size(); i++) {
            View item = items.get(i);
            if (item.getParent() != parent) {
                continue;
            }
            direct++;
            if (item.getGlobalVisibleRect(visible) && !visible.isEmpty()) {
                onScreen++;
            }
        }
        return onScreen > 0 ? direct : 0;
    }

    private static View lowestCommonAncestor(View a, View b) {
        List<View> chain = new ArrayList<>();
        ViewParent p = a.getParent();
        while (p instanceof View) {
            chain.add((View) p);
            p = ((View) p).getParent();
        }
        ViewParent q = b.getParent();
        while (q instanceof View) {
            if (chain.contains(q)) {
                return (View) q;
            }
            q = ((View) q).getParent();
        }
        return a;
    }

    /**
     * The container the glass refracts: the pages, never the bar. Alipay's is
     * {@code @android:id/tabcontent}; if that is missing, the largest sibling
     * under the row's parent is used.
     */
    private static ViewGroup findPages(View decor, View row) {
        if (decor != null) {
            View v = decor.findViewById(android.R.id.tabcontent);
            if (v instanceof ViewGroup && v != row && !isAncestor(v, row)) {
                return (ViewGroup) v;
            }
        }
        ViewGroup parent = row.getParent() instanceof ViewGroup
                ? (ViewGroup) row.getParent() : null;
        ViewGroup best = null;
        View cursor = row;
        while (parent != null) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                View c = parent.getChildAt(i);
                if (c == cursor || !(c instanceof ViewGroup) || isAncestor(c, row)) {
                    continue;
                }
                if (best == null || c.getHeight() * c.getWidth()
                        > best.getHeight() * best.getWidth()) {
                    best = (ViewGroup) c;
                }
            }
            if (best != null) {
                return best;
            }
            cursor = parent;
            parent = parent.getParent() instanceof ViewGroup
                    ? (ViewGroup) parent.getParent() : null;
        }
        return null;
    }

    private static boolean isAncestor(View maybeAncestor, View child) {
        ViewParent p = child.getParent();
        while (p instanceof View) {
            if (p == maybeAncestor) {
                return true;
            }
            p = ((View) p).getParent();
        }
        return false;
    }


    /**
     * v0.0.20: removes the overlay (and the static mask, if it ever
     * installed) when the master/per-app switch goes off. Backgrounds
     * and alphas the transparency pass cleared are restored from the
     * records kept in {@link Host#mCleared}; the native bar's layout
     * was never touched, so nothing else needs handing back.
     */
    static void uninstall() {
        Host live = sHostRef.get();
        if (live != null) {
            live.tearDown();
            sHostRef = new WeakReference<>(null);
        }
        View mask = sMaskRef.get();
        if (mask != null) {
            if (mask.getParent() instanceof ViewGroup) {
                ((ViewGroup) mask.getParent()).removeView(mask);
            }
            sMaskRef = new WeakReference<>(null);
        }
        LiquidGlassModule.log(android.util.Log.INFO,
                "alipay overlay uninstalled (switch off)");
    }

    /** Inlined from the fork's tree-dump helper (diagnostics not carried over). */
    static boolean isTabItem(View v) {
        String n = v.getClass().getName();
        return n.endsWith("TabWidgetItemView") && v instanceof ViewGroup;
    }

    /** Every window root the process owns, or an empty list on API < 29. */
    static List<View> globalWindowViews() {
        List<View> out = new ArrayList<>();
        try {
            Class<?> inspector = Class.forName("android.view.WindowInspector");
            java.lang.reflect.Method m =
                    inspector.getDeclaredMethod("getGlobalWindowViews");
            Object list = m.invoke(null);
            if (list instanceof List) {
                for (Object o : (List<?>) list) {
                    if (o instanceof View) {
                        out.add((View) o);
                    }
                }
            }
        } catch (Throwable t) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "WindowInspector unavailable: " + t);
        }
        return out;
    }

    // ------------------------------------------------------------------- host

    /**
     * The zero-height sibling. It reports no size of its own, so no layout of
     * the app's changes by a single pixel, and places its children by hand.
     */
    private static final class Host extends ViewGroup {

        private final Activity mActivity;
        private final View mRow;
        private final ViewGroup mRowParent;
        private final ViewGroup mPages;
        private final float mDensity;
        private final LiquidGlassPanel mGlass;
        private final Indicator mIndicator;

        private final Spring mSelL;
        private final Spring mSelT;
        private final Spring mSelR;
        private final Spring mSelB;

        private final int[] mRowPos = new int[2];
        private final int[] mSelfPos = new int[2];
        private final int[] mItemPos = new int[2];
        private final int[] mGlassPos = new int[2];
        private final int[] mNativePos = new int[2];
        private final RectF mPill = new RectF();
        private final Path mPillPath = new Path();
        private final Paint mShadow = new Paint(Paint.ANTI_ALIAS_FLAG);

        private long mLastFrameMs;
        private long mLastLogMs;
        private int mLastLoggedSelection = -1;
        private int mLastSelection = -1;
        private int mFrame;
        private int mDegenerateFrames;
        private boolean mHidden;
        private boolean mMaskInstalled;
        private boolean mTornDown;
        private boolean mSelectionSeeded;
        private boolean mNight;
        // v0.0.21 safe drag-select: taps are never intercepted
        // (listener returns false until a horizontal drag passes
        // the threshold), so native clicks/ripples stay intact.
        private boolean mDragging;
        private float mDragDownX;
        private float mDragDownY;
        private float mDragCenterX;
        private final java.util.Map<View, View.OnTouchListener>
                mOrigTouch = new java.util.WeakHashMap<>();

        private final ViewTreeObserver.OnPreDrawListener mPreDraw = this::refresh;
        private final Set<String> mNeutralized = new HashSet<>();
        /** Original bg/fg/alpha of views the transparency pass cleared,
         *  keyed weakly, so uninstall can hand the stock bar back. */
        private final java.util.Map<View, Object[]> mCleared =
                new java.util.WeakHashMap<>();
        /** How many pill heights above the bar the backdrop is sampled from. */
        private int mShiftFactor = 1;
        private boolean mShiftClampLogged;

        Host(Activity activity, View row, ViewGroup rowParent, ViewGroup pages) {
            super(row.getContext());
            mActivity = activity;
            mRow = row;
            mRowParent = rowParent;
            mPages = pages;
            mDensity = getResources().getDisplayMetrics().density;
            boolean night = GlassConfig.isDarkTheme(getContext());
            mNight = night;

            mGlass = new LiquidGlassPanel(getContext(), pages, mDensity, night);
            // The pill sits below the page container, so the capture is taken
            // from the strip directly above it; the gate is off because the
            // home page always hosts a banner WebView. The shift is positive:
            // the panel subtracts it from its own position, so a negative one
            // moved the capture a row height *down* and off the page.
            mGlass.setCaptureShift(0, Math.max(1, row.getHeight()));
            mGlass.setHybridGate(false);
            // Transparent glass. Upstream's 40% surface wash plus the backdrop's
            // solid base colour are what made the pill read as an opaque block;
            // the wash drops to ~5% and the base to a 15% veil, so what is left
            // is the blurred page, the refraction and the rim.
            mGlass.setWashScale(0.12f);
            mGlass.setTransparentBase(true);

            mIndicator = new Indicator(getContext(), night);

            mSelL = new Spring(0.85f, 320f, 0.5f, 0f);
            mSelT = new Spring(0.85f, 320f, 0.5f, 0f);
            mSelR = new Spring(0.85f, 320f, 0.5f, 0f);
            mSelB = new Spring(0.85f, 320f, 0.5f, 0f);

            setWillNotDraw(false);
            setClipChildren(false);
            setClipToPadding(false);
            // The overlay must never eat a tap meant for the native bar.
            setClickable(false);
            mGlass.setClickable(false);
            mIndicator.setClickable(false);
            addView(mGlass, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            addView(mIndicator, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }

        void attach() {
            ViewTreeObserver observer = getViewTreeObserver();
            if (observer.isAlive()) {
                observer.addOnPreDrawListener(mPreDraw);
            }
            neutralizeCoveringBackgrounds();
            attachDragListeners();
        }

        /** Chain-preserving touch listeners on the native tab items. */
        private void attachDragListeners() {
            if (!(mRow instanceof ViewGroup)) {
                return;
            }
            ViewGroup row = (ViewGroup) mRow;
            for (int i = 0; i < row.getChildCount(); i++) {
                View item = row.getChildAt(i);
                if (item.getVisibility() == View.GONE
                        || mOrigTouch.containsKey(item)) {
                    continue;
                }
                View.OnTouchListener orig = readTouchListener(item);
                mOrigTouch.put(item, orig);
                item.setOnTouchListener((v, ev) -> onItemTouch(v, ev, orig));
            }
        }

        private static View.OnTouchListener readTouchListener(View v) {
            try {
                java.lang.reflect.Field f = View.class
                        .getDeclaredField("mListenerInfo");
                f.setAccessible(true);
                Object info = f.get(v);
                if (info == null) {
                    return null;
                }
                java.lang.reflect.Field t = info.getClass()
                        .getDeclaredField("mOnTouchListener");
                t.setAccessible(true);
                Object l = t.get(info);
                return l instanceof View.OnTouchListener
                        ? (View.OnTouchListener) l : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private boolean onItemTouch(View v, MotionEvent ev,
                                    View.OnTouchListener orig) {
            if (mTornDown || mHidden
                    || !GlassConfig.masterEnabled || !GlassConfig.enabled) {
                return orig != null && orig.onTouch(v, ev);
            }
            float threshold = mDensity * 12f;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mDragging = false;
                    mDragDownX = ev.getRawX();
                    mDragDownY = ev.getRawY();
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (!mDragging
                            && Math.abs(ev.getRawX() - mDragDownX) > threshold
                            && Math.abs(ev.getRawX() - mDragDownX)
                                    > Math.abs(ev.getRawY() - mDragDownY)) {
                        mDragging = true;
                        if (v.getParent() != null) {
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                    }
                    if (mDragging) {
                        mDragCenterX = ev.getRawX() - mSelfPos[0];
                        mIndicator.invalidate();
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    if (mDragging) {
                        mDragging = false;
                        View target = nearestItem(ev.getRawX());
                        if (target != null) {
                            target.performClick();
                        }
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    if (mDragging) {
                        mDragging = false;
                        return true;
                    }
                    break;
                default:
                    break;
            }
            return orig != null && orig.onTouch(v, ev);
        }

        private View nearestItem(float rawX) {
            if (!(mRow instanceof ViewGroup)) {
                return null;
            }
            ViewGroup row = (ViewGroup) mRow;
            View best = null;
            float bestDist = Float.MAX_VALUE;
            int[] pos = new int[2];
            for (int i = 0; i < row.getChildCount(); i++) {
                View item = row.getChildAt(i);
                if (item.getVisibility() == View.GONE) {
                    continue;
                }
                item.getLocationOnScreen(pos);
                float center = pos[0] + item.getWidth() / 2f;
                float d = Math.abs(rawX - center);
                if (d < bestDist) {
                    bestDist = d;
                    best = item;
                }
            }
            return best;
        }

        @Override
        protected void onDetachedFromWindow() {
            // The observer dies with the window, but do not leave the callback
            // behind if the overlay is dropped while the tree lives on.
            try {
                ViewTreeObserver observer = getViewTreeObserver();
                if (observer.isAlive()) {
                    observer.removeOnPreDrawListener(mPreDraw);
                }
            } catch (Throwable ignored) {
            }
            super.onDetachedFromWindow();
        }

        void tearDown() {
            mTornDown = true;
            mDragging = false;
            for (java.util.Map.Entry<View, View.OnTouchListener> e
                    : mOrigTouch.entrySet()) {
                try {
                    e.getKey().setOnTouchListener(e.getValue());
                } catch (Throwable ignored) {
                }
            }
            mOrigTouch.clear();
            restoreCleared();
            try {
                ViewTreeObserver observer = getViewTreeObserver();
                if (observer.isAlive()) {
                    observer.removeOnPreDrawListener(mPreDraw);
                }
            } catch (Throwable ignored) {
            }
            if (getParent() instanceof ViewGroup) {
                ((ViewGroup) getParent()).removeView(this);
            }
        }


        /** Puts back every background/foreground/alpha we cleared. */
        private void restoreCleared() {
            for (java.util.Map.Entry<View, Object[]> e : mCleared.entrySet()) {
                View v = e.getKey();
                Object[] orig = e.getValue();
                try {
                    if (v.getBackground() == null && orig[0] != null) {
                        v.setBackground((Drawable) orig[0]);
                    }
                    if (v.getForeground() == null && orig[1] != null) {
                        v.setForeground((Drawable) orig[1]);
                    }
                    if (v.getAlpha() == 0f && orig[2] instanceof Float
                            && (Float) orig[2] > 0f) {
                        v.setAlpha((Float) orig[2]);
                    }
                } catch (Throwable ignored) {
                }
            }
            mCleared.clear();
        }

        private void recordCleared(View v) {
            if (!mCleared.containsKey(v)) {
                mCleared.put(v, new Object[]{
                        v.getBackground(), v.getForeground(), v.getAlpha()});
            }
        }

        /**
         * Reports nothing at all, in either direction.
         *
         * <p>Its children are measured and placed by hand, so the overlay never
         * needs space of its own — and asking for any would be dangerous: in a
         * horizontal LinearLayout a MATCH_PARENT child pushes the icon row
         * sideways off the screen, which is exactly the kind of damage this
         * strategy exists to avoid.
         */
        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(0, 0);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            layoutChildren();
        }

        /** Places both children on the row's measured rectangle. */
        private void layoutChildren() {
            int rowW = mRow.getWidth();
            int rowH = mRow.getHeight();
            if (rowW <= 0 || rowH <= 0) {
                return;
            }
            ViewGeom.unscaledScreenPos(mRow, mRowPos);
            ViewGeom.unscaledScreenPos(this, mSelfPos);
            int left = mRowPos[0] - mSelfPos[0];
            int top = mRowPos[1] - mSelfPos[1];
            int widthSpec = MeasureSpec.makeMeasureSpec(rowW, MeasureSpec.EXACTLY);
            int heightSpec = MeasureSpec.makeMeasureSpec(rowH, MeasureSpec.EXACTLY);

            mGlass.measure(widthSpec, heightSpec);
            mGlass.layout(left, top, left + rowW, top + rowH);
            mGlass.setCaptureShift(0, captureShiftUp(rowH));

            mPill.set(left, top, left + rowW, top + rowH);
            mPillPath.reset();
            float radius = rowH * 0.5f;
            mPillPath.addRoundRect(mPill, radius, radius, Path.Direction.CW);

            mIndicator.measure(widthSpec, heightSpec);
            mIndicator.layout(Math.round(mSelL.value()), Math.round(mSelT.value()),
                    Math.round(mSelR.value()), Math.round(mSelB.value()));
        }

        /**
         * How far above the bar the backdrop is sampled, in pixels. The pill
         * covers the bar's own children, so the capture comes from the strip
         * directly above it — a positive shift, because the panel subtracts it
         * from its own position.
         *
         * <p>The strip has to stay on screen: a capture that runs off the top
         * finds no page at all, so the shift is clamped to what fits above the
         * glass, with one row height of slack so the panel's own padding
         * cannot push the capture out either.
         */
        private int captureShiftUp(int rowH) {
            int want = rowH * mShiftFactor;
            int max = maxShiftUp(rowH);
            if (want > max) {
                noteShiftClamp(max);
                return max;
            }
            return want;
        }

        private int maxShiftUp(int rowH) {
            int max = mRowPos[1] - rowH;
            return max > 0 ? max : 0;
        }

        private void noteShiftClamp(int max) {
            if (mShiftClampLogged) {
                return;
            }
            mShiftClampLogged = true;
            LiquidGlassModule.log(android.util.Log.INFO,
                    "capture shift clamped to " + max + "px: one more pill "
                            + "height above the bar would leave the screen");
        }

        /** Per-frame: re-read the native geometry, re-place, verify, animate. */
        boolean refresh() {
            if (mTornDown) {
                return true;
            }
            try {
                if (mRow.isAttachedToWindow()
                        && mRow.getParent() == mRowParent
                        && mRow.getVisibility() != View.VISIBLE) {
                    // Secondary page inside the launcher activity
                    // (wallet/payment included): the native bar is
                    // hidden, so the overlay hides with it and touches
                    // nothing. No reinstall hunt on that page.
                    setHidden(true, "native bar hidden (secondary page)");
                    setMaskVisible(false);
                    return true;
                }
                if (!mRow.isAttachedToWindow() || mRow.getParent() != mRowParent
                        || mRow.getVisibility() != View.VISIBLE) {
                    // The app rebuilt its bar: hand over to a fresh install.
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "native bar was replaced, overlay reinstalling");
                    tearDown();
                    sHostRef = new WeakReference<>(null);
                    if (mActivity != null && mActivity.getWindow() != null) {
                        View decor = mActivity.getWindow().getDecorView();
                        decor.post(() -> tryInstall(mActivity, decor, 0));
                    }
                    return true;
                }

                int rowW = mRow.getWidth();
                int rowH = mRow.getHeight();
                if (rowW <= 0 || rowH <= 0) {
                    if (++mDegenerateFrames > DEGENERATE_FRAMES_BEFORE_MASK
                            && !mMaskInstalled) {
                        mMaskInstalled = true;
                        installStaticMask();
                    }
                    setHidden(true, "native bar rect is " + rowW + "x" + rowH);
                    return true;
                }
                mDegenerateFrames = 0;
                setMaskVisible(false);

                layoutChildren();

                // Where the glass really is, against where the native bar
                // really is, both on screen and after every transform.
                mGlass.getLocationOnScreen(mGlassPos);
                mRow.getLocationOnScreen(mNativePos);
                int deviation = Math.max(
                        Math.max(Math.abs(mGlassPos[0] - mNativePos[0]),
                                Math.abs(mGlassPos[1] - mNativePos[1])),
                        Math.max(Math.abs(mGlassPos[0] + mGlass.getWidth()
                                        - (mNativePos[0] + rowW)),
                                Math.abs(mGlassPos[1] + mGlass.getHeight()
                                        - (mNativePos[1] + rowH))));
                setHidden(deviation > MAX_DEVIATION_PX,
                        "glass is " + deviation + "px off the native bar");

                if (mFrame % 60 == 0) {
                    boolean night = GlassConfig.isDarkTheme(getContext());
                    if (night != mNight) {
                        mNight = night;
                        mGlass.setTheme(night);
                        mIndicator.setTheme(night);
                    }
                }
                boolean animating = updateSelection();
                if (mFrame++ % 15 == 0) {
                    neutralizeCoveringBackgrounds();
                }
                if (mFrame % 20 == 0 && mShiftFactor < 4
                        && !Backdrop.lastCaptureHit()
                        && mGlass.isShown() && mGlass.getWidth() > 0) {
                    // Nothing to refract where the capture is: the strip the
                    // pill samples is empty. Look one pill higher, where the
                    // page is — but never past the top of the screen, or the
                    // capture would leave it and never find a page again.
                    if ((mShiftFactor + 1) * rowH > maxShiftUp(rowH)) {
                        noteShiftClamp(captureShiftUp(rowH));
                    } else {
                        mShiftFactor++;
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "no page under the glass at shift x" + (mShiftFactor - 1)
                                        + ", sampling the backdrop x" + mShiftFactor
                                        + " pill heights above the bar");
                    }
                }
                if (animating) {
                    mIndicator.invalidate();
                }
                maybeLog(deviation);
            } catch (Throwable t) {
                LiquidGlassModule.logErr("overlay refresh failed", t);
            }
            return true;
        }

        private void setMaskVisible(boolean visible) {
            View mask = sMaskRef.get();
            if (mask != null) {
                int want = visible ? View.VISIBLE : View.INVISIBLE;
                if (mask.getVisibility() != want) {
                    mask.setVisibility(want);
                }
            }
        }

        private void setHidden(boolean hidden, String reason) {
            if (hidden == mHidden) {
                return;
            }
            mHidden = hidden;
            mGlass.setVisibility(hidden ? View.INVISIBLE : View.VISIBLE);
            mIndicator.setVisibility(hidden ? View.INVISIBLE : View.VISIBLE);
            LiquidGlassModule.log(hidden ? android.util.Log.WARN : android.util.Log.INFO,
                    (hidden ? "glass hidden: " : "glass shown: ") + reason);
        }

        /** Indicator target = the selected item's measured rect, plus padding. */
        private boolean updateSelection() {
            if (!(mRow instanceof ViewGroup)) {
                return false;
            }
            ViewGroup row = (ViewGroup) mRow;
            int slot = selectedSlot(row);
            View item = slot >= 0 ? TabBarBridge.tabAt(row, slot) : null;
            if (item == null || item.getWidth() <= 0 || item.getHeight() <= 0) {
                return false;
            }
            ViewGeom.unscaledScreenPos(item, mItemPos);
            int padH = Math.round(mDensity * 6f);
            int padV = Math.round(mDensity * 4f);
            float l = mItemPos[0] - mSelfPos[0] - padH;
            float t = mItemPos[1] - mSelfPos[1] - padV;
            float r = mItemPos[0] - mSelfPos[0] + item.getWidth() + padH;
            float b = mItemPos[1] - mSelfPos[1] + item.getHeight() + padV;
            // Never outside the pill.
            l = Math.max(l, mPill.left);
            t = Math.max(t, mPill.top);
            r = Math.min(r, mPill.right);
            b = Math.min(b, mPill.bottom);
            if (r <= l || b <= t) {
                return false;
            }
            if (mDragging) {
                float w = r - l;
                l = Math.max(mPill.left,
                        Math.min(mDragCenterX - w / 2f, mPill.right - w));
                r = l + w;
            }
            if (!mSelectionSeeded) {
                mSelectionSeeded = true;
                mSelL.snapTo(l);
                mSelT.snapTo(t);
                mSelR.snapTo(r);
                mSelB.snapTo(b);
                return false;
            }
            mSelL.animateTo(l);
            mSelT.animateTo(t);
            mSelR.animateTo(r);
            mSelB.animateTo(b);

            long now = SystemClock.uptimeMillis();
            float dt = mLastFrameMs == 0L ? 0f : (now - mLastFrameMs) / 1000f;
            mLastFrameMs = now;
            boolean running = mSelL.update(dt);
            running |= mSelT.update(dt);
            running |= mSelR.update(dt);
            running |= mSelB.update(dt);
            if (running) {
                mIndicator.layout(Math.round(mSelL.value()), Math.round(mSelT.value()),
                        Math.round(mSelR.value()), Math.round(mSelB.value()));
            }
            mLastSelection = slot;
            return running;
        }

        /** Alipay's TabHost knows the current tab; the view state is the fallback. */
        private int selectedSlot(ViewGroup row) {
            ViewParent p = row.getParent();
            while (p instanceof View) {
                if (p instanceof android.widget.TabHost) {
                    int current = ((android.widget.TabHost) p).getCurrentTab();
                    if (current >= 0) {
                        int slot = TabBarBridge.slotForIndex(row, current);
                        if (slot >= 0) {
                            return slot;
                        }
                    }
                    break;
                }
                p = ((View) p).getParent();
            }
            return TabBarBridge.selectedIndex(row);
        }

        /**
         * Everything painted <em>after</em> the overlay and big enough to cover
         * the pill has to go, or the glass is invisible behind it: the bar's
         * own background layer, the items' backgrounds, any full-bar image the
         * app keeps next to the row.
         *
         * <p>What is never touched: a view's size, position or layout
         * parameters, and the drawing of the icons and the labels themselves.
         * Only backgrounds, foregrounds and full-bar image layers are cleared,
         * and only when they cover at least 60% of the pill or of their own
         * parent — a badge or a red dot is small, so it stays. The app re-sets
         * its backgrounds on its own schedule, so this is re-asserted every
         * few frames.
         */
        private void neutralizeCoveringBackgrounds() {
            Rect pill = pillRectOnScreen();
            if (pill.width() <= 0 || pill.height() <= 0) {
                return;
            }
            long pillArea = (long) pill.width() * pill.height();

            // 1. the row and everything inside it (icons and labels stay).
            clearSubtree(mRow, 0);

            // 2. the bar's own background, painted *before* the row: Alipay
            //    keeps an opaque nine-patch there (tab_bar_bg_iv), under the
            //    glass, and that is what turns the pill into a solid block.
            View before = mRow;
            ViewGroup beforeParent = mRowParent;
            while (beforeParent != null) {
                int idx = beforeParent.indexOfChild(before);
                for (int i = 0; i < idx; i++) {
                    View sibling = beforeParent.getChildAt(i);
                    if (isBarBackground(sibling, pill, pillArea)) {
                        hideLayer(sibling, 0);
                    }
                }
                before = beforeParent;
                beforeParent = beforeParent.getParent() instanceof ViewGroup
                        ? (ViewGroup) beforeParent.getParent() : null;
            }

            // 3. anything painted after the overlay, from the row's parent up
            //    to the decor.
            View cursor = mRow;
            ViewGroup parent = mRowParent;
            while (parent != null) {
                int idx = parent.indexOfChild(cursor);
                for (int i = idx + 1; i < parent.getChildCount(); i++) {
                    View sibling = parent.getChildAt(i);
                    if (sibling == this || sibling == mRow
                            || containsTabItem(sibling, 0) || isBadgeLike(sibling)) {
                        continue;
                    }
                    // Never anything that holds the pages: blanking those would
                    // blank the content, not the bar.
                    if (sibling == mPages || contains(sibling, mPages, 0)) {
                        continue;
                    }
                    // Only bar-local layers: a full-height overlay is not the
                    // bar's background and must keep doing its job.
                    if (sibling.getHeight() > pill.height() * 3) {
                        continue;
                    }
                    if (!intersects(sibling, pill)
                            || areaOf(sibling) * 10 < pillArea * 6) {
                        continue; // a tip or a badge, not a bar background
                    }
                    hideLayer(sibling, 0);
                }
                cursor = parent;
                parent = parent.getParent() instanceof ViewGroup
                        ? (ViewGroup) parent.getParent() : null;
            }
        }

        /**
         * A full-width, bar-local layer painted before the icon row that holds
         * something opaque: the app's own bar background. It sits under the
         * glass, so leaving it alone is what makes the pill read as a block.
         */
        private boolean isBarBackground(View sibling, Rect pill, long pillArea) {
            if (sibling == this || sibling == mRow || sibling == mGlass
                    || sibling == mIndicator) {
                return false;
            }
            if (containsTabItem(sibling, 0) || isBadgeLike(sibling)) {
                return false;
            }
            // Never anything that holds the pages: blanking those would blank
            // the content, not the bar.
            if (sibling == mPages || contains(sibling, mPages, 0)) {
                return false;
            }
            // Only bar-local layers: a full-height overlay is not the bar's
            // background and must keep doing its job.
            if (sibling.getHeight() > pill.height() * 3) {
                return false;
            }
            if (!intersects(sibling, pill) || areaOf(sibling) * 10 < pillArea * 6) {
                return false; // a tip or a badge, not a bar background
            }
            return hasOpaqueLayer(sibling, 0);
        }

        /** Whether this subtree paints something fully opaque. */
        private static boolean hasOpaqueLayer(View v, int depth) {
            if (depth > 3) {
                return false;
            }
            Drawable bg = v.getBackground();
            if (bg != null && bg.getOpacity() == PixelFormat.OPAQUE) {
                return true;
            }
            Drawable fg = v.getForeground();
            if (fg != null && fg.getOpacity() == PixelFormat.OPAQUE) {
                return true;
            }
            if (!(v instanceof ViewGroup)) {
                return false;
            }
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hasOpaqueLayer(g.getChildAt(i), depth + 1)) {
                    return true;
                }
            }
            return false;
        }

        /** Depth 0 is the row, depth 1 the items; deeper needs a full-size hit. */
        private void clearSubtree(View v, int depth) {
            if (depth > 4 || (depth > 0 && isBadgeLike(v))) {
                return;
            }
            ViewParent p = v.getParent();
            long parentArea = p instanceof View
                    ? areaOf((View) p) : areaOf(v);
            if (depth <= 1 || areaOf(v) * 10 >= parentArea * 6) {
                clearBackgrounds(v);
            }
            if (!(v instanceof ViewGroup)) {
                return;
            }
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                clearSubtree(g.getChildAt(i), depth + 1);
            }
        }

        /**
         * A background layer the app paints over the glass, outside the row.
         * Only full-size layers go: a small view inside one is a badge or a
         * tip, and those keep their own drawing.
         */
        private void hideLayer(View v, int depth) {
            if (depth > 4 || isBadgeLike(v)) {
                return;
            }
            ViewParent p = v.getParent();
            long parentArea = p instanceof View ? areaOf((View) p) : areaOf(v);
            boolean full = depth == 0 || areaOf(v) * 10 >= parentArea * 6;
            if (full) {
                clearBackgrounds(v);
            }
            if (!(v instanceof ViewGroup)) {
                // A leaf holding a bitmap of the bar: only its alpha can go,
                // and never for a text view — that could be a real label.
                if (full && !(v instanceof android.widget.TextView)
                        && v.getAlpha() > 0f) {
                    recordCleared(v);
                    v.setAlpha(0f);
                    noteNeutralized(v, "leaf layer, alpha -> 0");
                }
                return;
            }
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                hideLayer(g.getChildAt(i), depth + 1);
            }
        }

        /**
         * A background always goes; a foreground only when it is opaque. The
         * foreground of a tab item is its press ripple, and a ripple is the
         * app's feedback, not a layer hiding the glass.
         */
        private void clearBackgrounds(View v) {
            if (v.getBackground() != null) {
                String was = describeDrawable(v.getBackground());
                recordCleared(v);
                v.setBackground(null);
                noteNeutralized(v, "background " + was);
            }
            Drawable fg = v.getForeground();
            if (fg != null && fg.getOpacity() == PixelFormat.OPAQUE) {
                String was = describeDrawable(fg);
                recordCleared(v);
                v.setForeground(null);
                noteNeutralized(v, "foreground " + was);
            }
        }

        private void noteNeutralized(View v, String what) {
            String key = v.getClass().getName() + "#" + v.getId();
            if (mNeutralized.add(key)) {
                LiquidGlassModule.log(android.util.Log.INFO,
                        "made transparent: " + v.getClass().getName()
                                + " id=" + idName(v) + " size=" + v.getWidth()
                                + "x" + v.getHeight() + " (" + what + ")");
            }
        }

        private Rect pillRectOnScreen() {
            Rect r = new Rect();
            mRow.getLocationOnScreen(mNativePos);
            r.set(mNativePos[0], mNativePos[1],
                    mNativePos[0] + mRow.getWidth(),
                    mNativePos[1] + mRow.getHeight());
            return r;
        }

        private static long areaOf(View v) {
            return (long) v.getWidth() * v.getHeight();
        }

        private static boolean intersects(View v, Rect r) {
            int[] p = new int[2];
            v.getLocationOnScreen(p);
            return p[0] < r.right && p[0] + v.getWidth() > r.left
                    && p[1] < r.bottom && p[1] + v.getHeight() > r.top;
        }

        private static boolean contains(View v, View target, int depth) {
            if (v == target) {
                return true;
            }
            if (depth > 8 || !(v instanceof ViewGroup)) {
                return false;
            }
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (contains(g.getChildAt(i), target, depth + 1)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean containsTabItem(View v, int depth) {
            if (depth > 6) {
                return false;
            }
            if (isTabItem(v)) {
                return true;
            }
            if (!(v instanceof ViewGroup)) {
                return false;
            }
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (containsTabItem(g.getChildAt(i), depth + 1)) {
                    return true;
                }
            }
            return false;
        }

        /** Badges, tips and animations: their own drawing is the content. */
        private static boolean isBadgeLike(View v) {
            String n = v.getClass().getName();
            return n.contains("Badge") || n.contains("Tip") || n.contains("Bubble")
                    || n.contains("Lottie") || n.contains("Gif") || n.contains("Guide")
                    || n.contains("Notice") || n.contains("RedDot");
        }

        private static String idName(View v) {
            int id = v.getId();
            if (id == View.NO_ID) {
                return "none";
            }
            try {
                return v.getResources().getResourceEntryName(id);
            } catch (Throwable t) {
                return "0x" + Integer.toHexString(id);
            }
        }

        private static String describeDrawable(Drawable d) {
            if (d == null) {
                return "none";
            }
            StringBuilder sb = new StringBuilder(d.getClass().getSimpleName());
            if (d instanceof ColorDrawable) {
                sb.append("(color=0x").append(Integer.toHexString(
                        ((ColorDrawable) d).getColor())).append(')');
            }
            sb.append("/");
            int op = d.getOpacity();
            sb.append(op == PixelFormat.OPAQUE ? "OPAQUE"
                    : op == PixelFormat.TRANSLUCENT ? "TRANSLUCENT" : "TRANSPARENT");
            return sb.toString();
        }

        private void maybeLog(int deviation) {
            long now = SystemClock.uptimeMillis();
            if (now - mLastLogMs < LOG_INTERVAL_MS && mLastSelection == mLastLoggedSelection) {
                return;
            }
            mLastLogMs = now;
            mLastLoggedSelection = mLastSelection;
            LiquidGlassModule.log(android.util.Log.INFO,
                    "rects: nativeBar=[" + mNativePos[0] + "," + mNativePos[1] + ","
                            + (mNativePos[0] + mRow.getWidth()) + ","
                            + (mNativePos[1] + mRow.getHeight()) + "] pill=["
                            + mGlassPos[0] + "," + mGlassPos[1] + ","
                            + (mGlassPos[0] + mGlass.getWidth()) + ","
                            + (mGlassPos[1] + mGlass.getHeight()) + "] selectedItem=["
                            + mItemPos[0] + "," + mItemPos[1] + "] deviation=" + deviation
                            + "px hidden=" + mHidden + " slot=" + mLastSelection);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (mPill.isEmpty() || mHidden) {
                return;
            }
            // The pill's own shadow, with the pill itself clipped out so the
            // glass is never painted over.
            int save = canvas.save();
            canvas.clipOutPath(mPillPath);
            mShadow.setColor(0x33000000);
            mShadow.setMaskFilter(new android.graphics.BlurMaskFilter(
                    Math.round(mDensity * 10f),
                    android.graphics.BlurMaskFilter.Blur.NORMAL));
            canvas.drawRoundRect(mPill, mPill.height() * 0.5f, mPill.height() * 0.5f,
                    mShadow);
            canvas.restoreToCount(save);
        }

        /**
         * Last resort when no rectangle can be measured: a static blurred strip
         * pinned to the bottom of the content view. It adds one view of its own
         * and still changes no layout parameter of the app's.
         */
        private void installStaticMask() {
            try {
                View content = mActivity.findViewById(android.R.id.content);
                if (!(content instanceof ViewGroup)) {
                    return;
                }
                View old = sMaskRef.get();
                if (old != null && old.getParent() != null) {
                    return;
                }
                int height = Math.round(mDensity * 56f);
                MaskView mask = new MaskView(getContext(), mPages, mDensity,
                        GlassConfig.isDarkTheme(getContext()));
                ((ViewGroup) content).addView(mask,
                        new android.widget.FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, height,
                                android.view.Gravity.BOTTOM));
                sMaskRef = new WeakReference<>(mask);
                LiquidGlassModule.log(android.util.Log.WARN,
                        "no measurable bar rect: static blurred mask installed instead");
            } catch (Throwable t) {
                LiquidGlassModule.logErr("static mask failed", t);
            }
        }
    }

    // -------------------------------------------------------------- indicator

    /** The rounded block behind the selected tab, drawn over the glass. */
    private static final class Indicator extends View {

        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);

        Indicator(Context ctx, boolean night) {
            super(ctx);
            setTheme(night);
            setWillNotDraw(false);
            setClickable(false);
        }

        void setTheme(boolean night) {
            mFill.setColor(night ? 0x38FFFFFF : 0x22000000);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float r = Math.min(w, h) * 0.5f;
            canvas.drawRoundRect(0, 0, w, h, r, r, mFill);
        }
    }

    // ------------------------------------------------------------- static mask

    /**
     * A blurred snapshot of the page bottom, drawn once and never re-measured.
     * Used only when the native bar's rectangle cannot be read at all.
     */
    private static final class MaskView extends View {

        private final ViewGroup mPages;
        private final float mDensity;
        private final boolean mNight;
        private final Paint mWash = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private RenderNode mNode;
        private boolean mCaptured;
        private boolean mSupported = Build.VERSION.SDK_INT >= LiquidGlassPanel.MIN_SDK;

        MaskView(Context ctx, ViewGroup pages, float density, boolean night) {
            super(ctx);
            mPages = pages;
            mDensity = density;
            mNight = night;
            mWash.setColor(night ? 0x662C2C2E : 0x66F2F2F7);
            mRim.setStyle(Paint.Style.STROKE);
            mRim.setStrokeWidth(density);
            mRim.setColor(night ? 0x1FFFFFFF : 0x2EFFFFFF);
            setWillNotDraw(false);
            setClickable(false);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float r = h * 0.5f;
            if (mSupported && !mCaptured && canvas.isHardwareAccelerated()) {
                try {
                    mNode = new RenderNode("alipayStaticMask");
                    int pad = Math.round(mDensity * 12f);
                    int nw = w + pad * 2;
                    int nh = h + pad * 2;
                    mNode.setPosition(0, 0, nw, nh);
                    RecordingCanvas rc = mNode.beginRecording(nw, nh);
                    try {
                        int[] pos = new int[2];
                        ViewGeom.unscaledScreenPos(this, pos);
                        Backdrop.draw(rc, mPages, mNight,
                                pos[0] - pad, pos[1] - pad - h, nw, nh);
                    } finally {
                        mNode.endRecording();
                    }
                    float blur = 4f * mDensity;
                    mNode.setRenderEffect(RenderEffect.createBlurEffect(
                            blur, blur, Shader.TileMode.CLAMP));
                    mCaptured = true;
                } catch (Throwable t) {
                    mSupported = false;
                    LiquidGlassModule.logErr("static mask capture failed", t);
                }
            }
            canvas.save();
            Path clip = new Path();
            clip.addRoundRect(0, 0, w, h, r, r, Path.Direction.CW);
            canvas.clipPath(clip);
            if (mCaptured && mNode != null) {
                int pad = Math.round(mDensity * 12f);
                canvas.translate(-pad, -pad);
                canvas.drawRenderNode(mNode);
                canvas.translate(pad, pad);
            }
            canvas.drawRect(0, 0, w, h, mWash);
            canvas.restore();
            canvas.drawRoundRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, r, r, mRim);
        }
    }
}
