package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.sodium.IndexedOpaque;
import java.util.Collection;
import net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.BuilderTaskOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：實心地形的本地索引（{@link IndexedOpaque}）——上傳（U2）。Sodium 0.9.2+mc26.3 的
 * {@code uploadResults(RenderRegion, Collection, UniformBufferManager)}（private，一個區域一次）只替半透明傳索引
 * （儲存、擁有者編號、setIndexData 都寫死 TRANSLUCENT）；它傳完頂點之後，實心的索引在這裡傳。
 * 用 RETURN（每個 return 都插），中途沒東西可傳而提早 return 的那條路也會走到——拿掉「這次沒有實心的面」的舊索引要靠它。
 */
@Mixin(value = RenderRegionManager.class, remap = false)
public abstract class RealSodiumIndexedUploadMixin {
    @Inject(method = "uploadResults(Lnet/caffeinemc/mods/sodium/client/render/chunk/region/RenderRegion;Ljava/util/Collection;Lnet/caffeinemc/mods/sodium/client/render/chunk/UniformBufferManager;)V",
            at = @At("RETURN"))
    private void s1mp1e$uploadSolidIndices(RenderRegion region, Collection<BuilderTaskOutput> results, UniformBufferManager uniforms,
                                           CallbackInfo ci) {
        IndexedOpaque.uploadIndices(region, results);
    }
}
