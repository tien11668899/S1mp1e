package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import dev.s1mp1e.client.perf.DirectPresent;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkViewport;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link DirectPresent}: a flipped render pass gets a negative-height viewport (row 0 = the top of the screen), mirrored
 * scissor rectangles and the opposite front face. Every pass sets the front face (all pipelines have it dynamic), again
 * after each pipeline bind (a pipeline without the dynamic state would leave it undefined for the next one).
 */
@Mixin(value = VulkanRenderPass.class, remap = false)
public abstract class DirectPresentPassMixin {
    @Shadow @Final private int outputHeight;
    @Shadow @Final private VkCommandBuffer commandBuffer;
    @Unique private boolean s1mp1e$flip;

    @WrapOperation(method = "<init>", require = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK12;vkCmdSetViewport(Lorg/lwjgl/vulkan/VkCommandBuffer;ILorg/lwjgl/vulkan/VkViewport$Buffer;)V"))
    private void s1mp1e$viewport(VkCommandBuffer cb, int first, VkViewport.Buffer viewport, Operation<Void> original) {
        boolean flip = DirectPresent.takeNextPass();
        this.s1mp1e$flip = flip;
        if (flip) {
            float h = viewport.height();
            viewport.y(viewport.y() + h);
            viewport.height(-h);
        }
        original.call(cb, first, viewport);
        DirectPresent.frontFace(cb, flip);
    }

    @WrapOperation(method = "<init>", require = 0, at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanRenderPass;setScissor(Lorg/lwjgl/system/MemoryStack;Lorg/lwjgl/vulkan/VkCommandBuffer;IIII)V"))
    private void s1mp1e$scissorInit(MemoryStack stack, VkCommandBuffer cb, int x, int y, int w, int h, Operation<Void> original) {
        this.s1mp1e$scissor(stack, cb, x, y, w, h, original);
    }

    @WrapOperation(method = "enableScissor", require = 0, at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanRenderPass;setScissor(Lorg/lwjgl/system/MemoryStack;Lorg/lwjgl/vulkan/VkCommandBuffer;IIII)V"))
    private void s1mp1e$scissorEnable(MemoryStack stack, VkCommandBuffer cb, int x, int y, int w, int h, Operation<Void> original) {
        this.s1mp1e$scissor(stack, cb, x, y, w, h, original);
    }

    @Unique
    private void s1mp1e$scissor(MemoryStack stack, VkCommandBuffer cb, int x, int y, int w, int h, Operation<Void> original) {
        if (this.s1mp1e$flip) {
            int ny = this.outputHeight - y - h;
            if (ny < 0) {
                h += ny;
                ny = 0;
            }
            y = ny;
            if (h < 0) h = 0;
        }
        original.call(stack, cb, x, y, w, h);
    }

    @Inject(method = "setPipeline", at = @At("TAIL"), require = 0)
    private void s1mp1e$frontFaceAfterBind(BackendRenderPipeline pipeline, CallbackInfo ci) {
        DirectPresent.frontFace(this.commandBuffer, this.s1mp1e$flip);
    }
}
