package dev.s1mp1e.o.mixin;

import dev.s1mp1e.o.client.perf.DirectRender;
import net.minecraft.client.render.platform.GLX;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Frames drawn straight into the window ({@link DirectRender}) see vanilla's "framebuffers off" answer. */
@Mixin(GLX.class)
public abstract class DirectRenderMixin {

    @Inject(method = "useFbo", at = @At("HEAD"), cancellable = true)
    private static void s1mp1e$direct(CallbackInfoReturnable<Boolean> cir) {
        if (DirectRender.isActive()) cir.setReturnValue(false);
    }
}
