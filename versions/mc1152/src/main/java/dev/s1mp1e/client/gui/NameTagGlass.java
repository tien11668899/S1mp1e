package dev.s1mp1e.client.gui;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.s1mp1e.glass.render.GlassCorners;
import dev.s1mp1e.glass.render.GlassProgram;
import dev.s1mp1e.glass.render.GlassRenderer;
import dev.s1mp1e.glass.render.SceneCapture;
import java.util.ArrayList;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.util.math.Matrix4f;
import net.minecraft.client.util.math.Vector4f;

/**
 * REAL refractive liquid-glass entity / player name-tag backdrop (the {@code NameTags} module's {@code Glass} mode),
 * 1.15.2 port of 26.x / 1.18.2's {@code NameTagGlass}.
 *
 * <p><b>Why this exists.</b> Name tags live in WORLD space, but the mod's refraction pipeline is GUI space: a glass
 * element refracts the per-frame "world-only" backdrop grabbed when the HUD starts. To make the plate truly refract the
 * terrain behind it, the whole tag is moved to the HUD stage: {@link #beginFrame} stores this frame's projection
 * ({@code WorldRenderer.render} HEAD); {@link #capture}, from the label hook in Glass mode, projects the vanilla plate's
 * four corners through {@code projection * pose} to a GUI rect and the hook cancels the vanilla label; {@link #render},
 * from the HUD pass ({@code HudDispatch}), draws a refractive glass panel per rect and the name on top, far tags first.
 *
 * <p><b>1.15.2.</b> The entity pose is built on the {@code MatrixStack} that already carries the camera rotation, so
 * the clip transform is {@code projection * pose}. Labels are plain Strings (formatting codes kept), the HUD pass has no
 * MatrixStack (fixed-function matrices through {@code RenderSystem}), and every font is its own {@link TextRenderer}:
 * the name is drawn with the name-tag font tier that matches its projected size ({@link NameTagFont#guiRenderer}).
 *
 * <p><b>Fair play.</b> Only labels vanilla is about to draw reach {@link #capture} (its own distance / visibility rules
 * already passed); a sneaking entity's depth-tested label and a zero-opacity plate are left to vanilla; nothing extra is
 * read about the entity.
 */
public final class NameTagGlass {

    private NameTagGlass() {}

    private static final boolean DEBUG = Boolean.getBoolean("s1mp1e.nametag.debug");

    /** The vanilla plate's local rect relative to the label's (x, y): x - 1 .. x + width, y - 1 .. y + 9. */
    private static final float PAD_L = 1f, PAD_T = 1f, PAD_B = 9f;
    private static final float LOCAL_H = PAD_T + PAD_B;   // 10

    private static Matrix4f proj;

    private static final class Tag {
        final float x0, y0, x1, y1, depth;
        final String text;
        Tag(float x0, float y0, float x1, float y1, float depth, String text) {
            this.x0 = x0; this.y0 = y0; this.x1 = x1; this.y1 = y1; this.depth = depth; this.text = text;
        }
    }

    private static final ArrayList<Tag> TAGS = new ArrayList<Tag>();

    /** Once per frame (at {@code WorldRenderer.render} HEAD): store this frame's projection, drop last frame's tags. */
    public static void beginFrame(Matrix4f projection) {
        TAGS.clear();
        proj = projection == null ? null : projection.copy();
    }

    /** Project the vanilla plate to a GUI rect and record it; true when the caller may cancel the vanilla label. */
    public static boolean capture(Matrix4f pose, float tx, float ty, String s) {
        if (proj == null || pose == null || s == null || s.isEmpty()) return false;
        MinecraftClient mc = MinecraftClient.getInstance();
        float w = mc.textRenderer.getStringWidth(s);
        float lx0 = tx - PAD_L, ly0 = ty - PAD_T, lx1 = tx + w, ly1 = ty + PAD_B;
        int gw = mc.getWindow().getScaledWidth(), gh = mc.getWindow().getScaledHeight();

        Matrix4f mvp = proj.copy();
        mvp.multiply(pose);
        float sx0 = Float.MAX_VALUE, sy0 = Float.MAX_VALUE, sx1 = -Float.MAX_VALUE, sy1 = -Float.MAX_VALUE;
        float[][] corners = { {lx0, ly0}, {lx1, ly0}, {lx1, ly1}, {lx0, ly1} };
        for (float[] c : corners) {
            Vector4f v = new Vector4f(c[0], c[1], 0f, 1f);
            v.transform(mvp);
            if (v.getW() <= 1e-4f) return false;   // behind the camera
            float sx = (v.getX() / v.getW() * 0.5f + 0.5f) * gw;
            float sy = (1f - (v.getY() / v.getW() * 0.5f + 0.5f)) * gh;
            sx0 = Math.min(sx0, sx); sy0 = Math.min(sy0, sy); sx1 = Math.max(sx1, sx); sy1 = Math.max(sy1, sy);
        }
        if (sx1 - sx0 < 0.5f || sy1 - sy0 < 0.5f) return false;
        Vector4f ctr = new Vector4f((lx0 + lx1) * 0.5f, (ly0 + ly1) * 0.5f, 0f, 1f);
        ctr.transform(mvp);
        if (DEBUG) System.out.println("[S1mp1e][NTG] '" + s + "' rect=" + sx0 + "," + sy0 + " -> " + sx1 + "," + sy1);
        TAGS.add(new Tag(sx0, sy0, sx1, sy1, ctr.getW(), s));
        return true;
    }

