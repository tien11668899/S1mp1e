package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * The render pass builder checks each attachment's format against the layout as it is added (before the pass reaches
 * {@code RenderPassLayoutAdaptMixin}). A different format of the same role (colour for colour, depth for depth: vanilla's
 * RGBA8 layouts over Real's HDR scene) is let through; the pass then gets a layout with the real formats
 * ({@link dev.s1mp1e.client.real.LayoutAdapt}). Any other mismatch still fails as before.
 */
@Mixin(value = RenderPassDescriptor.Builder.class, remap = false)
public abstract class RenderPassBuilderFormatMixin {
    @ModifyVariable(method = "withAttachment(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor$Attachment;)V",
            at = @At("STORE"), ordinal = 0)
    private GpuFormat s1mp1e$sameRole(GpuFormat expected, @Local(argsOnly = true) RenderPassDescriptor.Attachment attachment) {
        GpuFormat actual = attachment.textureView().texture().getFormat();
        if (actual != expected && actual.hasColorAspect() == expected.hasColorAspect() && actual.hasDepthAspect() == expected.hasDepthAspect()) {
            return actual;
        }
        return expected;
    }
}
