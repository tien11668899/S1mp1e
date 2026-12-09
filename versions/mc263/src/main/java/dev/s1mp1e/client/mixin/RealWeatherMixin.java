package dev.s1mp1e.client.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import dev.s1mp1e.client.real.Real;
import dev.s1mp1e.client.real.RealRain;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：主世界的雨、雪改由 {@link RealRain} 畫（每一格十幾條細雨絲 / 雪片，只畫有雨絲的像素）。原版的直條
 * 一格一片、二十格高，4K 下每個像素被疊畫幾十次（雷雨時 1.9 ms）。原版算格子（extractRenderState：哪幾格下雨、下雪、
 * 範圍、光照）照舊；它的 prepare（組頂點緩衝）與 render 換成我們的。雨滴打在地上的水花粒子照舊（粒子系統）。
 */
@Mixin(WeatherEffectRenderer.class)
public abstract class RealWeatherMixin {
    @Inject(method = "prepare(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/client/renderer/state/level/WeatherRenderState;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$prepareRain(Vec3 cameraPos, WeatherRenderState state, CallbackInfo ci) {
        if (Real.devNoPrecip) {   // DevShot 全景：不畫降水
            ci.cancel();
            return;
        }
        if (Real.screenWeatherOn()) {
            RealRain.prepare(cameraPos, state);
            ci.cancel();
        }
    }

    @Inject(method = "render(Lnet/minecraft/client/renderer/state/level/WeatherRenderState;Lcom/mojang/renderpearl/api/commands/RenderPass;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$drawRain(WeatherRenderState state, RenderPass pass, CallbackInfo ci) {
        if (Real.devNoPrecip) {
            ci.cancel();
            return;
        }
        if (RealRain.replaced()) {
            if (Real.screenWeatherOn()) RealRain.draw(pass);
            else RealRain.skip();
            ci.cancel();
        }
    }

    /** 進階透明（OIT）的路徑：原版的頂點緩衝這一幀沒有更新，不畫（Real 不走這條路）。 */
    @Inject(method = "renderOit", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$oitRain(CallbackInfo ci) {
        if (RealRain.replaced() || Real.devNoPrecip) ci.cancel();
    }
}
