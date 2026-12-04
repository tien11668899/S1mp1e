package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.module.MotionBlurModule;
import dev.s1mp1e.client.post.MotionBlur;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link MotionBlurModule}: blend the world frame right after vanilla's shader effect and before the HUD, so the HUD,
 * screens and the glass stay sharp. 1.17.1 (javap, yarn 1.17.1+build.65): {@code GameRenderer.render(FJZ)V} runs, only
 * when {@code tick && client.world != null}, renderWorld (with the hand), updateWorldIcon (the world-list icon),
 * WorldRenderer.drawEntityOutlinesFramebuffer, the optional ShaderEffect.render (the vanilla post chain: spectating a
 * creeper / spider / enderman), then {@code client.getFramebuffer().beginWrite(true)} at bc 291 — the last call of that
 * branch and the only beginWrite in render; InGameHud.render and the screen come after it. Hooked right after that
 * beginWrite, the main framebuffer is bound with its viewport set.
 */
@Mixin(GameRenderer.class)
public abstract class MotionBlurMixin {
    @Inject(method = "render(FJZ)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gl/Framebuffer;beginWrite(Z)V", shift = At.Shift.AFTER))
    private void s1mp1e$motionBlur(CallbackInfo ci) {
        if (MotionBlurModule.active()) MotionBlur.apply();
    }
}
