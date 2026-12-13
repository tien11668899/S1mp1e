package dev.s1mp1e.client.real;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryUtil;

/**
 * 沒開光影（原版 + Sodium 畫世界）時的著色率附件（2026-12-13）：原版在 4K 是片段著色的瓶頸（地形整個固定 2x2 的探測：
 * 820 → 1036 fps），可是整個 2x2 會糊。和光影的 rate.fsh 同一個想法：每畫完一幀世界（手、介面之前）跑一個很小的 pass，
 * 從剛畫好的畫面算每 16x16 格的對比（Weber 對比，水平、垂直分開；上升全收、下降每次收四分之一），下一幀 Sodium 的地形管線
 * （RealVrs.kind = 2：照附件）在低對比的格子 2x1 / 1x2 / 2x2、整格天空 2x2。手、介面、生物照舊逐像素。只在 Vulkan、
 * 顯示卡支援附件時（RealVrsPass 掛在 26.4 的 VkRenderPass 上）。S1MP1E_VANILLA_RATE=0 關；S1MP1E_VANILLA_RATE_T 門檻（預設 0.03）；
 * A/B 的 J_novanillarate。
 */
public final class VanillaRate {
    private VanillaRate() {
    }

    private static final boolean OFF = "0".equals(System.getenv("S1MP1E_VANILLA_RATE"));
    /** 門檻（Weber 對比）：沒有壓力時；自適應著色率（設定的目標幀率）跟不上時照光影同一個規則放寬（壓力 1 三倍、2 五倍）。 */
    private static final float T = envF("S1MP1E_VANILLA_RATE_T", 0.03F);
    /** 原版的自適應著色率壓力（0..2）：一幀的時間（牆上時鐘，平滑過）超過目標幀率的預算時慢慢加大，有餘裕時慢慢收回。 */
    private static float pressure, frameMs;
    private static long lastNs;
    private static GpuTexture rateTex;
    private static GpuTextureView rateView;
    private static final GpuTexture[] STATS = new GpuTexture[2];
    private static final GpuTextureView[] STATS_VIEW = new GpuTextureView[2];
    private static int srcW, srcH, frame, cur;
    private static boolean valid, active, failed, fresh = true;
    private static CompiledRenderPipeline pipe;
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

    /** 管線要不要照附件（RealVrs.kind）：原版的地形管線一建好就決定，之後照這一幀有沒有掛附件。 */
    static boolean enabled() {
        return !OFF;
    }

    private static boolean usable() {
        return !OFF && !failed && RealVrs.rate() && RealPipelines.vulkan() && !Real.abOn("novanillarate");
    }

    /** renderLevel HEAD，原版畫世界的那一幀：這一幀世界的 pass 掛上一幀算好的圖（大小對得上才掛）。 */
    public static void beginWorld(RenderTarget main) {
        active = usable() && valid && main != null && main.width == srcW && main.height == srcH;
        updatePressure();
        if (DEBUG && (debugN++ % 2000) == 0) System.out.println("[S1mp1e] vanilla rate: begin active=" + active + " pressure=" + pressure + " frameMs=" + frameMs + " usable=" + usable() + " valid=" + valid
                + " main=" + (main == null ? "null" : main.width + "x" + main.height) + " src=" + srcW + "x" + srcH + " attached=" + attached);
    }

    private static final boolean DEBUG = "1".equals(System.getenv("S1MP1E_VANILLA_RATE_DEBUG"));
    private static long debugN, attached;

    /** render3dHud HEAD（世界畫完、手和介面之前）：從這一幀的世界算下一幀的圖。 */
    public static void afterWorld() {
        boolean was = active;
        active = false;
        if (!usable() || Real.expectDrawLevel()) {
            valid = false;
            fresh = true;
            return;
        }
        if (!was && valid) {
            // 世界沒走 beginWorld（例如換了大小）：重新開始累積
            fresh = true;
        }
        try {
            run();
        } catch (Throwable t) {
            failed = true;
            valid = false;
            System.out.println("[S1mp1e] vanilla shading rate unavailable: " + t);
        }
    }

    /** 和 Real.updatePressure 同一個規則，只是用一幀的牆上時間（原版沒有 RealFrameTimer）。 */
    private static void updatePressure() {
        long now = System.nanoTime();
        float dt = lastNs == 0L ? 0.0F : Math.min((now - lastNs) / 1.0E9F, 0.25F);
        lastNs = now;
        if (dt <= 0.0F) return;
        frameMs = frameMs <= 0.0F ? dt * 1000.0F : frameMs + (dt * 1000.0F - frameMs) * Math.min(1.0F, dt * 8.0F);
        int target = dev.s1mp1e.client.module.RealShadersModule.adaptiveTarget();
        float k = Math.min(dt, 0.02F);
        if (target <= 0) {
            pressure = Math.max(0.0F, pressure - 2.0F * k);
            return;
        }
        float budget = 1000.0F / target;
        if (frameMs > budget) pressure = Math.min(2.0F, pressure + Math.min(2.0F, (frameMs / budget - 1.0F) * 8.0F + 0.2F) * k);
        else if (frameMs < budget * 0.9F) pressure = Math.max(0.0F, pressure - 0.4F * k);
    }

