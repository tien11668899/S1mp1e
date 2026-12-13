package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import dev.s1mp1e.client.real.RealVrs;
import java.util.Set;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 可變著色率（{@link RealVrs}）：裝置建立時多要一個可有可無的功能，不支援就不開。 */
@Mixin(value = VulkanFeatureSets.class, remap = false)
public abstract class VrsFeatureMixin {
    @ModifyReturnValue(method = "optionalFeatureSets", at = @At("RETURN"))
    private static Set<FeatureSet> s1mp1e$vrs(Set<FeatureSet> sets) {
        // 網格著色器（RealMesh）也在這裡一起要
        // 直接畫進交換鏈（perf.DirectPresent）要的動態 front face 也在這裡
        return dev.s1mp1e.client.perf.DirectPresent.withFeature(dev.s1mp1e.client.real.RealMesh.withFeature(RealVrs.withFeature(sets)));
    }
}
