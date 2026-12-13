package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import dev.s1mp1e.client.perf.DirectPresent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** {@link DirectPresent}: inside a flipped render pass the liquid-glass pipelines resolve to their LG_FLIP twins. */
@Mixin(RenderSystem.class)
public abstract class DirectPresentCompiledMixin {
    @Inject(method = "getCompiledPipelineNullable", at = @At("HEAD"), cancellable = true, require = 0)
    private static void s1mp1e$twin(RenderPipeline pipeline, com.mojang.renderpearl.api.pipeline.RenderPassLayout.Subpass subpass,
                                    CallbackInfoReturnable<CompiledRenderPipeline> cir) {
        // 26.4: pipelines are compiled per subpass
        RenderPipeline twin = DirectPresent.twinFor(pipeline);
        if (twin != null) cir.setReturnValue(RenderSystem.getCompiledPipelineNullable(twin, subpass));
    }
}
