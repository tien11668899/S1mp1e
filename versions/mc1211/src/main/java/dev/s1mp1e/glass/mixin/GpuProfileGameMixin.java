package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.perf.GpuProfiler;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link GpuProfiler}: the stages of {@code GameRenderer.render} — before the world, the world (with the hand), the
 * entity outline + post chain (up to the {@code beginWrite(true)} that ends the world branch), and the HUD / screens /
 * glass (to the method's end). 1.21.1 (javap): {@code render(RenderTickCounter, boolean)} calls {@code renderWorld} at
 * offset 244 and the branch's {@code Framebuffer.beginWrite(Z)V} at 305. require = 0: profiling never blocks start-up.
 */
@Mixin(GameRenderer.class)
public abstract class GpuProfileGameMixin {
    @Inject(method = "render(Lnet/minecraft/client/render/RenderTickCounter;Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/GameRenderer;renderWorld(Lnet/minecraft/client/render/RenderTickCounter;)V"),
            require = 0)
    private void s1mp1e$beforeWorld(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("pre-world");
    }

    @Inject(method = "render(Lnet/minecraft/client/render/RenderTickCounter;Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/GameRenderer;renderWorld(Lnet/minecraft/client/render/RenderTickCounter;)V",
            shift = At.Shift.AFTER), require = 0)
    private void s1mp1e$afterWorld(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("world");
    }

    @Inject(method = "render(Lnet/minecraft/client/render/RenderTickCounter;Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gl/Framebuffer;beginWrite(Z)V", shift = At.Shift.AFTER), require = 0)
    private void s1mp1e$afterPost(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("outline+post");
    }

    @Inject(method = "render(Lnet/minecraft/client/render/RenderTickCounter;Z)V", at = @At("TAIL"), require = 0)
    private void s1mp1e$afterGui(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("gui+glass");
    }
}
