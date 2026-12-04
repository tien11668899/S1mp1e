package dev.s1mp1e.o.client.perf;

import net.minecraft.client.render.pipeline.RenderTarget;
import net.minecraft.client.render.platform.GLX;
import net.minecraft.client.render.platform.GlStateManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30C;

/**
 * The end of every frame copies the main render target to the window. Vanilla 1.8.9 does it as a full-screen textured
 * quad drawn with alpha writes masked off (so at 4K: 8.3 M fragments, a texture read each, and a read-modify-write of
 * the window's pixels for the masked alpha). This does the same copy as a framebuffer blit (glBlitFramebuffer, no
 * fragment work, no masked writes). Afterwards the GL state is left exactly as vanilla's draw leaves it, so nothing
 * downstream sees a difference. Falls back to vanilla's draw when FBOs are off or anything fails. In game the copy is
 * usually gone altogether (DirectRender); this covers the frames that still go through the main target (menus).
 *
 * <p>On by default; see {@link #ON}. The first blit is checked for a GL error (a multisampled or otherwise
 * unblittable window), which switches back to vanilla's draw for good.
 */
public final class FastBlit {

    /**
     * On by default (2026-11-07, 4K explore A/B with the sky box drawn last: +5.3 % over neither). S1MP1E_FASTBLIT=0
     * (or -Ds1mp1e.fastBlit=false) turns it off; =2 keeps vanilla's quad draw.
     */
    private static final String MODE = String.valueOf(System.getenv("S1MP1E_FASTBLIT"));
    public static final boolean ON = !"0".equals(MODE) && !"false".equals(System.getProperty("s1mp1e.fastBlit"));
    /** The blit segment itself measures a little slower than vanilla's quad (132 vs 112 us at 4K), but the buffer swap
     *  after it shrinks more (298 -> 249 us), so the frame is shorter overall. */
    private static final boolean BLIT = !"2".equals(MODE);
    private static boolean broken, verified;

    private FastBlit() {}

    /** The main target to the window; false = not done, call vanilla's draw. */
    public static boolean blit(RenderTarget rt, int width, int height) {
        if (!ON || !BLIT || broken || !GLX.useFbo() || rt == null || rt.frameBufferId <= 0 || width <= 0 || height <= 0) return false;
        try {
            // the first blit is checked: a window the driver made multisampled, or a format the blit cannot convert,
            // fails without an exception (a GL error) and would leave the window black
            if (!verified) for (int i = 0; i < 16 && GL11.glGetError() != GL11.GL_NO_ERROR; i++) { /* clear stale errors */ }
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, rt.frameBufferId);
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, 0);
            GL30C.glBlitFramebuffer(0, 0, rt.viewWidth, rt.viewHeight, 0, 0, width, height,
                    GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
            GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
            if (!verified) {
                verified = true;
                int err = GL11.glGetError();
                if (err != GL11.GL_NO_ERROR) {
                    broken = true;
                    System.out.println("[S1mp1e] fast blit: GL error 0x" + Integer.toHexString(err) + ", using vanilla's draw");
                    return false;
                }
            }
        } catch (Throwable t) {
            broken = true;
            System.out.println("[S1mp1e] fast blit failed, using vanilla's: " + t);
            try { GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0); } catch (Throwable ignored) {}
            return false;
        }
        // the state vanilla's RenderTarget.draw(w, h, true) leaves behind
        GlStateManager.colorMask(true, true, true, true);
        GlStateManager.disableDepthTest();
        GlStateManager.depthMask(true);
        GlStateManager.matrixMode(5889);
        GlStateManager.loadIdentity();
        GlStateManager.ortho(0.0, width, height, 0.0, 1000.0, 3000.0);
        GlStateManager.matrixMode(5888);
        GlStateManager.loadIdentity();
        GlStateManager.translatef(0.0F, 0.0F, -2000.0F);
        GlStateManager.viewport(0, 0, width, height);
        GlStateManager.enableTexture();
        GlStateManager.disableLighting();
        GlStateManager.disableAlphaTest();
        GlStateManager.disableBlend();
        GlStateManager.enableColorMaterial();
        GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.bindTexture(0);
        if (CHECK && System.nanoTime() - lastCheck > 2_000_000_000L) {
            lastCheck = System.nanoTime();
            check(rt, width, height);
        }
        return true;
    }

    // ---- S1MP1E_FASTBLIT_CHECK=1: compare the window with the main target after the blit (debug; stalls the GPU) ----

    private static final boolean CHECK = "1".equals(System.getenv("S1MP1E_FASTBLIT_CHECK"));
    private static long lastCheck;
    private static final int N = 64;
    private static final java.nio.ByteBuffer A = org.lwjgl.BufferUtils.createByteBuffer(N * N * 4),
            B = org.lwjgl.BufferUtils.createByteBuffer(N * N * 4);

    private static void check(RenderTarget rt, int w, int h) {
        if (rt.viewWidth != w || rt.viewHeight != h) return;   // a scaled blit is not pixel-identical by design
        int[][] at = { { w / 2 - N / 2, h / 2 - N / 2 }, { 0, 0 }, { w - N, h - N }, { 0, h - N } };
        StringBuilder r = new StringBuilder("[S1mp1e] fast blit check (RGB differences per 64x64 region: centre, bottom-left, top-right, top-left):");
        for (int[] p : at) {
            A.clear(); B.clear();
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, rt.frameBufferId);
            GL11.glReadPixels(p[0], p[1], N, N, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, A);
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, 0);
            GL11.glReadBuffer(GL11.GL_BACK);
            GL11.glReadPixels(p[0], p[1], N, N, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, B);
            int diff = 0;
            for (int i = 0; i < N * N; i++) {
                int o = i * 4;
                if (A.get(o) != B.get(o) || A.get(o + 1) != B.get(o + 1) || A.get(o + 2) != B.get(o + 2)) diff++;
            }
            r.append(' ').append(diff);
        }
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
        System.out.println(r);
    }
}
