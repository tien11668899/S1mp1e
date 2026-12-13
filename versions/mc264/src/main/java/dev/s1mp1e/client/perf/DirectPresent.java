package dev.s1mp1e.client.perf;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTExtendedDynamicState;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkPhysicalDeviceExtendedDynamicStateFeaturesEXT;

/**
 * Direct present: on a frame that is presented, everything after the world (TAA, stars, hand, screen effects, GUI) draws
 * straight into the swapchain image, so the 4K copy main → swapchain ({@code VulkanGpuSurface.blitFromTexture}, ~0.15 ms,
 * exactly on the frames that make the 1 % low) is gone.
 *
 * <p>The catch is orientation: RenderPearl keeps OpenGL's convention (row 0 = the bottom of the screen) and the blit flips
 * it; a swapchain image wants row 0 at the top, and the surface allows no flip transform. So on a "flipped" frame every
 * render pass that draws into main (its colour or depth), into the swapchain image or into Real's TAA outputs (history,
 * motion-blur buffer) uses a negative-height viewport, a mirrored scissor and the opposite front face (all pipelines get a
 * dynamic front face, VK_EXT_extended_dynamic_state). Shaders that read by {@code gl_FragCoord} get told: Real's TAA, stars
 * and output shading-rate pass through {@code rf_dev.zw}; the liquid-glass shaders through LG_FLIP twins of their pipelines
 * (LG_Y = -1, picked in {@code RenderSystem.getCompiledPipelineNullable} while a flipped pass is open). Copies out of main
 * (the glass backdrop boxes) use top-origin rows.
 *
 * <p>Every frame that is allowed to is flipped, presented or not (so the TAA history keeps one orientation and the output
 * shading-rate image stays valid); the presented ones also render into the acquired image ({@link #engage}) and replace the
 * blit by a layout transition ({@link #finish}). Not flipped (classic, as before): a screen or overlay is open, post effects,
 * the world icon screenshot, a screenshot waiting for a full frame ({@link HudSkip}), film mode, OpenGL, or the A/B
 * {@code J_noflip}. {@code J_blit} keeps flipped frames but presents with a (non-flipping) blit. Between frames main is
 * stale after a direct frame: screenshots then wait for the next frame, which is forced classic.
 *
 * <p>{@code S1MP1E_DIRECT_PRESENT=0} turns all of it off (the swapchain is then created exactly as before).
 * {@code S1MP1E_DIRECT_DEBUGCOPY=1} copies every presented image back into main (with the flip) so DevShot can capture
 * direct frames.
 */
public final class DirectPresent {
    private DirectPresent() {
    }

    // 26.4（2026-12-13）：DirectPresent 的 mixin 在 26.4 沒有註冊（沒有人每個 pass 設 front face），但 withFeature 還是讓
    // VrsPipelineMixin 把每條管線的 front face 改成動態——動態狀態從沒設定是未定義行為（NVIDIA 剛好沒事，AMD / Intel 可能整個背面
    // 剔除反了）。接好之前一律關（S1MP1E_DIRECT_PRESENT=1 才開，測試用）
    public static final boolean OFF = !"1".equals(System.getenv("S1MP1E_DIRECT_PRESENT"));
    private static final boolean DEBUG_COPY = "1".equals(System.getenv("S1MP1E_DIRECT_DEBUGCOPY"));

    /** The surface side ({@code DirectPresentSurfaceMixin} on VulkanGpuSurface). */
    public interface Surface {
        /** The acquired image, -1 = none. */
        int s1mp1e$imageIndex();

        long s1mp1e$acquireSemaphore();

        long s1mp1e$presentSemaphore(int index);

        long[] s1mp1e$images();

        int s1mp1e$width();

        int s1mp1e$height();

        int s1mp1e$format();
    }

    // ---------------------------------------------------------------- device feature: dynamic front face
    private static volatile boolean dynFrontFace;
    private static FeatureSet featureSet;

