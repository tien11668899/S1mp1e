package dev.s1mp1e.client.post;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import dev.s1mp1e.client.module.MotionBlurModule;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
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
 *   <li>the world frame is drawn onto an RGBA16F history with alpha {@code 1 - w}, blended (SRC_ALPHA,
 *       ONE_MINUS_SRC_ALPHA), so history = (1 - w) · current + w · history ({@code motion_blur.fsh});</li>
 *   <li>the history is copied back over the world frame, without blending ({@code motion_blur_out.fsh}).</li>
 * </ol>
 * The float history keeps the blend's long tail from sticking at 8-bit steps when {@code w} is close to 1 (high frame
 * rates). {@code w = strength^(dt · 60)}, and 0 (take the frame as it is) after (re)allocation, a resize, a world change
 * or a camera jump of more than 8 blocks, so a teleport or a respawn never smears. No CPU readback. The vertex shader is
 * vanilla's {@code core/screenquad}, the one its own blits use. 26.2 port of the 26.3 class: blaze3d packages, the pass
 * takes the {@link RenderPipeline} itself and binds textures with {@code bindTexture}, and our pipelines are precompiled
 * through a shader source that reads the liquidglass shaders from this jar.
 */
public final class MotionBlur {
    private MotionBlur() {
    }

    private static final double JUMP_SQ = 8.0D * 8.0D;
    private static final int HISTORY_USAGE = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING
            | GpuTexture.USAGE_COPY_DST;
    /** Our fragment shaders from this jar; vanilla's (the screen quad) from the shader manager. */
    private static final ShaderSource SRC = (id, type) -> {
        if ("liquidglass".equals(id.getNamespace())) {
            return readResource("/assets/liquidglass/shaders/" + id.getPath() + (type == ShaderType.VERTEX ? ".vsh" : ".fsh"));
        }
        return Minecraft.getInstance().getShaderManager().getShader(id, type);
    };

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

    /** Blend this frame's world into the history and back. Render thread, between the world and the GUI. */
    public static void apply() {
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
        if (accum == null || accumFormat != historyFormat) {
            accum = compile(dev, "motion_blur", historyFormat, Optional.of(BlendFunction.TRANSLUCENT), true);
            accumFormat = historyFormat;
        }
        GpuFormat mainFormat = rt.getColorTexture().getFormat();
        if (resolve == null || resolveFormat != mainFormat) {
            resolve = compile(dev, "motion_blur_out", mainFormat, Optional.empty(), false);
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
        try (RenderPass pass = enc.createRenderPass(() -> "s1mp1e motion blur: accumulate", historyView, Optional.empty())) {
            pass.setPipeline(accum);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("MotionBlur", ubo);
            pass.bindTexture("InSampler", rt.getColorTextureView(), nearest);
            pass.draw(3, 1, 0, 0);
        }
        try (RenderPass pass = enc.createRenderPass(() -> "s1mp1e motion blur: resolve", rt.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(resolve);
            RenderSystem.bindDefaultUniforms(pass);
            pass.bindTexture("InSampler", historyView, nearest);
            pass.draw(3, 1, 0, 0);
        }
    }

    private static void ensureHistory(GpuDevice dev, int w, int h) {
        if (history != null && hw == w && hh == h) return;
        closeHistory();
        try {
            history = dev.createTexture(() -> "s1mp1e motion blur history", HISTORY_USAGE, GpuFormat.RGBA16_FLOAT, w, h, 1, 1);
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
    private static RenderPipeline compile(GpuDevice dev, String fsh, GpuFormat format, Optional<BlendFunction> blend, boolean withUbo) {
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
                .withVertexShader(Identifier.withDefaultNamespace("core/screenquad"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/" + fsh))
                .withColorTargetState(new ColorTargetState(blend, format, ColorTargetState.WRITE_ALL))
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .build();
        CompiledRenderPipeline c = dev.precompilePipeline(p, SRC);
        if (c == null || !c.isValid()) throw new IllegalStateException(fsh + " pipeline did not compile");
        return p;
    }

    private static String readResource(String path) {
        try (InputStream in = MotionBlur.class.getResourceAsStream(path)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }
}
