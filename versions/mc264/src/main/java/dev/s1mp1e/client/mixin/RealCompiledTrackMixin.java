package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import dev.s1mp1e.client.real.RealPipelines;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Every compiled pipeline handed to a caller passes here (cache hit or fresh compile): Real remembers the definition it came
 * from ({@link RealPipelines#track}), so the HDR copy, the hand, the entity prepass and the entity shadow can be made from it
 * when the pipeline is bound. The pipeline cache's own put (RealPipelineCacheMixin) missed some on 26.4.
 */
@Mixin(value = RenderSystem.class, remap = false)
public abstract class RealCompiledTrackMixin {
    /** Real's depth-only entity-shadow pass: the colour pipeline asked for becomes its depth-only copy before it compiles. */
    @ModifyVariable(method = "getCompiledPipelineNullable", at = @At("HEAD"), argsOnly = true)
    private static RenderPipeline s1mp1e$shadowCopy(RenderPipeline pipeline) {
        return RealPipelines.shadowSwap(pipeline);
    }

    @Inject(method = "getCompiledPipelineNullable", at = @At("RETURN"))
    private static void s1mp1e$trackCompiled(RenderPipeline pipeline, RenderPassLayout.Subpass subpass,
                                             CallbackInfoReturnable<CompiledRenderPipeline> cir) {
        CompiledRenderPipeline c = cir.getReturnValue();
        if (c != null) RealPipelines.track(pipeline, c);
    }
}
