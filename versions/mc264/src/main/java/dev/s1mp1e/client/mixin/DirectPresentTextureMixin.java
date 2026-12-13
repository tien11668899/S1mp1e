package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import dev.s1mp1e.client.perf.DirectPresent;
import java.nio.LongBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.VkBufferMemoryBarrier;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * {@link DirectPresent}: a VulkanGpuTexture over a swapchain image — no allocation, no initial layout barrier (the image
 * is not acquired then; DirectPresent moves it to GENERAL each frame), nothing freed (allocation 0).
 */
@Mixin(value = VulkanGpuTexture.class, remap = false)
public abstract class DirectPresentTextureMixin {
    @WrapOperation(method = "<init>", require = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/util/vma/Vma;vmaCreateImage(JLorg/lwjgl/vulkan/VkImageCreateInfo;Lorg/lwjgl/util/vma/VmaAllocationCreateInfo;Ljava/nio/LongBuffer;Lorg/lwjgl/PointerBuffer;Lorg/lwjgl/util/vma/VmaAllocationInfo;)I"))
    private int s1mp1e$wrap(long allocator, VkImageCreateInfo info, VmaAllocationCreateInfo alloc, LongBuffer image, PointerBuffer allocation,
                            VmaAllocationInfo allocInfo, Operation<Integer> original) {
        long wrap = DirectPresent.wrapping();
        if (wrap == 0L) return original.call(allocator, info, alloc, image, allocation, allocInfo);
        image.put(0, wrap);
        allocation.put(0, 0L);
        return 0;
    }

    @WrapOperation(method = "<init>", require = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK12;vkCmdPipelineBarrier(Lorg/lwjgl/vulkan/VkCommandBuffer;IIILorg/lwjgl/vulkan/VkMemoryBarrier$Buffer;Lorg/lwjgl/vulkan/VkBufferMemoryBarrier$Buffer;Lorg/lwjgl/vulkan/VkImageMemoryBarrier$Buffer;)V"))
    private void s1mp1e$noInitBarrier(VkCommandBuffer cb, int src, int dst, int flags, VkMemoryBarrier.Buffer mem, VkBufferMemoryBarrier.Buffer buf,
                                      VkImageMemoryBarrier.Buffer img, Operation<Void> original) {
        if (DirectPresent.wrapping() == 0L) original.call(cb, src, dst, flags, mem, buf, img);
    }

    @WrapOperation(method = "destroy", require = 0, at = @At(value = "INVOKE", target = "Lorg/lwjgl/util/vma/Vma;vmaDestroyImage(JJJ)V"))
    private void s1mp1e$noFree(long allocator, long image, long allocation, Operation<Void> original) {
        if (allocation != 0L) original.call(allocator, image, allocation);
    }
}
