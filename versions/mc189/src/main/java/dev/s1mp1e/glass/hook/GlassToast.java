package dev.s1mp1e.glass.hook;

import dev.s1mp1e.client.module.HudGlass;
import dev.s1mp1e.glass.render.GlassCorners;
import dev.s1mp1e.glass.render.GlassProgram;
import dev.s1mp1e.glass.render.GlassRenderer;
import net.minecraft.client.gui.achievement.GuiAchievement;
import net.minecraft.client.renderer.GlStateManager;

/**
 * 1.8.9's toast — the "Achievement get!" / tutorial popup ({@code GuiAchievement}) — as a liquid-glass card, like 26.3's
 * {@code ToastGlassMixin}, mc1122's {@code GlassToast} and the Ornithe line. {@code GlassExtrasTransformer} swaps the
 * popup's one frame blit in {@code updateAchievementWindow} ({@code drawTexturedModalRect(x, y, 96, 202, 160, 32)} from
 * {@code achievement_background.png}) for {@link #frame}; the card is drawn at the same rect, inside the popup's own slide
 * translation, so it slides with it. The icon, title and description draw on top unchanged. A faint grey scrim keeps
 * the text readable on bright terrain.
 */
public final class GlassToast {

    private GlassToast() {}

    /** Grey readability scrim over the card. */
    private static final int SCRIM = 0x30101018;

    /** Replaces {@code gui.drawTexturedModalRect(x, y, u, v, w, h)}: the glass card, or the vanilla frame on failure. */
    public static void frame(GuiAchievement gui, int x, int y, int u, int v, int w, int h) {
        try {
            if (w > 0 && h > 0) {
                HudGlass.glassTile(x, y, x + w, y + h, 0.92f);   // glass, or its flat rounded fallback
                if (GlassProgram.ensureReady() && GlassProgram.roundUsable()) {
                    GlassRenderer.roundRect(x, y, x + w, y + h, GlassCorners.radiusPx(w, h), SCRIM);
                }
                GlStateManager.color(1f, 1f, 1f, 1f);
                return;
            }
        } catch (Throwable ignored) {
            // fall through to the vanilla frame
        }
        try {
            gui.drawTexturedModalRect(x, y, u, v, w, h);
        } catch (Throwable ignored) {}
    }
}
