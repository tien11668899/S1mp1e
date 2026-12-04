package dev.s1mp1e.client.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import dev.s1mp1e.client.perf.GpuProfiler;
import java.nio.IntBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link GpuProfiler}：每幀畫了多少個索引（三角形 = 索引 / 3），依 Sodium 的地形層分開（GpuProfiler.sodiumPass，
 * RealSodiumRenderMixin 設定），其他的算在一起。地形是不是卡在 GPU 的三角形吞吐量，要先知道數量。
 */
@Mixin(VulkanRenderPass.class)
public abstract class GpuProfileDrawMixin {
    @Inject(method = "multiDrawIndexed(Ljava/nio/IntBuffer;III)V", at = @At("HEAD"), require = 0)
    private void s1mp1e$countMulti(IntBuffer params, int instanceCount, int firstInstance, int drawCount, CallbackInfo ci) {
        if (!GpuProfiler.ON) return;
        long sum = 0L;
        int base = params.position();
        // VkMultiDrawIndexedInfoEXT：firstIndex, indexCount, vertexOffset
        for (int i = 0; i < drawCount; i++) sum += params.get(base + i * 3 + 1);
        GpuProfiler.countIndices(sum * Math.max(1, instanceCount), drawCount);
    }

    @Inject(method = "drawIndexed", at = @At("HEAD"), require = 0)
    private void s1mp1e$countIndexed(int indexCount, int instanceCount, int firstIndex, int vertexOffset, int firstInstance, CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.countIndices((long) indexCount * Math.max(1, instanceCount), 1);
    }
}