    /** VrsFeatureMixin: ask for VK_EXT_extended_dynamic_state (optional; without it nothing here runs). */
    public static Set<FeatureSet> withFeature(Set<FeatureSet> sets) {
        if (OFF) return sets;
        try {
            if (featureSet == null) {
                VulkanPNextStruct struct = new VulkanPNextStruct(VkPhysicalDeviceExtendedDynamicStateFeaturesEXT.class);
                featureSet = new FeatureSet("S1mp1e dynamic front face", Set.of("VK_EXT_extended_dynamic_state"),
                        Set.of(new VulkanFeature(struct, "extendedDynamicState")),
                        device -> {
                            dynFrontFace = true;
                            System.out.println("[S1mp1e] direct present: dynamic front face available");
                            return true;
                        });
            }
            ObjectOpenHashSet<FeatureSet> out = new ObjectOpenHashSet<>(sets);
            out.add(featureSet);
            return out;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] direct present: dynamic state unavailable: " + t);
            return sets;
        }
    }

    /** All pipelines get a dynamic front face (VrsPipelineMixin). */
    public static boolean dynamicFrontFace() {
        return dynFrontFace;
    }

    /** Front face for a pass: the pipelines bake CLOCKWISE (1); a flipped viewport mirrors the winding. */
    public static void frontFace(VkCommandBuffer cb, boolean flipped) {
        if (dynFrontFace) EXTExtendedDynamicState.vkCmdSetFrontFaceEXT(cb, flipped ? 0 : 1);
    }

    // ---------------------------------------------------------------- per frame
    private static Surface surface;
    private static boolean frameFlipped, lastFlipped, engaged;
    private static int engagedIndex = -1;
    private static int forceClassic;
    private static RenderTarget realMain;
    private static DirectTarget target;
    private static long flippedFrames, classicFrames, directFrames, lastLog = System.nanoTime();

    /**
     * GameRenderer.render HEAD (after HudSkip.beginFrame): is this frame flipped?
     *
     * @param iconDue the world icon screenshot may be taken this frame (it reads main mid-frame)
     * @param postFx  vanilla post effects run on main this frame
     */
    public static void beginFrame(RenderTarget main, boolean drawsLevel, boolean iconDue, boolean postFx) {
        lastFlipped = frameFlipped;
        engaged = false;
        engagedIndex = -1;
        if (!(main instanceof DirectTarget)) realMain = main;   // after an exception mid-frame the swap may not be undone yet
        if (DEBUG_COPY) debugTimeout();
        frameFlipped = eligible(drawsLevel, iconDue, postFx);
        if (frameFlipped) flippedFrames++;
        else classicFrames++;
        log();
    }

    private static boolean eligible(boolean drawsLevel, boolean iconDue, boolean postFx) {
        if (OFF || !dynFrontFace || surface == null || !drawsLevel) return false;
        if (forceClassic > 0) {
            forceClassic--;
            return false;
        }
        if (iconDue || postFx || HudSkip.hasDeferred()) return false;
        if (dev.s1mp1e.client.real.Real.abOn("noflip") || !dev.s1mp1e.client.real.Real.expectDrawLevel()) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui.screen() != null || mc.gui.overlay() != null) return false;
        try {
            if (dev.s1mp1e.client.film.Film.isActive()) return false;
        } catch (Throwable ignored) {
        }
        return true;
    }

    /** This frame renders main, the swapchain image and Real's TAA outputs top row first. */
    public static boolean flipped() {
        return frameFlipped;
    }

    /** The previous frame was flipped: main holds no usable image between frames. */
    public static boolean lastFlipped() {
        return lastFlipped;
    }

    /** The next {@code n} frames render classic (a screenshot or a transition wants main as before). */
    public static void forceClassic(int n) {
        forceClassic = Math.max(forceClassic, n);
    }

    // ---------------------------------------------------------------- render passes
    private static boolean nextPass, inFlippedPass;

    /** VulkanCommandEncoder.createRenderPass, before vkCmdBeginRenderingKHR: does this pass draw flipped? */
    public static boolean beginPass(RenderPassDescriptor d) {
        boolean f = frameFlipped && touchesFlipSet(d);
        nextPass = f;
        inFlippedPass = f;
        return f;
    }

    /** VulkanCommandEncoder.submitRenderPass. */
    public static void endPass() {
        inFlippedPass = false;
        nextPass = false;
    }

    /** VulkanRenderPass.&lt;init&gt;: the flag {@link #beginPass} set for it. */
    public static boolean takeNextPass() {
        boolean f = nextPass;
        nextPass = false;
        return f;
    }

    private static boolean touchesFlipSet(RenderPassDescriptor d) {
        for (RenderPassDescriptor.Attachment a : com.seagull.liquidglass.client.render.Rp.colorAttachments(d)) {
            if (isFlipTexture(a.textureView())) return true;
        }
        RenderPassDescriptor.Attachment da = com.seagull.liquidglass.client.render.Rp.depthAttachment(d);
        return da != null && isFlipTexture(da.textureView());
    }

    private static boolean isFlipTexture(GpuTextureView v) {
        if (v == null) return false;
        GpuTexture t = v.texture();
        RenderTarget m = realMain;
        if (m != null && (t == m.getColorTexture() || t == m.getDepthTexture())) return true;
        if (engaged && engagedIndex >= 0 && engagedIndex < wrapTex.length && t == wrapTex[engagedIndex]) return true;
        return dev.s1mp1e.client.real.Real.isTaaOutput(t);
    }

    // ---------------------------------------------------------------- liquid-glass pipeline twins (LG_FLIP)
    public static final Map<RenderPipeline, RenderPipeline> TWINS = new Reference2ReferenceOpenHashMap<>();
    private static final Set<String> TWIN_SHADERS = Set.of("core/glass", "core/glass_capsule", "core/glass_lens", "core/glass_ring",
            "core/glass_tab_top", "core/glass_tab_bot", "core/glass_fade");

    /** RenderPipeline.Builder.build: does a pipeline with this fragment shader need an LG_FLIP twin? */
    public static boolean wantsTwin(Identifier fragment) {
        return !OFF && fragment != null && "liquidglass".equals(fragment.getNamespace()) && TWIN_SHADERS.contains(fragment.getPath());
    }

    /** RenderSystem.getCompiledPipelineNullable: the twin to use instead, or null. */
    public static RenderPipeline twinFor(RenderPipeline p) {
        return inFlippedPass ? TWINS.get(p) : null;
    }

    // ---------------------------------------------------------------- swapchain wrappers
    private static GpuTexture[] wrapTex = new GpuTexture[0];
    private static GpuTextureView[] wrapView = new GpuTextureView[0];
    private static long[] wrapImages = new long[0];
    private static int wrapW, wrapH;
    private static boolean wrapFailed, formatWarned;
    /** VulkanGpuTexture.&lt;init&gt; wraps this VkImage instead of allocating one (0 = allocate as usual). */
    private static long wrapping;

    public static long wrapping() {
        return wrapping;
    }

    /** VulkanGpuSurface.configure RETURN. */
    public static void onConfigured(Surface s) {
        surface = s;
    }

    /** VulkanGpuSurface.configure / close HEAD: the swapchain images are about to go away. */
    public static void dropWrappers() {
        for (int i = 0; i < wrapTex.length; i++) {
            try {
                if (wrapView[i] != null) wrapView[i].close();
                if (wrapTex[i] != null) wrapTex[i].close();
            } catch (Throwable ignored) {
            }
        }
        wrapTex = new GpuTexture[0];
        wrapView = new GpuTextureView[0];
        wrapImages = new long[0];
        engaged = false;
        engagedIndex = -1;
    }

    private static boolean ensureWrappers(Surface s, RenderTarget main) {
        if (wrapFailed) return false;
        long[] images = s.s1mp1e$images();
        int w = s.s1mp1e$width(), h = s.s1mp1e$height();
        GpuTexture mc = main.getColorTexture();
        if (mc == null || images.length == 0 || w != main.width || h != main.height) return false;
        if (VulkanConst.toVk(mc.getFormat()) != s.s1mp1e$format()) {
            if (!formatWarned) {
                formatWarned = true;
                System.out.println("[S1mp1e] direct present: swapchain format " + s.s1mp1e$format() + " != main " + mc.getFormat() + ", blitting");
            }
            return false;
        }
        if (wrapTex.length == images.length && wrapW == w && wrapH == h && Arrays.equals(images, wrapImages)) return true;
        dropWrappers();
        GpuDevice dev = RenderSystem.getDevice();
        try {
            GpuTexture[] tex = new GpuTexture[images.length];
            GpuTextureView[] views = new GpuTextureView[images.length];
            for (int i = 0; i < images.length; i++) {
                int k = i;
                wrapping = images[i];
                try {
                    tex[i] = dev.createTexture(() -> "s1mp1e swapchain " + k, 15, mc.getFormat(), w, h, 1, 1);
                } finally {
                    wrapping = 0L;
                }
                views[i] = dev.createTextureView(tex[i]);
            }
            wrapTex = tex;
            wrapView = views;
            wrapImages = images.clone();
            wrapW = w;
            wrapH = h;
            System.out.println("[S1mp1e] direct present: wrapped " + images.length + " swapchain images " + w + "x" + h);
            return true;
        } catch (Throwable t) {
            wrapFailed = true;
            System.out.println("[S1mp1e] direct present: wrapping the swapchain failed, blitting from now on: " + t);
            dropWrappers();
            return false;
        }
    }

    /** A {@link RenderTarget} over this frame's swapchain image and main's depth; owns nothing. */
    public static final class DirectTarget extends RenderTarget {
        DirectTarget(RenderTarget main) {
            super("s1mp1e direct present", main.getColorTexture().getFormat(),
                    main.getDepthTexture() != null ? main.getDepthTexture().getFormat() : null);
        }

        void set(GpuTexture color, GpuTextureView colorView, RenderTarget main) {
            this.colorTexture = color;
            this.colorTextureView = colorView;
            this.depthTexture = main.getDepthTexture();
            this.depthTextureView = main.getDepthTextureView();
            this.width = main.width;
            this.height = main.height;
        }

        @Override
        public void resize(int width, int height) {
        }

        @Override
        public void destroyBuffers() {
        }

        @Override
        public void createBuffers(int width, int height) {
        }
    }

    private static VulkanCommandEncoder backend() {
        Object enc = RenderSystem.getDevice().createCommandEncoder();
        if (enc instanceof com.mojang.renderpearl.frontend.FrontendCommandEncoder fe && fe.backend() instanceof VulkanCommandEncoder ve) return ve;
        return null;
    }

    /**
     * Real, right before its TAA / final pass: on a flipped frame that will be presented, wait for the acquired image, move it
     * to GENERAL and hand back a target over it (main itself otherwise).
     */
    public static RenderTarget engage(RenderTarget main) {
        if (!frameFlipped || engaged || main == null || dev.s1mp1e.client.real.Real.abOn("blit")) return main;
        Surface s = surface;
        if (s == null) return main;
        int idx = s.s1mp1e$imageIndex();
        if (idx < 0 || !ensureWrappers(s, main) || idx >= wrapTex.length) return main;
        VulkanCommandEncoder be = backend();
        if (be == null) return main;
        be.waitSemaphore(s.s1mp1e$acquireSemaphore(), 0L, 0x10000L);   // ALL_COMMANDS
        VkCommandBuffer cb = be.allocateAndBeginTransientCommandBuffer();
        barrier(cb, ((VulkanGpuTexture) wrapTex[idx]).vkImage(), 0, 1, 0L, 0x18000L);   // UNDEFINED → GENERAL
        VK12.vkEndCommandBuffer(cb);
        be.execute(cb);
        if (target == null) target = new DirectTarget(main);
        target.set(wrapTex[idx], wrapView[idx], main);
        engaged = true;
        engagedIndex = idx;
        directFrames++;
        return target;
    }

    /** This frame renders into the swapchain image. */
    public static boolean engaged() {
        return engaged;
    }

    /** GameRenderer.render RETURN (and HEAD, after an exception): the real main target to put back, or null. */
    public static RenderTarget restoreMain(RenderTarget current) {
        return current instanceof DirectTarget && realMain != null ? realMain : null;
    }

    /**
     * VulkanGpuSurface.blitFromTexture HEAD on an engaged frame: no blit — the image goes to PRESENT_SRC and the present
     * semaphore is signalled. True = handled (the caller cancels the blit).
     */
    public static boolean finish(VulkanCommandEncoder be) {
        if (!engaged) return false;
        engaged = false;
        Surface s = surface;
        int idx = engagedIndex;
        engagedIndex = -1;
        if (s == null || idx < 0 || idx >= wrapTex.length) return false;
        long image = ((VulkanGpuTexture) wrapTex[idx]).vkImage();
        VkCommandBuffer cb = be.allocateAndBeginTransientCommandBuffer();
        if (DEBUG_COPY && realMain != null && realMain.getColorTexture() instanceof VulkanGpuTexture main) {
            debugCopyBack(cb, image, main.vkImage(), wrapW, wrapH);
        }
        barrier(cb, image, 1, 1000001002, 0x18000L, 0L);   // GENERAL → PRESENT_SRC_KHR
        VK12.vkEndCommandBuffer(cb);
        be.execute(cb);
        if (DEBUG_COPY) runDebugShots();
        be.signalSemaphore(s.s1mp1e$presentSemaphore(idx), 0L, 0x10000L);
        return true;
    }

    private static void barrier(VkCommandBuffer cb, long image, int oldLayout, int newLayout, long srcAccess, long dstAccess) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier2.Buffer b = VkImageMemoryBarrier2.calloc(1, stack).sType$Default();
            b.srcStageMask(0x10000L).srcAccessMask(srcAccess).dstStageMask(0x10000L).dstAccessMask(dstAccess);
            b.oldLayout(oldLayout).newLayout(newLayout).srcQueueFamilyIndex(-1).dstQueueFamilyIndex(-1).image(image);
            b.subresourceRange().aspectMask(1).baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
            KHRSynchronization2.vkCmdPipelineBarrier2KHR(cb, VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(b));
        }
    }

    /** Debug: the presented image, flipped back to main's orientation, into main (DevShot reads main). */
    private static void debugCopyBack(VkCommandBuffer cb, long swap, long main, int w, int h) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageBlit.Buffer r = VkImageBlit.calloc(1, stack);
            r.srcSubresource(l -> l.aspectMask(1).mipLevel(0).baseArrayLayer(0).layerCount(1));
            r.dstSubresource(l -> l.aspectMask(1).mipLevel(0).baseArrayLayer(0).layerCount(1));
            r.srcOffsets(0).set(0, 0, 0);
            r.srcOffsets(1).set(w, h, 1);
            r.dstOffsets(0).set(0, h, 0);
            r.dstOffsets(1).set(w, 0, 1);
            VK12.vkCmdBlitImage(cb, swap, 1, main, 1, r, 0);
        }
    }

    // ---------------------------------------------------------------- debug: screenshots of direct frames
    private static final java.util.List<Runnable> DEBUG_SHOTS = new java.util.ArrayList<>();
    private static int debugWait;

    /**
     * HudSkip.deferScreenshot with {@code S1MP1E_DIRECT_DEBUGCOPY=1}: a between-frames read of main waits for the next frame
     * that goes straight into the swapchain (its image is copied back into main, then the read runs). True = taken over.
     */
    public static boolean deferToDirectFrame(Runnable redo) {
        if (!DEBUG_COPY || !frameFlipped) return false;
        DEBUG_SHOTS.add(redo);
        debugWait = 0;
        FastSync.forceNext = true;   // the very next frame (as HudSkip's deferral would): DevShot moves on one frame later
        return true;
    }

    /** finish(): after the copy back into main. */
    private static void runDebugShots() {
        if (DEBUG_SHOTS.isEmpty()) return;
        java.util.List<Runnable> run = new java.util.ArrayList<>(DEBUG_SHOTS);
        DEBUG_SHOTS.clear();
        runningShots = true;
        try {
            for (Runnable r : run) {
                try {
                    r.run();
                } catch (Throwable t) {
                    System.out.println("[S1mp1e] direct present: debug screenshot failed: " + t);
                }
            }
        } finally {
            runningShots = false;
        }
    }

    private static boolean runningShots;

    /** A deferred read is being replayed: let it through. */
    public static boolean runningShots() {
        return runningShots;
    }

    /** beginFrame: no direct frame for a while (e.g. the A/B's classic pass) — hand the reads back to HudSkip. */
    private static void debugTimeout() {
        if (DEBUG_SHOTS.isEmpty() || ++debugWait < 120) return;
        java.util.List<Runnable> run = new java.util.ArrayList<>(DEBUG_SHOTS);
        DEBUG_SHOTS.clear();
        for (Runnable r : run) HudSkip.deferAnyway(r);
    }

    /** blitFromTexture on a flipped frame that was not engaged: main is already top row first, so the blit must not flip. */
    public static boolean blitWithoutFlip() {
        return frameFlipped;
    }

    // ---------------------------------------------------------------- stats
    private static void log() {
        if (!"1".equals(System.getenv("S1MP1E_GPUPROF"))) return;
        long now = System.nanoTime();
        if (now - lastLog > 5_000_000_000L) {
            System.out.println(String.format("[S1mp1e] direct present: %d flipped (%d straight into the swapchain), %d classic",
                    flippedFrames, directFrames, classicFrames));
            flippedFrames = classicFrames = directFrames = 0;
            lastLog = now;
        }
    }
}
