package dev.s1mp1e.client.perf;

import com.mojang.blaze3d.pipeline.RenderTarget;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.gui.GuiRenderState;

/**
 * Frames that {@link FastSync} renders without presenting (about every other frame at 4K) skip the first-person hand and
 * the screen effects ({@code GameRenderer.render3dHud}), the depth clear before the GUI and the GUI's draw
 * ({@code GuiRenderer.render} / {@code endFrame}: prepare, upload, glass backdrop, draw) — nobody ever sees those frames.
 * The GUI's extraction still runs every frame as before (HUD logic, animations are time-based); a skipped frame only
 * resets what {@code GuiRenderer.render} would have reset at its end and at its HEAD (GuiRenderState, GuiAlpha,
 * GuiAmbient), so nothing piles up.
 *
 * <p>Not skipped: a screen or a loading overlay is up; the world is not drawn; the module's frame-blend motion blur runs (its
 * history needs the hand); a screenshot of the main target is waiting ({@link #deferScreenshot}); DevShot bursts
 * ({@link #devHold}). {@code S1MP1E_HUD_SKIP=0} turns it off; A/B {@code J_nohudskip} measures without it.
 *
 * <p>Screenshots: F2 and DevShot read the main target between frames — after a skipped frame it holds no hand or GUI. Such
 * a read is postponed to the end of the next frame's {@code GameRenderer.render}, and that frame draws everything.
 */
public final class HudSkip {
    private HudSkip() {
    }

    private static final boolean OFF = "0".equals(System.getenv("S1MP1E_HUD_SKIP"));
    /** DevShot bursts capture every frame: no skipping while set. */
    public static volatile boolean devHold;

    private static boolean skipping, lastSkipped, inRender;
    private static final List<Runnable> DEFERRED = new ArrayList<>();
    private static long skippedFrames, fullFrames, lastLog = System.nanoTime();

    /** GameRenderer.render HEAD: does this frame skip the hand and the GUI? */
    public static void beginFrame(boolean drawsLevel) {
        inRender = true;
        boolean unpresented = FastSync.takeUnpresented();
        skipping = false;
        if (!unpresented || OFF || devHold || !drawsLevel || !DEFERRED.isEmpty()) return;
        if (dev.s1mp1e.client.real.Real.abOn("nohudskip")) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui.screen() != null || mc.gui.overlay() != null) return;
        // the module's own blend runs after the hand (its history would miss the hand); with Real drawing the world the
        // blur is part of Real's TAA pass, before the hand, and the module's pass is skipped
        if (dev.s1mp1e.client.module.MotionBlurModule.active() && !dev.s1mp1e.client.real.Real.expectDrawLevel()) return;
        skipping = true;
    }

    /**
     * GUI extraction ({@code Gui.extractRenderState} HEAD): a frame FastSync already decided not to present skips the GUI's
     * extraction too (2026-12-04) — the whole HUD state (hotbar, chat, S1mp1e modules, minimap, text layout) was built every
     * frame and thrown away on unpresented ones: +0.045 ms a frame on average (A/B nohud), more than the draw itself. HUD logic
     * and animations are time-based; FPS counters read Minecraft.getFps(). Same exceptions as {@link #beginFrame}; A/B
     * {@code J_nohudextract} = old.
     */
    public static boolean skipExtract() {
        if (OFF || devHold || FastSync.presentingNow || !DEFERRED.isEmpty()) return false;
        if (dev.s1mp1e.client.real.Real.abOn("nohudskip") || dev.s1mp1e.client.real.Real.abOn("nohudextract")) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.gui.screen() != null || mc.gui.overlay() != null) return false;
        if (dev.s1mp1e.client.module.MotionBlurModule.active() && !dev.s1mp1e.client.real.Real.expectDrawLevel()) return false;
        extractSkipped++;
        return true;
    }

    public static long extractSkipped;

    /** This frame skips the hand, the screen effects and the GUI draw. */
    public static boolean skipping() {
        return skipping;
    }

    /** A screenshot waits for the end of this frame: it must draw main as before ({@link DirectPresent}). */
    public static boolean hasDeferred() {
        return !DEFERRED.isEmpty();
    }

    /** GuiRenderer.render on a skipped frame: only the per-frame resets. */
    public static void skipGui(GuiRenderState state) {
        dev.s1mp1e.client.gui.GuiAlpha.reset();
        com.seagull.liquidglass.client.render.GuiAmbient.clear();
        state.reset();
    }

    /** GameRenderer.render RETURN: after a full frame, take the screenshots that waited for one. */
    public static void endFrame() {
        lastSkipped = skipping;
        skipping = false;
        if (lastSkipped) skippedFrames++;
        else fullFrames++;
        if (!lastSkipped && !DEFERRED.isEmpty()) {
            List<Runnable> run = new ArrayList<>(DEFERRED);
            DEFERRED.clear();
            for (Runnable r : run) {
                try {
                    r.run();
                } catch (Throwable t) {
                    System.out.println("[S1mp1e] HUD skip: deferred screenshot failed: " + t);
                }
            }
        }
        inRender = false;
        log();
    }

    /**
     * Screenshot.takeScreenshot HEAD: a read of the main target between frames right after a skipped frame (no hand, no
     * GUI in it) runs at the end of the next frame instead. True = deferred (the caller cancels the original call).
     */
    public static boolean deferScreenshot(RenderTarget target, Runnable redo) {
        // DirectPresent：上一幀是翻轉的（直接畫進交換鏈，主畫面沒有那一幀）也一樣等下一幀——下一幀會照舊畫（hasDeferred）
        if (inRender || DirectPresent.runningShots() || !(lastSkipped || DirectPresent.flipped())) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.gameRenderer == null || target != mc.gameRenderer.mainRenderTarget()) return false;
        if (DirectPresent.deferToDirectFrame(redo)) return true;   // S1MP1E_DIRECT_DEBUGCOPY=1：等下一個直接呈現的幀
        DEFERRED.add(redo);
        return true;
    }

    /** DirectPresent (debug): a read that found no direct frame to wait for waits for a full classic frame instead. */
    public static void deferAnyway(Runnable redo) {
        DEFERRED.add(redo);
    }

    private static void log() {
        if (!"1".equals(System.getenv("S1MP1E_GPUPROF"))) return;
        long now = System.nanoTime();
        if (now - lastLog > 5_000_000_000L) {
            System.out.println(String.format("[S1mp1e] HUD skip: %d frames without hand/GUI (%d skipped the GUI extraction too), %d full", skippedFrames, extractSkipped, fullFrames));
            extractSkipped = 0;
            skippedFrames = fullFrames = 0;
            lastLog = now;
        }
    }
}
