package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.module.MotionBlurModule;
import dev.s1mp1e.client.post.MotionBlur;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link MotionBlurModule}: blend the world frame before the GUI, so the HUD, screens and the glass stay sharp.
 * 1.21.11 (javap): {@code GameRenderer.render(DeltaTracker, boolean)} runs, only on frames that draw the world
 * ({@code if (renderLevel && bl && level != null)}), renderLevel (314, with the hand), tryTakeScreenshotIfNeeded (318,
 * the world-list icon), {@code LevelRenderer.doEntityOutline()} (328), the optional vanilla post chain
 * (PostChain.process, 382) and the profiler pop; FogRenderer.endFrame (395) and the GUI follow for every frame. As on 26.2, which has the same shape, the hook sits after the entity outline (there is no
 * applyPostEffects step; a vanilla post chain, which only spectating a creeper / spider / enderman turns on, then
 * processes the blurred frame).
 */
@Mixin(GameRenderer.class)
public abstract class MotionBlurMixin {
    @Inject(method = "render(Lnet/minecraft/client/DeltaTracker;Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;doEntityOutline()V", shift = At.Shift.AFTER))
    private void s1mp1e$motionBlur(CallbackInfo ci) {
        if (MotionBlurModule.active()) MotionBlur.apply();
    }
}
