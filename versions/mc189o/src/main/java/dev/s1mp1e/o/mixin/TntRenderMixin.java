package dev.s1mp1e.o.mixin;

import dev.s1mp1e.o.glass.hook.TntCountdown;
import net.minecraft.client.render.entity.PrimedTntRenderer;
import net.minecraft.entity.PrimedTntEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link TntCountdown}: at {@code PrimedTntRenderer.render} HEAD the GL model-view is this frame's camera and
 * {@code (x, y, z)} the TNT's offset from the render origin, so its label point can be projected exactly where the TNT
 * is drawn (first or third person, view bobbing included).
 */
@Mixin(PrimedTntRenderer.class)
public abstract class TntRenderMixin {
    @Inject(method = "render(Lnet/minecraft/entity/PrimedTntEntity;DDDFF)V", at = @At("HEAD"), require = 0)
    private void s1mp1e$tntLabel(PrimedTntEntity tnt, double x, double y, double z, float yaw, float tickDelta,
                                 CallbackInfo ci) {
        TntCountdown.capture(tnt, x, y, z, tickDelta);
    }
}
