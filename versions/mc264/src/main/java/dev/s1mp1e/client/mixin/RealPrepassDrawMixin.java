package dev.s1mp1e.client.mixin;

import com.mojang.renderpearl.frontend.FrontendRenderPass;
import dev.s1mp1e.client.real.Real;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：生物深度預先 pass 的第一遍裡，不參與的管線（不是打光的不透明實體：半透明、發光層、光澤、線條…）的繪製丟掉
 * ——它們在第二遍照常畫一次（畫兩次的話半透明的會疊兩層）。只在 {@link Real#entityPrepass} = 1 而且
 * {@link Real#entityPrepassSkip} 時。
 */
@Mixin(FrontendRenderPass.class)
public abstract class RealPrepassDrawMixin {
    @Inject(method = {"drawIndexed", "drawIndexedIndirect", "drawMultipleIndexed", "draw", "drawIndirect"}, at = @At("HEAD"), cancellable = true)
    private void s1mp1e$skipInPrepass(CallbackInfo ci) {
        if (Real.entityPrepass == 1 && Real.entityPrepassSkip) ci.cancel();
    }
}
