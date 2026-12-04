package dev.s1mp1e.client.real;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import java.util.OptionalLong;

/**
 * Real 每一幀畫世界花的 GPU 時間：兩個時間戳（Real.onProjection 開頭、TAA / 最後合成之後），{@value #FRAMES} 幀之後不阻塞地讀回
 * （還沒好就跳過那一格）。給自適應著色率用（{@link Real#vrsPressure}）；GPUPROF 關著時也一直在跑，每幀只多兩個時間戳。
 */
final class RealFrameTimer {
    private RealFrameTimer() {
    }

    private static final int FRAMES = 6;
    private static GpuQueryPool pool;
    private static boolean broken;
    private static final boolean[] begun = new boolean[FRAMES], done = new boolean[FRAMES], tailDone = new boolean[FRAMES];
    private static long frame;
    private static boolean open, tailPending;
    /** 最近讀到的一幀、平滑過的（毫秒；-1 = 還沒有）。 */
    static float lastMs = -1.0F, avgMs = -1.0F;
    /** 世界畫完之後到這一幀結束（星星、手、介面、貼到視窗的複製；沒送出去的幀沒有複製）：平滑過的毫秒，-1 = 還沒有。 */
    static float avgTailMs = -1.0F;

    /** 這一幀的世界開始畫（GPU 時間的起點）。先讀回這一格上次（{@value #FRAMES} 幀前）的結果。 */
    static void begin() {
        if (broken) return;
        try {
            if (pool == null) pool = RenderSystem.getDevice().createTimestampQueryPool(FRAMES * 3);
            int s = (int) (frame % FRAMES);
            if (begun[s] && done[s]) {
                OptionalLong[] v = pool.getValues(s * 3, tailDone[s] ? 3 : 2);
                if (v.length >= 2 && v[0].isPresent() && v[1].isPresent()) {
                    float ms = (v[1].getAsLong() - v[0].getAsLong()) / 1.0E6F;
                    if (ms > 0.0F && ms < 200.0F) {
                        lastMs = ms;
                        avgMs = avgMs < 0.0F ? ms : avgMs + (ms - avgMs) * 0.15F;
                    }
                    if (v.length == 3 && v[2].isPresent()) {
                        float t = (v[2].getAsLong() - v[1].getAsLong()) / 1.0E6F;
                        if (t >= 0.0F && t < 50.0F) avgTailMs = avgTailMs < 0.0F ? t : avgTailMs + (t - avgTailMs) * 0.05F;
                    }
                }
            }
            RenderSystem.getDevice().createCommandEncoder().writeTimestamp(pool, s * 3);
            begun[s] = true;
            done[s] = false;
            open = true;
        } catch (Throwable t) {
            broken = true;
            System.out.println("[S1mp1e] Real: frame timer disabled: " + t);
        }
    }

    /** 這一幀的世界畫完了（TAA / 最後合成之後）。 */
    static void end() {
        if (broken || !open) return;
        open = false;
        try {
            int s = (int) (frame % FRAMES);
            RenderSystem.getDevice().createCommandEncoder().writeTimestamp(pool, s * 3 + 1);
            done[s] = true;
            tailDone[s] = false;
            tailPending = true;
        } catch (Throwable t) {
            broken = true;
            System.out.println("[S1mp1e] Real: frame timer disabled: " + t);
        }
        frame++;
    }

    /** 這一幀結束（Minecraft.renderFrame 的最後，貼到視窗之後）：尾段的時間戳。 */
    static void tail() {
        if (broken || !tailPending || pool == null) return;
        tailPending = false;
        try {
            int s = (int) ((frame - 1) % FRAMES);
            RenderSystem.getDevice().createCommandEncoder().writeTimestamp(pool, s * 3 + 2);
            tailDone[s] = true;
        } catch (Throwable t) {
            broken = true;
            System.out.println("[S1mp1e] Real: frame timer disabled: " + t);
        }
    }
}