    /** HUD pass: draw the recorded tags as refractive glass + text, far first, then clear. */
    public static void render() {
        if (TAGS.isEmpty()) return;
        try {
            TAGS.sort((a, b) -> Float.compare(b.depth, a.depth));
            TextRenderer base = MinecraftClient.getInstance().textRenderer;
            for (Tag t : TAGS) {
                float w = t.x1 - t.x0, h = t.y1 - t.y0;
                if (w <= 0f || h <= 0f) continue;
                float px = h * 0.32f, py = h * 0.10f;
                plate(t.x0 - px, t.y0 - py, t.x1 + px, t.y1 + py);

                float ts = h / LOCAL_H;
                TextRenderer font = NameTagFont.guiRenderer(base, ts);
                float tw = font.getStringWidth(t.text) * ts;
                float th = GlassFont.height() * ts;
                float cx = (t.x0 + t.x1) * 0.5f, cy = (t.y0 + t.y1) * 0.5f;
                RenderSystem.pushMatrix();
                try {
                    RenderSystem.translatef(cx - tw * 0.5f, cy - th * 0.5f, 0f);
                    RenderSystem.scalef(ts, ts, 1f);
                    font.draw(t.text, 0f, 0f, 0xFFFFFFFF);   // no shadow (global rule); colour codes in the name apply
                } finally {
                    RenderSystem.popMatrix();
                }
            }
        } catch (Throwable ignored) {
            // one bad frame never breaks the HUD
        } finally {
            TAGS.clear();
        }
    }

    /**
     * The name tags' glass around a vanilla-sized plate rect (GUI px), with an alpha for {@link TntCountdown}'s fades:
     * grown by 32 % of its height left and right and 10 % top and bottom, as {@link #render} grows each tag's plate,
     * then {@link #plate}'s glass, hotbar corner and 0.14 scrim (a frosted dark fill without the glass program).
     */
    static void glassPlate(float x0, float y0, float x1, float y1, float alpha) {
        float h = y1 - y0;
        float px = h * 0.32f, py = h * 0.10f;
        float gx0 = x0 - px, gy0 = y0 - py, gx1 = x1 + px, gy1 = y1 + py;
        float w = gx1 - gx0, gh = gy1 - gy0;
        float r = Math.min(GlassCorners.HOTBAR_RADIUS, Math.min(w, gh) * 0.5f);
        if (GlassProgram.usable() && SceneCapture.hasBackdrop()) {
            GlassRenderer.glass(gx0, gy0, gx1, gy1, GlassRenderer.PAD_PANEL, GlassCorners.cornerFrac(w, gh, r), 0f, alpha,
                    GlassRenderer.FROST_PANEL);
            if (GlassProgram.roundUsable()) GlassRenderer.roundRect(gx0, gy0, gx1, gy1, r, (Math.round(36 * alpha) << 24) | 0x1C1C1E);
            return;
        }
        if (GlassProgram.roundUsable()) GlassRenderer.roundRect(gx0, gy0, gx1, gy1, r, (Math.round(148 * alpha) << 24) | 0x1C1C1E);
    }

    /** The glass plate: refraction + frost from the glass program and a 0.14 scrim; a frosted fill without a backdrop. */
    private static void plate(float x0, float y0, float x1, float y1) {
        float w = x1 - x0, h = y1 - y0;
        float r = Math.min(GlassCorners.HOTBAR_RADIUS, Math.min(w, h) * 0.5f);
        if (GlassProgram.usable() && SceneCapture.hasBackdrop()) {
            GlassRenderer.glass(x0, y0, x1, y1, GlassRenderer.PAD_PANEL, GlassCorners.cornerFrac(w, h, r), 0f, 1f,
                    GlassRenderer.FROST_PANEL);
            if (GlassProgram.roundUsable()) GlassRenderer.roundRect(x0, y0, x1, y1, r, (36 << 24) | 0x1C1C1E);
            return;
        }
        if (GlassProgram.roundUsable()) GlassRenderer.roundRect(x0, y0, x1, y1, r, (148 << 24) | 0x1C1C1E);
    }
}
