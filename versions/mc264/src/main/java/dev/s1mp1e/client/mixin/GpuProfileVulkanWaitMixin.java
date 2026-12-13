package dev.s1mp1e.client.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import dev.s1mp1e.client.perf.GpuProfiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** {@link GpuProfiler}: render-thread time spent waiting for earlier submissions to finish (Vulkan backend). */
@Mixin(VulkanCommandEncoder.class)
public abstract class GpuProfileVulkanWaitMixin {
    @Unique private static long s1mp1e$t0;

    @Inject(method = "awaitSubmitCompletion", at = @At("HEAD"), require = 0)
    private void s1mp1e$waitHead(long a, long b, CallbackInfoReturnable<Boolean> cir) { if (GpuProfiler.ON) s1mp1e$t0 = System.nanoTime(); }

    @Inject(method = "awaitSubmitCompletion", at = @At("RETURN"), require = 0)
    private void s1mp1e$waitTail(long a, long b, CallbackInfoReturnable<Boolean> cir) { if (GpuProfiler.ON) GpuProfiler.waitNs += System.nanoTime() - s1mp1e$t0; }

    // ---- 每幀有幾道完整屏障、幾個 render pass、幾次寫緩衝（RenderPearl 在每個 render pass 結束、每次清除、寫入、複製後
    //      都插一道「全部階段等全部階段」的屏障）
    @Inject(method = "memoryBarrier(Lorg/lwjgl/vulkan/VkCommandBuffer;Lorg/lwjgl/system/MemoryStack;)V", at = @At("HEAD"), require = 0)
    private static void s1mp1e$countBarrier(org.lwjgl.vulkan.VkCommandBuffer cb, org.lwjgl.system.MemoryStack stack,
                                             org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.barriers++;
    }

    @Inject(method = "createRenderPass", at = @At("HEAD"), require = 0)
    private void s1mp1e$countPass(com.mojang.renderpearl.api.commands.RenderPassDescriptor d,
                                  CallbackInfoReturnable<?> cir) {
        if (GpuProfiler.ON) GpuProfiler.renderPasses++;
    }

    @Inject(method = "writeToBuffer", at = @At("HEAD"), require = 0)
    private void s1mp1e$countWrite(com.mojang.renderpearl.api.buffers.GpuBufferSlice dst, java.nio.ByteBuffer data,
                                   org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.bufferWrites++;
    }
}
