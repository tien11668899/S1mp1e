package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.perf.GpuProfiler;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link GpuProfiler}: the stages of {@code GameRenderer.render} — clear + lightmap, the world (with the hand), entity
 * outline + post effect (+ motion blur), the GUI with the glass. 1.21.5 (javap): renderWorld, then (world frames) the
 * outline / post, then {@code createCommandEncoder().clearDepthTexture(…)} — the GUI depth clear every frame makes
 * before the HUD, the screen and the toasts; the GUI stage is booked from right after it.
 */
@Mixin(GameRenderer.class)
public abstract class GpuProfileGameMixin {
    @Inject(method = "render(Lnet/minecraft/client/render/RenderTickCounter;Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/GameRenderer;renderWorld(Lnet/minecraft/client/render/RenderTickCounter;)V"), require = 0)
    private void s1mp1e$beforeWorld(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("clear+lightmap");
    }

    @Inject(method = "render(Lnet/minecraft/client/render/RenderTickCounter;Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/GameRenderer;renderWorld(Lnet/minecraft/client/render/RenderTickCounter;)V",
            shift = At.Shift.AFTER), require = 0)
    private void s1mp1e$afterWorld(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("world");
    }

    @Inject(method = "render(Lnet/minecraft/client/render/RenderTickCounter;Z)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/CommandEncoder;clearDepthTexture(Lcom/mojang/blaze3d/textures/GpuTexture;D)V",
            ordinal = 0, shift = At.Shift.AFTER), require = 0)
    private void s1mp1e$beforeGui(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("outline+post");
    }

    @Inject(method = "render(Lnet/minecraft/client/render/RenderTickCounter;Z)V", at = @At("TAIL"), require = 0)
    private void s1mp1e$afterGui(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("gui+glass");
    }
}
