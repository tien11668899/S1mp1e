package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.sodium.IndexedOpaque;
import java.util.Map;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：實心地形的本地索引（{@link IndexedOpaque}）——區域的索引 arena 搬動時，實心的起點也要跟著更新（U3）。
 * Sodium 0.9.2+mc26.3（javap）兩個回呼都寫死半透明：
 * <ul>
 *   <li>{@code onIndexBufferChange()}（整個緩衝換了：上傳時長大、背景整理 SharedBufferArena.continueEmptying / transferOwnerTo）
 *       只叫 TRANSLUCENT 的 onIndexBufferResized → 實心的起點會變舊、畫出亂碼；</li>
 *   <li>{@code onIndexSegmentChange(int owner)}（一段被搬走）不管擁有者是哪個 pass 都交給 TRANSLUCENT 的儲存 → 實心的擁有者會讓它丟
 *       「Index allocation is null but it was modified」。擁有者編號 = packOwnerIndex(區塊, pass) = pass << 16 | 區塊；
 *       -1（SHARED_INDEX_DATA_INDEX）是半透明的共用索引。</li>
 * </ul>
 */
@Mixin(value = RenderRegion.class, remap = false)
public abstract class RealSodiumIndexedRegionMixin {
    @Shadow
    @Final
    private Map<TerrainRenderPass, SectionRenderDataStorage> sectionRenderData;

    @Shadow
    public abstract void clearCachedBatchFor(TerrainRenderPass pass);

    @Inject(method = "onIndexBufferChange()V", at = @At("TAIL"))
    private void s1mp1e$indexBufferMoved(CallbackInfo ci) {
        for (TerrainRenderPass pass : DefaultTerrainRenderPasses.ALL) {
            if (pass.isTranslucent() || !IndexedOpaque.isIndexed(pass)) continue;
            SectionRenderDataStorage storage = this.sectionRenderData.get(pass);
            if (storage == null) continue;
            storage.onIndexBufferResized();   // 每個有本地索引的區塊重設起點（setLocalBaseElement）
            this.clearCachedBatchFor(pass);
        }
    }

    @Inject(method = "onIndexSegmentChange(I)V", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$indexSegmentMoved(int ownerIndex, CallbackInfo ci) {
        if (ownerIndex == RenderRegion.SHARED_INDEX_DATA_INDEX) return;
        int passIndex = RenderRegion.unpackPassIndex(ownerIndex);
        if (passIndex >= DefaultTerrainRenderPasses.ALL.length) return;
        TerrainRenderPass pass = DefaultTerrainRenderPasses.ALL[passIndex];
        if (pass.isTranslucent()) return;   // 半透明照 Sodium 原本的
        SectionRenderDataStorage storage = this.sectionRenderData.get(pass);
        if (storage != null) storage.onIndexSegmentChanged(RenderRegion.unpackSectionIndex(ownerIndex));
        this.clearCachedBatchFor(pass);
        ci.cancel();
    }
}
