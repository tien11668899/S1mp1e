package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import dev.s1mp1e.client.real.RealMesh;
import java.nio.LongBuffer;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 網格版地形管線（{@link RealMesh}，名字含 pipeline/real/tmesh/）：
 * <ul>
 *   <li>資料（descriptor）讓網格、任務著色器也能讀（RenderPearl 只給頂點 | 片段）；</li>
 *   <li>「頂點著色器」那一階段改成網格著色器（SPIR-V 已經是網格著色器，RealMeshCompilerMixin），不要頂點輸入、圖元組裝
 *       （有網格著色器的管線規定忽略它們，設成 null 比較乾淨）。</li>
 * </ul>
 * push constant 的範圍 RenderPearl 本來就給全部階段（Integer.MAX_VALUE）。
 */
@Mixin(value = VulkanRenderPipeline.class, remap = false)
public abstract class RealMeshPipelineMixin {
    @WrapOperation(method = "compile", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK12;vkCreateDescriptorSetLayout(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkDescriptorSetLayoutCreateInfo;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"))
    private static int s1mp1e$meshDescriptors(VkDevice device, VkDescriptorSetLayoutCreateInfo info, VkAllocationCallbacks callbacks,
                                              LongBuffer out, Operation<Integer> original,
                                              @Local(argsOnly = true) CompiledRenderPipeline.CreateInfo pipeline) {
        if (RealMesh.isMeshPipeline(pipeline.name())) {
            VkDescriptorSetLayoutBinding.Buffer b = info.pBindings();
            if (b != null) {
                // VK_SHADER_STAGE_TASK_BIT_EXT 0x40 | VK_SHADER_STAGE_MESH_BIT_EXT 0x80
                for (int i = 0; i < b.remaining(); i++) b.get(i).stageFlags(b.get(i).stageFlags() | 0xC0);
            }
        }
        return original.call(device, info, callbacks, out);
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK12;vkCreateGraphicsPipelines(Lorg/lwjgl/vulkan/VkDevice;JLorg/lwjgl/vulkan/VkGraphicsPipelineCreateInfo$Buffer;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"))
    private static int s1mp1e$meshStage(VkDevice device, long cache, VkGraphicsPipelineCreateInfo.Buffer infos, VkAllocationCallbacks callbacks,
                                        LongBuffer out, Operation<Integer> original,
                                        @Local(argsOnly = true) CompiledRenderPipeline.CreateInfo pipeline) {
        if (RealMesh.isMeshPipeline(pipeline.name())) {
            VkGraphicsPipelineCreateInfo ci = infos.get(0);
            VkPipelineShaderStageCreateInfo.Buffer stages = ci.pStages();
            for (int i = 0; i < stages.remaining(); i++) {
                if (stages.get(i).stage() == 0x1) stages.get(i).stage(0x80);   // VERTEX → MESH_BIT_EXT
            }
            ci.pVertexInputState(null);
            ci.pInputAssemblyState(null);
        }
        return original.call(device, cache, infos, callbacks, out);
    }
}
