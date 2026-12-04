package dev.s1mp1e.client.mixin;

import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSurface;
import java.nio.LongBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VkExtent2D;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Benchmark switches for the Vulkan swapchain, with a log line of what it was created with. At 900+ FPS the render
 * thread waited ~1 ms in vkAcquireNextImageKHR on a third of the frames. {@code S1MP1E_VK_SWAP_IMAGES=n} asks for at
 * least n images (vanilla: max(3, the surface minimum)); {@code S1MP1E_VK_PRESENT=0..3} forces VkPresentModeKHR
 * (0 immediate, 1 mailbox, 2 fifo, 3 fifo relaxed). Unset = vanilla.
 * <p>
 * FIFO priming (experiment, off by default, {@code S1MP1E_VK_FIFO_PRIME=1} turns it on): a developer report says that on NVIDIA
 * under Windows a Vulkan window whose surface never had a FIFO swapchain is presented as "Composed: Copy with GPU GDI", and
 * that after one FIFO swapchain IMMEDIATE / MAILBOX go "Hardware: Independent Flip". Here it made things much worse
 * (frame time doubled, frames bunched at the refresh interval), so it stays off.
 */
@Mixin(VulkanGpuSurface.class)
public abstract class VulkanSwapchainMixin {
    @Unique private static final int IMAGES = parse(System.getenv("S1MP1E_VK_SWAP_IMAGES"), 8);
    @Unique private static final int PRESENT = parse(System.getenv("S1MP1E_VK_PRESENT"), 3) - 1;   // -1 = vanilla
    // 2026-11-30 實測（4K 視窗、RTX 5060、Win10）：預熱之後幀時間從 1.63 ms 變成 3.1 ms，兩成多的幀卡在 239 Hz 的刷新間隔上
    // （像被垂直同步）。所以預設關，只留 S1MP1E_VK_FIFO_PRIME=1 做實驗
    @Unique private static final boolean FIFO_PRIME = "1".equals(System.getenv("S1MP1E_VK_FIFO_PRIME"));

    @Shadow @Final private VulkanDevice device;
    @Shadow @Final private long surface;
    @Shadow @Final private int swapchainImageFormat;
    @Unique private boolean s1mp1e$fifoPrimed;

    @Unique
    private static int parse(String s, int max) {
        try { return s == null ? 0 : Math.max(0, Math.min(max, Integer.parseInt(s.trim()))) + (max == 3 ? 1 : 0); }
        catch (NumberFormatException e) { return 0; }
    }

    @Inject(method = "configure", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanGpuSurface;destroySwapchain()V", shift = At.Shift.AFTER), require = 0)
    private void s1mp1e$fifoPrime(GpuSurface.Configuration config, CallbackInfo ci) {
        int mode = PRESENT >= 0 ? PRESENT : (config.presentMode() == GpuSurface.PresentMode.FIFO ? KHRSurface.VK_PRESENT_MODE_FIFO_KHR : -1);
        if (!FIFO_PRIME || s1mp1e$fifoPrimed || mode == KHRSurface.VK_PRESENT_MODE_FIFO_KHR) return;
        s1mp1e$fifoPrimed = true;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSurfaceCapabilitiesKHR caps = VkSurfaceCapabilitiesKHR.calloc(stack);
            int r = KHRSurface.vkGetPhysicalDeviceSurfaceCapabilitiesKHR(device.vkDevice().getPhysicalDevice(), surface, caps);
            int w = Math.max(caps.minImageExtent().width(), Math.min(caps.maxImageExtent().width(), config.width()));
            int h = Math.max(caps.minImageExtent().height(), Math.min(caps.maxImageExtent().height(), config.height()));
            if (r != 0 || w <= 0 || h <= 0) {
                s1mp1e$fifoPrimed = false;   // 視窗最小化之類：下次建交換鏈再試
                return;
            }
            VkSwapchainCreateInfoKHR info = VkSwapchainCreateInfoKHR.calloc(stack).sType$Default()
                    .surface(surface)
                    .minImageCount(Math.max(3, caps.minImageCount()))
                    .imageFormat(swapchainImageFormat)
                    .imageColorSpace(KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                    .imageExtent(VkExtent2D.calloc(stack).set(w, h))
                    .imageArrayLayers(1)
                    .imageUsage(2)   // TRANSFER_DST, same as the real one
                    .imageSharingMode(0)
                    .preTransform(caps.currentTransform())
                    .compositeAlpha(1)
                    .presentMode(KHRSurface.VK_PRESENT_MODE_FIFO_KHR)
                    .clipped(true);
            LongBuffer handle = stack.callocLong(1);
            int c = KHRSwapchain.vkCreateSwapchainKHR(device.vkDevice(), info, null, handle);
            if (c == 0) KHRSwapchain.vkDestroySwapchainKHR(device.vkDevice(), handle.get(0), null);
            System.out.println("[S1mp1e] Vulkan swapchain: primed the window with a FIFO swapchain " + w + "x" + h + " (result " + c + ")");
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Vulkan swapchain: FIFO priming failed: " + t);
        }
    }

    @ModifyArg(method = "configure", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;minImageCount(I)Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;"), require = 0)
    private int s1mp1e$images(int n) {
        int images = Math.max(n, IMAGES);
        System.out.println("[S1mp1e] Vulkan swapchain: min images " + images + " (vanilla " + n + ")");
        return images;
    }

    /**
     * 實驗（S1MP1E_VK_SWAP_RGBA=1）：交換鏈用 R8G8B8A8（和主畫面同格式）。原版挑驅動列出的第一個 RGBA8 / BGRA8，NVIDIA 先列 BGRA8，
     * 最後貼到視窗的 vkCmdBlitImage 要換通道順序；同格式時也許走得比較快。
     */
    @Unique private static final boolean SWAP_RGBA = "1".equals(System.getenv("S1MP1E_VK_SWAP_RGBA"));

    @Inject(method = "pickSwapchainSurfaceFormat", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$rgbaSwapchain(org.lwjgl.vulkan.VkSurfaceFormatKHR.Buffer formats,
                                      org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<org.lwjgl.vulkan.VkSurfaceFormatKHR> cir) {
        if (!SWAP_RGBA) return;
        for (org.lwjgl.vulkan.VkSurfaceFormatKHR f : formats) {
            if (f.colorSpace() == 0 && f.format() == 37) {
                System.out.println("[S1mp1e] Vulkan swapchain: R8G8B8A8 (experiment)");
                cir.setReturnValue(f);
                return;
            }
        }
    }

    @ModifyArg(method = "configure", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;presentMode(I)Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;"), require = 0)
    private int s1mp1e$presentMode(int mode) {
        int m = PRESENT >= 0 ? PRESENT : mode;
        dev.s1mp1e.client.perf.FastSync.presentMode = m;
        System.out.println("[S1mp1e] Vulkan swapchain: present mode " + m + " (vanilla " + mode + "; 0 immediate, 1 mailbox, 2 fifo, 3 fifo relaxed)");
        return m;
    }
}
