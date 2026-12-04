package dev.s1mp1e.o.glass.hook;

import dev.s1mp1e.o.client.module.HudGlass;
import dev.s1mp1e.o.glass.render.GlassCorners;
import dev.s1mp1e.o.glass.render.GlassProgram;
import dev.s1mp1e.o.glass.render.GlassRenderer;
import net.minecraft.client.render.platform.GlStateManager;

/**
 * 1.8.9's toast — the "Achievement get!" / tutorial popup ({@code ToastGui}, MCP {@code GuiAchievement}) — as a
 * liquid-glass card, like 26.3's {@code ToastGlassMixin} and mc1122's {@code GlassToast}. {@code ToastGlassMixin} wraps
 * the popup's one frame blit ({@code drawTexture(x, y, 96, 202, 160, 32)} from {@code achievement_background.png}); the
 * card is drawn at the same rect, inside the popup's own slide translation, so it slides with it. The icon, title and
 * description draw on top unchanged. A faint grey scrim keeps the text readable on bright terrain.
 */
public final class GlassToast {

    private GlassToast() {}

    /** Grey readability scrim over the card. */
    private static final int SCRIM = 0x30101018;

    /** @return true when the card was drawn (vanilla's frame blit is then skipped). */
    public static boolean card(int x, int y, int w, int h) {
        if (w <= 0 || h <= 0) return false;
        try {
            HudGlass.glassTile(x, y, x + w, y + h, 0.92f);   // glass, or its flat rounded fallback
            if (GlassProgram.ensureReady() && GlassProgram.roundUsable()) {
                GlassRenderer.roundRect(x, y, x + w, y + h, GlassCorners.radiusPx(w, h), SCRIM);
            }
            GlStateManager.color4f(1f, 1f, 1f, 1f);
            return true;
        } catch (Throwable t) {
            return false;   // the vanilla frame then draws
        }
    }
}
