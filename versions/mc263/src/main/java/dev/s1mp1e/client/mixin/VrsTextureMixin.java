package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import dev.s1mp1e.client.real.RealVrs;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 可變著色率（{@link RealVrs}）：著色率附件的貼圖多一個用途（VK_IMAGE_USAGE_FRAGMENT_SHADING_RATE_ATTACHMENT_BIT_KHR）。 */
@Mixin(value = VulkanGpuTexture.class, remap = false)
public abstract class VrsTextureMixin {
    @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanConst;textureUsageToVk(ILcom/mojang/renderpearl/api/GpuFormat;)I"))
    private int s1mp1e$rateUsage(int usage, GpuFormat format, Operation<Integer> original, @Local(argsOnly = true) String label) {
        int vk = original.call(usage, format);
        return RealVrs.isRateTexture(label) ? vk | 0x100 : vk;
    }
}
