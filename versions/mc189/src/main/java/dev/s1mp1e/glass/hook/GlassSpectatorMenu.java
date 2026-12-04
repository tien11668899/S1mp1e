package dev.s1mp1e.glass.hook;

import dev.s1mp1e.glass.render.GlassProgram;
import dev.s1mp1e.glass.render.GlassRenderer;
import dev.s1mp1e.glass.render.SceneCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiSpectator;
import net.minecraft.client.renderer.GlStateManager;

/**
 * allglass #20 (26.3 {@code SpritePathGlassMixin}, spectators only): the spectator menu — the hotbar-like bar a spectator
 * gets with the number keys or the wheel — drawn as the glass hotbar instead of vanilla's {@code widgets.png} sprite: a
 * frosted strip with capsule ends, and the selected slot as the hotbar's lifted glass square. {@code
 * GlassExtrasTransformer} passes the page method's alpha to {@link #alpha} at its head and swaps its two
 * {@code drawTexturedModalRect(FFIIII)} blits — the 182 × 22 bar at (centerX − 91, y) and the 24 × 22 selection at
 * (centerX − 92 + 20 · selected, y − 1) — for {@link #blit}. Without a world backdrop this frame vanilla's sprites draw.
 */
public final class GlassSpectatorMenu {

    private GlassSpectatorMenu() {}

    private static float alpha = 1f;

    /** The menu's fade alpha, from the page method's {@code float} argument. */
    public static void alpha(float a) {
        alpha = a;
    }

    /** Replaces {@code gui.drawTexturedModalRect(x, y, u, v, w, h)} for the bar ({@code v == 0}) and the selection. */
    public static void blit(GuiSpectator gui, float x, float y, int u, int v, int w, int h) {
        try {
            if (SceneCapture.hasBackdrop() && GlassProgram.ensureReady() && GlassProgram.usable()) {
                float a = Math.max(0f, Math.min(1f, alpha));
                boolean dim = Minecraft.getMinecraft().currentScreen != null;
                if (dim) GlassProgram.setShadowScale(0f);
                try {
                    if (v == 0) {   // the bar: frosted strip, capsule ends (the glass hotbar's base)
                        GlassRenderer.glass(x, y, x + w, y + h, GlassRenderer.PAD_PILL, 1.0f, 0f, a, GlassRenderer.FROST_PANEL);
                    } else {        // the selection: the hotbar's 18 x 18 lifted glass square, centred on the slot
                        float cx = x + w / 2f, top = y + 3f;
                        GlassRenderer.glass(cx - 9f, top, cx + 9f, top + 18f, 6f, 1.0f, 0.12f, a, GlassRenderer.FROST_NONE);
                    }
                } finally {
                    if (dim) GlassProgram.setShadowScale(1f);
                }
                GlStateManager.enableBlend();
                GlStateManager.color(1f, 1f, 1f, a);   // what vanilla had set for the icons that follow
                return;
            }
        } catch (Throwable ignored) {
            // fall through to the vanilla sprite
        }
        gui.drawTexturedModalRect(x, y, u, v, w, h);
    }
}
