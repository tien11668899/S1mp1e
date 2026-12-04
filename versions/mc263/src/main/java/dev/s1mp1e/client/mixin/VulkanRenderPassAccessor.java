package dev.s1mp1e.client.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * 網格著色器的繪製（{@link dev.s1mp1e.client.real.RealMesh#draw}）：RenderPearl 沒有 vkCmdDrawMeshTasksEXT，自己錄進這個 pass 的
 * command buffer；之前先讓它把綁定的資料推上去（和它自己的 draw* 一樣）。
 */
@Mixin(value = VulkanRenderPass.class, remap = false)
public interface VulkanRenderPassAccessor {
    @Accessor("commandBuffer")
    VkCommandBuffer s1mp1e$commandBuffer();

    @Invoker("pushDescriptors")
    void s1mp1e$pushDescriptors();
}
