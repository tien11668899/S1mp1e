package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import dev.s1mp1e.client.real.RealMesh;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 網格著色器（{@link RealMesh}）自己讀地形的頂點、索引緩衝（texel buffer）：裝置開了網格著色器時，頂點、索引用途的緩衝
 * 多一個 VK_BUFFER_USAGE_UNIFORM_TEXEL_BUFFER_BIT（4）——Vulkan 規定建 buffer view 的緩衝要有這個用途。
 */
@Mixin(value = VulkanConst.class, remap = false)
public abstract class RealMeshBufferUsageMixin {
    @ModifyReturnValue(method = "bufferUsageToVk", at = @At("RETURN"))
    private static int s1mp1e$texelUsage(int vk, @Local(argsOnly = true) int usage) {
        // GpuBuffer.USAGE_VERTEX 32 | USAGE_INDEX 64
        return (usage & (32 | 64)) != 0 && RealMesh.deviceOn() ? vk | 4 : vk;
    }
}
