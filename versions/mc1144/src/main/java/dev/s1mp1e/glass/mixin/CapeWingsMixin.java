package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.module.DragonWingsModule;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.entity.feature.CapeFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** While the DragonWings module shows wings on the local player, its cape is not drawn (the wings take its place). */
@Mixin(CapeFeatureRenderer.class)
public abstract class CapeWingsMixin {
    @Inject(method = "render(Lnet/minecraft/client/network/AbstractClientPlayerEntity;FFFFFFF)V",
            at = @At("HEAD"), cancellable = true)
    private void s1mp1e$wingsReplaceCape(AbstractClientPlayerEntity player, float limbAngle, float limbDistance,
                                         float tickDelta, float age, float headYaw, float headPitch, float scale,
                                         CallbackInfo ci) {
        // the Dragon Wings or the glass cape take the cape's place on the local player
        if (DragonWingsModule.showsOn(player) || dev.s1mp1e.client.cape.GlassCape.replacesCapeOn(player)) ci.cancel();
    }
}
