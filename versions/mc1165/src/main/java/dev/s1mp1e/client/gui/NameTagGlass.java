package dev.s1mp1e.client.gui;

import dev.s1mp1e.glass.render.GlassCorners;
import dev.s1mp1e.glass.render.GlassProgram;
import dev.s1mp1e.glass.render.GlassRenderer;
import dev.s1mp1e.glass.render.SceneCapture;
import java.util.ArrayList;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.text.Text;
import net.minecraft.util.math.Matrix4f;
import net.minecraft.util.math.Vector4f;

/**
 * REAL refractive liquid-glass entity / player name-tag backdrop (the {@code NameTags} module's {@code Glass} mode),
 * 1.16.5 port of 26.x / 1.18.2's {@code NameTagGlass}.
 *
 * <p><b>Why this exists.</b> Name tags live in WORLD space, but the mod's refraction pipeline is GUI space: a glass
 * element refracts the per-frame "world-only" backdrop grabbed when the HUD starts (before any HUD is drawn). A tint of
 * the vanilla world-space plate can only ever be flat; to make the plate truly refract the terrain behind it, the whole
 * tag is moved to the HUD stage:
 * <ol>
 *   <li>{@link #beginFrame} stores this frame's projection (captured at {@code WorldRenderer.render} HEAD) and clears
 *       last frame's tags.</li>
 *   <li>{@link #capture} is called from the name-tag render hook ({@code EntityRenderer.renderLabelIfPresent} HEAD) in
 *       Glass mode: it projects the vanilla plate's four local corners through {@code projection * pose} to a GUI-scaled
 *       screen rect, records it, and the hook then CANCELS the vanilla label — so that spot of the backdrop grab is
 *       clean terrain, no vanilla plate or text.</li>
 *   <li>{@link #render} is called from the HUD pass (after the vanilla HUD, the world backdrop already grabbed): a real
 *       refractive glass panel over each recorded rect, the name text crisp on top, far tags first.</li>
 * </ol>
 *
 * <p><b>1.16.5 transform note.</b> As on 1.18.2 the entity pose is built on the {@code MatrixStack} that already carries
 * the camera rotation (renderWorld rotates it before {@code WorldRenderer.render}), so the clip transform is
 * {@code projection * pose}; {@code Matrix4f} is Mojang's ({@code copy} + {@code multiply}) and {@code Vector4f.transform}.
 * The name is drawn in the name-tag font tier that matches its projected size ({@link NameTagFont#guiText}).
 *
 * <p><b>Fair play.</b> Only labels vanilla is about to draw reach {@link #capture} (its own distance / visibility rules
 * already passed); a sneaking entity's depth-tested label and a zero-opacity plate are left to vanilla; nothing extra is
 * read about the entity.
 */
public final class NameTagGlass {

    private NameTagGlass() {}

    /** Diagnostic logging for projection alignment; a plain getBoolean, never forced on. */
    private static final boolean DEBUG = Boolean.getBoolean("s1mp1e.nametag.debug");

    /** The vanilla name-tag background's local-space rect relative to the label's (x, y): the TextRenderer background
     *  quad spans left = x - 1, top = y - 1, right = x + width, bottom = y + 9. */
    private static final float PAD_L = 1f, PAD_T = 1f, PAD_B = 9f;

    /** Local plate height in font units (top pad 1 + line 9) — used to scale the on-screen text to the projected plate. */
    private static final float LOCAL_H = PAD_T + PAD_B;   // 10

    /** This frame's world projection, captured at WorldRenderer.render HEAD. */
    private static Matrix4f proj;

    private static final class Tag {
        final float x0, y0, x1, y1;   // GUI-scaled screen AABB
        final float depth;            // clip w at the plate centre: bigger = farther
        final String text;
        final int rgb;
        Tag(float x0, float y0, float x1, float y1, float depth, String text, int rgb) {
            this.x0 = x0; this.y0 = y0; this.x1 = x1; this.y1 = y1; this.depth = depth; this.text = text; this.rgb = rgb;
        }
    }

    private static final ArrayList<Tag> TAGS = new ArrayList<Tag>();

    /** Once per frame (at {@code WorldRenderer.render} HEAD): store this frame's projection, drop last frame's tags. */
    public static void beginFrame(Matrix4f projection) {
        TAGS.clear();
        proj = projection == null ? null : projection.copy();
    }

