package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.TntCountdown;
import net.minecraft.client.render.entity.TntEntityRenderer;
import net.minecraft.entity.TntEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link TntCountdown}: at {@code TntEntityRenderer.render} HEAD the GL model-view is this frame's camera and
 * {@code (x, y, z)} the TNT's offset from the render origin, so its label point can be projected exactly where the
 * TNT is drawn (first or third person, view bobbing included).
 */
@Mixin(TntEntityRenderer.class)
public abstract class TntRenderMixin {
    @Inject(method = "render(Lnet/minecraft/entity/TntEntity;DDDFF)V", at = @At("HEAD"))
    private void s1mp1e$tntLabel(TntEntity tnt, double x, double y, double z, float yaw, float tickDelta,
                                 CallbackInfo ci) {
        TntCountdown.capture(tnt, x, y, z, tickDelta);
    }
}
