package dev.s1mp1e.glass.hook;

import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.glass.render.GlassCorners;
import net.minecraft.client.gui.GuiSlot;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * allglass #4 — the list's selected row becomes a liquid-glass capsule (hotbar corner radius, lift .81) instead of
 * vanilla's grey outline + black inset. The coremod redirects the {@code isSelected(j)} call inside
 * {@code GuiSlot.drawSelectionBox} to {@link #selected}: we paint the capsule for the genuinely-selected row (queried
 * through the real {@code isSelected}) and ALWAYS return {@code false}, so vanilla's selection quad is never built —
 * which sidesteps the stale-{@code BufferBuilder} corruption that biting into a filled buffer would cause (spec trap
 * #2). The capsule is drawn once a frame, before the first visible row's {@code drawSlot}, so every row's icon and
 * text land on top of it, and it glides between rows ({@link #selected}).
 */
public final class SelectionGlassHook {

    private SelectionGlassHook() {}

    private static Method mIsSelected, mListWidth;
    private static Field fHeaderPad, fAmount;
    private static boolean resolved;

    /** Glide time constant (26.3 SelectionListGlide {@code LG_TAU}). */
    private static final float TAU = 0.07f;

    /**
     * Per list: the eased capsule position (a row index in content space, NaN = none), this frame's target, the selected
     * row seen while the rows were painted, the last row index painted (rows run upward from the top every frame, so an
     * index at or below the last one starts a new frame) and when the position last moved.
     */
    private static final class Glide {
        float pos = Float.NaN;
        int target = -1, seen = -1, lastIndex = Integer.MAX_VALUE;
        long ns;
    }

    private static final java.util.Map<GuiSlot, Glide> GLIDES = new java.util.WeakHashMap<GuiSlot, Glide>();

    /**
     * Called for every visible row (the coremod's redirect of {@code isSelected(j)} in {@code drawSelectionBox}); the
     * capsule is painted once a frame, at the first visible row (so every row's icon and text land on top of it), at a
     * position that eases toward the selected row (26.3 {@code SelectionListGlideMixin}, as on the Ornithe line): it
     * glides between rows when the selection changes and stays glued to the content while the list scrolls. A selection
     * first seen (the list just opened, the row scrolled back into view) appears in place. Always returns false, so
     * vanilla never draws its own selection quad.
     */
    public static boolean selected(GuiSlot slot, int index) {
        try {
            resolve();
            if (slot == null || mIsSelected == null) return false;
            boolean sel = (Boolean) mIsSelected.invoke(slot, index);
            Glide g = GLIDES.get(slot);
            if (g == null) GLIDES.put(slot, g = new Glide());
            if (index <= g.lastIndex) {                 // first visible row of a new frame
                g.target = g.seen;                      // the row seen selected during the previous frame
                g.seen = -1;
                step(g, slot.slotHeight);
                if (!Float.isNaN(g.pos)) capsule(slot, g.pos);
            }
            g.lastIndex = index;
            if (sel) {
                g.seen = index;
                if (Float.isNaN(g.pos)) {               // nothing drawn yet: appear in place, this frame
                    g.pos = index;
                    g.target = index;
                    g.ns = System.nanoTime();
                    capsule(slot, index);
                }
            }
        } catch (Throwable ignored) {
            // leave the row un-highlighted rather than crash the list; vanilla box stays suppressed either way
        }
        return false;   // vanilla never draws its own selection quad
    }

    private static void step(Glide g, int slotHeight) {
        if (g.target < 0) {                             // nothing selected (or the selection is off screen)
            g.pos = Float.NaN;
            return;
        }
        long now = System.nanoTime();
        if (Float.isNaN(g.pos)) {
            g.pos = g.target;
        } else {
            float dt = g.ns == 0L ? 1f / 60f : Math.min(0.05f, (now - g.ns) / 1.0e9f);
            g.pos += (g.target - g.pos) * (1f - (float) Math.exp(-dt / TAU));
            if (Math.abs(g.target - g.pos) * Math.max(1, slotHeight) < 0.1f) g.pos = g.target;
        }
        g.ns = now;
    }

    /** The glass capsule for (fractional) row {@code row}, with vanilla's row geometry; rows off the list are skipped. */
    private static void capsule(GuiSlot slot, float row) throws Exception {
        int slotHeight = slot.slotHeight;
        int headerPad = fHeaderPad != null ? fHeaderPad.getInt(slot) : 0;
        int listWidth = mListWidth != null ? (Integer) mListWidth.invoke(slot) : 220;
        float amount = fAmount != null ? fAmount.getFloat(slot) : 0f;

        // Vanilla row-top maths from drawSelectionBox: insideTop = top + 4 - amountScrolled.
        float insideTop = slot.top + 4 - (int) amount;
        float k = insideTop + row * slotHeight + headerPad;    // row top
        int l = slotHeight - 4;                                 // row inner height
        if (k > slot.bottom || k + l < slot.top) return;        // vanilla's own row cull
        int i1 = slot.left + (slot.width / 2 - listWidth / 2);
        int j1 = slot.left + slot.width / 2 + listWidth / 2;

        float x0 = i1, y0 = k - 2, x1 = j1, y1 = k + l + 2;
        GlassWidgets.capsule(x0, y0, x1, y1,
                GlassCorners.hotbarCorner(x1 - x0, y1 - y0), 0.81f, 1.0f, true);
    }

    private static void resolve() {
        if (resolved) return;
        resolved = true;
        for (String n : new String[]{"isSelected", "func_148131_a"}) {
            try { mIsSelected = GuiSlot.class.getDeclaredMethod(n, int.class); mIsSelected.setAccessible(true); break; }
            catch (NoSuchMethodException ignored) {}
        }
        for (String n : new String[]{"amountScrolled", "field_148169_q"}) {
            try { fAmount = GuiSlot.class.getDeclaredField(n); fAmount.setAccessible(true); break; }
            catch (NoSuchFieldException ignored) {}
        }
        for (String n : new String[]{"getListWidth", "func_148139_c"}) {
            try { mListWidth = GuiSlot.class.getDeclaredMethod(n); mListWidth.setAccessible(true); break; }
            catch (NoSuchMethodException ignored) {}
        }
        for (String n : new String[]{"headerPadding", "field_148160_j"}) {
            try { fHeaderPad = GuiSlot.class.getDeclaredField(n); fHeaderPad.setAccessible(true); break; }
            catch (NoSuchFieldException ignored) {}
        }
    }
}