    /**
     * Project the vanilla plate for a name tag to a GUI-scaled screen rect and record it. Returns {@code true} when a
     * valid on-screen rect was produced (the caller then cancels the vanilla label); {@code false} leaves the vanilla
     * tag untouched (no projection this frame, behind the camera, or empty text).
     */
    public static boolean capture(Matrix4f pose, float tx, float ty, Text text, int rgb) {
        if (proj == null || pose == null || text == null) return false;
        String s = text.getString();
        if (s.isEmpty()) return false;

        MinecraftClient mc = MinecraftClient.getInstance();
        float w = mc.textRenderer.getWidth(text);
        float lx0 = tx - PAD_L, ly0 = ty - PAD_T;
        float lx1 = tx + w,     ly1 = ty + PAD_B;
        int gw = mc.getWindow().getScaledWidth();
        int gh = mc.getWindow().getScaledHeight();

        Matrix4f mvp = proj.copy();
        mvp.multiply(pose);
        float[] r = projectRect(mvp, lx0, ly0, lx1, ly1, gw, gh);
        if (r == null) return false;
        if (DEBUG) System.out.println("[S1mp1e][NTG] '" + s + "' gui=" + gw + "x" + gh + " rect=" + r[0] + "," + r[1]
                + " -> " + r[2] + "," + r[3] + " w=" + r[4]);
        if (r[2] - r[0] < 0.5f || r[3] - r[1] < 0.5f) return false;
        TAGS.add(new Tag(r[0], r[1], r[2], r[3], r[4], s, rgb & 0xFFFFFF));
        return true;
    }

    /** Project the local rect's four corners; returns {x0,y0,x1,y1, depth} GUI-scaled, or null if behind the camera. */
    private static float[] projectRect(Matrix4f mvp, float lx0, float ly0, float lx1, float ly1, int gw, int gh) {
        float sx0 = Float.MAX_VALUE, sy0 = Float.MAX_VALUE, sx1 = -Float.MAX_VALUE, sy1 = -Float.MAX_VALUE;
        float[][] corners = { {lx0, ly0}, {lx1, ly0}, {lx1, ly1}, {lx0, ly1} };
        for (float[] c : corners) {
            Vector4f v = new Vector4f(c[0], c[1], 0f, 1f);
            v.transform(mvp);
            if (v.getW() <= 1e-4f) return null;
            float sx = (v.getX() / v.getW() * 0.5f + 0.5f) * gw;
            float sy = (1f - (v.getY() / v.getW() * 0.5f + 0.5f)) * gh;
            if (sx < sx0) sx0 = sx;
            if (sy < sy0) sy0 = sy;
            if (sx > sx1) sx1 = sx;
            if (sy > sy1) sy1 = sy;
        }
        Vector4f ctr = new Vector4f((lx0 + lx1) * 0.5f, (ly0 + ly1) * 0.5f, 0f, 1f);
        ctr.transform(mvp);
        return new float[]{sx0, sy0, sx1, sy1, ctr.getW()};
    }

    /** HUD pass: draw the recorded tags as refractive glass + text, far first, then clear. */
    public static void render(MatrixStack matrices) {
        if (TAGS.isEmpty()) return;
        try {
            TAGS.sort((a, b) -> Float.compare(b.depth, a.depth));   // far first: a nearer plate refracts over it
            TextRenderer font = MinecraftClient.getInstance().textRenderer;
            for (Tag t : TAGS) {
                float w = t.x1 - t.x0, h = t.y1 - t.y0;
                if (w <= 0f || h <= 0f) continue;

                // The plate grows (not the text) around its centre: vanilla's 1 px padding leaves the glyphs touching
                // the rounded rim. Hotbar corner radius, a whisper of scrim, the hotbar's glass program.
                float px = h * 0.32f, py = h * 0.10f;
                plate(t.x0 - px, t.y0 - py, t.x1 + px, t.y1 + py);

                // name text, scaled to the projected plate and centred; no shadow (global rule)
                float ts = h / LOCAL_H;
                Text name = NameTagFont.guiText(t.text, ts);
                float tw = font.getWidth(name) * ts;
                float th = GlassFont.height() * ts;
                float cx = (t.x0 + t.x1) * 0.5f, cy = (t.y0 + t.y1) * 0.5f;
                matrices.push();
                try {
                    matrices.translate(cx - tw * 0.5f, cy - th * 0.5f, 0f);
                    matrices.scale(ts, ts, 1f);
                    font.draw(matrices, name, 0f, 0f, 0xFF000000 | (t.rgb & 0xFFFFFF));
                } finally {
                    matrices.pop();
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

    /** The glass plate: 1.18.2's {@code GlassWidgets.panel(..., radius, scrim)} — refraction + frost from the glass
     *  program, a 0.14 dark scrim on top; a frosted dark fill when the program or the backdrop is unavailable. */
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
