package dev.s1mp1e.o.glass.hook;

import dev.s1mp1e.o.client.gui.GlassWidgets;
import dev.s1mp1e.o.glass.render.GlassCorners;
import net.minecraft.client.gui.widget.ListWidget;

/**
 * allglass #4 — the list's selected row becomes a liquid-glass capsule (hotbar corner radius, lift .81) instead of
 * vanilla's grey outline + black inset. The {@code ListWidgetMixin} wraps the {@code isEntrySelected(j)} call inside
 * {@code ListWidget.renderList} (MCP {@code drawSelectionBox}): it hands us the REAL selected flag, we paint the
 * capsule for the genuinely-selected row, and the wrapper ALWAYS returns {@code false}, so vanilla's selection quad is
 * never built — which sidesteps the stale-{@code BufferBuilder} corruption that biting into a filled buffer would
 * cause (spec trap #2). The capsule is drawn once a frame, before the first visible row's {@code renderEntry}, so every
 * row's icon and text land on top of it, and it glides between rows ({@link #paint}).
 *
 * <p>Geometry matches vanilla {@code renderList}: the caller passes {@code y = minY + 4 - scrollAmount} and the row top
 * is {@code k = y + index*entryHeight + headerHeight}; the quad spans {@code k-2 .. k+l+2} where {@code l =
 * entryHeight - 4}, across {@code minX + width/2 ± getRowWidth()/2}. All fields are reachable via the access widener
 * (minX/minY/entryHeight/headerHeight/scrollAmount) or public (getRowWidth).
 */
public final class SelectionGlassHook {

    private SelectionGlassHook() {}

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

    private static final java.util.Map<ListWidget, Glide> GLIDES = new java.util.WeakHashMap<ListWidget, Glide>();

    /**
     * Called for every visible row before it is drawn, with its real selected flag; the caller suppresses the vanilla
     * quad. The capsule is painted once a frame, at the first visible row (so every row's icon and text land on top of
     * it), at a position that eases toward the selected row (26.3 {@code SelectionListGlideMixin}): it glides between
     * rows when the selection changes and stays glued to the content while the list scrolls. A selection first seen
     * (the list just opened, the row scrolled back into view) appears in place.
     */
    public static void paint(ListWidget slot, int index, boolean sel) {
        if (slot == null) return;
        try {
            Glide g = GLIDES.get(slot);
            if (g == null) GLIDES.put(slot, g = new Glide());
            if (index <= g.lastIndex) {                 // first visible row of a new frame
                g.target = g.seen;                      // the row seen selected during the previous frame
                g.seen = -1;
                step(g, slot.entryHeight);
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
            // leave the row un-highlighted rather than crash the list; the vanilla quad stays suppressed either way
        }
    }

    private static void step(Glide g, int entryHeight) {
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
            if (Math.abs(g.target - g.pos) * Math.max(1, entryHeight) < 0.1f) g.pos = g.target;
        }
        g.ns = now;
    }

    /** The glass capsule for (fractional) row {@code row}, with vanilla's row geometry; rows off the list are skipped. */
    private static void capsule(ListWidget slot, float row) {
        int entryHeight = slot.entryHeight;
        int headerHeight = slot.headerHeight;
        int listWidth = slot.getRowWidth();
        float amount = slot.scrollAmount;

        float insideTop = slot.minY + 4 - (int) amount;          // vanilla: l = minY + 4 - scrollAmount
        float k = insideTop + row * entryHeight + headerHeight;  // row top
        int l = entryHeight - 4;                                 // row inner height
        if (k > slot.maxY || k + l < slot.minY) return;          // vanilla's own row cull
        int i1 = slot.minX + (slot.width / 2 - listWidth / 2);
        int j1 = slot.minX + slot.width / 2 + listWidth / 2;

        float x0 = i1, y0 = k - 2, x1 = j1, y1 = k + l + 2;
        GlassWidgets.capsule(x0, y0, x1, y1,
                GlassCorners.cornerKnob(x1 - x0, y1 - y0), 0.81f, 1.0f, true);
    }
}
