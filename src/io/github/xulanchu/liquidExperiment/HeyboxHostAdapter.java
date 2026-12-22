package io.github.xulanchu.liquidExperiment;

// Merged in v0.0.32 from the user's own Xiaoheihe adapter (written
// with MiniMax M4 as a fork of lengroo/pdd-LiquidGlass, MIT;
// attribution in NOTICE). FileLog/tree-dump removed; diagnostics
// go through DiagLog like every other host.

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.RadioButton;
import android.widget.RadioGroup;

import java.util.ArrayList;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Xiaoheihe (小黑盒): the bottom bar is a stock {@link RadioGroup}.
 *
 * <p>Every answer here is the logic this module already ran inside
 * {@link HeyboxOverlay} and {@link DropletPanel}; it was moved, not rewritten,
 * so the bar is found, read and switched exactly as before. What changed is
 * where it lives: host knowledge sits in one file, and nothing that draws
 * glass or handles touches has to ask which app it is in.
 *
 * <p>Structurally the simplest host so far: {@code MainActivity} inflates a
 * {@code RelativeLayout} ({@code id/vg_main_root}) holding the bar as
 * {@code id/rg_main} (match_parent x 56dp, {@code layout_alignParentBottom})
 * with five {@code RadioButton} children ({@code rb_1}..{@code rb_5}).
 * {@code rb_3} ships GONE, so four tabs are visible and the app may flip that
 * at runtime — which is why nothing here is ever cached.
 *
 * <p>Resource <em>names</em> survive this app's build (only layout file names
 * are obfuscated), so the id lookup works and the structural scan is the
 * fallback for a future release that renames them.
 */
final class HeyboxHostAdapter {

    private static final HeyboxHostAdapter INSTANCE = new HeyboxHostAdapter();

    static HeyboxHostAdapter current() {
        return INSTANCE;
    }

    /** How deep the whole tree is searched for the bar. */
    private static final int MAX_SCAN_DEPTH = 40;

    private static final String BAR_ID_NAME = "rg_main";

    private static final String PAGES_ID_NAME = "fl_container";

    /**
     * Siblings that carry content and must survive the background
     * neutralization: the tips row, the page container and the hidden mid-tab
     * card. The generic area/height rules would leave them alone anyway — this
     * makes it explicit, and it is what the log's {@code made transparent:}
     * lines are checked against.
     */
    private static final String[] PROTECTED_IDS = {
            "vg_tips", "fl_container", "vg_mid_tab", "vg_main_root",
    };

    public String name() {
        return "heybox";
    }

    // --------------------------------------------------------------- locating

    /**
     * The RadioGroup that is the bottom bar, searched across every window the
     * process owns.
     *
     * <p>By name first: {@code getIdentifier("rg_main", "id", pkg)} — this
     * app's resource <em>names</em> survive its build, only file names such as
     * {@code layout/activity_main} → {@code res/R5g.xml} are obfuscated. Then
     * by shape: a group with at least three visible RadioButtons, the lowest
     * one on screen.
     */
    public View findBar(Activity activity, View decor) {
        List<View> roots = new ArrayList<>(globalWindowViews());
        if (decor != null) {
            roots.add(decor.getRootView());
        }
        try {
            String pkg = activity.getPackageName();
            int id = activity.getResources().getIdentifier(BAR_ID_NAME, "id", pkg);
            if (id != 0) {
                for (View root : roots) {
                    View v = root.findViewById(id);
                    if (v instanceof ViewGroup && radioCount((ViewGroup) v) >= 3) {
                        return v;
                    }
                }
            }
        } catch (Throwable t) {
            LiquidGlassModule.log(android.util.Log.WARN,
                    "bar lookup by id failed: " + t);
        }
        View best = null;
        int bestBottom = Integer.MIN_VALUE;
        for (View root : roots) {
            View v = scanForRadioBar(root, 0);
            if (v == null) {
                continue;
            }
            int[] pos = new int[2];
            v.getLocationOnScreen(pos);
            int bottom = pos[1] + v.getHeight();
            if (bottom > bestBottom) {
                bestBottom = bottom;
                best = v;
            }
        }
        return best;
    }

    private static View scanForRadioBar(View v, int depth) {
        if (depth > MAX_SCAN_DEPTH || !(v instanceof ViewGroup)) {
            return null;
        }
        ViewGroup g = (ViewGroup) v;
        if (g instanceof RadioGroup && radioCount(g) >= 3 && g.getHeight() > 0) {
            return g;
        }
        for (int i = 0; i < g.getChildCount(); i++) {
            View found = scanForRadioBar(g.getChildAt(i), depth + 1);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** Visible, laid-out RadioButtons under this group. */
    private static int radioCount(ViewGroup g) {
        int n = 0;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c instanceof RadioButton && c.getVisibility() == View.VISIBLE
                    && c.getWidth() > 0 && c.getHeight() > 0) {
                n++;
            }
        }
        return n;
    }

