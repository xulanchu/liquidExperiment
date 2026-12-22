package io.github.xulanchu.liquidExperiment;

// Merged in v0.0.32 from the user's own Xiaoheihe adapter (written
// with MiniMax M4 as a fork of lengroo/pdd-LiquidGlass, MIT;
// attribution in NOTICE). FileLog/tree-dump removed; diagnostics
// go through DiagLog like every other host.

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RecordingCanvas;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.RadioButton;
import android.widget.RadioGroup;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Xiaoheihe's (小黑盒) bottom bar as a pure overlay.
 *
 * <p>The bar is a stock {@code android.widget.RadioGroup} ({@code id/rg_main})
 * inside the {@code RelativeLayout} that roots {@code layout/activity_main} of
 * {@code com.max.xiaoheihe.MainActivity}, with five {@code RadioButton} children
 * ({@code rb_1}..{@code rb_5}, width 0dp + weight 1, {@code drawableTop},
 * {@code button=@null}); {@code rb_3} ships GONE, so four tabs are visible by
 * default and the app may change that at runtime.
 *
 * <p>The native bar is left exactly where it is, with one extra constraint
 * of its own. The app drives that RadioGroup through exactly
 * three calls — {@code getCheckedRadioButtonId()}, {@code check(int)} and
 * {@code getChildAt(int)} — and never touches a layout parameter, a visibility
 * or a background. So:
 *
 * <ul>
 *   <li>the glass is a <em>sibling</em> of the RadioGroup, inserted immediately
 *       before it in {@code vg_main_root}. It measures itself to the whole
 *       parent and lays its children out by hand onto the bar's measured
 *       rectangle. It has to own a real display list: a view that reports 0x0
 *       records into a 0x0 surface on a hardware canvas, so every child is
 *       clipped away and nothing is ever drawn;</li>
 *   <li>it is never a child of the RadioGroup — that would shift every
 *       {@code getChildAt(i)} index and break the app's own slot arithmetic —
 *       and it never carries an id, or it could answer
 *       {@code getCheckedRadioButtonId()};</li>
 *   <li>the visible tab count and every rectangle are re-read every frame: the
 *       icons and titles are server-configurable
 *       ({@code setCompoundDrawables} + {@code setText}) and a tab can go GONE
 *       or come back, so nothing about the tabs is cached;</li>
 *   <li>only the bar's own opaque background ({@code color_bg_subtle_day_night})
 *       is cleared. The badge row {@code vg_tips}, the page container
 *       {@code fl_container}, the 3dp {@code bottom_shadow_gradient} and the
 *       hidden {@code vg_mid_tab} are protected by name and never touched;</li>
 *   <li>if the glass ends up more than {@link #MAX_DEVIATION_PX} away from the
 *       native bar it is hidden rather than drawn in the wrong place.</li>
 * </ul>
 *
 * <p>Everything here was derived from a static analysis of Xiaoheihe 1.3.406
 * (versionCode 1164): the dex, the resource table and the layout XML. It has
 * not been run on a device.
 */
final class HeyboxOverlay {

    /** Beyond this the glass is not drawn: a pill in the wrong place is worse than none. */
    private static final int MAX_DEVIATION_PX = 4;

    private static final int MAX_ATTEMPTS = 40;

    private static final int DUMP_INTERVAL_FRAMES = 1800;

    private static final long RETRY_DELAY_MS = 250L;

    private static final long LOG_INTERVAL_MS = 1500L;

    private static final int DEGENERATE_FRAMES_BEFORE_MASK = 90;

    /**
     * The bar's own background colour, by resource name. The overlay clears the
     * bar's background so the glass can show through it and repaints the same
     * colour underneath the pill, so the strip the app used to cover never
     * falls through to the window background.
     */
    private static final String BAR_BG_COLOR_NAME = "color_bg_subtle_day_night";

    /**
     * Ceiling for the pill's side inset, dp. The tabs are laid out across the
     * full width of the bar and are not re-parented, so the pill can only pull
     * in as far as the outermost icons allow.
     */
    private static final float MAX_SIDE_INSET_DP = 16f;

    /** The glass grows its capture by this much on every side; see LiquidGlassPanel. */
    private static final float CAPTURE_PAD_DP = 24f;

    private static WeakReference<Host> sHostRef = new WeakReference<>(null);
    private static WeakReference<View> sMaskRef = new WeakReference<>(null);
    private static boolean sDumped;

    private HeyboxOverlay() {
    }

    static void tryInstall(Activity activity, View decor, int attempt) {
        try {
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            // v0.0.32 switch gate (retry chains bypass Installer):
            if (!GlassConfig.masterEnabled || !GlassConfig.enabled
                    || !HostApp.XIAOHEIHE.isLauncherActivity(
                            activity.getClass().getName())) {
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
            View row = findBar(activity, decor);
            if (row == null) {
                if (attempt < MAX_ATTEMPTS) {
                    decor.postDelayed(
                            () -> tryInstall(activity, decor, attempt + 1),
                            RETRY_DELAY_MS);
                } else {
                    LiquidGlassModule.log(android.util.Log.WARN,
                            "no bar found after " + MAX_ATTEMPTS
                                    + " attempts, overlay not installed");
                    DiagLog.report("WARN", "xiaoheihe bar not found after retries");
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
                    "bar has no parent, overlay not installed");
            return;
        }
        ViewGroup pages = findPages(activity, decor, row);
        if (pages == null) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "no page container found, overlay not installed");
            return;
        }
        Host host = new Host(activity, row, parent, pages);
        // Immediately before the bar: below the icons, above any background
        // sibling the app paints in the same container. No id, ever.
        int index = Math.max(0, parent.indexOfChild(row));
        // MATCH_PARENT, not 0: a 0x0 view records nothing on a hardware
        // canvas, so the glass and the droplet would be clipped away whole.
        // Nothing else moves — a RelativeLayout places its children by rule,
        // not by index, and this one carries no rule at all.
        parent.addView(host, index, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        sHostRef = new WeakReference<>(host);
        host.attach();
        SwipeSelectController.attach(activity, row, HeyboxHostAdapter.current(), host);
        LiquidGlassModule.log(android.util.Log.INFO,
                "overlay installed (no reparent, no layout params touched, no id): bar="
                        + row.getClass().getName() + " parent=" + parent.getClass().getName()
                        + " pages=" + pages.getClass().getName()
                        + " barSize=" + row.getWidth() + "x" + row.getHeight());
        if (!sDumped) {
            sDumped = true;
            DiagLog.report("INFO", "xiaoheihe overlay installed");
        }
    }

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
                "xiaoheihe overlay uninstalled (switch off)");
    }

    /** Called from the RadioGroup.check hook; the per-frame refresh does the real work. */
    static void onTabChanged(Activity activity, View decor, View bar, int index) {
        Host host = sHostRef.get();
        if (host != null && host.isAttachedToWindow()) {
            host.refresh();
            return;
        }
        tryInstall(activity, decor, 0);
    }

    // --------------------------------------------------------------- locating

                        // --------------------------------------------------------------- locating

    /**
     * The bottom bar, by whatever means this app answers to.
     *
     * <p>All of it — the resource name, the structural fallback, the page
     * container — is {@link HeyboxHostAdapter}'s business now. These two stay
     * as the overlay's entry points so nothing else in the file has to know
     * that an adapter exists.
     */
    static View findBar(Activity activity, View decor) {
        HeyboxHostAdapter adapter = HeyboxHostAdapter.current();
        return adapter != null ? adapter.findBar(activity, decor) : null;
    }

    private static ViewGroup findPages(Activity activity, View decor, View row) {
        HeyboxHostAdapter adapter = HeyboxHostAdapter.current();
        return adapter != null ? adapter.findPages(activity, decor, row) : null;
    }

    // ------------------------------------------------------------------- host

    /**
     * The zero-height sibling. It reports no size of its own, so no layout of
     * the app's changes by a single pixel, and places its children by hand.
     */
    private static final class Host extends ViewGroup
            implements SwipeSelectController.Target {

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
        private final int[] mDrawnPos = new int[2];
        /** The finger's screen x while a swipe runs; NaN when none does. */
        private volatile float mSwipeX = Float.NaN;
        private final RectF mBar = new RectF();
        private final RectF mPill = new RectF();
        private final Paint mBase = new Paint(Paint.ANTI_ALIAS_FLAG);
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
        private boolean mLastCaptureHit = true;
        private boolean mHostSizeLogged;
        private boolean mGlassDrawnLogged;
        private boolean mInsetClampLogged;
        /** The bar's own colour, read once before its background is cleared. */
        private int mSavedBarColour;

        private final ViewTreeObserver.OnPreDrawListener mPreDraw = this::refresh;
        private final Set<String> mNeutralized = new HashSet<>();
        /** Original bg/fg/alpha per neutralized view, for restore. */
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
            // The pill covers the bar's own children, so the capture is taken
            // from the strip directly above it; the shift is positive, because
            // the panel subtracts it from its own position.
            mGlass.setCaptureShift(0, Math.max(1, row.getHeight()));
            mGlass.setHybridGate(false);
            mGlass.setWashScale(0.12f);
            // Solid, not a 15% veil: the pill now sits on the bar's own colour,
            // so an uncovered capture must not read as a dark fringe.
            mGlass.setTransparentBase(false);
            updateBaseColour();

            mIndicator = new Indicator(getContext(), night);

            mSelL = new Spring(0.85f, 320f, 0.5f, 0f);
            mSelT = new Spring(0.85f, 320f, 0.5f, 0f);
            mSelR = new Spring(0.85f, 320f, 0.5f, 0f);
            mSelB = new Spring(0.85f, 320f, 0.5f, 0f);

            mGlass.setClickable(false);
            mIndicator.setClickable(false);
            setClickable(false);
            setWillNotDraw(false);
            setClipChildren(false);
            setClipToPadding(false);
            addView(mGlass, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            addView(mIndicator, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }

        // ------------------------------------------------------- swipe target

        @Override
        public void onSwipeStart() {
        }

        @Override
        public void onSwipeMove(float rawX) {
            mSwipeX = rawX;
            // A drag across the bar changes nothing the host wants to redraw, so
            // without asking for a frame here the droplet would sit still until
            // some unrelated invalidation happened to schedule one. The overlay
            // redraws from an OnPreDrawListener, and this is what makes the
            // next pass happen.
            postInvalidateOnAnimation();
        }

        @Override
        public void onSwipeEnd() {
            mSwipeX = Float.NaN;
            // Same reason: the springs have to be given the first frame of the
            // way back.
            postInvalidateOnAnimation();
        }

        /**
         * A screen x in this layer's own coordinates, taken from where the
         * layer is actually drawn. With no ancestor scaling anything — the
         * normal case — that is the same answer as the unscaled geometry the
         * rest of this class works in.
         */
        private float localX(float rawX) {
            getLocationOnScreen(mDrawnPos);
            float scale = ViewGeom.cumulativeScale(this);
            return (rawX - mDrawnPos[0]) / (scale < 0.01f ? 1f : scale);
        }

        void attach() {
            ViewTreeObserver observer = getViewTreeObserver();
            if (observer.isAlive()) {
                observer.addOnPreDrawListener(mPreDraw);
            }
            neutralizeCoveringBackgrounds();
            dumpSiblings("install");
        }

        @Override
        protected void onDetachedFromWindow() {
            SwipeSelectController.detach(this);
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
            restoreCleared();
            SwipeSelectController.detach(this);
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

        /**
         * Fills the bar's parent, so the overlay owns a real display list.
         *
         * <p>It used to report 0x0, which sounds safer — nothing in the host's
         * layout can be pushed around by a child that takes no space — but on a
         * hardware canvas a view records into a surface the size of its own
         * bounds, so a 0x0 overlay clipped away everything it drew: the glass
         * was invisible and the cleared bar fell through to the window
         * background. The children are still laid out by hand onto the bar's
         * rectangle, so the extra size is never painted on.
         */
        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY
                    ? MeasureSpec.getSize(widthSpec) : mRowParent.getWidth();
            int h = MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY
                    ? MeasureSpec.getSize(heightSpec) : mRowParent.getHeight();
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            layoutChildren();
        }

        /** Places both children on the pill, which floats inside the bar. */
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
            mBar.set(left, top, left + rowW, top + rowH);

            int side = sideInsetPx();
            mPill.set(left + side, top, left + rowW - side, top + rowH);
            int pillW = Math.round(mPill.width());
            int pillH = Math.round(mPill.height());
            if (pillW <= 0 || pillH <= 0) {
                return;
            }
            int widthSpec = MeasureSpec.makeMeasureSpec(pillW, MeasureSpec.EXACTLY);
            int heightSpec = MeasureSpec.makeMeasureSpec(pillH, MeasureSpec.EXACTLY);

            mGlass.measure(widthSpec, heightSpec);
            mGlass.layout(Math.round(mPill.left), Math.round(mPill.top),
                    Math.round(mPill.right), Math.round(mPill.bottom));
            mGlass.setCaptureShift(0, captureShiftUp(pillH));

            mPillPath.reset();
            float radius = pillH * 0.5f;
            mPillPath.addRoundRect(mPill, radius, radius, Path.Direction.CW);

            mIndicator.measure(widthSpec, heightSpec);
            mIndicator.layout(Math.round(mSelL.value()), Math.round(mSelT.value()),
                    Math.round(mSelR.value()), Math.round(mSelB.value()));
        }

        /**
         * The pill's side inset, from the setting, capped: the tabs span the
         * whole width of the bar and are left exactly where the app put them,
         * so the pill can only pull in as far as the outermost icons allow.
         */
        private int sideInsetPx() {
            int want = Math.round(mDensity * GlassConfig.pillSideInsetDp);
            int cap = Math.round(mDensity * MAX_SIDE_INSET_DP);
            if (want > cap) {
                if (!mInsetClampLogged) {
                    mInsetClampLogged = true;
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "pill side inset capped at " + MAX_SIDE_INSET_DP
                                    + "dp (wanted " + GlassConfig.pillSideInsetDp
                                    + "dp): the tabs span the full bar width");
                }
                return cap;
            }
            return Math.max(0, want);
        }

        /**
         * The bar's own colour, resolved by name so a day/night switch follows
         * the app. Falls back to the colour read off the bar's own background
         * before it was cleared, then to a fixed pair.
         */
        private void updateBaseColour() {
            int colour = 0;
            try {
                int id = getResources().getIdentifier(BAR_BG_COLOR_NAME, "color",
                        mActivity.getPackageName());
                if (id != 0) {
                    colour = getResources().getColor(id, getContext().getTheme());
                }
            } catch (Throwable ignored) {
            }
            if (colour == 0) {
                colour = mSavedBarColour != 0 ? mSavedBarColour
                        : (mNight ? 0xFF14191E : 0xFFF7F8F9);
            }
            mBase.setColor(colour);
        }

        /**
         * How far above the pill the backdrop is sampled, in pixels: a positive
         * shift, because the panel subtracts it from its own position.
         *
         * <p>The pill covers the bar's own children, which must never be
         * recorded into the glass, and the page container ends exactly where the
         * bar starts. So the sampled strip ends at the page's bottom edge:
         * {@code pillHeight + pad}, where the pad is the margin the glass grows
         * its capture by. Anything further up is only tried when no page was
         * found there.
         */
        private int captureShiftUp(int pillH) {
            int pad = capturePadPx();
            int want = pillH + pad + (mShiftFactor - 1) * pillH;
            int max = maxShiftUp();
            if (want > max) {
                noteShiftClamp(max);
                return max;
            }
            return want;
        }

        /** The largest shift that still samples something on screen. */
        private int maxShiftUp() {
            int max = mRowPos[1] - capturePadPx();
            return max > 0 ? max : 0;
        }

        /** The glass's own capture margin, so the two never drift apart. */
        private int capturePadPx() {
            int pad = mGlass.capturePad();
            return pad > 0 ? pad : Math.round(mDensity * CAPTURE_PAD_DP);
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
                if (!mRow.isAttachedToWindow() || mRow.getParent() != mRowParent
                        || mRow.getVisibility() != View.VISIBLE) {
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

                layoutChildren();

                mGlass.getLocationOnScreen(mGlassPos);
                mRow.getLocationOnScreen(mNativePos);
                int side = sideInsetPx();
                int deviation = Math.max(
                        Math.max(Math.abs(mGlassPos[0] - (mNativePos[0] + side)),
                                Math.abs(mGlassPos[1] - mNativePos[1])),
                        Math.max(Math.abs(mGlassPos[0] + mGlass.getWidth()
                                        - (mNativePos[0] + rowW - side)),
                                Math.abs(mGlassPos[1] + mGlass.getHeight()
                                        - (mNativePos[1] + rowH))));
                setHidden(deviation > MAX_DEVIATION_PX,
                        "glass is " + deviation + "px off the pill it should cover");
                if (!mHostSizeLogged) {
                    mHostSizeLogged = true;
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "overlay host laid out: " + getWidth() + "x" + getHeight()
                                    + " at " + mSelfPos[0] + "," + mSelfPos[1]
                                    + " bar=" + rowW + "x" + rowH
                                    + " pill=" + Math.round(mPill.width()) + "x"
                                    + Math.round(mPill.height())
                                    + " sideInset=" + side + "px");
                }
                if (!mGlassDrawnLogged && mGlass.hasDrawn()) {
                    mGlassDrawnLogged = true;
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "glass panel drew its first frame: " + mGlass.getWidth()
                                    + "x" + mGlass.getHeight() + " lens="
                                    + mGlass.hasLens() + " host=" + getWidth()
                                    + "x" + getHeight());
                }

                if (mFrame % 60 == 0) {
                    boolean night = GlassConfig.isDarkTheme(getContext());
                    if (night != mNight) {
                        mNight = night;
                        mGlass.setTheme(night);
                        mIndicator.setTheme(night);
                    }
                    updateBaseColour();
                }
                boolean animating = updateSelection();
                if (mFrame++ % 15 == 0) {
                    neutralizeCoveringBackgrounds();
                }
                if (mFrame % DUMP_INTERVAL_FRAMES == 0) {
                    dumpSiblings("periodic");
                }
                int pillH = Math.round(mPill.height());
                boolean hit = Backdrop.lastCaptureHit();
                if (hit != mLastCaptureHit) {
                    mLastCaptureHit = hit;
                    LiquidGlassModule.log(hit ? android.util.Log.INFO
                                    : android.util.Log.WARN,
                            "backdrop capture: hit=" + hit + " shift=x" + mShiftFactor
                                    + " (" + captureShiftUp(pillH) + "px above the pill)");
                }
                if (mFrame % 20 == 0 && mShiftFactor < 4
                        && !hit
                        && mGlass.isShown() && mGlass.getWidth() > 0) {
                    if (captureShiftUp(pillH) + pillH > maxShiftUp()) {
                        noteShiftClamp(captureShiftUp(pillH));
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

        /** Indicator target = the checked tab's measured rect, plus padding. */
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
            l = Math.max(l, mPill.left);
            t = Math.max(t, mPill.top);
            r = Math.min(r, mPill.right);
            b = Math.min(b, mPill.bottom);
            float swipeX = mSwipeX;
            if (!Float.isNaN(swipeX)) {
                // 跟手：宽度仍是当前选中项的，中心跟着手指走，且不出药丸。
                // 选中项一变，上面的矩形跟着变；松手后 mSwipeX 归 NaN，
                // 弹簧把液滴带回新的选中项。
                float w = r - l;
                float cx = localX(swipeX);
                l = cx - w * 0.5f;
                r = cx + w * 0.5f;
                if (l < mPill.left) {
                    l = mPill.left;
                    r = l + w;
                }
                if (r > mPill.right) {
                    r = mPill.right;
                    l = r - w;
                }
            }
            if (r <= l || b <= t) {
                return false;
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

                /**
         * The selected tab's visible slot, asked of the adapter on every
         * frame and never cached: {@code rb_3} ships GONE and the app may
         * show or hide it, so the same checked id can sit in a different slot.
         */
        private int selectedSlot(ViewGroup row) {
            HeyboxHostAdapter adapter = HeyboxHostAdapter.current();
            if (adapter != null) {
                return adapter.selectedSlot(row);
            }
            int slot = TabBarBridge.radioSlot(row);
            if (slot >= 0) {
                return slot;
            }
            return TabBarBridge.selectedIndex(row);
        }

        /**
         * Everything painted <em>after</em> the overlay and big enough to cover
         * the pill has to go, or the glass is invisible behind it: the bar's
         * own opaque background ({@code color_bg_subtle_day_night}) and any
         * full-bar layer the app keeps next to it.
         *
         * <p>What is never touched: a view's size, position or layout
         * parameters, the drawing of the icons and labels themselves, and every
         * sibling named in the adapter's protected list — the badge row, the page
         * container and the hidden mid-tab card keep painting exactly as they
         * did.
         */
        private void neutralizeCoveringBackgrounds() {
            Rect pill = pillRectOnScreen();
            if (pill.width() <= 0 || pill.height() <= 0) {
                return;
            }
            long pillArea = (long) pill.width() * pill.height();

            // 1. the bar itself and everything inside it (icons and labels stay).
            if (mSavedBarColour == 0
                    && mRow.getBackground() instanceof ColorDrawable) {
                mSavedBarColour = ((ColorDrawable) mRow.getBackground()).getColor();
                updateBaseColour();
            }
            clearSubtree(mRow, 0);

            // 2. any full-bar background painted *before* the row.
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

            // 3. anything painted after the overlay, from the bar's parent up
            //    to the decor.
            View cursor = mRow;
            ViewGroup parent = mRowParent;
            while (parent != null) {
                int idx = parent.indexOfChild(cursor);
                for (int i = idx + 1; i < parent.getChildCount(); i++) {
                    View sibling = parent.getChildAt(i);
                    if (sibling == this || sibling == mRow || isProtected(sibling)
                            || containsTabItem(sibling, 0) || isBadgeLike(sibling)) {
                        continue;
                    }
                    if (sibling == mPages || contains(sibling, mPages, 0)) {
                        continue;
                    }
                    if (sibling.getHeight() > pill.height() * 3) {
                        continue;
                    }
                    if (!intersects(sibling, pill)
                            || areaOf(sibling) * 10 < pillArea * 6) {
                        continue; // the 3dp shadow gradient, a tip, a badge
                    }
                    hideLayer(sibling, 0);
                }
                cursor = parent;
                parent = parent.getParent() instanceof ViewGroup
                        ? (ViewGroup) parent.getParent() : null;
            }
        }

                /** The adapter names what must never be neutralized, whatever it paints. */
        private static boolean isProtected(View v) {
            HeyboxHostAdapter adapter = HeyboxHostAdapter.current();
            return adapter != null && adapter.isProtected(v);
        }

        private boolean isBarBackground(View sibling, Rect pill, long pillArea) {
            if (sibling == this || sibling == mRow || sibling == mGlass
                    || sibling == mIndicator || isProtected(sibling)) {
                return false;
            }
            if (containsTabItem(sibling, 0) || isBadgeLike(sibling)) {
                return false;
            }
            if (sibling == mPages || contains(sibling, mPages, 0)) {
                return false;
            }
            if (sibling.getHeight() > pill.height() * 3) {
                return false;
            }
            if (!intersects(sibling, pill) || areaOf(sibling) * 10 < pillArea * 6) {
                return false;
            }
            return hasOpaqueLayer(sibling, 0);
        }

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

        /** Depth 0 is the bar, depth 1 the tabs; deeper needs a full-size hit. */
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

        private void hideLayer(View v, int depth) {
            if (depth > 4 || isBadgeLike(v) || isProtected(v)) {
                return;
            }
            ViewParent p = v.getParent();
            long parentArea = p instanceof View ? areaOf((View) p) : areaOf(v);
            boolean full = depth == 0 || areaOf(v) * 10 >= parentArea * 6;
            if (full) {
                clearBackgrounds(v);
            }
            if (!(v instanceof ViewGroup)) {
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
         * foreground of a tab is its press ripple, and a ripple is the app's
         * feedback, not a layer hiding the glass. A RadioButton's icon is a
         * <em>compound drawable</em>, which this never touches.
         */
        private void recordCleared(View v) {
            if (!mCleared.containsKey(v)) {
                mCleared.put(v, new Object[]{
                        v.getBackground(), v.getForeground(),
                        v.getAlpha()});
            }
        }

        private void restoreCleared() {
            for (java.util.Map.Entry<View, Object[]> e
                    : mCleared.entrySet()) {
                View v = e.getKey();
                Object[] orig = e.getValue();
                try {
                    if (v.getBackground() == null
                            && orig[0] != null) {
                        v.setBackground((Drawable) orig[0]);
                    }
                    if (v.getForeground() == null
                            && orig[1] != null) {
                        v.setForeground((Drawable) orig[1]);
                    }
                    if (v.getAlpha() == 0f
                            && orig[2] instanceof Float
                            && (Float) orig[2] != 0f) {
                        v.setAlpha((Float) orig[2]);
                    }
                } catch (Throwable ignored) {
                }
            }
            mCleared.clear();
        }

        private void clearBackgrounds(View v) {
            recordCleared(v);
            if (v.getBackground() != null) {
                String was = describeDrawable(v.getBackground());
                v.setBackground(null);
                noteNeutralized(v, "background " + was);
            }
            Drawable fg = v.getForeground();
            if (fg != null && fg.getOpacity() == PixelFormat.OPAQUE) {
                String was = describeDrawable(fg);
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

        /** Xiaoheihe's tab item: a RadioButton, nothing else. */
        private static boolean isTabItem(View v) {
            return v instanceof RadioButton;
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
                    || n.contains("Notice") || n.contains("RedDot") || n.contains("Msg");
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

        /**
         * The evidence for the transparency pass: every sibling of the bar, in
         * draw order, with what it paints. Dumped once on install and then
         * every few seconds, because the app rebuilds this container.
         */
        private void dumpSiblings(String reason) {
            try {
                StringBuilder sb = new StringBuilder();
                sb.append("=== overlay siblings (").append(reason).append(") parent=")
                        .append(mRowParent.getClass().getName())
                        .append(" children=").append(mRowParent.getChildCount())
                        .append(" barIndex=").append(mRowParent.indexOfChild(mRow))
                        .append(" overlayIndex=").append(mRowParent.indexOfChild(this))
                        .append(" overlayId=").append(idName(this))
                        .append('\n');
                for (int i = 0; i < mRowParent.getChildCount(); i++) {
                    View c = mRowParent.getChildAt(i);
                    sb.append("  #").append(i);
                    if (c == this) {
                        sb.append(" [overlay]");
                    } else if (c == mRow) {
                        sb.append(" [bar]");
                    }
                    sb.append(' ').append(c.getClass().getName())
                            .append(" id=").append(idName(c))
                            .append(" size=").append(c.getWidth()).append('x')
                            .append(c.getHeight())
                            .append(" vis=").append(c.getVisibility())
                            .append(" alpha=").append(c.getAlpha())
                            .append(" bg=").append(describeDrawable(c.getBackground()))
                            .append(" fg=").append(describeDrawable(c.getForeground()))
                            .append(" protected=").append(isProtected(c))
                            .append(" hasTabItems=").append(containsTabItem(c, 0))
                            .append('\n');
                }
                sb.append("  bar bg=").append(describeDrawable(mRow.getBackground()))
                        .append(" fg=").append(describeDrawable(mRow.getForeground()))
                        .append(" children=")
                        .append(mRow instanceof ViewGroup
                                ? ((ViewGroup) mRow).getChildCount() : 0)
                        .append('\n');
                if (mRow instanceof ViewGroup) {
                    ViewGroup g = (ViewGroup) mRow;
                    for (int i = 0; i < g.getChildCount(); i++) {
                        View c = g.getChildAt(i);
                        sb.append("    tab#").append(i).append(' ')
                                .append(c.getClass().getSimpleName())
                                .append(" id=").append(idName(c))
                                .append(" size=").append(c.getWidth()).append('x')
                                .append(c.getHeight())
                                .append(" vis=").append(c.getVisibility())
                                .append(" checked=")
                                .append(c instanceof RadioButton
                                        && ((RadioButton) c).isChecked())
                                .append(" bg=").append(describeDrawable(c.getBackground()))
                                .append('\n');
                    }
                }
                LiquidGlassModule.log(android.util.Log.INFO, sb.toString());
            } catch (Throwable t) {
                LiquidGlassModule.logErr("sibling dump failed", t);
            }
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
                            + "px hidden=" + mHidden + " slot=" + mLastSelection
                            + " visibleTabs=" + TabBarBridge.tabCount((ViewGroup) mRow)
                            + " host=" + getWidth() + "x" + getHeight()
                            + " drawn=" + mGlass.hasDrawn());
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (mBar.width() <= 0 || mBar.height() <= 0) {
                return;
            }
            // The bar's own background was cleared so the glass can show
            // through it; paint the same colour back here, under the pill and
            // whether or not the glass is showing. Without this the strip the
            // app used to cover falls through to the window background, which
            // on this host is black.
            canvas.drawRect(mBar, mBase);
            if (mPill.isEmpty() || mHidden) {
                return;
            }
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
            setClickable(false);
            setWillNotDraw(false);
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
            setClickable(false);
            setWillNotDraw(false);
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
                    mNode = new RenderNode("heyboxStaticMask");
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
