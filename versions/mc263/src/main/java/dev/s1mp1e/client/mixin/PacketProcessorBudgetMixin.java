package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.perf.PacketBudget;
import java.util.Queue;
import net.minecraft.network.PacketProcessor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link PacketBudget}: the client's packet queue (handled on the render thread, once per frame in Minecraft.runTick) is
 * drained with a time budget instead of all at once — the integrated server sends its packets in a burst every tick
 * (20 a second), and that burst (0.5–5 ms) landed on one frame. The server's own PacketProcessor is untouched.
 */
@Mixin(PacketProcessor.class)
public abstract class PacketProcessorBudgetMixin {
    @Shadow @Final private Queue<?> packetsToBeHandled;
    @Shadow private boolean closed;

    @Inject(method = "processQueuedPackets", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$budget(CallbackInfo ci) {
        if (this.closed || !PacketBudget.active()) return;
        Queue<?> q = this.packetsToBeHandled;
        long now = System.nanoTime();
        // world join, teleport (a huge queue), or packets waiting longer than MAX_DELAY_NS (low frame rate): drain it all
        boolean all = q.size() > PacketBudget.CATCH_UP || now - PacketBudget.lastEmptyNs > PacketBudget.MAX_DELAY_NS;
        long deadline = now + PacketBudget.budgetNs();
        int n = 0;
        boolean heavyDone = false, perHeavy = !dev.s1mp1e.client.real.Real.abOn("noheavypacket");
        Object item;
        while ((item = q.peek()) != null) {
            // 區塊資料（一個 0.3–1.7 ms）一幀最多一個：以前「至少 8 個」會讓飛行時好幾個區塊擠在同一幀（1% low 的尖峰）
            boolean heavy = perHeavy && PacketBudget.heavy(((ListenerAndPacketInvoker) item).s1mp1e$packet());
            if (heavy && heavyDone && !all) break;
            q.poll();
            ((ListenerAndPacketInvoker) item).s1mp1e$handle();
            if (heavy) {
                heavyDone = true;
                PacketBudget.heavyHandled++;
            }
            if (++n >= PacketBudget.MIN_PACKETS && !all && System.nanoTime() > deadline) break;
        }
        int left = q.size();
        if (left == 0) PacketBudget.lastEmptyNs = System.nanoTime();
        PacketBudget.processed(n, left);
        ci.cancel();
    }
}
