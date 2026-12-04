package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.perf.GpuProfiler;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link GpuProfiler}: the frame's first mark (before the game renderer), the blit of the main framebuffer to the window,
 * and the frame's end. 1.21.1 (javap): {@code MinecraftClient.render(boolean)} calls {@code GameRenderer.render} (offset
 * 415), {@code Framebuffer.draw(II)V} (524, the blit) and {@code Window.swapBuffers} (570). require = 0: profiling never
 * blocks start-up.
 */
@Mixin(MinecraftClient.class)
public abstract class GpuProfileFrameMixin {
    @Inject(method = "render(Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/GameRenderer;render(Lnet/minecraft/client/render/RenderTickCounter;Z)V"),
            require = 0)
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
