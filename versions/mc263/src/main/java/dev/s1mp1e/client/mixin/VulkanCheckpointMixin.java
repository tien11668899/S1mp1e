package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.real.Real;
import java.util.function.Supplier;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * RenderPearl 在 NVIDIA 上自動開著診斷檢查點（VK_NV_device_diagnostic_checkpoints）：每個 render pass 的開始、結束都記一個
 * vkCmdSetCheckpointNV（和它的標籤字串）——只有顯示卡當掉時用來印「卡在哪一個 pass」。效能 A/B 的 nocheckpoint（J_nocheckpoint）
 * 或 S1MP1E_VK_CHECKPOINTS=0 時不記。
 */
@Mixin(targets = "com.mojang.renderpearl.backend.vulkan.checkpoints.AbstractCheckpointStorage", remap = false)
public abstract class VulkanCheckpointMixin {
    private static final boolean OFF = "0".equals(System.getenv("S1MP1E_VK_CHECKPOINTS"));

    @Inject(method = "recordCheckpoint(Lorg/lwjgl/vulkan/VkCommandBuffer;Lcom/mojang/renderpearl/backend/vulkan/checkpoints/CheckpointExtension$CheckpointType;Ljava/util/function/Supplier;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$skipCheckpoint(VkCommandBuffer commandBuffer, @org.spongepowered.asm.mixin.injection.Coerce Object type, Supplier<String> label,
                                       CallbackInfo ci) {
        if (OFF || Real.abOn("nocheckpoint")) ci.cancel();
    }
}
