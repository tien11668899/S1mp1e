package dev.s1mp1e.client.post;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.s1mp1e.client.module.MotionBlurModule;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.OptionalInt;
import java.util.function.BiFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;

/**
 * {@link MotionBlurModule}'s two full-screen passes, run by {@code MotionBlurMixin} between the world and the GUI:
 * <ol>
 *   <li>the world frame is drawn onto an RGBA16F history with alpha {@code 1 - w}, blended (SRC_ALPHA,
 *       ONE_MINUS_SRC_ALPHA), so history = (1 - w) · current + w · history ({@code motion_blur.fsh});</li>
 *   <li>the history is copied back over the world frame, without blending ({@code motion_blur_out.fsh}).</li>
 * </ol>
 * The float history keeps the blend's long tail from sticking at 8-bit steps when {@code w} is close to 1 (high frame
 * rates). {@code w = strength^(dt · 60)}, and 0 (take the frame as it is) after (re)allocation, a resize, a world change
 * or a camera jump of more than 8 blocks, so a teleport or a respawn never smears. No CPU readback.
 *
 * <p>1.21.6-1.21.8 port of the 26.2 class, built like vanilla's own blit ({@code RenderTarget.blitAndBlendToTexture}):
 * the {@code core/blit_screen} vertex shader over the shared unit quad ({@code RenderSystem.getQuadVertexBuffer()} +
 * the sequential QUADS index buffer, {@code drawIndexed(0, 0, 6, 1)}), {@code bindSampler("InSampler", view)}, uniform
 * blocks by name ({@code withUniform}). blaze3d here only knows RGBA8 / RED8 / DEPTH32, so the history is created as
 * RGBA8 and its storage re-specified as GL_RGBA16F before anything attaches it ({@link #toHalfFloat}); if the driver
 * refuses, it stays RGBA8. 1.21.6-1.21.8 render with OpenGL only. Every GL state change goes through blaze3d's render
 * passes and {@code GlStateManager} (the one texture binding the re-specification needs is put back), so vanilla and the
 * liquid glass see the state they expect.
 */
public final class MotionBlur {
    private MotionBlur() {
    }

    private static final double JUMP_SQ = 8.0D * 8.0D;
    private static final int HISTORY_USAGE = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING
            | GpuTexture.USAGE_COPY_DST;
    /** Our fragment shaders from this jar; vanilla's (the blit vertex shader) from the shader manager. */
    private static final BiFunction<ResourceLocation, ShaderType, String> SRC = (id, type) -> {
        if ("liquidglass".equals(id.getNamespace())) {
            return readResource("/assets/liquidglass/shaders/" + id.getPath() + (type == ShaderType.VERTEX ? ".vsh" : ".fsh"));
        }
        return Minecraft.getInstance().getShaderManager().getShader(id, type);
    };

    private static boolean failed;
    private static RenderPipeline accum;
    private static RenderPipeline resolve;
    private static GpuBuffer ubo;
    private static final ByteBuffer UBO_DATA = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
    private static GpuTexture history;
    private static GpuTextureView historyView;
    private static int hw, hh;
    private static boolean fresh = true;
    private static boolean floatWarned;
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
        RenderTarget rt = mc.getMainRenderTarget();
        if (rt == null || rt.width <= 0 || rt.height <= 0 || rt.getColorTexture() == null || rt.getColorTextureView() == null) return;
        GpuDevice dev = RenderSystem.getDevice();
        ensureHistory(dev, rt.width, rt.height);
        if (accum == null) accum = compile(dev, "motion_blur", true);
        if (resolve == null) resolve = compile(dev, "motion_blur_out", false);
        if (ubo == null) {
            ubo = dev.createBuffer(() -> "s1mp1e motion blur", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, 16);
        }

        long now = System.nanoTime();
        float dt = lastNanos == 0L ? 0.0F : Math.min(0.25F, (now - lastNanos) / 1.0E9F);
        lastNanos = now;
        Object level = mc.level;
        if (level != lastLevel) {
            lastLevel = level;
            fresh = true;
        }
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        double dx = cam.x - lastX, dy = cam.y - lastY, dz = cam.z - lastZ;
        if (dx * dx + dy * dy + dz * dz > JUMP_SQ) fresh = true;
        lastX = cam.x;
        lastY = cam.y;
        lastZ = cam.z;
        float w = fresh || MotionBlurModule.strength() <= 0.0F ? 0.0F : (float) Math.pow(MotionBlurModule.strength(), Math.max(dt, 1.0E-4F) * 60.0F);

