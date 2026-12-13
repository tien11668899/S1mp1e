package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.device.GpuSurface;
import dev.s1mp1e.client.perf.FastSync;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * {@link FastSync}: the frame loop's swapchain acquire. A skipped acquire leaves the surface un-acquired, and
 * Minecraft's own {@code isAcquired()} checks then skip the blit and the present for this frame only.
 * <p>
 * Tried 2026-12-01 (4K window, RTX 5060): acquiring right before the blit instead of at the start of the frame, so
 * recording overlaps the ~0.6 ms acquire wait. Same-session A/B: 1.740 ms -> ~1.79 ms (slower), the presented share
 * unchanged (~50%: the window path takes ~300 presents a second). Removed.
 * <p>
 * Tried 2026-12-03 (exclusive fullscreen 4K 240 Hz): a presented frame submitting its own rendering first, then
 * acquiring late, then the blit in a second submit (so the GPU has work while the CPU waits for the image): 544 -> 462
 * fps, 1 % low 348 -> 271 (two submits per frame halve RenderPearl's frames in flight). Removed again — don't retry.
 */
@Mixin(Minecraft.class)
public abstract class FrontendSurfaceFastSyncMixin {
    @WrapOperation(method = "renderFrame(Z)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/device/GpuSurface;acquireNextTexture()V"), require = 0)
    private void s1mp1e$fastSync(GpuSurface surface, Operation<Void> original) {
        if (!FastSync.shouldAcquire()) return;
        original.call(surface);
        FastSync.acquired();
    }
}
