package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import dev.s1mp1e.client.real.RealVrs;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkRenderingFragmentShadingRateAttachmentInfoKHR;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 可變著色率（{@link RealVrs}）：要用著色率附件的 render pass（地形、最後合成、TAA）開始時掛上那一張；還沒做的深度清除（{@link RealClear}）也在這裡做。 */
@Mixin(value = VulkanCommandEncoder.class, remap = false)
public abstract class VrsPassMixin {
    @WrapOperation(method = "createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/backend/api/RenderPassBackend;",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/vulkan/KHRDynamicRendering;vkCmdBeginRenderingKHR(Lorg/lwjgl/vulkan/VkCommandBuffer;Lorg/lwjgl/vulkan/VkRenderingInfo;)V"))
    private void s1mp1e$rate(VkCommandBuffer commands, VkRenderingInfo info, Operation<Void> original, @Local(argsOnly = true) RenderPassDescriptor descriptor) {
        // perf.DirectPresent：畫到主畫面／交換鏈／TAA 輸出的 pass 在翻轉的幀上由上往下存（VulkanRenderPass 接著設反向的 viewport）
        if (dev.s1mp1e.client.perf.DirectPresent.beginPass(descriptor)) s1mp1e$flipArea(info, descriptor);
        s1mp1e$depthClear(info, descriptor);
        long view = RealVrs.rateView(descriptor);
        if (view == 0L) {
            original.call(commands, info);
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRenderingFragmentShadingRateAttachmentInfoKHR rate = VkRenderingFragmentShadingRateAttachmentInfoKHR.calloc(stack).sType$Default();
            rate.imageView(view);
            rate.imageLayout(1);   // GENERAL（RenderPearl 的所有貼圖都是）
            rate.shadingRateAttachmentTexelSize(e -> e.width(RealVrs.RATE_TEXEL).height(RealVrs.RATE_TEXEL));
            long before = info.pNext();
            rate.pNext(before);
            info.pNext(rate.address());
            original.call(commands, info);
            info.pNext(before);
        }
    }

    /** 翻轉的 pass：只畫一部分時，畫的範圍也上下顛倒（整張的不變）。 */
    @org.spongepowered.asm.mixin.Unique
    private static void s1mp1e$flipArea(VkRenderingInfo info, RenderPassDescriptor descriptor) {
        int h = 0;
        for (RenderPassDescriptor.Attachment a : com.seagull.liquidglass.client.render.Rp.colorAttachments(descriptor)) {
            h = a.textureView().getHeight(0);
        }
        RenderPassDescriptor.Attachment depth = com.seagull.liquidglass.client.render.Rp.depthAttachment(descriptor);
        if (h == 0 && depth != null) h = depth.textureView().getHeight(0);
        org.lwjgl.vulkan.VkRect2D a = info.renderArea();
        int y = a.offset().y(), ah = a.extent().height();
        if (h > 0 && (y != 0 || ah != h)) a.offset().y(Math.max(0, h - y - ah));
    }

    @org.spongepowered.asm.mixin.injection.Inject(method = "submitRenderPass", at = @At("HEAD"), require = 0)
    private void s1mp1e$endFlipPass(org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        dev.s1mp1e.client.perf.DirectPresent.endPass();
    }

    /** 這個 pass 畫到的深度還沒清：開始時順便清（整張都畫得到才行；畫不到整張的照原樣先清）。 */
    @org.spongepowered.asm.mixin.Unique
    private void s1mp1e$depthClear(VkRenderingInfo info, RenderPassDescriptor descriptor) {
        com.mojang.renderpearl.api.textures.GpuTexture t = dev.s1mp1e.client.real.RealClear.pending();
        RenderPassDescriptor.Attachment d = com.seagull.liquidglass.client.render.Rp.depthAttachment(descriptor);
        if (t == null || d == null || d.textureView().texture() != t) return;
        float v = dev.s1mp1e.client.real.RealClear.value();
        dev.s1mp1e.client.real.RealClear.done();
        if (d.clearValue() != null) return;   // 這個 pass 自己就會清
        org.lwjgl.vulkan.VkRect2D a = info.renderArea();
        org.lwjgl.vulkan.VkRenderingAttachmentInfo att = info.pDepthAttachment();
        boolean full = a.offset().x() == 0 && a.offset().y() == 0 && a.extent().width() >= t.getWidth(0) && a.extent().height() >= t.getHeight(0);
        if (!full || att == null) {
            dev.s1mp1e.client.real.RealClear.disarm();
            ((VulkanCommandEncoder) (Object) this).clearDepthTexture(t, v);
            return;
        }
        att.loadOp(1);   // VK_ATTACHMENT_LOAD_OP_CLEAR
        att.clearValue(c -> c.depthStencil(e -> e.depth(v).stencil(0)));
    }
}