    /** RealVrs.rateView：這個 pass 的第一個顏色附件和主畫面一樣大（原版的世界），掛原版的圖。 */
    static GpuTextureView rateFor(GpuTextureView v) {
        if (!active || v == null || rateView == null) return null;
        GpuTexture t = v.texture();
        boolean ok = t.getWidth(0) == srcW && t.getHeight(0) == srcH;
        if (ok) attached++;
        else if (DEBUG && (debugN % 2000) == 1) System.out.println("[S1mp1e] vanilla rate: pass target " + t.getWidth(0) + "x" + t.getHeight(0) + " " + t.getLabel());
        return ok ? rateView : null;
    }

    private static void run() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        RenderTarget rt = mc.gameRenderer.mainRenderTarget();
        if (rt == null || rt.getColorTextureView() == null || rt.getDepthTextureView() == null) {
            valid = false;
            return;
        }
        GpuDevice dev = RenderSystem.getDevice();
        int cw = (rt.width + RealVrs.RATE_TEXEL - 1) / RealVrs.RATE_TEXEL, ch = (rt.height + RealVrs.RATE_TEXEL - 1) / RealVrs.RATE_TEXEL;
        if (rateTex == null || srcW != rt.width || srcH != rt.height) {
            close();
            rateTex = dev.createTexture(() -> RealVrs.RATE_LABEL + " vanilla", GpuTexture.USAGE_RENDER_ATTACHMENT, GpuFormat.R8_UINT, cw, ch, 1, 1);
            rateView = dev.createTextureView(rateTex);
            for (int i = 0; i < 2; i++) {
                int k = i;
                STATS[i] = dev.createTexture(() -> "s1mp1e vanilla shading statistics " + k,
                        GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM, cw, ch, 1, 1);
                STATS_VIEW[i] = dev.createTextureView(STATS[i]);
            }
            srcW = rt.width;
            srcH = rt.height;
            fresh = true;
            valid = false;
        }
        if (pipe == null || pipe.isClosed()) {
            // 26.3：資源重新載入會關掉管線快取發出去的管線——關掉了就重新編譯
            if (layout == null) layout = BindGroupLayout.builder()
                    .withUniform("VanillaRate", UniformType.UNIFORM_BUFFER)
                    .withUniform("VrColor", UniformType.COMBINED_IMAGE_SAMPLER)
                    .withUniform("VrDepth", UniformType.COMBINED_IMAGE_SAMPLER)
                    .withUniform("VrPrev", UniformType.COMBINED_IMAGE_SAMPLER)
                    .build();
            RenderPipeline def = RenderPipeline.builder()
                    .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/vanilla_rate"))
                    .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                    .withBindGroupLayout(layout)
                    .withVertexShader(Identifier.withDefaultNamespace("core/screenquad"))
                    .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/vanilla_rate"))
                    .withColorTargetState(0, new ColorTargetState(Optional.empty(), GpuFormat.R8_UINT, ColorTargetState.WRITE_ALL))
                    .withColorTargetState(1, new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL))
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                    .build();
            pipe = RenderSystem.getCompiledPipeline(def);
            if (pipe == null || pipe.isClosed()) throw new IllegalStateException("vanilla_rate did not compile");
            if (ubo == null) ubo = dev.createBuffer(() -> "s1mp1e vanilla shading rate", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, 32L);
        }
        int prev = cur, next = 1 - cur;
        CommandEncoder enc = dev.createCommandEncoder();
        UBO_DATA.clear();
        UBO_DATA.putFloat(rt.width).putFloat(rt.height).putFloat(1.0F / rt.width).putFloat(1.0F / rt.height);
        float t = Real.abOn("vanillanopressure") ? T : T * (1.0F + 2.0F * Math.min(pressure, 1.0F) + 2.0F * Math.max(pressure - 1.0F, 0.0F));
        UBO_DATA.putFloat(frame & 3).putFloat(t).putFloat(fresh ? 1.0F : 0.0F).putFloat(pressure).flip();
        enc.writeToBuffer(ubo.slice(), UBO_DATA);
        GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        RenderPassDescriptor desc = RenderPassDescriptor.builder(() -> "s1mp1e vanilla shading rate")
                .withColorAttachment(rateView).withColorAttachment(STATS_VIEW[next]).build();
        try (RenderPass pass = enc.createRenderPass(desc)) {
            pass.setPipeline(pipe);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("VanillaRate", ubo);
            pass.setUniform("VrColor", rt.getColorTextureView(), nearest);
            pass.setUniform("VrDepth", rt.getDepthTextureView(), nearest);
            pass.setUniform("VrPrev", STATS_VIEW[prev], nearest);
            pass.draw(3, 1, 0, 0);
        }
        cur = next;
        frame++;
        fresh = false;
        valid = true;
    }

    private static void close() {
        try { if (rateView != null) rateView.close(); } catch (Throwable ignored) { }
        try { if (rateTex != null) rateTex.close(); } catch (Throwable ignored) { }
        for (int i = 0; i < 2; i++) {
            try { if (STATS_VIEW[i] != null) STATS_VIEW[i].close(); } catch (Throwable ignored) { }
            try { if (STATS[i] != null) STATS[i].close(); } catch (Throwable ignored) { }
            STATS_VIEW[i] = null;
            STATS[i] = null;
        }
        rateView = null;
        rateTex = null;
        valid = false;
    }
}
