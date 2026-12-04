package dev.s1mp1e.client.realmixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.s1mp1e.client.real.sodium.IndexedOpaque;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * S1mp1e Real：實心地形的本地索引（{@link IndexedOpaque}）——畫（Sodium 0.9.2+mc26.3 的 DefaultChunkRenderer，javap 有區域變數表）。
 * <ul>
 *   <li>prepare / render 的區域變數 {@code useIndexedTessellation}（原本 = pass.isTranslucent() && indexedRenderingEnabled）：
 *       實心也是 true → prepare 不替它擴充共用的四邊形索引，render 不綁共用索引、改成每個區域綁區域的索引緩衝；</li>
 *   <li>fillCommandBuffer：本地索引的區塊原本交給 addLocalIndexedDrawCommands（只給半透明用：索引數 = 頂點數 / 4 * 6、
 *       slot 當成面向編號）——實心改用 {@link IndexedOpaque#addRuns}（照 slot 的面向表、七個欄位是索引數）；</li>
 *   <li>沒有本地索引的實心區塊會走到 addSharedIndexedDrawCommands：區域的索引緩衝裡沒有共用的四邊形樣式，畫了是亂的 →
 *       不畫，並關掉整個功能（{@link IndexedOpaque#noteMissing}）。</li>
 * </ul>
 */
@Mixin(value = DefaultChunkRenderer.class, remap = false)
public abstract class RealSodiumIndexedDrawMixin {
    @ModifyVariable(method = "prepare(Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderListIterable;Lnet/caffeinemc/mods/sodium/client/render/viewport/CameraTransform;Z)V",
            at = @At("STORE"), name = "useIndexedTessellation")
    private boolean s1mp1e$indexedPrepare(boolean indexed, @Local(ordinal = 0) TerrainRenderPass pass) {
        return indexed || IndexedOpaque.isIndexed(pass);
    }

    @ModifyVariable(method = "render(Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderListIterable;Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;Lnet/caffeinemc/mods/sodium/client/render/viewport/CameraTransform;Lnet/caffeinemc/mods/sodium/client/util/FogParameters;ZLcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lcom/mojang/renderpearl/api/buffers/GpuBuffer;Lnet/minecraft/client/renderer/oit/OitStage;)V",
            at = @At("STORE"), name = "useIndexedTessellation")
    private boolean s1mp1e$indexedRender(boolean indexed, @Local(argsOnly = true) TerrainRenderPass pass) {
        return indexed || IndexedOpaque.isIndexed(pass);
    }

    @WrapOperation(method = "fillCommandBuffer", at = @At(value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/DefaultChunkRenderer;addLocalIndexedDrawCommands(Lnet/caffeinemc/mods/sodium/client/gpu/device/batch/MultiDrawBatch;JI)V"))
    private static void s1mp1e$indexedRuns(MultiDrawBatch batch, long pMeshData, int mask, Operation<Void> original,
                                           @Local(argsOnly = true) TerrainRenderPass pass) {
        if (IndexedOpaque.isIndexed(pass)) IndexedOpaque.addRuns(batch, pMeshData, mask);
        else original.call(batch, pMeshData, mask);
    }

    @WrapOperation(method = "fillCommandBuffer", at = @At(value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/DefaultChunkRenderer;addSharedIndexedDrawCommands(Lnet/caffeinemc/mods/sodium/client/gpu/device/batch/MultiDrawBatch;JI)V"))
    private static void s1mp1e$noSharedForIndexed(MultiDrawBatch batch, long pMeshData, int mask, Operation<Void> original,
                                                  @Local(argsOnly = true) TerrainRenderPass pass) {
        if (IndexedOpaque.isIndexed(pass)) {
            IndexedOpaque.noteMissing(pMeshData);
            return;
        }
        original.call(batch, pMeshData, mask);
    }
}
