package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.real.Real;
import net.minecraft.client.renderer.ScreenEffectRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：在水裡時原版蓋在整個畫面上的水的貼圖不畫（{@link Real#waterOverlayOff}）。4K 下那是一次全螢幕的讀寫混合（0.11 ms），
 * Real 已經照水的介質算了吸收、散射、光柱與焦散。
 */
@Mixin(ScreenEffectRenderer.class)
public abstract class RealWaterOverlayMixin {
    @Inject(method = "submitWater", at = @At("HEAD"), cancellable = true, require = 0)
    private static void s1mp1e$noWaterOverlay(CallbackInfo ci) {
        if (Real.waterOverlayOff()) ci.cancel();
    }
}
