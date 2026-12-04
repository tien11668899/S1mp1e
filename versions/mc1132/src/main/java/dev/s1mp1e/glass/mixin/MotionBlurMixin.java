package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.module.MotionBlurModule;
import dev.s1mp1e.glass.render.MotionBlur;
import net.minecraft.class_4218;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link MotionBlurModule}: blend the world frame right after vanilla's post effects and before the GUI, so the HUD,
 * screens and the glass stay sharp. 1.13.2 (javap, legacy yarn): {@code class_4218} is GameRenderer and
 * {@code method_19061(FJZ)V} its render. Inside {@code if (tick && client.world != null)} it runs
 * {@code method_19060} (renderWorld; {@code method_19074} draws the hand last), {@code method_19094} (the world-list
 * screenshot), then, inside {@code if (GLX.shadersSupported)}, {@code WorldRenderer.drawEntityOutlineFramebuffer}, the
 * optional {@code ShaderEffect.render} (the post chain) and {@code client.getFramebuffer().bind(true)} (offset 371,
 * the only Framebuffer.bind in render; beginWrite in later yarns), which binds the main framebuffer and its viewport
 * again. The GUI ({@code InGameHud.render}, screens, overlay) follows. The hook sits right after that call, so it only
 * runs on frames that draw the world through the framebuffer.
 */
@Mixin(class_4218.class)
public abstract class MotionBlurMixin {
    @Inject(method = "method_19061(FJZ)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gl/Framebuffer;bind(Z)V", shift = At.Shift.AFTER))
    private void s1mp1e$motionBlur(CallbackInfo ci) {
        if (MotionBlurModule.active()) MotionBlur.apply();
    }
}
