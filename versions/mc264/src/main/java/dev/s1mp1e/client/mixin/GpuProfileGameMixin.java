package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.perf.GpuProfiler;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** {@link GpuProfiler}: the stages of {@code GameRenderer.render} — clear + lightmap, the level, outline + post, GUI. */
@Mixin(GameRenderer.class)
public abstract class GpuProfileGameMixin {
    @Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderLevel()V"), require = 0)
    private void s1mp1e$beforeLevel(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("clear+lightmap");
    }

    @Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderLevel()V", shift = At.Shift.AFTER), require = 0)
    private void s1mp1e$afterLevel(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("level:rest");
    }

    @Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V"), require = 0)
    private void s1mp1e$beforeGui(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("outline+post");
    }

    @Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V", shift = At.Shift.AFTER), require = 0)
    private void s1mp1e$afterGui(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("gui+glass");
    }

    // ---- 手的那一段（render3dHud）：清深度、畫手、其餘（畫面效果、合併深度）
    @Inject(method = "render3dHud", at = @At("HEAD"), require = 0)
    private void s1mp1e$hudHead(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("~hud");
    }

    @Inject(method = "render3dHud", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderItemInHand(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V"), require = 0)
    private void s1mp1e$hudCleared(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("hud depth clear");
    }

    @Inject(method = "render3dHud", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderItemInHand(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V", shift = At.Shift.AFTER), require = 0)
    private void s1mp1e$handDrawn(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("hand");
    }

    @Inject(method = "render3dHud", at = @At("TAIL"), require = 0)
    private void s1mp1e$hudTail(CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("hud rest");
    }

    @Inject(method = "integrate3DHudDepth", at = @At("HEAD"), require = 0)
    private void s1mp1e$integrateLog(CallbackInfo ci) {
        if (GpuProfiler.ON && !s1mp1e$integrateLogged) {
            s1mp1e$integrateLogged = true;
            System.out.println("[GPUPROF] integrate3DHudDepth runs (consistent depth required): post effects " + ((net.minecraft.client.renderer.GameRenderer) (Object) this).getAppliedPostEffects());
        }
    }

    private static boolean s1mp1e$integrateLogged;
}
