package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.module.MotionBlurModule;
import dev.s1mp1e.client.post.MotionBlur;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link MotionBlurModule}: blend the world frame before the GUI renderer, so the HUD, screens and the glass stay sharp.
 * 26.2 (javap): {@code GameRenderer.render(DeltaTracker, boolean)} runs, only on frames that draw the world,
 * renderLevel (with the hand), tryTakeScreenshotIfNeeded (the world-list icon), LevelRenderer.doEntityOutline, then the
 * optional vanilla post chain; GuiRenderer.render comes later. The hook sits after the entity outline, the last
 * unconditional call of that branch (26.2 has no applyPostEffects step to follow; a vanilla post chain, which only
 * spectating a creeper / spider / enderman turns on, then processes the blurred frame).
 */
@Mixin(GameRenderer.class)
public abstract class MotionBlurMixin {
    @Inject(method = "render(Lnet/minecraft/client/DeltaTracker;Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;doEntityOutline()V", shift = At.Shift.AFTER))
    private void s1mp1e$motionBlur(CallbackInfo ci) {
        if (MotionBlurModule.active()) MotionBlur.apply();
    }
}
