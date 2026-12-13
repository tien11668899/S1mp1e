package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.real.Real;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** S1mp1e Real 效能探測：A/B 的 noparticles 那一段不畫粒子（量粒子佔多少 GPU 時間）。玩家平常不會走到。 */
@Mixin(SubmitNodeCollection.class)
public abstract class RealParticleProbeMixin {
    @Inject(method = "submitQuadParticleGroup", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$probeNoParticles(QuadParticleRenderState state, CallbackInfo ci) {
        if (Real.abOn("noparticles")) ci.cancel();
    }
}
