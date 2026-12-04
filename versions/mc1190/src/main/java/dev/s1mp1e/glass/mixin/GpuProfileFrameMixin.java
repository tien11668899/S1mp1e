package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.perf.GpuProfiler;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link GpuProfiler}: the frame's first mark (before the game renderer) and its last (after the blit to the window).
 * 1.19.2 (javap): {@code MinecraftClient.render(Z)V} clears and binds the main framebuffer, calls
 * {@code GameRenderer.render(FJZ)V} once, then blits with {@code Framebuffer.draw(II)V} once before swapping buffers.
 * All inert unless {@code S1MP1E_GPUPROF=1}; require = 0, so a frame loop another mod rewrites is simply not timed.
 */
@Mixin(MinecraftClient.class)
public abstract class GpuProfileFrameMixin {
    @Inject(method = "render(Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/GameRenderer;render(FJZ)V"), require = 0)
    private void s1mp1e$gpuStart(boolean tick, CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("start");
    }

    @Inject(method = "render(Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gl/Framebuffer;draw(II)V", shift = At.Shift.AFTER), require = 0)
    private void s1mp1e$gpuBlit(boolean tick, CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("blitToWindow");
    }

    @Inject(method = "render(Z)V", at = @At("TAIL"), require = 0)
    private void s1mp1e$gpuEnd(boolean tick, CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.endFrame();
    }
}
