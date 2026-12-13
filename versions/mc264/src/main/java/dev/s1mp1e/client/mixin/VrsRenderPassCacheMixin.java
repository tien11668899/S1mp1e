package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.vulkan.RenderPassCache;
import dev.s1mp1e.client.real.RealVrsPass;
import java.nio.LongBuffer;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkRenderPassCreateInfo2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 26.4 著色率附件（real.RealVrsPass）：建變體時 VkRenderPass 多一個著色率附件。 */
@Mixin(value = RenderPassCache.class, remap = false)
public abstract class VrsRenderPassCacheMixin {
    @WrapOperation(method = "getRenderPass(Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout;Lcom/mojang/renderpearl/backend/vulkan/RenderPassCache$PermutationKey;)J",
            at = @At(value = "INVOKE",
                    target = "Lorg/lwjgl/vulkan/VK12;vkCreateRenderPass2(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkRenderPassCreateInfo2;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"))
    private int s1mp1e$rate(VkDevice device, VkRenderPassCreateInfo2 info, VkAllocationCallbacks callbacks, LongBuffer out, Operation<Integer> original) {
        if (!RealVrsPass.building) return original.call(device, info, callbacks, out);
        return RealVrsPass.createRenderPass(device, info, callbacks, out, original);
    }
}
