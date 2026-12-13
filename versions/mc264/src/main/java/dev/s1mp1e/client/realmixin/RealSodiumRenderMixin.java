package dev.s1mp1e.client.realmixin;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import dev.s1mp1e.client.real.Real;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：Sodium 畫一層地形之前，把我們的地形著色器要的資料（每幀共用資料、大氣常數）設在 render pass 上；
 * render pass 會在 Sodium 換上管線時自動綁定（名字不在管線裡的就忽略）。
 */
@Mixin(value = DefaultChunkRenderer.class, remap = false)
public abstract class RealSodiumRenderMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void s1mp1e$realUniforms(ChunkRenderMatrices matrices, ChunkRenderListIterable lists, TerrainRenderPass pass,
                                     CameraTransform camera, FogParameters fog, boolean translucentSort, RenderPass renderPass,
                                     GpuBufferSlice globals, GpuBuffer sectionTimes, OitStage stage, boolean last,
                                     CallbackInfo ci) {
        if (Real.inLevel) Real.bindTerrain(renderPass);
        // 體素磚（bricks.Bricks）用 Sodium 實心那一層同一套 u_Globals、區塊時間、貼圖集
        if (!pass.isTranslucent() && !pass.supportsFragmentDiscard()) {
            dev.s1mp1e.client.real.bricks.Bricks.sodiumGlobals = globals;
            dev.s1mp1e.client.real.bricks.Bricks.sodiumSectionTimes = sectionTimes;
            dev.s1mp1e.client.real.bricks.Bricks.sodiumAtlas = pass.getAtlas();
            // Sodium 0.9.4 no longer passes the sampler in: it takes the level renderer's terrain sampler (same here)
            dev.s1mp1e.client.real.bricks.Bricks.sodiumSampler =
                    ((net.caffeinemc.mods.sodium.client.world.LevelRendererExtension) net.minecraft.client.Minecraft.getInstance().levelRenderer)
                            .sodium$getTerrainSampler();
        }
        if (dev.s1mp1e.client.perf.GpuProfiler.ON) {
            dev.s1mp1e.client.perf.GpuProfiler.mark("~sodium " + s1mp1e$passName(pass));
            dev.s1mp1e.client.perf.GpuProfiler.sodiumPass = pass.isTranslucent() ? 2 : pass.supportsFragmentDiscard() ? 1 : 0;
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void s1mp1e$realProfTail(ChunkRenderMatrices matrices, ChunkRenderListIterable lists, TerrainRenderPass pass,
                                     CameraTransform camera, FogParameters fog, boolean translucentSort, RenderPass renderPass,
                                     GpuBufferSlice globals, GpuBuffer sectionTimes, OitStage stage, boolean last,
                                     CallbackInfo ci) {
        if (dev.s1mp1e.client.perf.GpuProfiler.ON) {
            dev.s1mp1e.client.perf.GpuProfiler.mark("sodium " + s1mp1e$passName(pass));
            dev.s1mp1e.client.perf.GpuProfiler.sodiumPass = -1;
        }
    }

    /**
     * 遮擋剔除：Sodium 只在可見清單變了才重組每個區域的繪製批次，剔除的判斷可能變了的時候要它重組——平常每幀輪流
     * 1/8 的區域，相機跑出餘量或開關變了才全部（{@link dev.s1mp1e.client.real.Occlusion#takeRefreshPhase}）。
     */
    @Inject(method = "prepare", at = @At("HEAD"))
    private void s1mp1e$occlusionRefresh(net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable lists,
                                        CameraTransform camera, boolean flag, CallbackInfo ci) {
        dev.s1mp1e.client.real.bricks.Bricks.update();
        dev.s1mp1e.client.real.sodium.LodScheduler.check(lists);
        dev.s1mp1e.client.real.sodium.OcclusionFilter.recheck(lists);
        dev.s1mp1e.client.real.sodium.OcclusionFilter.uncull(lists);
        int phase = dev.s1mp1e.client.real.Occlusion.takeRefreshPhase();
        if (dev.s1mp1e.client.real.sodium.OcclusionFilter.ringChanged()) phase = -1;   // 探測 J_ringskip 切換：全部重組
        if (phase == -2) return;
        java.util.Iterator<net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList> it = lists.iterator(false);
        while (it.hasNext()) {
            net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion r = it.next().getRegion();
            if (phase == -1 || dev.s1mp1e.client.real.Occlusion.regionPhase(r.getChunkX(), r.getChunkY(), r.getChunkZ()) == phase)
                r.clearAllCachedBatches();
        }
    }

    /** 遮擋剔除（{@link dev.s1mp1e.client.real.Occlusion}）：組繪製清單時跳過被完全擋住的區塊。 */
    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(method = "fillCommandBuffer", at = @At(value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderList;sectionsWithGeometryIterator(Z)Lnet/caffeinemc/mods/sodium/client/util/iterator/ByteIterator;"))
    private static net.caffeinemc.mods.sodium.client.util.iterator.ByteIterator s1mp1e$occlusion(
            net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList list, boolean reverse,
            com.llamalad7.mixinextras.injector.wrapoperation.Operation<net.caffeinemc.mods.sodium.client.util.iterator.ByteIterator> original,
            @com.llamalad7.mixinextras.sugar.Local(argsOnly = true) TerrainRenderPass pass) {
        net.caffeinemc.mods.sodium.client.util.iterator.ByteIterator it = original.call(list, reverse);
        if (it == null) return it;
        net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion r = list.getRegion();
        if (!dev.s1mp1e.client.real.Occlusion.active()) {
            // 這一幀不剔除：這個區域重組後沒有被剔除的區塊（剔除紀錄跟著清掉）
            dev.s1mp1e.client.real.sodium.OcclusionFilter.clear(r);
        } else {
            it = new dev.s1mp1e.client.real.sodium.OcclusionFilter(it, r);
        }
        // 體素磚接手的區塊：實心、鏤空兩層不畫網格（半透明那一層照畫：水、岩漿、玻璃）
        if (!pass.isTranslucent() && Real.inLevel && dev.s1mp1e.client.real.bricks.Bricks.on()) it = dev.s1mp1e.client.real.bricks.BrickFilter.wrap(it, r);
        return it;
    }

    /** 效能 A/B（nofacecull）：關掉 Sodium 依方向剔除面（繪製次數少一半以上、三角形多一倍），量地形是卡在繪製次數還是三角形。 */
    @com.llamalad7.mixinextras.injector.ModifyExpressionValue(method = "prepare", at = @At(value = "FIELD",
            target = "Lnet/caffeinemc/mods/sodium/client/gui/SodiumOptions$PerformanceSettings;useBlockFaceCulling:Z"), require = 0)
    private boolean s1mp1e$abFaceCull(boolean original) {
        return original && !Real.abOn("nofacecull");
    }

    private static String s1mp1e$passName(TerrainRenderPass pass) {
        return pass.isTranslucent() ? "translucent" : pass.supportsFragmentDiscard() ? "cutout" : "solid";
    }
}
