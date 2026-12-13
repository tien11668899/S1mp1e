package dev.s1mp1e.client.post;

import dev.s1mp1e.client.perf.HudSkip;
import dev.s1mp1e.client.real.Real;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.s1mp1e.client.module.MotionBlurModule;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector4f;

/**
 * {@link MotionBlurModule}'s two full-screen passes, run by {@code MotionBlurMixin} between the world and the GUI:
 * <ol>
 *   <li>the world frame is drawn onto an RGB10A2 history (RGBA16F until 2026-12-13) with alpha {@code 1 - w}, blended (SRC_ALPHA,
 *       ONE_MINUS_SRC_ALPHA), so history = (1 - w) · current + w · history ({@code motion_blur.fsh});</li>
 *   <li>the history is copied back over the world frame, without blending ({@code motion_blur_out.fsh}).</li>
 * </ol>
 * The float history keeps the blend's long tail from sticking at 8-bit steps when {@code w} is close to 1 (high frame
 * rates). {@code w = strength^(dt · 60)}, and 0 (take the frame as it is) after (re)allocation, a resize, a world change
 * or a camera jump of more than 8 blocks, so a teleport or a respawn never smears. No CPU readback. The vertex shader is
 * vanilla's {@code core/screentriangle} (26.4; was core/screenquad), the one its own blits use.
 */
public final class MotionBlur {
    private MotionBlur() {
    }

    private static final double JUMP_SQ = 8.0D * 8.0D;
    private static final int HISTORY_USAGE = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING
            | GpuTexture.USAGE_COPY_DST;

    private static boolean failed;
    private static BindGroupLayout layout;
    private static RenderPipeline accum;
    private static GpuFormat accumFormat;
    private static RenderPipeline resolve;
    private static GpuFormat resolveFormat;
    private static GpuBuffer ubo;
    private static final ByteBuffer UBO_DATA = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
    private static GpuTexture history;
    private static GpuTextureView historyView;
    private static int hw, hh;
    private static boolean fresh = true;
    private static long lastNanos;
    private static Object lastLevel;
    private static double lastX, lastY, lastZ;

    /**
     * S1mp1e Real 的 TAA 已經在同一個 pass 裡把這一幀和上一幀混好了（省掉這裡兩個 4K 的 pass）：這一幀跳過。
     * 歷史標成要重來，Real 關掉之後的第一幀才不會混進很久以前的畫面。
     */
    private static boolean handledByReal;

    public static void handledByReal() {
        handledByReal = true;
    }

    /** This frame's blend already ran before the hand ({@link #beforeHand}). */
    private static boolean ranThisFrame;

    /**
     * Vanilla world (2026-12-13): blend before the first-person hand ({@code GameRenderer.render3dHud} HEAD) — the history
     * is the world only, like Real's TAA blur, so frames {@link dev.s1mp1e.client.perf.HudSkip} does not present still
     * blend while skipping the hand, the GUI and the copy back to main. A/B {@code J_mbafterhand} = old (after the post effects).
     */
    public static void beforeHand() {
        if (ranThisFrame || Real.abOn("mbafterhand")) return;
        ranThisFrame = true;
        applyNow();
    }

    /** Blend this frame's world into the history and back. Render thread, between the world and the GUI. */
    public static void apply() {
        applyNow();
    }

    /** After the post effects (MotionBlurMixin): blend here only if it did not run before the hand (old order, or no hand pass). */
    public static void endFrame() {
        boolean ran = ranThisFrame;
        ranThisFrame = false;
        if (!ran) applyNow();
    }

    private static void applyNow() {
        if (handledByReal) {
            handledByReal = false;
            fresh = true;
            lastNanos = 0L;
            return;
        }
        if (failed) return;
        try {
            run();
        } catch (Throwable t) {
            failed = true;   // once per session: the module stays on but draws nothing
            release();
            System.out.println("[S1mp1e] motion blur unavailable: " + t);
        }
    }

    /** Free the history (module turned off, or a failure). The pipelines and the 16-byte uniform buffer stay. */
    public static void release() {
        closeHistory();
        lastNanos = 0L;
        lastLevel = null;
        fresh = true;
    }

