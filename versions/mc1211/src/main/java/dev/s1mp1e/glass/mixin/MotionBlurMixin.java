package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.module.MotionBlurModule;
import dev.s1mp1e.client.post.MotionBlur;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link MotionBlurModule}: blend the world frame right after vanilla's post effects and before the HUD, so the HUD,
 * screens and the glass stay sharp. 1.21.1 (javap): {@code GameRenderer.render(RenderTickCounter, boolean)} runs, only on
 * frames that draw the world, renderWorld (with the hand), updateWorldIcon, WorldRenderer.drawEntityOutlinesFramebuffer,
 * the optional PostEffectProcessor.render, then {@code client.getFramebuffer().beginWrite(true)} (offset 305, the
 * branch's last call and the only beginWrite in the method); InGameHud.render comes later. The hook sits right after
 * that beginWrite: the main framebuffer is bound again and holds the finished world frame.
 */
@Mixin(GameRenderer.class)
public abstract class MotionBlurMixin {
    @Inject(method = "render(Lnet/minecraft/client/render/RenderTickCounter;Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gl/Framebuffer;beginWrite(Z)V", shift = At.Shift.AFTER))
    private void s1mp1e$motionBlur(CallbackInfo ci) {
        if (MotionBlurModule.active()) MotionBlur.apply();
    }
}
