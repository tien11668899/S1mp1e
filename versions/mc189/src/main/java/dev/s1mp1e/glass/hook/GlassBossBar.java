package dev.s1mp1e.glass.hook;

import dev.s1mp1e.client.module.HudGlass;
import dev.s1mp1e.glass.render.GlassProgram;
import dev.s1mp1e.glass.render.GlassRenderer;
import dev.s1mp1e.glass.render.SceneCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.entity.boss.BossStatus;

/**
 * Feature G3 — the boss health bar. 1.8.9 has a SINGLE dragon/wither bar (no colour / multi-bar system), driven
 * by {@link BossStatus}. {@code S1mp1eTransformer} splices {@code if (GlassBossBar.draw()) return;} onto the head
 * of {@code GuiIngame.renderBossHealth}, so this fully replaces the vanilla texture bar.
 *
 * <p>The health fill is the iOS slider blue ({@code 0xFF0A84FF}) as a capsule with round ends; UNDER it sits a
 * concentric liquid-glass capsule 2 px larger on every side with TRUE semicircle ends. The normal glass shader
 * caps its corner at a quarter of the short side, so the true-capsule ends come from the LENS program
 * ({@code glass_lens.fsh}, CORNER_FRAC 1.0) — the same refracting-glass-with-full-capsule-corner variant the
 * slider thumb uses. The blue fill is drawn with {@link GlassRenderer#roundRect} (radius = half the height = a
 * true semicircle). The boss name keeps its vanilla position and shadow.
 *
 * <p><b>Fade-out ghost</b> (26.3 {@code BossGhost}, as on the Ornithe line). When the boss goes (killed, out of range,
 * the timer runs out) vanilla simply stops drawing, so the bar pops. This method runs at the head of
 * {@code renderBossHealth} on every HUD frame, so the first frame without a boss starts a ghost: the same capsule,
 * fill and name, drawn where the bar was, fading out over {@link #OUT_S}.
 */
public final class GlassBossBar {

    private GlassBossBar() {}

    /** iOS systemBlue — the config-slider / boss-fill accent. */
    private static final int FILL = 0xFF0A84FF;
    private static final int BAR_W = 182;
    private static final int BAR_H = 5;
    private static final int BAR_TOP = 12;
    private static final int MARGIN = 2;
    /** How long the ghost of a bar that went away takes to fade out (26.3 BossGhost). */
    private static final float OUT_S = 0.15f;

    /** The last bar drawn (name, fill width) and whether it was drawn on the previous HUD frame. */
    private static String lastName;
    private static int lastFillW;
    private static boolean shownLastFrame;
    /** When the ghost started (System.nanoTime), 0 = no ghost. */
    private static long ghostStart;

