package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.module.MotionBlurModule;
import dev.s1mp1e.client.post.MotionBlur;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link MotionBlurModule}: blend the world frame right after vanilla's post effects and before the GUI renderer, so the
 * HUD, screens and the glass stay sharp. 26.3 (javap): {@code GameRenderer.render()} runs renderLevel (with the hand),
 * tryTakeScreenshotIfNeeded (the world-list icon), LevelRenderer.blitEntityOutline, applyPostEffects, then later
 * GuiRenderer.render; this branch only runs on frames that draw the world.
 */
@Mixin(GameRenderer.class)
public abstract class MotionBlurMixin {
    @Inject(method = "render()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;applyPostEffects()V", shift = At.Shift.AFTER))
    private void s1mp1e$motionBlur(CallbackInfo ci) {
        if (MotionBlurModule.active()) MotionBlur.endFrame();
    }
}
