package dev.s1mp1e.client.real;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.seagull.liquidglass.client.render.Rp;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryUtil;

/**
 * 沒開光影時的內部解析度（2026-12-13）：原版 + Sodium 在比視窗小的畫面上畫世界（地形、天空、雲、生物、粒子——
 * LevelRenderer 的所有目標照 GameRenderer.mainRenderTarget 的大小建），畫完（手、介面之前）用 Catmull-Rom（5 次雙線性取樣）
 * 放大回主畫面；手、介面照視窗解析度。和光影的「渲染比例」同一個想法，只是沒有 TAA。原版的著色率附件、動態模糊都在
 * 內部解析度做；FastSync 不顯示的幀（HudSkip）不放大（主畫面沒有人看）。比例：S1MP1E_VANILLA_SCALE 或設定（1 = 關）。
 */
public final class VanillaScale {
    private VanillaScale() {
    }

    private static final float ENV = envF("S1MP1E_VANILLA_SCALE", -1.0F);
    private static TextureTarget small;
    private static RenderTarget full;
    private static boolean active, failed;
    private static RenderPipeline pipe;
    private static BindGroupLayout layout;
    private static GpuBuffer ubo;
    private static final ByteBuffer UBO_DATA = MemoryUtil.memAlloc(32).order(ByteOrder.nativeOrder());

    private static float envF(String k, float d) {
        try {
            String v = System.getenv(k);
            return v == null ? d : Float.parseFloat(v.trim());
        } catch (NumberFormatException e) {
            return d;
        }
    }

    /** 這一幀原版的世界畫在多大（視窗的比例；1 = 原生）。 */
    public static float scale() {
        float s = ENV > 0.0F ? ENV : dev.s1mp1e.client.module.RealShadersModule.vanillaScale();
        return Math.max(0.5F, Math.min(1.0F, s));
    }

    /** 這一幀的世界在內部解析度（renderLevel 到 render3dHud 之間）。 */
    public static boolean active() {
        return active;
    }

    /** renderLevel HEAD（原版畫世界）：換成內部解析度的畫面；回傳 null = 照原生。 */
    public static RenderTarget begin(RenderTarget main) {
        active = false;
        float s = scale();
        if (failed || s >= 0.999F || main == null || main.getColorTexture() == null || Real.abOn("vanillanative")) {
            return null;
        }
        int w = Math.max(16, Math.round(main.width * s)), h = Math.max(16, Math.round(main.height * s));
        try {
            if (small == null || small.width != w || small.height != h || small.getColorTexture() == null
                    || small.getColorTexture().getFormat() != main.getColorTexture().getFormat()) {
                if (small != null) small.destroyBuffers();
                small = new TextureTarget("s1mp1e vanilla scaled world", w, h, main.getColorTexture().getFormat(), GpuFormat.D32_FLOAT);
            }
        } catch (Throwable t) {
            failed = true;
            System.out.println("[S1mp1e] vanilla render scale unavailable: " + t);
            return null;
        }
        full = main;
        active = true;
        return small;
    }

    /**
     * renderLevel 叫 render3dHud 之前：世界畫完了——原版的著色率、動態模糊在內部解析度做（render3dHud HEAD 那兩個呼叫就跳過），
     * 要顯示的幀放大回主畫面。回傳主畫面（換回去）。
     */
    public static RenderTarget end() {
        if (!active) return null;
        VanillaRate.afterWorld();
        if (dev.s1mp1e.client.module.MotionBlurModule.active()) dev.s1mp1e.client.post.MotionBlur.beforeHand();
        active = false;
        RenderTarget main = full;
        full = null;
        if (!dev.s1mp1e.client.perf.HudSkip.skipping() || Real.abOn("vanillaupscaleall")) {
            try {
                upscale(small, main);
            } catch (Throwable t) {
                failed = true;
                System.out.println("[S1mp1e] vanilla upscale failed: " + t);
            }
        }
        return main;
    }

    private static void upscale(RenderTarget src, RenderTarget dst) {
        GpuDevice dev = RenderSystem.getDevice();
        GpuFormat format = dst.getColorTexture().getFormat();
        if (pipe == null) {
            layout = BindGroupLayout.builder()
                    .withUniform("VanillaScale", UniformType.UNIFORM_BUFFER)
                    .withUniform("InSampler", UniformType.COMBINED_IMAGE_SAMPLER)
                    .build();
            pipe = RenderPipeline.builder()
                    .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/vanilla_upscale"))
                    .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                    .withBindGroupLayout(layout)
                    .withVertexShader(Identifier.withDefaultNamespace("core/screentriangle"))
                    .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/vanilla_upscale"))
                    .withColorTargetState(new ColorTargetState(Optional.empty(), ColorTargetState.WRITE_ALL))
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                    .build();
            if (Rp.compiled(pipe, Rp.layout(format)) == null) throw new IllegalStateException("vanilla_upscale did not compile");
            ubo = dev.createBuffer(() -> "s1mp1e vanilla upscale", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, 32L);
        }
        CommandEncoder enc = dev.createCommandEncoder();
        UBO_DATA.clear();
        UBO_DATA.putFloat(src.width).putFloat(src.height).putFloat(1.0F / src.width).putFloat(1.0F / src.height);
        UBO_DATA.putFloat(dst.width).putFloat(dst.height).putFloat(1.0F / dst.width).putFloat(1.0F / dst.height).flip();
        enc.writeToBuffer(ubo.slice(), UBO_DATA);
        try (RenderPass pass = Rp.pass(enc, () -> "s1mp1e vanilla upscale", dst.getColorTextureView(), Optional.empty())) {
            Rp.bind(pass, pipe);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("VanillaScale", ubo);
            pass.setUniform("InSampler", src.getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            pass.draw(3, 1, 0, 0);
        }
    }
}
