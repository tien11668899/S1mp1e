package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.device.SurfaceException;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSurface;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import dev.s1mp1e.client.perf.AsyncAcquire;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link AsyncAcquire}: the present (after the frame's submit) and the next vkAcquireNextImageKHR run on a helper thread;
 * acquireNextTexture takes the result (the image index and the acquire semaphore it signalled — the one RenderPearl's
 * rotation would use next — or a present error, reported the way RenderPearl does). The swapchain is recreated
 * (configure) or the surface closed only after the helper is done.
 */
@Mixin(VulkanGpuSurface.class)
public abstract class VulkanAsyncAcquireMixin {
    @Shadow @Final private VulkanDevice device;
    @Shadow @Final private VkQueue presentQueue;
    @Shadow private long swapchain;
    @Shadow @Final private long[] acquireSemaphores;
    @Shadow private long[] presentSemaphores;
    @Shadow private int currentAcquireSemaphore;
    @Shadow private int currentImageIndex;
    @Shadow private boolean swapchainSuboptimal;
    @Shadow private boolean swapchainOutOfDate;
    @Shadow private SurfaceException eatenException;

    /** Present + next acquire on the helper (the frame's submit, which signals the present semaphore, is done). */
    @Inject(method = "present", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$asyncPresent(CallbackInfo ci) {
        if (!AsyncAcquire.presentWanted() || this.swapchainOutOfDate || this.eatenException != null || this.swapchain == 0L) return;
        int image = this.currentImageIndex;
        if (image < 0 || image >= this.presentSemaphores.length) return;
        int next = (this.currentAcquireSemaphore + 1) % this.acquireSemaphores.length;
        if (AsyncAcquire.kickPresent(this, this.device.vkDevice(), this.presentQueue, this.swapchain, image,
                this.presentSemaphores[image], this.acquireSemaphores[next], next)) {
            this.currentImageIndex = -1;
            ci.cancel();
        }
    }

    /** A present on the render thread: the next acquire still goes to the helper. */
    @Inject(method = "present", at = @At("RETURN"), require = 0)
    private void s1mp1e$asyncKick(CallbackInfo ci) {
        if (!AsyncAcquire.wanted() || this.swapchainOutOfDate || this.eatenException != null || this.swapchain == 0L) return;
        int next = (this.currentAcquireSemaphore + 1) % this.acquireSemaphores.length;
        AsyncAcquire.kick(this, this.device.vkDevice(), this.swapchain, this.acquireSemaphores[next], next);
    }

    @WrapOperation(method = "present", require = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/KHRSwapchain;vkQueuePresentKHR(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkPresentInfoKHR;)I"))
    private int s1mp1e$presentLocked(VkQueue queue, VkPresentInfoKHR info, Operation<Integer> original) {
        AsyncAcquire.QUEUE.lock();
        try {
            return original.call(queue, info);
        } finally {
            AsyncAcquire.QUEUE.unlock();
        }
    }

    @Inject(method = "acquireNextTexture", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$asyncTake(CallbackInfo ci) {
        if (this.eatenException != null || this.swapchainOutOfDate) {
            AsyncAcquire.drain(this, this.presentQueue, this.acquireSemaphores);   // the original reports the error
            return;
        }
        AsyncAcquire.Result r = AsyncAcquire.take(this, this.swapchain, this.presentQueue, this.acquireSemaphores);
        if (r == null) return;
        int pc = r.presentCode();
        if (pc == AsyncAcquire.VK_ERROR_OUT_OF_DATE_KHR) {
            // as RenderPearl's present: remembered, thrown by the acquire (the original, below)
            this.swapchainSuboptimal = true;
            this.swapchainOutOfDate = true;
            this.eatenException = new SurfaceException("Failed to present image, swapchain out of date");
            return;
        }
        if (pc == AsyncAcquire.VK_SUBOPTIMAL_KHR) this.swapchainSuboptimal = true;
        else if (pc != VK10.VK_SUCCESS) VulkanUtils.crashIfFailure(this.device, pc, "Failed to present image (helper thread)");
        if (!r.acquired()) return;
        this.currentAcquireSemaphore = r.semIndex();
        this.currentImageIndex = r.imageIndex();
        if (r.suboptimal()) this.swapchainSuboptimal = true;
        ci.cancel();
    }

    @Inject(method = {"configure", "close"}, at = @At("HEAD"), require = 0)
    private void s1mp1e$asyncDrain(CallbackInfo ci) {
        AsyncAcquire.drain(this, this.presentQueue, this.acquireSemaphores);
    }
}
