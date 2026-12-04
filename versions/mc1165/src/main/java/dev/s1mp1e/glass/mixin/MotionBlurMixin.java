package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.module.MotionBlurModule;
import dev.s1mp1e.glass.render.MotionBlur;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link MotionBlurModule}: blend the world frame right after vanilla's post effects and before the GUI, so the HUD,
 * screens and the glass stay sharp. 1.16.5 (javap): {@code GameRenderer.render(FJZ)V}, inside
 * {@code if (tick && client.world != null)}, runs renderWorld (the hand included), updateWorldIcon (the world-list
 * screenshot), {@code WorldRenderer.drawEntityOutlinesFramebuffer}, the optional {@code ShaderEffect.render} (the post
 * chain), then {@code client.getFramebuffer().beginWrite(true)} (offset 351, the only beginWrite in render) - the
 * branch's last call, which binds the main framebuffer and its viewport again. The GUI (InGameHud, screens, overlay)
 * follows. The hook sits right after that call, so it only runs on frames that draw the world.
 */
@Mixin(GameRenderer.class)
public abstract class MotionBlurMixin {
    @Inject(method = "render(FJZ)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gl/Framebuffer;beginWrite(Z)V", shift = At.Shift.AFTER))
    private void s1mp1e$motionBlur(CallbackInfo ci) {
        if (MotionBlurModule.active()) MotionBlur.apply();
    }
}
