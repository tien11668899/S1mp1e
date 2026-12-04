package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.perf.GpuProfiler;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link GpuProfiler}: the stages of {@code GameRenderer.render(FJZ)V} — up to the level, the level (sky, terrain,
 * entities, hand; its passes are split by {@code GpuProfileLevelMixin}), the world icon + entity outline + vanilla post
 * effect + motion blur, then the HUD, screens and overlays with their glass. 1.19.2 (javap): one
 * {@code renderWorld(FJLMatrixStack;)V} and one {@code InGameHud.render(MatrixStack;F)V} call in {@code render}; without
 * a world neither runs and the whole GUI lands in "gui+glass". Inert unless {@code S1MP1E_GPUPROF=1}.
 */
@Mixin(GameRenderer.class)
public abstract class GpuProfileGameMixin {
    @Inject(method = "render(FJZ)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/GameRenderer;renderWorld(FJLnet/minecraft/client/util/math/MatrixStack;)V"),
            require = 0)
    private void s1mp1e$beforeLevel(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("pre-level");
    }

    @Inject(method = "render(FJZ)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/GameRenderer;renderWorld(FJLnet/minecraft/client/util/math/MatrixStack;)V",
            shift = At.Shift.AFTER), require = 0)
    private void s1mp1e$afterLevel(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("level:rest");
    }

    @Inject(method = "render(FJZ)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/hud/InGameHud;render(Lnet/minecraft/client/util/math/MatrixStack;F)V"),
            require = 0)
    private void s1mp1e$beforeGui(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("outline+post");
    }

    @Inject(method = "render(FJZ)V", at = @At("TAIL"), require = 0)
    private void s1mp1e$afterGui(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("gui+glass");
    }
}
