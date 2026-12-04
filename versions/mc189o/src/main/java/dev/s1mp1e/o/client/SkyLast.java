package dev.s1mp1e.o.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.client.render.platform.Lighting;
import net.minecraft.client.render.texture.TextureAtlas;
import org.lwjgl.opengl.GL11;

/**
 * The pack sky box drawn after the opaque terrain instead of before it.
 *
 * <p>Vanilla draws the sky first and the terrain over it, so at 4K the sky box fills every one of the 8.3 M pixels,
 * and the terrain then paints over most of them again. Drawn after the solid and cutout terrain, at the far plane
 * (glDepthRange(1, 1), depth test LEQUAL, no depth writes), every sky fragment behind terrain fails the depth test and
 * is rejected before shading, so the sky box only shades the pixels where it is actually seen. The picture is the
 * same: nothing between the sky and the entities reads the colour buffer (clouds would, so with clouds on the sky
 * stays first), the cutout layers' see-through texels never wrote depth, and everything drawn later (entities,
 * particles, water, the hand) is drawn over the sky exactly as before. Depth clamp keeps the cube from being clipped
 * by the terrain projection's nearer far plane.
 *
 * <p>On by default (2026-11-07, 4K explore A/B: +3.9 %; sky pass 81 -> 40 us of GPU time). S1MP1E_SKYLAST=0 (or
 * -Ds1mp1e.skyLast=false) restores vanilla's order.
 */
public final class SkyLast {

    /** The world renderer's sky box draw (PackSkyboxMixin). */
    public interface Drawer {
        void s1mp1e$drawDeferredSky(float tickDelta);
    }

    /** Not final: the Bench's sky test flips it between two frames to compare both orders. */
    public static boolean ON = !"0".equals(System.getenv("S1MP1E_SKYLAST")) && !"false".equals(System.getProperty("s1mp1e.skyLast"));
    private static final int GL_DEPTH_CLAMP = 0x864F;

    private static boolean pending;
    private static float pendingDelta;

    private SkyLast() {}

    /** At renderSky: true = not now, the sky box is drawn before the entities. */
    public static boolean defer(float tickDelta) {
        if (!ON) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.anaglyph || mc.options.getCloudRenderMode() != 0) return false;
        pending = true;
        pendingDelta = tickDelta;
        return true;
    }

    /** Before WorldRenderer.renderEntities (vanilla has just turned the item lighting on). */
    public static void drawBeforeEntities() {
        if (!pending) return;
        draw();
        Lighting.turnOn();
    }

    /** End of the world pass: a pass that did not reach the entities still gets its sky (behind what is there). */
    public static void drawIfPending() {
        if (pending) draw();
    }

    private static void draw() {
        pending = false;
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.worldRenderer instanceof Drawer)) return;
        dev.s1mp1e.o.client.perf.GpuProfile.pushOwn("s1:skyLast");   // bench GPU timeline only
        GlStateManager.enableDepthTest();
        GlStateManager.depthFunc(515);              // LEQUAL: passes only where the depth is still the cleared 1.0
        GL11.glDepthRange(1.0, 1.0);                // every sky fragment at the far plane
        GL11.glEnable(GL_DEPTH_CLAMP);              // and never clipped by the far plane
        try {
            ((Drawer) mc.worldRenderer).s1mp1e$drawDeferredSky(pendingDelta);
        } finally {
            GL11.glDisable(GL_DEPTH_CLAMP);
            GL11.glDepthRange(0.0, 1.0);
            dev.s1mp1e.o.client.perf.GpuProfile.popOwn();
        }
        mc.getTextureManager().bind(TextureAtlas.BLOCKS_LOCATION);
    }
}
