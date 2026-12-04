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
 * screens and the glass stay sharp. 1.14.4 (javap): {@code GameRenderer.render(FJZ)V}, inside
 * {@code if (tick && client.world != null)}, runs renderWorld (renderCenter draws the hand last), updateWorldIcon (the
 * world-list screenshot), then, inside {@code if (GLX.usePostProcess)}, {@code WorldRenderer.drawEntityOutlinesFramebuffer},
 * the optional {@code ShaderEffect.render} (the post chain) and {@code client.getFramebuffer().beginWrite(true)}
 * (offset 374, the only beginWrite in render), which binds the main framebuffer and its viewport again. The GUI
 * ({@code InGameHud.render}, screens, overlay) follows. The hook sits right after that call, so it only runs on frames
 * that draw the world through the framebuffer.
 */
@Mixin(GameRenderer.class)
public abstract class MotionBlurMixin {
    @Inject(method = "render(FJZ)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gl/Framebuffer;beginWrite(Z)V", shift = At.Shift.AFTER))
    private void s1mp1e$motionBlur(CallbackInfo ci) {
        if (MotionBlurModule.active()) MotionBlur.apply();
    }
}
