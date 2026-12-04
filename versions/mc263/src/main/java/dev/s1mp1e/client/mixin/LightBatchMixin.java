package dev.s1mp1e.client.mixin;

import java.util.Deque;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 區塊的光照資料分批套用（2026-12-04，飛行的 1% low）：原版每幀（ClientLevel.update → pollLightUpdates）套用最多
 * max(10, n/10) 個區塊的光照資料，之後 runLightUpdates 只要有變動就把整張光照資料表（所有載入的區段 x 天空、方塊兩層）
 * 複製一次（LayerLightSectionStorage.swapSectionMap）——飛行時新區塊一直進來，幾乎每幀都在複製，JFR 裡佔渲染執行緒 4%。
 * 幀率高時（上一幀 &lt; 4 ms）佇列不長就每 8 幀才套用一批：複製次數變成 1/8，新區塊的光照晚幾毫秒到。佇列很長（進世界、瞬移）
 * 或幀率低時照原版。A/B 的 J_nolightbatch = 原版。
 */
@Mixin(ClientLevel.class)
public abstract class LightBatchMixin {
    @Shadow @Final private Deque<Runnable> lightUpdateQueue;

    private static long s1mp1e$lastNs, s1mp1e$frameNs;
    private static int s1mp1e$frame;

    @Inject(method = "pollLightUpdates", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$batch(CallbackInfo ci) {
        long now = System.nanoTime();
        s1mp1e$frameNs = now - s1mp1e$lastNs;
        s1mp1e$lastNs = now;
        if (dev.s1mp1e.client.real.Real.abOn("nolightbatch")) return;
        int n = this.lightUpdateQueue.size();
        if (n == 0 || n > 200 || s1mp1e$frameNs > 4_000_000L) return;
        if ((++s1mp1e$frame & 7) != 0) ci.cancel();
    }
}
