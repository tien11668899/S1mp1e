package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import dev.s1mp1e.client.real.Real;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.GameRenderState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * S1mp1e Real 渲染器（{@link Real}）的進出點。26.3 的 {@code GameRenderer.renderLevel()}：算投影矩陣 →
 * {@code LevelRenderer.render}（世界）→ {@code render3dHud}（手、畫面效果）。世界畫的那一段把 {@code mainRenderTarget}
 * 換成我們的 HDR 緩衝——LevelRenderer 每次都是向 GameRenderer 要主畫面（{@code mainRenderTarget()}），所以整個世界都畫進來；
 * 手之前做完曝光與色調映射，再換回原本的主畫面。
 */
@Mixin(GameRenderer.class)
public abstract class RealGameRendererMixin {
    @Shadow @Final @Mutable private RenderTarget mainRenderTarget;
    @Shadow @Final private GameRenderState gameRenderState;

    /**
     * perf.DirectPresent：這一幀畫進交換鏈的話，Real 的最後合成把主畫面換成了交換鏈那張（手、介面都畫在上面）；
     * 這一幀畫完（以及萬一上一幀中途出了例外，下一幀開頭）換回真正的主畫面。
     */
    @Inject(method = "render()V", at = @At("RETURN"))
    private void s1mp1e$directRestore(CallbackInfo ci) {
        RenderTarget main = dev.s1mp1e.client.perf.DirectPresent.restoreMain(this.mainRenderTarget);
        if (main != null) this.mainRenderTarget = main;
    }

    @Inject(method = "render()V", at = @At("HEAD"))
    private void s1mp1e$directSafety(CallbackInfo ci) {
        RenderTarget main = dev.s1mp1e.client.perf.DirectPresent.restoreMain(this.mainRenderTarget);
        if (main != null) this.mainRenderTarget = main;
    }

    @Inject(method = "renderLevel()V", at = @At("HEAD"))
    private void s1mp1e$realBegin(CallbackInfo ci) {
        RenderTarget hdr = Real.beginLevel(this.mainRenderTarget);
        if (hdr != null) this.mainRenderTarget = hdr;
        else {
            // 沒開光影：內部解析度（VanillaScale，比例 1 = 照原生）；原版的著色率附件照這一幀畫世界的那張
            RenderTarget small = dev.s1mp1e.client.real.VanillaScale.begin(this.mainRenderTarget);
            if (small != null) this.mainRenderTarget = small;
            dev.s1mp1e.client.real.VanillaRate.beginWorld(this.mainRenderTarget);
        }
    }

    @ModifyArg(method = "renderLevel()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
    private Matrix4f s1mp1e$realProjection(Matrix4f projection) {
        // 開 TAA 時回傳加了次像素偏移的矩陣（原版、Sodium 都用這一個畫世界）
        return Real.inLevel ? Real.onProjection(projection, this.gameRenderState.levelRenderState) : projection;
    }

    @Inject(method = "renderLevel()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;render3dHud(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/OptionsRenderState;Z)V"))
    private void s1mp1e$realEnd(CallbackInfo ci) {
        if (dev.s1mp1e.client.real.VanillaScale.active()) {
            RenderTarget main = dev.s1mp1e.client.real.VanillaScale.end();
            if (main != null) this.mainRenderTarget = main;
            return;
        }
        if (!Real.inLevel) return;
        RenderTarget main = Real.endLevel();
        if (main != null) this.mainRenderTarget = main;
    }

    /** 手畫在主畫面清過的深度上，不必畫在另一張深度再併回去（見 {@link Real#hudConsistentDepth}）。 */
    @ModifyArg(method = "renderLevel()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;render3dHud(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/OptionsRenderState;Z)V"),
            index = 3, require = 0)
    private boolean s1mp1e$realHudDepth(boolean consistentDepthRequired) {
        return Real.hudConsistentDepth(consistentDepthRequired);
    }

    /** 效能剖析（S1MP1E_REAL_PROF=nohand）：不畫手，量手那一段到底花多少。 */
    @Inject(method = "renderItemInHand", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$profNoHand(CallbackInfo ci) {
        if (dev.s1mp1e.client.real.RealPipelines.PROF.contains("nohand") || Real.abOn("nohand")) {
            ci.cancel();
            return;
        }
        // 第一人稱的手和手上的東西：這一幀的世界是我們畫的話，手也用我們的光照（RealRenderPassMixin → RealPipelines.adaptHand）
        Real.beginHand();
    }

    @Inject(method = "renderItemInHand", at = @At("RETURN"), require = 0)
    private void s1mp1e$handDone(CallbackInfo ci) {
        Real.endHand();
    }

    /**
     * 我們畫世界的那一幀：render() 開頭那次 4K 主畫面的顏色＋深度清除沒有用——TAA 寫滿主畫面的每個像素，
     * 畫手、畫介面之前也各自再清一次深度。我們中途放棄時，原版 frame graph 自己的清除 pass 會清（見 Real.skipSceneColorClear）。
     * 只在這一幀要畫世界、而且上一幀是我們畫的時候跳過（選單等不畫世界的畫面照清）。
     */
    @org.spongepowered.asm.mixin.injection.Redirect(method = "render()V", require = 0, at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;clearColorAndDepthTextures(Lcom/mojang/renderpearl/api/textures/GpuTexture;Lorg/joml/Vector4fc;Lcom/mojang/renderpearl/api/textures/GpuTexture;D)V"))
    private void s1mp1e$skipMainClear(com.mojang.renderpearl.api.commands.CommandEncoder enc, com.mojang.renderpearl.api.textures.GpuTexture color,
                                      org.joml.Vector4fc clearColor, com.mojang.renderpearl.api.textures.GpuTexture depth, double clearDepth) {
        if (this.gameRenderState.shouldRenderLevel && Real.expectDrawLevel()) return;
        enc.clearColorAndDepthTextures(color, clearColor, depth, clearDepth);
    }

    /** 手之前、介面之前清主畫面的深度：延後到下一個畫到它的 pass 開始時順便清（{@link dev.s1mp1e.client.real.RealClear}）。 */
    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(method = {"render3dHud", "render()V"}, require = 0, at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;clearDepthTexture(Lcom/mojang/renderpearl/api/textures/GpuTexture;D)V"))
    private void s1mp1e$deferDepthClear(com.mojang.renderpearl.api.commands.CommandEncoder enc, com.mojang.renderpearl.api.textures.GpuTexture depth,
                                        double clearDepth, com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original) {
        if (depth == this.mainRenderTarget.getDepthTexture()) dev.s1mp1e.client.real.RealClear.arm();
        try {
            original.call(enc, depth, clearDepth);
        } finally {
            dev.s1mp1e.client.real.RealClear.disarm();
        }
    }

    /** 保險：流程中斷（例外）時也把原本的主畫面換回來。 */
    @Inject(method = "renderLevel()V", at = @At("RETURN"))
    private void s1mp1e$realSafety(CallbackInfo ci) {
        if (!Real.inLevel) return;
        RenderTarget main = Real.abortLevel();
        if (main != null) this.mainRenderTarget = main;
    }

    /** 我們接手時用傳統的半透明排序（OIT 要好幾張額外的緩衝，水和玻璃改由我們自己的著色器處理）。 */
    @Inject(method = "useImprovedTransparency()Z", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$realClassicTransparency(CallbackInfoReturnable<Boolean> cir) {
        if (Real.inLevel) cir.setReturnValue(false);
    }
}
