package dev.s1mp1e.o.client.perf;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.screen.inventory.menu.InventoryMenuScreen;
import net.minecraft.client.render.pipeline.RenderTarget;
import net.minecraft.client.render.platform.GLX;
import net.minecraft.client.render.platform.GlStateManager;

/**
 * In game, draw straight into the window instead of into the main render target and copying that to the window at
 * the end of the frame.
 *
 * <p>Measured 2026-11-07 at 4K (the player's settings), interleaved A/B: +8 % on a PvP island map (2160 -> 2345 FPS)
 * and +6 % in a forest flight (1077 -> 1146): the end-of-frame copy of the main target to the window is gone. The glass
 * backdrop copies then read the window, which is slower than reading an FBO; SceneCapture's 1 ms hold-over makes up for
 * it at these frame rates. It is vanilla 1.8.9's own "no framebuffer" path: {@code GLX.useFbo()} answers false
 * (DirectRenderMixin) for the frames drawn this way, so vanilla, Argentum and everything else take the path they take
 * when FBOs are off. The player's fboEnable option is never touched.
 *
 * <p>Only in game with no screen, or the inventory, a container (not the creative one) or chat open: menus keep the main
 * target, so the screen-to-screen dissolve still finds the last frame in it (ScreenDissolve takes its snapshot one
 * frame late when a menu opens over a frame drawn here). Never in spectator mode (vanilla's spectator outlines need the
 * main target). Decided once per frame right before GameRenderer.render (MinecraftMixin's render tick wrap; runGame has
 * bound the main target by then, so a switch rebinds), so a frame never mixes the two paths.
 *
 * <p>On by default; S1MP1E_DIRECT=0 (or -Ds1mp1e.direct=false) keeps the main target always.
 */
public final class DirectRender {

    public static final boolean ON = !"0".equals(System.getenv("S1MP1E_DIRECT")) && !"false".equals(System.getProperty("s1mp1e.direct"));
    private static final boolean DEBUG = "1".equals(System.getenv("S1MP1E_DIRECT_DEBUG"));
    /** Test switch S1MP1E_DIRECT=2: direct in menus and on the title screen too (no screen dissolves). */
    private static final boolean ALWAYS = "2".equals(System.getenv("S1MP1E_DIRECT"));

    private static volatile boolean active;
    private static boolean announced;
    private static long lastWhyNs;

    private DirectRender() {}

    /** True while this frame draws straight into the window. */
    public static boolean isActive() {
        return active;
    }

    /** Right before GameRenderer.render: pick this frame's path and bind its framebuffer. */
    public static void beginFrame(Minecraft mc) {
        boolean want = ON && mc.options.fboEnable && (ALWAYS || (mc.world != null && mc.player != null && !mc.player.isSpectator()
                && (mc.screen == null || mc.screen instanceof ChatScreen
                    || (mc.screen instanceof InventoryMenuScreen
                        && !(mc.screen instanceof net.minecraft.client.gui.screen.inventory.menu.CreativeInventoryScreen)))));
        if (DEBUG && !want && System.nanoTime() - lastWhyNs > 2_000_000_000L) {
            lastWhyNs = System.nanoTime();
            System.out.println("[S1mp1e] direct render off: ON=" + ON + " fboEnable=" + mc.options.fboEnable + " world="
                    + (mc.world != null) + " spectator=" + (mc.player != null && mc.player.isSpectator()) + " screen="
                    + (mc.screen == null ? "none" : mc.screen.getClass().getName()));
        }
        if (want) {
            // from here on useFbo() answers false: the main target's unbind and its copy to the window are no-ops
            active = true;
            GLX.bindFramebuffer(GLX.GL_FRAMEBUFFER, 0);
            GlStateManager.viewport(0, 0, mc.width, mc.height);
            if (!announced) {
                announced = true;
                System.out.println("[S1mp1e] direct render on (frames in game drawn straight into the window)");
            }
        } else if (active) {
            active = false;
            // back to the main target, which runGame could not bind this frame (useFbo still answered false then). A window
            // resize while drawing direct left it at the old size (RenderTarget.resize only records the size when FBOs
            // are off)
            RenderTarget rt = mc.getRenderTarget();
            if (rt != null) {
                if ((rt.width != mc.width || rt.height != mc.height) && mc.width > 0 && mc.height > 0) rt.resize(mc.width, mc.height);
                rt.bindWrite(true);
            }
        }
    }
}
