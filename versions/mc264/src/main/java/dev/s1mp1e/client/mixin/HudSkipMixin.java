package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTexture;
import dev.s1mp1e.client.perf.HudSkip;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.renderer.state.GameRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link HudSkip}: frames that are never presented skip the hand + screen effects ({@code render3dHud}), the depth clear
 * before the GUI and the GUI draw. 26.3 {@code GameRenderer.render()}: clear, renderLevel (world, then render3dHud),
 * post effects, fogRenderer.endFrame, clearDepthTexture(main depth), GuiRenderer.render, GuiRenderer.endFrame.
 */
@Mixin(GameRenderer.class)
public abstract class HudSkipMixin {
    @Shadow @Final private GameRenderState gameRenderState;
    @Shadow @Final private FogRenderer fogRenderer;

    @Shadow private long lastScreenshotAttempt;
    @Shadow private boolean hasWorldScreenshot;
    @Shadow @Final private net.minecraft.client.Minecraft minecraft;

    @Shadow
    public abstract com.mojang.blaze3d.pipeline.RenderTarget mainRenderTarget();

    @Inject(method = "render()V", at = @At("HEAD"))
    private void s1mp1e$hudSkipBegin(CallbackInfo ci) {
        HudSkip.beginFrame(this.gameRenderState.shouldRenderLevel);
        // perf.DirectPresent：這一幀翻不翻（世界存檔圖示的截圖會在畫面中途讀主畫面；後製特效也讀主畫面）
        boolean iconDue = !this.hasWorldScreenshot && this.minecraft.isLocalServer()
                && net.minecraft.util.Util.getMillis() - this.lastScreenshotAttempt >= 1000L;
        dev.s1mp1e.client.perf.DirectPresent.beginFrame(this.mainRenderTarget(), this.gameRenderState.shouldRenderLevel, iconDue,
                !this.gameRenderState.requestedPostEffects.isEmpty());
    }

    @Inject(method = "render()V", at = @At("RETURN"))
    private void s1mp1e$hudSkipEnd(CallbackInfo ci) {
        HudSkip.endFrame();
    }

    /** The hand, the screen effects (fire, water, freezing…), the debug crosshair; what follows only needs the GUI fog. */
    @Inject(method = "render3dHud", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$hudSkipHand(CallbackInfo ci) {
        // 原版的著色率附件：從這一幀畫好的世界算下一幀的（動態模糊改主畫面之前）
        dev.s1mp1e.client.real.VanillaRate.afterWorld();
        // 模組的動態模糊（原版畫世界時）在手之前混：歷史裡只有世界（和 Real 一樣，手不模糊），手、介面不畫的幀照樣能混
        if (dev.s1mp1e.client.module.MotionBlurModule.active()) dev.s1mp1e.client.post.MotionBlur.beforeHand();
        if (!HudSkip.skipping()) return;
        RenderSystem.setShaderFog(this.fogRenderer.getBuffer(FogRenderer.FogMode.NONE));
        ci.cancel();
    }

    /** The depth clear before the GUI: nothing draws on that depth this frame (the next hand pass clears it again). */
    @WrapOperation(method = "render()V", require = 0, at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;clearDepthTexture(Lcom/mojang/renderpearl/api/textures/GpuTexture;D)V"))
    private void s1mp1e$hudSkipGuiClear(CommandEncoder enc, GpuTexture depth, double value, Operation<Void> original) {
        if (HudSkip.skipping()) return;
        // 26.4（2026-12-13）：寫實渲染畫的那一幀，介面只畫顏色（GuiRenderer 的 executeDrawRange 用 COLOR_ONLY），這張深度到下一次畫手
        // 之前沒人讀（畫手那段自己會清）——原版在這裡又清一次整張 4K 深度（DepthClearMixin 把它拖到送出時、還帶著屏障）。
        // A/B 的 J_guiclear = 照清
        if (dev.s1mp1e.client.real.Real.frameActiveNow() && !dev.s1mp1e.client.real.Real.abOn("guiclear")) return;
        original.call(enc, depth, value);
    }

    @WrapOperation(method = "render()V", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V"))
    private void s1mp1e$hudSkipGui(GuiRenderer gui, Operation<Void> original) {
        if (HudSkip.skipping()) HudSkip.skipGui(this.gameRenderState.guiRenderState);
        else original.call(gui);
    }

    /** The item atlas counts frames by this call: a skipped frame did not use it at all. */
    @WrapOperation(method = "render()V", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/render/GuiRenderer;endFrame()V"))
    private void s1mp1e$hudSkipGuiEnd(GuiRenderer gui, Operation<Void> original) {
        if (!HudSkip.skipping()) original.call(gui);
    }
}
