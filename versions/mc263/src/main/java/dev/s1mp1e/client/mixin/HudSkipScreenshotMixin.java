package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import dev.s1mp1e.client.perf.HudSkip;
import java.util.function.Consumer;
import net.minecraft.client.Screenshot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link HudSkip#deferScreenshot}: every read-back of the main target (F2 via {@code Screenshot.grab}, DevShot) goes
 * through {@code takeScreenshot(RenderTarget, int, Consumer)}; between frames, after a frame that skipped the hand and the
 * GUI, it waits for the end of the next (full) frame.
 */
@Mixin(Screenshot.class)
public abstract class HudSkipScreenshotMixin {
    @Inject(method = "takeScreenshot(Lcom/mojang/blaze3d/pipeline/RenderTarget;ILjava/util/function/Consumer;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void s1mp1e$deferAfterSkip(RenderTarget target, int downscale, Consumer<NativeImage> callback, CallbackInfo ci) {
        if (HudSkip.deferScreenshot(target, () -> Screenshot.takeScreenshot(target, downscale, callback))) ci.cancel();
    }
}
