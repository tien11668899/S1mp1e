package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSurface;
import dev.s1mp1e.client.perf.DirectPresent;
import it.unimi.dsi.fastutil.longs.LongList;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkOffset3D;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * {@link DirectPresent}: the swapchain is RGBA8 (the format every pipeline that draws main targets) and can be a colour
 * attachment / copy source; its images are handed to DirectPresent; an engaged frame presents without the blit, a flipped
 * frame that was not engaged blits without the vertical flip.
 */
@Mixin(value = VulkanGpuSurface.class, remap = false)
public abstract class DirectPresentSurfaceMixin implements DirectPresent.Surface {
    @Shadow @Final private long[] acquireSemaphores;
    @Shadow private int currentAcquireSemaphore;
    @Shadow private long[] presentSemaphores;
    @Shadow private int currentImageIndex;
    @Shadow @Final private LongList swapchainImages;
    @Shadow private int swapchainWidth;
    @Shadow private int swapchainHeight;
    @Shadow @Final private int swapchainImageFormat;

    @Override
    public int s1mp1e$imageIndex() {
        return this.currentImageIndex;
    }

    @Override
    public long s1mp1e$acquireSemaphore() {
        return this.acquireSemaphores[this.currentAcquireSemaphore];
    }

    @Override
    public long s1mp1e$presentSemaphore(int index) {
        return this.presentSemaphores[index];
    }

    @Override
    public long[] s1mp1e$images() {
        return this.swapchainImages.toLongArray();
    }

    @Override
    public int s1mp1e$width() {
        return this.swapchainWidth;
    }

    @Override
    public int s1mp1e$height() {
        return this.swapchainHeight;
    }

    @Override
    public int s1mp1e$format() {
        return this.swapchainImageFormat;
    }

    /** R8G8B8A8_UNORM / sRGB non-linear when the surface offers it (NVIDIA lists BGRA first). */
    @Inject(method = "pickSwapchainSurfaceFormat", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$rgba(VkSurfaceFormatKHR.Buffer formats, CallbackInfoReturnable<VkSurfaceFormatKHR> cir) {
        if (DirectPresent.OFF) return;
        for (VkSurfaceFormatKHR f : formats) {
            if (f.colorSpace() == 0 && f.format() == 37) {
                cir.setReturnValue(f);
                return;
            }
        }
    }

    /** + TRANSFER_SRC, SAMPLED, COLOR_ATTACHMENT (vanilla: TRANSFER_DST only). */
    @ModifyArg(method = "configure", require = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;imageUsage(I)Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;"))
    private int s1mp1e$usage(int usage) {
        return DirectPresent.OFF ? usage : usage | 0x1 | 0x4 | 0x10;
    }

    @Inject(method = {"configure", "close"}, at = @At("HEAD"), require = 0)
    private void s1mp1e$dropWrappers(CallbackInfo ci) {
        DirectPresent.dropWrappers();
    }

    @Inject(method = "configure", at = @At("RETURN"), require = 0)
    private void s1mp1e$configured(GpuSurface.Configuration config, CallbackInfo ci) {
        if (!DirectPresent.OFF) DirectPresent.onConfigured(this);
    }

    /** The frame was drawn into the swapchain image: transition + present semaphore instead of the blit. */
    @Inject(method = "blitFromTexture", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$direct(CommandEncoderBackend encoder, GpuTextureView view, CallbackInfo ci) {
        if (DirectPresent.engaged() && encoder instanceof VulkanCommandEncoder ve && DirectPresent.finish(ve)) ci.cancel();
    }

    /** Main already holds the frame top row first (a flipped frame that did not render into the image): no flip. */
    @WrapOperation(method = "blitFromTexture", require = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK12;vkCmdBlitImage(Lorg/lwjgl/vulkan/VkCommandBuffer;JIJILorg/lwjgl/vulkan/VkImageBlit$Buffer;I)V"))
    private void s1mp1e$blitNoFlip(VkCommandBuffer cb, long src, int srcLayout, long dst, int dstLayout, VkImageBlit.Buffer regions, int filter,
                                   Operation<Void> original) {
        if (DirectPresent.blitWithoutFlip()) {
            VkOffset3D d0 = regions.dstOffsets(0), d1 = regions.dstOffsets(1);
            int y0 = d0.y(), y1 = d1.y();
            d0.y(Math.min(y0, y1));
            d1.y(Math.max(y0, y1));
        }
        original.call(cb, src, srcLayout, dst, dstLayout, regions, filter);
    }
}
