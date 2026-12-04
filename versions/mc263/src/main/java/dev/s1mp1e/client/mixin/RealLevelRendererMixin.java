package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTexture;
import org.joml.Vector4fc;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.framegraph.FramePass;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.s1mp1e.client.real.Real;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.renderer.CloudRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.WorldBorderRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.client.renderer.state.level.WorldBorderRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real 在原版世界渲染裡的接點：
 * <ul>
 *   <li>原版的天空（貼圖的太陽、月亮、天空盤）和雲不畫；我們的天空在主 pass 裡、不透明的東西畫完之後畫。</li>
 *   <li>半透明的那一段（Sodium 的半透明地形 = 水、玻璃、冰，地形之後的半透明物件，天氣，世界邊界）從主 pass 搬到
 *       主 pass 後面我們自己加的一個 pass：先把不透明的畫面與深度複製一份，水才能做真正的折射、依水深的吸收和反射。
 *       搬過去的東西照原版的順序畫，所以雨絲落在湖面上之類的前後關係不變。</li>
 * </ul>
 */
@Mixin(LevelRenderer.class)
public abstract class RealLevelRendererMixin {
    @Shadow @Final private LevelTargetBundle targets;
    @Shadow @Final private TextureManager textureManager;
    @Shadow @Final private LevelRenderState levelRenderState;
    @Shadow @Final private OptionsRenderState optionsRenderState;
    @Shadow @Final private WorldBorderRenderer worldBorderRenderer;
    @Shadow @Final private WeatherEffectRenderer weatherEffectRenderer;
    @Shadow private @Nullable GpuSampler chunkLayerSampler;

