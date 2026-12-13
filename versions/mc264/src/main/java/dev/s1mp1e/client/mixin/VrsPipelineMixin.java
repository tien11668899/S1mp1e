package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import dev.s1mp1e.client.real.RealVrs;
import java.nio.LongBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineFragmentShadingRateStateCreateInfoKHR;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 可變著色率（{@link RealVrs}）：地形與遠景的管線掛上「照頂點著色器給的著色率（有附件時取較粗的）」，天空、最後合成、TAA 掛上
 * 「照附件」；裝置開了附件功能時，所有管線都加上動態渲染規定的旗標（pass 有沒有掛附件都能用）。
 */
@Mixin(value = VulkanRenderPipeline.class, remap = false)
public abstract class VrsPipelineMixin {
    @WrapOperation(method = "compile", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK12;vkCreateGraphicsPipelines(Lorg/lwjgl/vulkan/VkDevice;JLorg/lwjgl/vulkan/VkGraphicsPipelineCreateInfo$Buffer;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"))
    private static int s1mp1e$vrs(VkDevice device, long cache, VkGraphicsPipelineCreateInfo.Buffer infos, VkAllocationCallbacks callbacks, LongBuffer out,
                                  Operation<Integer> original, @Local(argsOnly = true) VulkanDevice vulkanDevice,
                                  @Local(argsOnly = true) CompiledRenderPipeline.CreateInfo info) {
        int kind = RealVrs.kind(info.name());
        boolean flag = RealVrs.flagPipelines();
        boolean combine = RealVrs.attachCombine();
        // perf.DirectPresent：所有管線的 front face 都改成動態（翻轉的 pass 用反方向）
        boolean frontFace = dev.s1mp1e.client.perf.DirectPresent.dynamicFrontFace();
        if (kind == 0 && !flag && !frontFace) return original.call(device, cache, infos, callbacks, out);
        long before = infos.pNext();
        int flags = infos.flags();
        org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo dynBefore = infos.pDynamicState();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (frontFace && dynBefore != null) {
                java.nio.IntBuffer old = dynBefore.pDynamicStates();
                int n = old == null ? 0 : old.remaining();
                java.nio.IntBuffer states = stack.mallocInt(n + 1);
                for (int i = 0; i < n; i++) states.put(i, old.get(old.position() + i));
                states.put(n, org.lwjgl.vulkan.EXTExtendedDynamicState.VK_DYNAMIC_STATE_FRONT_FACE_EXT);
                infos.pDynamicState(org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default().pDynamicStates(states));
            }
            if (flag) infos.flags(flags | 0x00200000);   // VK_PIPELINE_CREATE_RENDERING_FRAGMENT_SHADING_RATE_ATTACHMENT_BIT_KHR
            if (kind != 0) {
                VkPipelineFragmentShadingRateStateCreateInfoKHR rate = VkPipelineFragmentShadingRateStateCreateInfoKHR.calloc(stack).sType$Default();
                rate.fragmentSize(e -> e.width(kind == 3 ? 2 : 1).height(kind == 3 ? 2 : 1));
                if (kind == 3) {
                    rate.combinerOps(0, 0);                  // 管線的 2x2（KEEP：頂點著色器不給）
                    rate.combinerOps(1, 0);                  // 附件不管（KEEP）
                } else if (kind == 1) {
                    rate.combinerOps(0, 1);                  // 管線 × 圖元：用圖元（頂點著色器）給的（REPLACE）
                    rate.combinerOps(1, combine ? 3 : 0);    // × 附件：取較粗的（MAX）；沒有附件功能就不用（KEEP）
                } else {
                    rate.combinerOps(0, 0);                  // 管線的 1x1（KEEP）
                    rate.combinerOps(1, 1);                  // × 附件：用附件的（REPLACE；沒掛附件就是 1x1）
                }
                rate.pNext(before);
                infos.pNext(rate.address());
            }
            return original.call(device, cache, infos, callbacks, out);
        } finally {
            infos.pNext(before);
            infos.flags(flags);
            infos.pDynamicState(dynBefore);
        }
    }
}
