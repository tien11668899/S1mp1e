package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.perf.GpuProfiler;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** {@link GpuProfiler}: the frame's first mark (before the game renderer) and its last (after the blit to the window). */
@Mixin(Minecraft.class)
public abstract class GpuProfileFrameMixin {
    // 渲染執行緒的牆上時間分段（GPUPROF「worst 1%」的 cpu phases）：幀開始 → extract 前（tick、更新）→ render 前（extract）
    // → 送出前（錄指令）→ 幀結束（送出、等 GPU、present）。Windows 的執行緒 CPU 時間以 15.6 ms 為單位跳，單幀量不準
    @Inject(method = "renderFrame(Z)V", at = @At("HEAD"), require = 0)
    private void s1mp1e$cpu0(boolean tick, CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.cpuMark(0);
    }

    @Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;extract"), require = 0)
    private void s1mp1e$cpu1(boolean tick, CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.cpuMark(1);
    }

    @Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;submit()V"), require = 0)
    private void s1mp1e$cpu3(boolean tick, CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.cpuMark(3);
    }

    @Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;render()V"), require = 0)
    private void s1mp1e$gpuStart(boolean tick, CallbackInfo ci) {
        if (GpuProfiler.ON) {
            GpuProfiler.cpuMark(2);
            GpuProfiler.mark("start");
        }
        // 這一幀分到的環境粒子（AnimateTickSpread：客戶端 tick 那 2 × 667 格攤到 tick 之間的每一幀）
        dev.s1mp1e.client.perf.AnimateTickSpread.frame();
    }

    @Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/device/GpuSurface;blitFromTexture(Lcom/mojang/renderpearl/api/commands/CommandEncoder;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V",
            shift = At.Shift.AFTER), require = 0)
    private void s1mp1e$gpuBlit(boolean tick, CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("blitToWindow");
    }

    /** The client tick (20 a second, on the render thread between frames): the profiler tags the next frame. */
    @Inject(method = "tick()V", at = @At("HEAD"), require = 0)
    private void s1mp1e$tickSeen(CallbackInfo ci) {
        if (GpuProfiler.ON) {
            GpuProfiler.tickSeen = true;
            GpuProfiler.tickStartNs = System.nanoTime();
        }
    }

    @Inject(method = "tick()V", at = @At("RETURN"), require = 0)
    private void s1mp1e$tickDone(CallbackInfo ci) {
        if (GpuProfiler.ON && GpuProfiler.tickStartNs != 0L) GpuProfiler.tickDone(System.nanoTime() - GpuProfiler.tickStartNs);
    }

    /** Every frame ends here, also the ones that render without presenting (FastSync). */
    @Inject(method = "renderFrame(Z)V", at = @At("TAIL"), require = 0)
    private void s1mp1e$gpuEnd(boolean tick, CallbackInfo ci) {
        dev.s1mp1e.client.real.Real.frameTail();   // 自適應著色率：世界之後的那一段（星星、手、介面、貼到視窗）實際多久
        if (GpuProfiler.ON) GpuProfiler.endFrame();
    }
}