    private static void run() {
        Minecraft mc = Minecraft.getInstance();
        RenderTarget rt = mc.gameRenderer.mainRenderTarget();
        if (rt == null || rt.width <= 0 || rt.height <= 0 || rt.getColorTexture() == null) return;
        GpuDevice dev = RenderSystem.getDevice();
        ensureHistory(dev, rt.width, rt.height);
        GpuFormat historyFormat = history.getFormat();
        // 26.4: definitions only; Rp.bind fetches the compiled pipeline for the pass's subpass from the current cache
        // (a resource reload closes the cache's pipelines: the next bind simply compiles again)
        if (accum == null || accumFormat != historyFormat) {
            accum = compile("motion_blur", historyFormat, Optional.of(BlendFunction.TRANSLUCENT), true);
            accumFormat = historyFormat;
        }
        GpuFormat mainFormat = rt.getColorTexture().getFormat();
        if (resolve == null || resolveFormat != mainFormat) {
            resolve = compile("motion_blur_out", mainFormat, Optional.empty(), false);
            resolveFormat = mainFormat;
        }
        if (ubo == null) {
            ubo = dev.createBuffer(() -> "s1mp1e motion blur", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, 16L);
        }

        long now = System.nanoTime();
        float dt = lastNanos == 0L ? 0.0F : Math.min(0.25F, (now - lastNanos) / 1.0E9F);
        lastNanos = now;
        Object level = mc.level;
        if (level != lastLevel) {
            lastLevel = level;
            fresh = true;
        }
        Vec3 cam = mc.gameRenderer.mainCamera().position();
        double dx = cam.x - lastX, dy = cam.y - lastY, dz = cam.z - lastZ;
        if (dx * dx + dy * dy + dz * dz > JUMP_SQ) fresh = true;
        lastX = cam.x;
        lastY = cam.y;
        lastZ = cam.z;
        float w = fresh || MotionBlurModule.strength() <= 0.0F ? 0.0F : (float) Math.pow(MotionBlurModule.strength(), Math.max(dt, 1.0E-4F) * 60.0F);

        CommandEncoder enc = dev.createCommandEncoder();
        if (fresh) {
            // a new float texture can hold NaNs, and blending keeps them (NaN · 0): start from black
            enc.clearColorTexture(history, new Vector4f(0.0F, 0.0F, 0.0F, 0.0F));
            fresh = false;
        }
        UBO_DATA.clear();
        UBO_DATA.putFloat(w).putFloat(0.0F).putFloat(0.0F).putFloat(0.0F).flip();
        enc.writeToBuffer(ubo.slice(), UBO_DATA);
        GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        try (RenderPass pass = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e motion blur: accumulate", historyView, Optional.empty())) {
            com.seagull.liquidglass.client.render.Rp.bind(pass, accum);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("MotionBlur", ubo);
            pass.setUniform("InSampler", rt.getColorTextureView(), nearest);
            pass.draw(3, 1, 0, 0);
        }
        // a frame FastSync will not present: main is never shown (the hand and the GUI are skipped too) — keep only the history
        if (HudSkip.skipping() && !Real.abOn("mbafterhand")) return;
        try (RenderPass pass = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e motion blur: resolve", rt.getColorTextureView(), Optional.empty())) {
            com.seagull.liquidglass.client.render.Rp.bind(pass, resolve);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("InSampler", historyView, nearest);
            pass.draw(3, 1, 0, 0);
        }
    }

    private static void ensureHistory(GpuDevice dev, int w, int h) {
        if (history != null && hw == w && hh == h) return;
        closeHistory();
        try {
            // 10 位元（2026-12-13）：每幀讀寫一張 4K，RGBA16F 是 8 位元組、這個 4 位元組（原版 4K 時這兩個 pass 佔一幀約 0.2 ms）；
            // 一階 1/1023 比主畫面的 8 位元細，混合的尾巴卡住的門檻在高幀率（w 接近 1）時約一階 8 位元，看不出來。
            // S1MP1E_MB_HISTORY=16f = 以前的浮點
            history = dev.createTexture(() -> "s1mp1e motion blur history", HISTORY_USAGE,
                    "16f".equals(System.getenv("S1MP1E_MB_HISTORY")) ? GpuFormat.RGBA16_FLOAT : GpuFormat.RGB10A2_UNORM, w, h, 1, 1);
        } catch (Throwable t) {
            // no float render target: an 8-bit history (a faint trail can stick at very high frame rates)
            history = dev.createTexture(() -> "s1mp1e motion blur history", HISTORY_USAGE, GpuFormat.RGBA8_UNORM, w, h, 1, 1);
        }
        historyView = dev.createTextureView(history);
        hw = w;
        hh = h;
        fresh = true;
    }

    private static void closeHistory() {
        try { if (historyView != null) historyView.close(); } catch (Throwable ignored) { }
        try { if (history != null) history.close(); } catch (Throwable ignored) { }
        historyView = null;
        history = null;
        hw = 0;
        hh = 0;
    }

    /** A full-screen pipeline: vanilla's screen quad, our fragment shader, one colour target of {@code format}. */
    private static RenderPipeline compile(String fsh, GpuFormat format, Optional<BlendFunction> blend, boolean withUbo) {
        RenderPipeline.Builder b = RenderPipeline.builder()
                // the format is part of the location: the pipeline cache is keyed by it
                .withLocation(Identifier.fromNamespaceAndPath("liquidglass",
                        "pipeline/" + fsh + "_" + format.name().toLowerCase(Locale.ROOT)))
                .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                .withBindGroupLayout(BindGroupLayouts.IN_SAMPLER);
        if (withUbo) {
            if (layout == null) layout = BindGroupLayout.builder().withUniform("MotionBlur", UniformType.UNIFORM_BUFFER).build();
            b = b.withBindGroupLayout(layout);
        }
        RenderPipeline p = b
                .withVertexShader(Identifier.withDefaultNamespace("core/screentriangle"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/" + fsh))
                .withColorTargetState(new ColorTargetState(blend, ColorTargetState.WRITE_ALL))
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .build();
        // compile now, for the layout it is drawn with, so a shader that does not compile fails here (apply() then turns
        // motion blur off for the session) instead of in the middle of a frame
        if (com.seagull.liquidglass.client.render.Rp.compiled(p, com.seagull.liquidglass.client.render.Rp.layout(format)) == null)
            throw new IllegalStateException(fsh + " pipeline did not compile");
        return p;
    }
}
