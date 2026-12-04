package dev.s1mp1e.glass.hook;

import dev.s1mp1e.client.module.NameTagModule;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import dev.s1mp1e.glass.render.GlassCorners;
import dev.s1mp1e.glass.render.GlassProgram;
import dev.s1mp1e.glass.render.GlassRenderer;
import dev.s1mp1e.glass.render.SceneCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * REAL refracting liquid-glass name tags (26.3 {@code NameTagGlass}), the NameTags module's opt-in {@code Refract} look.
 * A world-space plate has nothing to refract, so the tag moves to the GUI stage:
 * <ol>
 *   <li>{@link #capture} runs inside vanilla's static {@code EntityRenderer.drawNameplate} (every name tag, living or
 *       not, is drawn there on 1.12.2) right after it set up the tag's transform ({@code GlassExtrasTransformer}'s
 *       splice after the {@code scale}): it projects the plate's corners and the text origin through the current
 *       modelview / projection to GUI pixels, records the tag, and the splice pops vanilla's matrix and returns — so
 *       that spot of the frame is clean world;</li>
 *   <li>{@link #onHud} (HUD {@code Pre(ALL)}, right after the glass HUD grabbed the world-only backdrop) draws a
 *       refracting glass plate over each recorded rect and the name on top at its projected size, far tags first — the
 *       text then picks a sharp {@code GlassFont} size tier by itself.</li>
 * </ol>
 * <b>Fair play and fallbacks.</b> Only tags vanilla itself draws reach {@link #capture} (its distance / team rules are
 * untouched), and a sneaking player's faint, depth-tested plate is always left to vanilla. A tag whose anchor is hidden behind blocks,
 * one that would be off screen, any frame with F1 (no HUD pass) and anything that fails stays vanilla — drawn with the
 * frosted tint as before — so nothing becomes more visible through walls than it was. The splice's one
 * {@code popMatrix} balances vanilla's own {@code pushMatrix} before it returns. Render thread only.
 */
public final class NameTagGlass {

    public NameTagGlass() {}

    private static final class Tag {
        String text;
        float x0, y0, x1, y1;   // plate rect, GUI px
        float tx, ty, ts;       // text origin (GUI px) and GUI px per tag unit
        double dist;
    }

    private static final int MAX_TAGS = 64;
    private static final List<Tag> TAGS = new ArrayList<Tag>();
    private static final FloatBuffer MV = BufferUtils.createFloatBuffer(16), PR = BufferUtils.createFloatBuffer(16);
    private static final IntBuffer VP = BufferUtils.createIntBuffer(16);
    private static final float[] P = new float[2];

    /**
     * Called with vanilla's tag transform current, with {@code drawNameplate}'s own arguments: the plate's anchor
     * relative to the camera entity (its {@code y} already includes the entity height + 0.5), the plate's vertical
     * shift (-10 for "deadmau5") and the sneak flag. @return true when the tag was recorded (the caller pops vanilla's
     * matrix and returns), false to let vanilla draw it.
     */
    public static boolean capture(String text, float x, float y, float z, int verticalShift, boolean sneaking) {
        if (sneaking || !NameTagModule.refractMode() || text == null || text.isEmpty()) return false;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc.gameSettings.hideGUI || mc.world == null || TAGS.size() >= MAX_TAGS) return false;
            if (!GlassProgram.ensureReady() || !GlassProgram.usable()) return false;
            if (occluded(mc, x, y, z)) return false;
            MV.clear(); PR.clear(); VP.clear();
            GlStateManager.getFloat(GL11.GL_MODELVIEW_MATRIX, MV);
            GlStateManager.getFloat(GL11.GL_PROJECTION_MATRIX, PR);
            GL11.glGetInteger(GL11.GL_VIEWPORT, VP);
            if (PR.get(11) > -0.5F) return false;   // orthographic: an entity drawn inside a GUI, not the world pass
            int sf = Math.max(1, new ScaledResolution(mc).getScaleFactor());
            int half = mc.fontRenderer.getStringWidth(text) / 2;
            int i = verticalShift;   // vanilla's own offset (-10 for "deadmau5")
            Tag t = new Tag();
            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
            float[][] corners = { { -half - 1, -1 + i }, { half + 1, -1 + i }, { -half - 1, 8 + i }, { half + 1, 8 + i } };
            for (float[] c : corners) {
                if (!project(c[0], c[1], sf)) return false;
                minX = Math.min(minX, P[0]); maxX = Math.max(maxX, P[0]);
                minY = Math.min(minY, P[1]); maxY = Math.max(maxY, P[1]);
            }
            if (!project(-half, i, sf)) return false;
            t.tx = P[0];
            t.ty = P[1];
            if (!project(-half, i + 1, sf)) return false;
            t.ts = (float) Math.hypot(P[0] - t.tx, P[1] - t.ty);
            float gw = VP.get(2) / (float) sf, gh = VP.get(3) / (float) sf;
            if (t.ts <= 0.05f || maxX < 0 || maxY < 0 || minX > gw || minY > gh) return false;   // tiny or off screen
            t.x0 = minX; t.y0 = minY; t.x1 = maxX; t.y1 = maxY;
            t.text = text;
            t.dist = (double) x * x + (double) y * y + (double) z * z;
            TAGS.add(t);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** True when blocks stand between the eye and the tag's anchor (vanilla then draws it, faint through the wall). */
    private static boolean occluded(Minecraft mc, float x, float y, float z) {
        Entity cam = mc.getRenderViewEntity();
        if (cam == null) return false;
        double ex = cam.posX, ey = cam.posY + cam.getEyeHeight(), ez = cam.posZ;
        Vec3d eye = new Vec3d(ex, ey, ez);
        Vec3d tag = new Vec3d(cam.posX + x, cam.posY + y, cam.posZ + z);
        return mc.world.rayTraceBlocks(eye, tag) != null;
    }

    /** GUI pixels of tag-space (x, y, 0) under MV / PR / VP, into {@link #P}; false behind the eye. */
    private static boolean project(float x, float y, int sf) {
        float ex = MV.get(0) * x + MV.get(4) * y + MV.get(12);
        float ey = MV.get(1) * x + MV.get(5) * y + MV.get(13);
        float ez = MV.get(2) * x + MV.get(6) * y + MV.get(14);
        float ew = MV.get(3) * x + MV.get(7) * y + MV.get(15);
        float cx = PR.get(0) * ex + PR.get(4) * ey + PR.get(8) * ez + PR.get(12) * ew;
        float cy = PR.get(1) * ex + PR.get(5) * ey + PR.get(9) * ez + PR.get(13) * ew;
        float cw = PR.get(3) * ex + PR.get(7) * ey + PR.get(11) * ez + PR.get(15) * ew;
        if (cw <= 1.0E-4F) return false;
        float wx = (cx / cw * 0.5F + 0.5F) * VP.get(2) + VP.get(0);
        float wy = (cy / cw * 0.5F + 0.5F) * VP.get(3) + VP.get(1);
        P[0] = wx / sf;
        P[1] = (VP.get(3) - wy) / sf;   // window y up -> GUI y down
        return true;
    }

    /** HUD pass, right after the glass HUD's world-only backdrop grab (HIGHEST): draw this frame's captured tags. */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onHud(RenderGameOverlayEvent.Pre e) {
        if (e.getType() != RenderGameOverlayEvent.ElementType.ALL) return;
        if (TAGS.isEmpty()) return;
        List<Tag> tags = new ArrayList<Tag>(TAGS);
        TAGS.clear();
        try {
            Minecraft mc = Minecraft.getMinecraft();
            boolean glass = SceneCapture.hasBackdrop() && GlassProgram.ensureReady() && GlassProgram.usable();
            Collections.sort(tags, new Comparator<Tag>() {
                @Override public int compare(Tag a, Tag b) { return Double.compare(b.dist, a.dist); }   // far first
            });
            boolean dim = mc.currentScreen != null;
            if (dim) GlassProgram.setShadowScale(0f);
            try {
                for (Tag t : tags) {
                    float w = t.x1 - t.x0, h = t.y1 - t.y0;
                    if (glass) {
                        GlassRenderer.glass(t.x0, t.y0, t.x1, t.y1, GlassRenderer.PAD_PANEL,
                                GlassCorners.hotbarCorner(w, h), 0f, 0.92f, GlassRenderer.FROST_PANEL);
                    } else {
                        GlassRenderer.roundRect(t.x0, t.y0, t.x1, t.y1, Math.min(w, h) * 0.3f, 0x66101014);
                    }
                    GlStateManager.pushMatrix();
                    GlStateManager.translate(t.tx, t.ty, 0f);
                    GlStateManager.scale(t.ts, t.ts, 1f);
                    GlStateManager.enableBlend();
                    mc.fontRenderer.drawString(t.text, 0, 0, 0xFFFFFFFF);
                    GlStateManager.popMatrix();
                }
            } finally {
                if (dim) GlassProgram.setShadowScale(1f);
                GlStateManager.color(1f, 1f, 1f, 1f);
            }
        } catch (Throwable ignored) {
            // name tags are decoration on top of the HUD pass: a failure only loses this frame's tags
        }
    }
}
