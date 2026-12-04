package dev.s1mp1e.client.mixin;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import dev.s1mp1e.client.perf.DirectPresent;
import java.util.Map;
import java.util.Optional;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * {@link DirectPresent}: every liquid-glass pipeline whose shader reads the backdrop by {@code gl_FragCoord} with a screen
 * direction (LG_Y) gets a twin built from the same state plus {@code LG_FLIP} — the one a flipped (top row first) pass uses.
 * Built from a snippet of this builder, so the original builder is not changed.
 */
@Mixin(value = RenderPipeline.Builder.class, remap = false)
public abstract class DirectPresentTwinMixin {
    @Shadow @Final private Map<ShaderType, Identifier> shaders;
    @Shadow private Optional<Identifier> location;
    @Unique private static boolean s1mp1e$twinning;

    @Inject(method = "build", at = @At("RETURN"), require = 0)
    private void s1mp1e$twin(CallbackInfoReturnable<RenderPipeline> cir) {
        if (s1mp1e$twinning || this.location.isEmpty() || !DirectPresent.wantsTwin(this.shaders.get(ShaderType.FRAGMENT))) return;
        s1mp1e$twinning = true;
        try {
            Identifier loc = this.location.get();
            RenderPipeline twin = RenderPipeline.builder(((RenderPipeline.Builder) (Object) this).buildSnippet())
                    .withLocation(Identifier.fromNamespaceAndPath(loc.getNamespace(), loc.getPath() + "_lgflip"))
                    .withShaderDefine("LG_FLIP")
                    .build();
            DirectPresent.TWINS.put(cir.getReturnValue(), twin);
        } catch (Throwable t) {
            System.out.println("[S1mp1e] direct present: no LG_FLIP twin for " + this.location + ": " + t);
        } finally {
            s1mp1e$twinning = false;
        }
    }
}
