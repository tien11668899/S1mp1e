package dev.s1mp1e.client.gui;

import com.mojang.blaze3d.platform.GlStateManager;
import dev.s1mp1e.glass.compat.Mc1132;
import dev.s1mp1e.glass.render.GlassCorners;
import dev.s1mp1e.glass.render.GlassProgram;
import dev.s1mp1e.glass.render.GlassRenderer;
import dev.s1mp1e.glass.render.SceneCapture;
import java.util.ArrayList;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;

/**
 * REAL refractive liquid-glass entity / player name-tag backdrop (the {@code NameTags} module's {@code Glass} mode),
 * 1.13.2 port of 26.x / 1.18.2's {@code NameTagGlass}.
 *
 * <p>Name tags live in WORLD space, but the glass refraction is GUI space (it bends the "world-only" backdrop grabbed
 * when the HUD starts), so the tag is moved to the HUD stage: {@link #capture}, from the floating-text hook in Glass
 * mode, projects the vanilla plate to a GUI rect and the hook cancels the vanilla label; {@link #render}, from the HUD
 * pass ({@code HudDispatch}), draws a refractive glass panel per rect and the name on top, far tags first.
 *
 * <p><b>1.13.2 projection.</b> There is no matrix stack: {@code class_4218.method_19068} (renderFloatingText) draws the label with
 * fixed-function GL ({@code translate(x, y, z)}, billboard {@code rotate(-yaw, Y)}, {@code rotate(pitch, X)},
 * {@code scale(-0.025, -0.025, 0.025)}; the pitch mirrored in the third-person front view) under the camera's model-view
 * {@code rotate(pitch, X) * rotate(yaw + 180, Y)}.
 * Those cancel to a quad parallel to the screen, so the plate's corners are the label centre in view space plus
 * {@code (0.025 * lx, -0.025 * ly)}; the centre is the camera-relative position turned by the camera, and the projection
 * is the world perspective ({@code NameTagFovMixin}'s FOV, the framebuffer's aspect). View bobbing is left out.
 * The plate is vanilla's 1.13.2 quad: x from {@code -width/2 - 1} to {@code width/2 + 1}, y from {@code offset - 1} to
 * {@code offset + 8}; the name is drawn in the name-tag font tier that matches its size ({@link NameTagFont}).
 *
 * <p><b>Fair play.</b> Only labels vanilla is about to draw reach {@link #capture}; a sneaking entity's depth-tested
 * label and a zero-opacity plate are left to vanilla; nothing extra is read about the entity.
 */
public final class NameTagGlass {

    private NameTagGlass() {}

    private static final float LOCAL_H = 9f;   // vanilla's 1.13.2 plate: y - 1 .. y + 8

    private static final class Tag {
        final float x0, y0, x1, y1, depth;
        final String text;
        Tag(float x0, float y0, float x1, float y1, float depth, String text) {
            this.x0 = x0; this.y0 = y0; this.x1 = x1; this.y1 = y1; this.depth = depth; this.text = text;
        }
    }

    private static final ArrayList<Tag> TAGS = new ArrayList<Tag>();

    /**
     * Project the vanilla plate of a floating label to a GUI rect and record it; true when the caller may cancel the
     * vanilla label. Arguments are renderFloatingText's own: the label's camera-relative position, its vertical
     * offset, the camera's yaw / pitch and the front-view flag (which mirrors the pitch, as the helper does).
     */
    public static boolean capture(String s, float x, float y, float z, int offset, float yaw, float pitch,
                                  boolean frontal) {
        if (s == null || s.isEmpty()) return false;
        MinecraftClient mc = MinecraftClient.getInstance();
        int half = mc.textRenderer.getStringWidth(s) / 2;
        float lx0 = -half - 1, lx1 = half + 1, ly0 = offset - 1, ly1 = offset + 8;

        // the label centre in view space: rotate(pitch, X) * rotate(yaw + 180, Y) applied to the camera-relative position
        double yr = Math.toRadians(yaw), pr = Math.toRadians(frontal ? -pitch : pitch);
        double cy = Math.cos(yr), sy = Math.sin(yr), cp = Math.cos(pr), sp = Math.sin(pr);
        double qx = -cy * x - sy * z, qy = y, qz = sy * x - cy * z;
        double vx = qx, vy = cp * qy - sp * qz, vz = sp * qy + cp * qz;
        if (vz > -0.05) return false;   // behind the camera (or at the near plane)

        double f = 1.0 / Math.tan(Math.toRadians(NameTagFont.fov()) * 0.5);
        int fbW = Mc1132.fbW(), fbH = Mc1132.fbH();
        if (fbW <= 0 || fbH <= 0) return false;
        double aspect = fbW / (double) fbH, d = -vz;
        int gw = Mc1132.scaledW(), gh = Mc1132.scaledH();
        float sx0 = (float) ((f / aspect * (vx + 0.025 * lx0) / d * 0.5 + 0.5) * gw);
        float sx1 = (float) ((f / aspect * (vx + 0.025 * lx1) / d * 0.5 + 0.5) * gw);
        float sy0 = (float) ((1.0 - (f * (vy - 0.025 * ly0) / d * 0.5 + 0.5)) * gh);
        float sy1 = (float) ((1.0 - (f * (vy - 0.025 * ly1) / d * 0.5 + 0.5)) * gh);
        if (sx1 - sx0 < 0.5f || sy1 - sy0 < 0.5f) return false;
        TAGS.add(new Tag(sx0, sy0, sx1, sy1, (float) d, s));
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
                GlStateManager.pushMatrix();
                try {
                    GlStateManager.translate(cx - tw * 0.5f, cy - th * 0.5f, 0f);
                    GlStateManager.scale(ts, ts, 1f);
                    font.method_18355(t.text, 0f, 0f, 0xFFFFFFFF);   // no shadow (global rule); colour codes in the name apply
                } finally {
                    GlStateManager.popMatrix();
                }
            }
        } catch (Throwable ignored) {
            // one bad frame never breaks the HUD
        } finally {
            TAGS.clear();
        }
    }

    /** Last frame's tags must not linger when no HUD pass ran (F1, a screen without the HUD): dropped per world frame. */
    public static void beginFrame() {
        TAGS.clear();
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
