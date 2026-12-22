package io.github.xulanchu.liquidExperiment;

// Merged in v0.0.32 from the user's own Xiaoheihe adapter (written
// with MiniMax M4 as a fork of lengroo/pdd-LiquidGlass, MIT;
// attribution in NOTICE). FileLog/tree-dump removed; diagnostics
// go through DiagLog like every other host.

import android.app.Activity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

/**
 * Horizontal swipe across the bottom bar selects tabs.
 *
 * <p>One implementation, every host: everything app-specific is asked of the
 * {@link HeyboxHostAdapter} (how many tabs there are right now, which view is the
 * tab in a slot, how the app itself switches tabs, which tab is selected), so
 * adding an app never touches this file.
 *
 * <p>How a touch is treated:
 * <ul>
 *   <li>A finger that goes down anywhere outside the bar is left alone, and so
 *       is one that only moves vertically inside it — a scroll must stay a
 *       scroll.</li>
 *   <li>Until the finger has travelled further than the system's own touch
 *       slop, nothing happens at all: the press, its ripple and a long-press
 *       belong to the app and are handed to it untouched.</li>
 *   <li>Past the slop, and only when the movement is more sideways than
 *       vertical, the gesture becomes a swipe. From that event on, what the app
 *       receives is a {@code ACTION_CANCEL} copy instead of the real event, so
 *       the press it already started is cancelled (no click fires on release)
 *       and nothing downstream is half-dragged.</li>
 *   <li>While dragging, the tab under the finger is switched to through the
 *       adapter as soon as the finger crosses into it — the boundary between
 *       two tabs is the midpoint between them, which is exactly where a slot's
 *       measured rectangle ends.</li>
 * </ul>
 *
 * <p>Nothing here consumes an event by returning early: the module hooks
 * {@code Activity.dispatchTouchEvent}, lets the original run, and only swaps
 * the event it was given. A swipe therefore cannot break the app's own click
 * handling, because the app is always called.
 */
final class SwipeSelectController {

    /** What the overlay has to do while a swipe is running. */
    interface Target {

        /** A swipe has begun; the droplet may start following the finger. */
        void onSwipeStart();

        /** The finger moved; {@code rawX} is its screen x. */
        void onSwipeMove(float rawX);

        /** The swipe is over; the droplet falls back onto the selected tab. */
        void onSwipeEnd();
    }

    private static final int IDLE = 0;
    private static final int ARMED = 1;
    private static final int DRAGGING = 2;

    private static volatile SwipeSelectController sActive;

    private final Activity mActivity;
    private final ViewGroup mBar;
    private final HeyboxHostAdapter mAdapter;
    private final Target mTarget;
    private final int mSlop;

    private int mState = IDLE;
    private float mDownX;
    private float mDownY;

    private SwipeSelectController(Activity activity, ViewGroup bar,
                                 HeyboxHostAdapter adapter, Target target) {
        mActivity = activity;
        mBar = bar;
        mAdapter = adapter;
        mTarget = target;
        mSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
    }

    /** Makes this bar's controller the one the touch hook talks to. */
    static void attach(Activity activity, View bar, HeyboxHostAdapter adapter, Target target) {
        if (activity == null || !(bar instanceof ViewGroup)
                || adapter == null || target == null) {
            return;
        }
        SwipeSelectController next =
                new SwipeSelectController(activity, (ViewGroup) bar, adapter, target);
        SwipeSelectController previous = sActive;
        sActive = next;
        if (previous != null) {
            previous.abort();
        }
        LiquidGlassModule.log(android.util.Log.INFO,
                "swipe controller attached: host=" + adapter.name()
                        + " tabs=" + adapter.tabCount((ViewGroup) bar)
                        + " slop=" + next.mSlop);
    }

    /** Releases the controller that drives {@code target}, if it is still ours. */
    static void detach(Target target) {
        SwipeSelectController current = sActive;
        if (current != null && current.mTarget == target) {
            sActive = null;
            current.abort();
        }
    }

    static SwipeSelectController active() {
        return sActive;
    }

    /** Whether this controller belongs to the object the hook was called on. */
    boolean owns(Object thiz) {
        return thiz == mActivity;
    }

    /**
     * The event the app should receive instead of {@code ev}, or null to hand
     * the original over untouched.
     */
    MotionEvent rewrite(MotionEvent ev) {
        try {
            return handle(ev);
        } catch (Throwable t) {
            LiquidGlassModule.logErr("swipe handling failed", t);
            abort();
            return null;
        }
    }

