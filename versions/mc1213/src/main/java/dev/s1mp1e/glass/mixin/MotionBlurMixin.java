package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.module.MotionBlurModule;
import dev.s1mp1e.glass.render.MotionBlur;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link MotionBlurModule}: blend the world frame right after vanilla's post effect and before the HUD, so the HUD,
 * screens and the glass stay sharp. 1.21.2-1.21.4 (javap): {@code GameRenderer.render(RenderTickCounter, boolean)} runs,
 * only on frames that draw the world, renderWorld (with the hand), updateWorldIcon,
 * WorldRenderer.drawEntityOutlinesFramebuffer, the optional post effect ({@code PostEffectProcessor.render}), then
 * {@code client.getFramebuffer().beginWrite(true)}, the last call of that branch and the only {@code beginWrite} in the
 * method; InGameHud.render comes later. Right after it the main target is bound with its viewport.
 */
@Mixin(GameRenderer.class)
public abstract class MotionBlurMixin {
    @Inject(method = "render(Lnet/minecraft/client/render/RenderTickCounter;Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gl/Framebuffer;beginWrite(Z)V", shift = At.Shift.AFTER))
    private void s1mp1e$motionBlur(CallbackInfo ci) {
        if (MotionBlurModule.active()) MotionBlur.apply();
    }
}
