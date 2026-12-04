package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.s1mp1e.client.perf.AsyncAcquire;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSubmitInfo2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * {@link AsyncAcquire#QUEUE}: the graphics queue is externally synchronised — RenderPearl's submit and waitIdle take the
 * same lock as the helper thread's present.
 */
@Mixin(targets = {"com.mojang.renderpearl.backend.vulkan.VulkanQueue", "com.mojang.renderpearl.backend.vulkan.VulkanQueue$Submission"})
public abstract class VulkanQueueLockMixin {
    @WrapOperation(method = "close", require = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/KHRSynchronization2;vkQueueSubmit2KHR(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkSubmitInfo2$Buffer;J)I"))
    private int s1mp1e$submitLocked(VkQueue queue, VkSubmitInfo2.Buffer submits, long fence, Operation<Integer> original) {
        boolean prof = dev.s1mp1e.client.perf.GpuProfiler.ON;
        long t0 = prof ? System.nanoTime() : 0L;
        AsyncAcquire.QUEUE.lock();
        long t1 = prof ? System.nanoTime() : 0L;
        try {
            return original.call(queue, submits, fence);
        } finally {
            AsyncAcquire.QUEUE.unlock();
            if (prof) {
                // GPUPROF：等鎖多久（輔助執行緒的 present 擋住送出）、送出本身多久
                dev.s1mp1e.client.perf.GpuProfiler.frameWork(2, t1 - t0);
                dev.s1mp1e.client.perf.GpuProfiler.frameWork(3, System.nanoTime() - t1);
            }
        }
    }

    @WrapOperation(method = "waitIdle", require = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK12;vkQueueWaitIdle(Lorg/lwjgl/vulkan/VkQueue;)I"))
    private int s1mp1e$waitIdleLocked(VkQueue queue, Operation<Integer> original) {
        AsyncAcquire.QUEUE.lock();
        try {
            return original.call(queue);
        } finally {
            AsyncAcquire.QUEUE.unlock();
        }
    }
}
