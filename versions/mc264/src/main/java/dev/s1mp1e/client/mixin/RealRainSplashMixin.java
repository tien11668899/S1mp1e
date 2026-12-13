package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.real.Real;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.WaterDropParticle;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：雨滴打在地上濺起的水珠（原版的 rain 粒子，WaterDropParticle）縮成 0.35 倍。原版每 tick 在天氣半徑裡生九十幾顆、
 * 每顆是 0.1–0.2 格的方片（Real 畫成一顆圓水珠，見 particle.fsh 的 K_WATER），雷雨時同時有一千多顆：鏡頭往下看時近處的一顆
 * 就蓋上萬個像素，整段 0.24 ms。真的濺起來的水珠只有幾公釐到一兩公分；縮小後像素量約八分之一。A/B：bigsplash 換回原大小。
 */
@Mixin(WaterDropParticle.class)
public abstract class RealRainSplashMixin {
    @Inject(method = "<init>", at = @At("RETURN"), require = 0)
    private void s1mp1e$smallSplash(ClientLevel level, double x, double y, double z, TextureAtlasSprite sprite, CallbackInfo ci) {
        if (Real.smallSplashOn()) ((SingleQuadParticle) (Object) this).scale(0.35F);
    }
}
