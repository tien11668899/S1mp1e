package dev.s1mp1e.client.mixin;

import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.frontend.FrontendCommandEncoder;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import dev.s1mp1e.client.real.LayoutAdapt;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Every render pass goes through here (all createRenderPass overloads end in the descriptor one): a pass whose attachments'
 * formats differ from its layout (vanilla's fixed RGBA8 layouts over Real's HDR scene) gets the same layout with the real
 * formats ({@link LayoutAdapt}). Inert while the formats match.
 */
@Mixin(value = FrontendCommandEncoder.class, remap = false)
public abstract class RenderPassLayoutAdaptMixin {
    @ModifyVariable(method = "createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/api/commands/RenderPass;",
            at = @At("HEAD"), argsOnly = true)
    private RenderPassDescriptor s1mp1e$layoutForAttachments(RenderPassDescriptor descriptor) {
        // Real's deferred depth clear (RealClear, DepthClearMixin) lands on the first pass that draws to that depth
        return dev.s1mp1e.client.real.RealClear.applyTo(LayoutAdapt.adapt(descriptor));
    }

    @Shadow private boolean isInRenderPass;

    /**
     * The encoder marks itself "in a pass" before the backend creates it: a backend failure (a pass Real asked for) would
     * leave every later pass of the game refused ("Close the existing render pass"). The mark is taken back first.
     */
    @WrapOperation(method = "createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/api/commands/RenderPass;",
            at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/backend/api/CommandEncoderBackend;createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/backend/api/RenderPassBackend;"))
    private com.mojang.renderpearl.backend.api.RenderPassBackend s1mp1e$unmarkOnFailure(CommandEncoderBackend backend, RenderPassDescriptor descriptor,
                                                                                    Operation<com.mojang.renderpearl.backend.api.RenderPassBackend> original) {
        try {
            return original.call(backend, descriptor);
        } catch (RuntimeException | Error e) {
            this.isInRenderPass = false;
            throw e;
        }
    }
}
