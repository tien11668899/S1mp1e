package dev.s1mp1e.o.mixin;

import dev.s1mp1e.o.client.SkyLast;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Where the deferred pack sky box is drawn ({@link SkyLast}): right before the entities, after the opaque terrain. */
@Mixin(GameRenderer.class)
public abstract class SkyLastMixin {

    @Inject(method = "render(IFJ)V", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/render/world/WorldRenderer;renderEntities(Lnet/minecraft/entity/Entity;Lnet/minecraft/client/render/Culler;F)V"))
    private void s1mp1e$skyBeforeEntities(int pass, float tickDelta, long limit, CallbackInfo ci) {
        SkyLast.drawBeforeEntities();
    }

    @Inject(method = "render(IFJ)V", at = @At("TAIL"))
    private void s1mp1e$skySafetyNet(int pass, float tickDelta, long limit, CallbackInfo ci) {
        SkyLast.drawIfPending();
    }
}