    private MotionEvent handle(MotionEvent ev) {
        if (!GlassConfig.swipeSelect || !GlassConfig.enabled
                || !GlassConfig.masterEnabled) {
            abort();
            return null;
        }
        int action = ev.getActionMasked();
        float rawX = ev.getRawX();
        float rawY = ev.getRawY();

        if (action == MotionEvent.ACTION_DOWN) {
            // A new gesture always starts clean, whatever the last one did.
            abort();
            if (hits(mBar, rawX, rawY)) {
                mState = ARMED;
                mDownX = rawX;
                mDownY = rawY;
            }
            return null;
        }

        if (mState == IDLE) {
            return null;
        }

        if (ev.getPointerCount() > 1) {
            // A second finger: stop here rather than guess which one drags.
            return endDrag(ev);
        }

        if (action == MotionEvent.ACTION_MOVE) {
            if (mState == ARMED) {
                float dx = rawX - mDownX;
                float dy = rawY - mDownY;
                if (Math.abs(dx) <= mSlop && Math.abs(dy) <= mSlop) {
                    return null; // not a swipe yet: the app keeps its press
                }
                if (Math.abs(dx) <= Math.abs(dy)) {
                    // A scroll. Everything from here on belongs to the app.
                    mState = IDLE;
                    return null;
                }
                if (mAdapter.tabCount(mBar) < 2) {
                    mState = IDLE;
                    return null;
                }
                begin(rawX);
                return cancel(ev);
            }
            mTarget.onSwipeMove(rawX);
            switchToSlotUnder(rawX);
            return cancel(ev);
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean dragging = mState == DRAGGING;
            mState = IDLE;
            if (!dragging) {
                return null; // an ordinary tap: the app gets its click
            }
            LiquidGlassModule.log(android.util.Log.INFO, "swipe end");
            mTarget.onSwipeEnd();
            return cancel(ev);
        }

        return null;
    }

    private void begin(float rawX) {
        mState = DRAGGING;
        LiquidGlassModule.log(android.util.Log.INFO, "swipe start");
        mTarget.onSwipeStart();
        mTarget.onSwipeMove(rawX);
        switchToSlotUnder(rawX);
    }

    private MotionEvent endDrag(MotionEvent ev) {
        if (mState != DRAGGING) {
            // Nothing of ours to stop; the app keeps whatever it had started.
            mState = IDLE;
            return null;
        }
        mState = IDLE;
        LiquidGlassModule.log(android.util.Log.INFO, "swipe end");
        mTarget.onSwipeEnd();
        return cancel(ev);
    }

    private void abort() {
        if (mState == DRAGGING) {
            LiquidGlassModule.log(android.util.Log.INFO, "swipe end (aborted)");
            try {
                mTarget.onSwipeEnd();
            } catch (Throwable ignored) {
            }
        }
        mState = IDLE;
    }

    /**
     * Switches to the tab the finger is over, if it is not the selected one.
     * The slot is re-read on every event: apps show and hide tabs at runtime,
     * and the rectangles come from the live layout, never from a cache.
     */
    private void switchToSlotUnder(float rawX) {
        int count = mAdapter.tabCount(mBar);
        if (count < 2) {
            return;
        }
        int slot = slotAt(count, rawX);
        if (slot < 0 || slot == mAdapter.selectedSlot(mBar)) {
            return;
        }
        if (mAdapter.switchTo(mBar, slot)) {
            LiquidGlassModule.log(android.util.Log.INFO, "swipe switch to " + slot);
        }
    }

    /**
     * The slot whose measured rectangle contains {@code rawX}; a finger that
     * has left the bar on either side lands on the nearest tab instead.
     */
    private int slotAt(int count, float rawX) {
        int[] pos = new int[2];
        int best = -1;
        float bestDistance = Float.MAX_VALUE;
        for (int slot = 0; slot < count; slot++) {
            View item = mAdapter.tabAt(mBar, slot);
            if (item == null || item.getWidth() <= 0) {
                continue;
            }
            item.getLocationOnScreen(pos);
            float scale = ViewGeom.cumulativeScale(item);
            float left = pos[0];
            float right = left + item.getWidth() * scale;
            if (rawX >= left && rawX < right) {
                return slot;
            }
            float distance = rawX < left ? left - rawX : rawX - right;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = slot;
            }
        }
        return best;
    }

    /** Whether a screen point is inside the view as it is actually drawn. */
    private static boolean hits(View v, float rawX, float rawY) {
        if (v == null || !v.isAttachedToWindow()
                || v.getWidth() <= 0 || v.getHeight() <= 0) {
            return false;
        }
        int[] pos = new int[2];
        v.getLocationOnScreen(pos);
        float scale = ViewGeom.cumulativeScale(v);
        float left = pos[0];
        float top = pos[1];
        float right = left + v.getWidth() * scale;
        float bottom = top + v.getHeight() * scale;
        return rawX >= left && rawX < right && rawY >= top && rawY < bottom;
    }

    /** A copy of {@code ev} that tells the app its press is over. */
    private static MotionEvent cancel(MotionEvent ev) {
        MotionEvent copy = MotionEvent.obtain(ev);
        copy.setAction(MotionEvent.ACTION_CANCEL);
        return copy;
    }
}