    /**
     * The container the glass refracts: the pages, never the bar. Xiaoheihe's
     * is {@code fl_container}; if that name ever moves, the largest sibling
     * that does not contain the bar is used.
     */
    public ViewGroup findPages(Activity activity, View decor, View bar) {
        try {
            String pkg = activity.getPackageName();
            int id = activity.getResources().getIdentifier(PAGES_ID_NAME, "id", pkg);
            if (id != 0 && decor != null) {
                View v = decor.findViewById(id);
                if (v instanceof ViewGroup && v != bar && !isAncestor(v, bar)) {
                    return (ViewGroup) v;
                }
            }
        } catch (Throwable ignored) {
        }
        ViewGroup parent = bar.getParent() instanceof ViewGroup
                ? (ViewGroup) bar.getParent() : null;
        ViewGroup best = null;
        View cursor = bar;
        while (parent != null) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                View c = parent.getChildAt(i);
                if (c == cursor || !(c instanceof ViewGroup) || isAncestor(c, bar)) {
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

    // ------------------------------------------------------------------ tabs

    public int tabCount(ViewGroup bar) {
        return TabBarBridge.tabCount(bar);
    }

    public View tabAt(ViewGroup bar, int slot) {
        return TabBarBridge.tabAt(bar, slot);
    }

    /**
     * The app's own switch: {@code RadioGroup.check(id)}. That is the call the
     * app itself uses on every tab tap, so its listener, its fragment
     * transaction and this module's {@code RadioGroup.check} hook all run
     * exactly as they do for a finger tap.
     */
    public boolean switchTo(ViewGroup bar, int slot) {
        if (!(bar instanceof RadioGroup)) {
            return false;
        }
        View item = TabBarBridge.tabAt(bar, slot);
        if (item == null || item.getId() == View.NO_ID) {
            return false;
        }
        ((RadioGroup) bar).check(item.getId());
        return true;
    }

    /**
     * The checked RadioButton's visible slot. Read off the RadioGroup's own
     * answer first, then off the buttons' checked state; the view-state
     * reading every other host uses is the last resort.
     *
     * <p>Never cached: {@code rb_3} ships GONE and the app may show or
     * hide it, so the same checked id can sit in a different slot.
     */
    public int selectedSlot(ViewGroup bar) {
        int slot = TabBarBridge.radioSlot(bar);
        if (slot >= 0) {
            return slot;
        }
        return TabBarBridge.selectedIndex(bar);
    }

    // ------------------------------------------------------------- protected

    /** Named in {@link #PROTECTED_IDS}: never neutralized, whatever it paints. */
    public boolean isProtected(View v) {
        int id = v.getId();
        if (id == View.NO_ID) {
            return false;
        }
        try {
            String name = v.getResources().getResourceEntryName(id);
            for (String p : PROTECTED_IDS) {
                if (p.equals(name)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ---------------------------------------------------------------- accent

    /**
     * Xiaoheihe's selection colour, read by resource name.
     *
     * <p>The bar is monochrome on purpose: the selected tab is
     * {@code color_text_primary_day_night} (day {@code #14191E}, night
     * {@code #E1E2E3}) and the unselected one
     * {@code color_text_tertiary_day_night}. There is no brand accent at all,
     * so probing the labels would only produce a colour the neutral-colour
     * guard then throws away, and the droplet would end up wearing another
     * app's blue. The name survives the build (resource <em>names</em> are not
     * obfuscated in this app, only file names are), and the literal pair is
     * the fallback.
     */
    public int accentColor(ViewGroup bar) {
        try {
            android.content.res.Resources res = bar.getResources();
            String pkg = bar.getContext().getPackageName();
            int id = res.getIdentifier("color_text_primary_day_night", "color", pkg);
            if (id != 0) {
                int c = res.getColor(id, bar.getContext().getTheme());
                if (c != 0) {
                    return c;
                }
            }
        } catch (Throwable ignored) {
        }
        return GlassConfig.isDarkTheme(bar.getContext()) ? 0xFFE1E2E3 : 0xFF14191E;
    }

    public int fallbackAccentColor() {
        return 0xFF14191E;
    }

    /** All window roots in this process (inlined from the
     *  adapter's tree-dump helper, which is not merged). */
    private static List<View> globalWindowViews() {
        List<View> out = new ArrayList<>();
        try {
            Class<?> inspector = Class.forName("android.view.WindowInspector");
            Method m = inspector.getDeclaredMethod("getGlobalWindowViews");
            Object list = m.invoke(null);
            if (list instanceof List) {
                for (Object o : (List<?>) list) {
                    if (o instanceof View) {
                        out.add((View) o);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }
}