    @Inject(method = "addSkyPass", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$realNoVanillaSky(CallbackInfo ci) {
        if (Real.inLevel) ci.cancel();
    }

    /** 世界的 clear pass：我們畫的那一幀只清深度（顏色每個像素都會被蓋掉，見 {@link Real#skipSceneColorClear}）。 */
    @WrapOperation(method = "lambda$render$0", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;clearColorAndDepthTextures(Lcom/mojang/renderpearl/api/textures/GpuTexture;Lorg/joml/Vector4fc;Lcom/mojang/renderpearl/api/textures/GpuTexture;D)V"),
            require = 0)
    private void s1mp1e$realClearDepthOnly(CommandEncoder encoder, GpuTexture color, Vector4fc clearColor, GpuTexture depth, double clearDepth,
                                           Operation<Void> original) {
        // 剖析：清畫面之前、還沒標記到的 GPU 工作（生物場景 0.058 ms、岩漿 0.029：上傳的頂點資料、貼圖？）和清畫面本身分開記
        if (dev.s1mp1e.client.perf.GpuProfiler.ON) dev.s1mp1e.client.perf.GpuProfiler.mark("pre-clear");
        if (Real.skipSceneColorClear()) {
            dev.s1mp1e.client.real.RealClear.arm();
            try {
                encoder.clearDepthTexture(depth, clearDepth);
            } finally {
                dev.s1mp1e.client.real.RealClear.disarm();
            }
        }
        else original.call(encoder, color, clearColor, depth, clearDepth);
        if (dev.s1mp1e.client.perf.GpuProfiler.ON) dev.s1mp1e.client.perf.GpuProfiler.mark("scene clear");
    }

    @Inject(method = "executeClassicTransparency", at = @At("HEAD"))
    private void s1mp1e$realSky(ChunkSectionsToRender chunks, FeatureRenderDispatcher.PreparedFrame frame, RenderPass pass, CallbackInfo ci) {
        if (Real.inLevel) Real.drawSky(pass);
    }

    @WrapWithCondition(method = "executeClassicTransparency", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/CloudRenderer;render(Lnet/minecraft/client/CloudStatus;Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private boolean s1mp1e$realNoClouds(CloudRenderer clouds, CloudStatus status, RenderPass pass) {
        return !Real.inLevel;
    }

    // ---- 半透明的那一段：主 pass 裡不畫，搬到後面的 pass

    @WrapWithCondition(method = "executeClassicTransparency", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Z)V"))
    private boolean s1mp1e$realLateTerrain(ChunkSectionsToRender chunks, ChunkSectionLayerGroup group, RenderPass pass, GpuSampler sampler,
                                           GpuTextureView atlas, boolean wireframe) {
        return !Real.lateTranslucent();
    }

    @WrapWithCondition(method = "executeClassicTransparency", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;executeTranslucentAfterTerrain(Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private boolean s1mp1e$realLateFeatures(FeatureRenderDispatcher.PreparedFrame frame, RenderPass pass) {
        return !Real.lateTranslucent();
    }

    @WrapWithCondition(method = "executeClassicTransparency", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer;render(Lnet/minecraft/client/renderer/state/level/WeatherRenderState;Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private boolean s1mp1e$realLateWeather(WeatherEffectRenderer weather, WeatherRenderState state, RenderPass pass) {
        return !Real.lateTranslucent();
    }

    @WrapWithCondition(method = "executeClassicTransparency", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/WorldBorderRenderer;render(Lnet/minecraft/client/renderer/state/level/WorldBorderRenderState;Lcom/mojang/renderpearl/api/commands/RenderPass;Lnet/minecraft/world/phys/Vec3;D)V"))
    private boolean s1mp1e$realLateBorder(WorldBorderRenderer border, WorldBorderRenderState state, RenderPass pass, Vec3 cam, double distance) {
        return !Real.lateTranslucent();
    }

    /**
     * 主 pass 之前加一個 pass：把這一幀準備好的實體（不透明的部分）從光源方向再畫一次，成為實體的影子圖（Real.drawEntityShadows）。
     * 讀寫主畫面只是為了排在主 pass 前面（frame graph 依資源的讀寫決定順序），實際上不碰它。
     */
    @Inject(method = "addMainPass", at = @At("HEAD"))
    private void s1mp1e$realEntityShadows(FrameGraphBuilder frame, FeatureRenderDispatcher.PreparedFrame featureFrame, GpuBufferSlice terrainFog,
                                          ChunkSectionsToRender chunks, boolean consistentDepthRequired, CallbackInfo ci) {
        if (!Real.entityShadowPassNow()) return;
        FramePass pass = frame.addPass("s1mp1e real entity shadows");
        this.targets.main = pass.readsAndWrites(this.targets.main);
        pass.executes(() -> Real.drawEntityShadows(featureFrame));
    }

    /** 主 pass 之後加一個 pass：複製不透明的畫面與深度，再照原版順序畫半透明的那一段。 */
    @Inject(method = "addMainPass", at = @At("RETURN"))
    private void s1mp1e$realAddLatePass(FrameGraphBuilder frame, FeatureRenderDispatcher.PreparedFrame featureFrame, GpuBufferSlice terrainFog,
                                        ChunkSectionsToRender chunks, boolean consistentDepthRequired, CallbackInfo ci) {
        if (!Real.lateTranslucent()) return;
        FramePass pass = frame.addPass("s1mp1e real translucent");
        this.targets.main = pass.readsAndWrites(this.targets.main);
        pass.executes(() -> {
            RenderPass rp = Real.beginLateTranslucent(this.targets.main.get());
            if (rp == null) return;
            try {
                GpuTextureView atlas = this.textureManager.getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
                if (this.chunkLayerSampler != null) {
                    chunks.renderGroup(ChunkSectionLayerGroup.TRANSLUCENT, rp, this.chunkLayerSampler, atlas, this.levelRenderState.renderWireframeTerrain);
                }
                featureFrame.executeTranslucentAfterTerrain(rp);
                Vec3 cam = this.levelRenderState.cameraRenderState.pos;
                this.weatherEffectRenderer.render(this.levelRenderState.weatherRenderState, rp);
                this.worldBorderRenderer.render(this.levelRenderState.worldBorderRenderState, rp, cam, this.optionsRenderState.renderDistance * 16);
            } finally {
                rp.close();
            }
        });
    }
}