        CommandEncoder enc = dev.createCommandEncoder();
        if (fresh) {
            // a new float texture can hold NaNs, and blending keeps them (NaN · 0): start from black
            enc.clearColorTexture(history, 0);
            fresh = false;
        }
        UBO_DATA.clear();
        UBO_DATA.putFloat(w).putFloat(0.0F).putFloat(0.0F).putFloat(0.0F).flip();
        enc.writeToBuffer(ubo.slice(), UBO_DATA);
        // the blit geometry of RenderTarget.blitAndBlendToTexture: the unit quad, indexed as two triangles
        RenderSystem.AutoStorageIndexBuffer quadIndices = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
        GpuBuffer indices = quadIndices.getBuffer(6);
        GpuBuffer quad = RenderSystem.getQuadVertexBuffer();
        try (RenderPass pass = enc.createRenderPass(() -> "s1mp1e motion blur: accumulate", historyView, OptionalInt.empty())) {
            pass.setPipeline(accum);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("MotionBlur", ubo);
            pass.setVertexBuffer(0, quad);
            pass.setIndexBuffer(indices, quadIndices.type());
            pass.bindSampler("InSampler", rt.getColorTextureView());
            pass.drawIndexed(0, 0, 6, 1);
        }
        try (RenderPass pass = enc.createRenderPass(() -> "s1mp1e motion blur: resolve", rt.getColorTextureView(), OptionalInt.empty())) {
            pass.setPipeline(resolve);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setVertexBuffer(0, quad);
            pass.setIndexBuffer(indices, quadIndices.type());
            pass.bindSampler("InSampler", historyView);
            pass.drawIndexed(0, 0, 6, 1);
        }
    }

    private static void ensureHistory(GpuDevice dev, int w, int h) {
        if (history != null && hw == w && hh == h) return;
        closeHistory();
        // createTexture leaves the new texture bound on the active unit: put the previous binding back afterwards
        int prevTexture = GlStateManager._getInteger(GL11C.GL_TEXTURE_BINDING_2D);
        try {
            history = dev.createTexture(() -> "s1mp1e motion blur history", HISTORY_USAGE, TextureFormat.RGBA8, w, h, 1, 1);
            if (!toHalfFloat(history, w, h) && !floatWarned) {
                floatWarned = true;   // an 8-bit history: a faint trail can stick at very high frame rates
                System.out.println("[S1mp1e] motion blur: no RGBA16F render target, using an RGBA8 history");
            }
        } finally {
            GlStateManager._bindTexture(prevTexture);
        }
        history.setTextureFilter(FilterMode.NEAREST, false);   // read 1:1, texel for pixel
        history.setAddressMode(AddressMode.CLAMP_TO_EDGE);
        historyView = dev.createTextureView(history);
        hw = w;
        hh = h;
        fresh = true;
    }

    /**
     * Re-specify the RGBA8 history's storage as GL_RGBA16F (core since OpenGL 3.0 and colour-renderable). blaze3d
     * allocates with glTexImage2D (mutable storage) and attaches a texture to a framebuffer only when a pass first draws
     * into it, so the framebuffer it builds later sees the float image. Bound through {@code GlStateManager} so its
     * binding cache stays true. False (the RGBA8 storage is kept) on a GL error.
     */
    private static boolean toHalfFloat(GpuTexture tex, int w, int h) {
        if (!(tex instanceof GlTexture gl)) return false;
        try {
            GlStateManager._bindTexture(gl.glId());
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL30C.GL_RGBA16F, w, h, 0, GL11C.GL_RGBA, GL11C.GL_FLOAT, (ByteBuffer) null);
            return GL11C.glGetError() == GL11C.GL_NO_ERROR;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void closeHistory() {
        try { if (historyView != null) historyView.close(); } catch (Throwable ignored) { }
        try { if (history != null) history.close(); } catch (Throwable ignored) { }
        historyView = null;
        history = null;
        hw = 0;
        hh = 0;
    }

    /**
     * A full-screen pipeline laid out like vanilla's {@code pipeline/entity_outline_blit}: {@code core/blit_screen}
     * vertex shader over POSITION quads, no depth test or write, our fragment shader reading {@code InSampler}.
     */
    private static RenderPipeline compile(GpuDevice dev, String fsh, boolean accumulate) {
        RenderPipeline.Builder b = RenderPipeline.builder()
                .withLocation(ResourceLocation.fromNamespaceAndPath("liquidglass", "pipeline/" + fsh))
                .withVertexShader(ResourceLocation.withDefaultNamespace("core/blit_screen"))
                .withFragmentShader(ResourceLocation.fromNamespaceAndPath("liquidglass", "core/" + fsh))
                .withSampler("InSampler")
                .withDepthWrite(false)
                .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
                .withVertexFormat(DefaultVertexFormat.POSITION, VertexFormat.Mode.QUADS);
        b = accumulate
                ? b.withUniform("MotionBlur", UniformType.UNIFORM_BUFFER).withBlend(BlendFunction.TRANSLUCENT)
                : b.withoutBlend();
        RenderPipeline p = b.build();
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