    /** @return true when a boss bar exists (and was drawn), so vanilla's own bar is skipped. */
    public static boolean draw() {
        if (BossStatus.bossName == null || BossStatus.statusBarTime <= 0) {
            ghost();
            return false;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return false;
        try {
            --BossStatus.statusBarTime;   // vanilla decrements here; we own the draw now

            ScaledResolution sr = new ScaledResolution(mc);
            int sw = sr.getScaledWidth();
            int k = sw / 2 - BAR_W / 2;
            int fillW = (int) (BossStatus.healthScale * (float) (BAR_W + 1));
            if (fillW < 0) fillW = 0;
            if (fillW > BAR_W) fillW = BAR_W;
            lastName = BossStatus.bossName;
            lastFillW = fillW;
            shownLastFrame = true;
            ghostStart = 0L;

            int cx0 = k - MARGIN, cy0 = BAR_TOP - MARGIN;
            int cx1 = k + BAR_W + MARGIN, cy1 = BAR_TOP + BAR_H + MARGIN;   // 9 px tall -> true capsule

            boolean lens = GlassProgram.ensureReady() && GlassProgram.lensUsable() && SceneCapture.hasBackdrop();
            // Suppress the drop shadow while a screen dims the scene, like the hotbar.
            GlassProgram.setShadowScale(mc.currentScreen != null ? 0f : 1f);
            try {
                if (lens) {
                    // concentric liquid-glass capsule, TRUE semicircle ends (LENS = CORNER_FRAC 1.0)
                    GlassRenderer.lens(cx0, cy0, cx1, cy1, 1.0f, 0f, 0.902f, GlassRenderer.FROST_PANEL);
                } else {
                    HudGlass.glassBox(cx0, cy0, cx1, cy1, 0.9f);
                }
            } finally {
                GlassProgram.setShadowScale(1f);
            }

            // blue health fill, round ends (radius = half the bar height)
            if (fillW > 0) {
                boolean round = GlassProgram.ensureReady() && GlassProgram.roundUsable();
                if (round) {
                    GlassRenderer.roundRect(k, BAR_TOP, k + fillW, BAR_TOP + BAR_H, BAR_H / 2f, FILL);
                } else {
                    HudGlass.roundFill(k, BAR_TOP, fillW, BAR_H, BAR_H / 2, FILL);
                }
            }

            // boss name — vanilla position + shadow (information, unchanged)
            FontRenderer font = mc.fontRendererObj;
            String s = BossStatus.bossName;
            font.drawStringWithShadow(s, (float) (sw / 2 - font.getStringWidth(s) / 2), (float) (BAR_TOP - 10), 0xFFFFFF);
            GlStateManager.color(1f, 1f, 1f, 1f);
        } catch (Throwable t) {
            // fall back to a flat bar so a boss fight never loses its health bar
            try {
                ScaledResolution sr = new ScaledResolution(mc);
                int sw = sr.getScaledWidth();
                int k = sw / 2 - BAR_W / 2;
                int fillW = (int) (BossStatus.healthScale * (float) (BAR_W + 1));
                Gui.drawRect(k - MARGIN, BAR_TOP - MARGIN, k + BAR_W + MARGIN, BAR_TOP + BAR_H + MARGIN, 0x80101014);
                if (fillW > 0) Gui.drawRect(k, BAR_TOP, k + fillW, BAR_TOP + BAR_H, FILL);
                GlStateManager.color(1f, 1f, 1f, 1f);
            } catch (Throwable ignored) {}
        }
        return true;
    }

    /** No boss this frame: start the ghost if there was one last frame, and draw it while it fades. */
    private static void ghost() {
        long now = System.nanoTime();
        if (shownLastFrame) {
            shownLastFrame = false;
            ghostStart = now;
        }
        if (ghostStart == 0L || lastName == null) return;
        float t = (now - ghostStart) / 1.0e9f / OUT_S;
        if (t >= 1f) {
            ghostStart = 0L;
            return;
        }
        float a = 1f - t;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return;
        try {
            int sw = new ScaledResolution(mc).getScaledWidth();
            int k = sw / 2 - BAR_W / 2;
            int cx0 = k - MARGIN, cy0 = BAR_TOP - MARGIN;
            int cx1 = k + BAR_W + MARGIN, cy1 = BAR_TOP + BAR_H + MARGIN;
            boolean lens = GlassProgram.ensureReady() && GlassProgram.lensUsable() && SceneCapture.hasBackdrop();
            GlassProgram.setShadowScale(mc.currentScreen != null ? 0f : a);
            try {
                if (lens) GlassRenderer.lens(cx0, cy0, cx1, cy1, 1.0f, 0f, 0.902f * a, GlassRenderer.FROST_PANEL);
                else HudGlass.glassBox(cx0, cy0, cx1, cy1, 0.9f * a);
            } finally {
                GlassProgram.setShadowScale(1f);
            }
            int alpha = Math.round(255f * a) & 0xFF;
            if (lastFillW > 0) {
                int fill = alpha << 24 | (FILL & 0xFFFFFF);
                if (GlassProgram.ensureReady() && GlassProgram.roundUsable()) {
                    GlassRenderer.roundRect(k, BAR_TOP, k + lastFillW, BAR_TOP + BAR_H, BAR_H / 2f, fill);
                } else {
                    HudGlass.roundFill(k, BAR_TOP, lastFillW, BAR_H, BAR_H / 2, fill);
                }
            }
            if (alpha >= 4) {
                FontRenderer font = mc.fontRendererObj;
                font.drawStringWithShadow(lastName, (float) (sw / 2 - font.getStringWidth(lastName) / 2),
                        (float) (BAR_TOP - 10), alpha << 24 | 0xFFFFFF);
            }
            GlStateManager.color(1f, 1f, 1f, 1f);
        } catch (Throwable t2) {
            ghostStart = 0L;   // a ghost is decoration: drop it rather than retry every frame
        }
    }
}
