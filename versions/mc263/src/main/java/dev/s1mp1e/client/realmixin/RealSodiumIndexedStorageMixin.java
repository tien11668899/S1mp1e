package dev.s1mp1e.client.realmixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.s1mp1e.client.real.sodium.IndexedOpaque;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * S1mp1e Real：實心地形的本地索引（{@link IndexedOpaque}）——區域替實心 pass 建的 SectionRenderDataStorage 也要能存索引（U1）。
 * Sodium 0.9.2+mc26.3（javap）：{@code createStorage} 是 {@code new SectionRenderDataStorage(pass.isTranslucent())}；
 * 只改傳給建構子的那個值，不動 isTranslucent 本身（排序、反向走訪都還靠它）。
 * 開關在 RenderSectionManager 建好時就鎖定，所以同一個區域的儲存不會一半存索引一半不存。
 */
@Mixin(value = RenderRegion.class, remap = false)
public abstract class RealSodiumIndexedStorageMixin {
    @WrapOperation(method = "createStorage(Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;)Lnet/caffeinemc/mods/sodium/client/render/chunk/data/SectionRenderDataStorage;",
            at = @At(value = "INVOKE",
                    target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;isTranslucent()Z"))
    private boolean s1mp1e$storeIndices(TerrainRenderPass pass, Operation<Boolean> original) {
        return original.call(pass) || IndexedOpaque.isIndexed(pass);
    }
}
