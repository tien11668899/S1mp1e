package dev.s1mp1e.glass.render;

import dev.s1mp1e.client.gui.GlassWidgets;

/**
 * An ambient clip for a sub-tree of GUI drawing that must be clipped as a whole — the recipe book sliding out from
 * behind the inventory ({@link RecipeBookSlide}). The 1.12.2 counterpart of 26.3's {@code GuiAmbient} (clip only: this
 * line has no scoped GUI alpha).
 *
 * <p>Vanilla draws simply follow the GL scissor. The mod's own nested clips do not: {@link GlassWidgets#beginScissor}
 * REPLACES the scissor box and {@link GlassWidgets#endScissor} switches scissoring off — the search field's typing
 * animation ({@code TypingAnim}, inside the book) does both, which would leak the field's text over the inventory and
 * drop the clip for the rest of the book. So while an ambient clip is set, {@code beginScissor} intersects with it and
 * {@code endScissor} restores it instead of disabling. Outside such a window this class is a no-op. GUI px, absolute
 * (glScissor ignores the model-view). Render thread only; not nestable.
 */
public final class GuiAmbient {
    private GuiAmbient() {}

    private static float[] clip;

    /** Start clipping everything to the absolute GUI rect (x0, y0)–(x1, y1). Pair with {@link #clear}. */
    public static void clip(float x0, float y0, float x1, float y1) {
        clip = null;
        GlassWidgets.beginScissor(x0, y0, x1, y1);
        clip = new float[] { x0, y0, x1, y1 };
    }

    /** End the ambient clip (scissoring off). */
    public static void clear() {
        if (clip == null) return;
        clip = null;
        GlassWidgets.endScissor();
    }

    /** The ambient clip rect {x0, y0, x1, y1} in GUI px, or null when none is set. */
    public static float[] current() {
        return clip;
    }

    /** A nested scissor ended: re-apply the ambient clip. False when there is none (scissoring goes off). */
    public static boolean restore() {
        float[] c = clip;
        if (c == null) return false;
        GlassWidgets.beginScissor(c[0], c[1], c[2], c[3]);
        return true;
    }
}
