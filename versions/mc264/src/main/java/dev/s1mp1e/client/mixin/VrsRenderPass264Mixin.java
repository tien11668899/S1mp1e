package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.backend.vulkan.RenderPassCache;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import dev.s1mp1e.client.real.RealVrs;
import dev.s1mp1e.client.real.RealVrsPass;
import java.nio.LongBuffer;
import java.util.List;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 26.4 著色率附件（real.RealVrsPass）：要掛附件的 pass 換成有附件的 VkRenderPass 變體，framebuffer 多掛那張圖。 */
@Mixin(value = VulkanCommandEncoder.class, remap = false)
public abstract class VrsRenderPass264Mixin {
    @WrapOperation(method = "createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/backend/api/RenderPassBackend;",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/backend/vulkan/RenderPassCache;getRenderPass(Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout;Ljava/util/List;)J"))
    private long s1mp1e$ratePass(RenderPassCache cache, RenderPassLayout layout, List<RenderPassDescriptor.Attachment> atts, Operation<Long> original,
                                 @Local(argsOnly = true) RenderPassDescriptor descriptor) {
        RealVrsPass.pendingView = 0L;
        long view = RealVrs.rateView(descriptor);
        if (view != 0L) {
            long rp = RealVrsPass.ratePass(cache, layout, atts, original);
            if (rp != 0L) {
                RealVrsPass.pendingView = view;
                return rp;
            }
        }
        return original.call(cache, layout, atts);
    }

    @WrapOperation(method = "createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/backend/api/RenderPassBackend;",
            at = @At(value = "INVOKE",
                    target = "Lorg/lwjgl/vulkan/VK12;vkCreateFramebuffer(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkFramebufferCreateInfo;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"))
    private int s1mp1e$rateFramebuffer(VkDevice device, VkFramebufferCreateInfo info, VkAllocationCallbacks callbacks, LongBuffer out, Operation<Integer> original) {
        return RealVrsPass.createFramebuffer(device, info, callbacks, out, original);
    }
}
