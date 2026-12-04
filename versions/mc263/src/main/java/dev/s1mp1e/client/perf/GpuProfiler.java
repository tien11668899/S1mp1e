package dev.s1mp1e.client.perf;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.GpuQueryPool;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalLong;

/**
 * GPU time per stage of a frame, for finding what the GPU spends a 4K frame on ({@code S1MP1E_GPUPROF=1}; inert
 * otherwise). Timestamps go through renderpearl's own query pool, so the same marks work on OpenGL and Vulkan. Each
 * {@link #mark} closes the stage that ended there; the results are read back {@value #FRAMES} frames later (no stall),
 * averaged, and printed every 5 s as {@code [GPUPROF] frames=… total=…ms | stage=ms …}.
 */
public final class GpuProfiler {
    public static final boolean ON = "1".equals(System.getenv("S1MP1E_GPUPROF"));
    private static final int FRAMES = 4;
    private static final int MARKS = 64;   // 一幀最多記幾個點（Real 一幀 41–49 個：40 時後面的 blitToWindow、gui、手被悄悄丟掉）

    private static GpuQueryPool pool;
    private static boolean broken;
    private static final String[][] names = new String[FRAMES][MARKS];
    private static final int[] count = new int[FRAMES];
    private static long frame;
    private static final Map<String, double[]> acc = new LinkedHashMap<>();
    private static double totalMs;
    private static int samples;
    private static long lastPrint = System.nanoTime();
    // per frame, for telling slow frames apart: wall time, render-thread CPU time, GPU time (the GPU value arrives
    // FRAMES frames late, so the three are kept by frame number)
    private static final int RING = 8192;
    private static final double[] wallMs = new double[RING], cpuMs = new double[RING], gpuMs = new double[RING];
    // Vulkan: render-thread time in swapchain acquire / present and in waits for earlier submissions (mixins add to these)
    public static long acquireNs, presentNs, waitNs;
    private static final double[] acqMs = new double[RING], presMs = new double[RING], waitMs = new double[RING];
    /** 這一幀的種類（Real 設：低 2 位 = 低頻 pass 輪替的相位、4 = 輪替有效、8 = 重畫了陰影貼圖、16 = 算了體積雲霧）。 */
    public static int tag;
    /** 「慢幀」的門檻（毫秒；S1MP1E_GPUPROF_SLOW）。 */
    private static final double SLOW_MS = parseSlow();
    private static long lastGcCount = -1L;
    /** 上一次 endFrame 之後跑過 Minecraft.tick（客戶端的 20 TPS tick）。 */
    public static volatile boolean tickSeen;
    public static long tickStartNs;
    private static long tickSumNs, tickMaxNs, tickN;

    private static final String[] TICK_PARTS = {"gameMode", "gui", "gameRenderer", "entities", "blockEntities", "music", "sound", "tutorial", "level", "animateTick", "particles", "connection", "keyboard"};
    private static final long[] TICK_PART_NS = new long[TICK_PARTS.length];

    // 封包、工作佇列（runTick 裡）；送出指令時等佇列鎖（AsyncAcquire 的輔助執行緒正在 present）、vkQueueSubmit2 本身
    private static final String[] FRAME_WORK = {"packets", "tasks", "queue lock wait", "queue submit"};
    private static final long[] FW_SUM = new long[4], FW_MAX = new long[4];
    private static final long[] FW_BIG = new long[4];   // 超過 0.3 ms 的次數

    /** 每一幀 runTick 裡的工作（封包、工作佇列；GpuProfileTickMixin）。 */
    public static void frameWork(int k, long ns) {
        FW_SUM[k] += ns;
        if (ns > FW_MAX[k]) FW_MAX[k] = ns;
        if (ns > 300_000L) FW_BIG[k]++;
    }

    /** Minecraft.tick 裡的一段（GpuProfileTickMixin）。 */
    public static void tickPart(int k, long ns) {
        if (k >= 0 && k < TICK_PART_NS.length) TICK_PART_NS[k] += ns;
    }

    /** Minecraft.tick 花了多久（渲染執行緒上、兩幀之間）。 */
    public static void tickDone(long ns) {
        tickSumNs += ns;
        tickN++;
        if (ns > tickMaxNs) tickMaxNs = ns;
    }
    private static final java.util.List<java.lang.management.GarbageCollectorMXBean> GC_BEANS = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans();

    private static double parseSlow() {
        try {
            String v = System.getenv("S1MP1E_GPUPROF_SLOW");
            return v == null || v.isBlank() ? 2.0 : Double.parseDouble(v.trim());
        } catch (NumberFormatException e) {
            return 2.0;
        }
    }
    private static final int[] tagRing = new int[RING];
    private static final java.lang.management.ThreadMXBean MX = java.lang.management.ManagementFactory.getThreadMXBean();
    // 渲染執行緒的牆上時間分段（GpuProfileFrameMixin：0 幀開始、1 extract 前、2 render 前、3 送出前；幀結束 = endFrame）
    private static final long[] CPU_T = new long[4];
    private static final double[][] cpuPh = new double[4][RING];

    public static void cpuMark(int i) {
        CPU_T[i] = System.nanoTime();
    }
    private static long lastWall, lastCpu;
    private static int perFrame;

    private GpuProfiler() {}

    /** A timestamp: the GPU time since the previous mark is booked under {@code stage}. */
    public static void mark(String stage) {
        if (!ON || broken) return;
        try {
            if (pool == null) pool = RenderSystem.getDevice().createTimestampQueryPool(FRAMES * MARKS);
            int slot = (int) (frame % FRAMES), i = count[slot];
            if (i >= MARKS) return;
            RenderSystem.getDevice().createCommandEncoder().writeTimestamp(pool, slot * MARKS + i);
            names[slot][i] = stage;
            count[slot] = i + 1;
        } catch (Throwable t) {
            broken = true;
            System.out.println("[GPUPROF] disabled: " + t);
        }
    }

    /** After the frame's last mark: read the slot written {@value #FRAMES} frames ago, then reuse it. */
    public static void endFrame() {
        if (!ON || broken || pool == null) return;
        long wallNow = System.nanoTime(), cpuNow = MX.getCurrentThreadCpuTime();
        {
            int ci = (int) (frame % RING);
            long t0 = CPU_T[0], t1 = CPU_T[1], t2 = CPU_T[2], t3 = CPU_T[3];
            boolean ok = t0 != 0L && t1 >= t0 && t2 >= t1 && t3 >= t2 && wallNow >= t3;
            cpuPh[0][ci] = ok ? (t1 - t0) / 1e6 : 0.0;
            cpuPh[1][ci] = ok ? (t2 - t1) / 1e6 : 0.0;
            cpuPh[2][ci] = ok ? (t3 - t2) / 1e6 : 0.0;
            cpuPh[3][ci] = ok ? (wallNow - t3) / 1e6 : 0.0;
            CPU_T[0] = CPU_T[1] = CPU_T[2] = CPU_T[3] = 0L;
        }
        // 這一幀之前跑過客戶端的 tick（Minecraft.tick，GpuProfileFrameMixin 設 tickSeen）：tag 32——看慢幀是不是 tick 的那幾幀；
        // 累計的 GC 次數變了：tag 64。（用遊戲時間判斷不準：客戶端的時鐘每幀都在走）
        if (tickSeen) tag |= 128;
        tickSeen = false;
        try {
            long gc = 0L;
            for (java.lang.management.GarbageCollectorMXBean b : GC_BEANS) gc += Math.max(0L, b.getCollectionCount());
            if (gc != lastGcCount) tag |= 256;
            lastGcCount = gc;
        } catch (Throwable ignored) {
        }
        int fi = (int) (frame % RING);
        wallMs[fi] = lastWall == 0 ? 0 : (wallNow - lastWall) / 1e6;
        cpuMs[fi] = lastCpu == 0 ? 0 : (cpuNow - lastCpu) / 1e6;
        acqMs[fi] = acquireNs / 1e6; presMs[fi] = presentNs / 1e6; waitMs[fi] = waitNs / 1e6;
        tagRing[fi] = tag;
        tag = 0;
        acquireNs = 0; presentNs = 0; waitNs = 0;
        countFrames++;
        lastWall = wallNow;
        lastCpu = cpuNow;
        frame++;
        int slot = (int) (frame % FRAMES), n = count[slot];
        if (n >= 2) {
            try {
                OptionalLong[] v = pool.getValues(slot * MARKS, n);
                boolean ready = true;
                for (OptionalLong x : v) ready &= x.isPresent();
                if (ready) {
                    for (int k = 1; k < n; k++) {
                        double[] a = acc.computeIfAbsent(names[slot][k], x -> new double[2]);
                        a[0] += (v[k].getAsLong() - v[k - 1].getAsLong()) / 1e6;
                        a[1]++;
                    }
                    double g = (v[n - 1].getAsLong() - v[0].getAsLong()) / 1e6;
                    totalMs += g;
                    samples++;
                    gpuMs[(int) ((frame - FRAMES) % RING)] = g;   // this slot was written FRAMES frames ago
                    perFrame++;
                }
            } catch (Throwable t) {
                broken = true;
                System.out.println("[GPUPROF] disabled: " + t);
            }
        }
        count[slot] = 0;
        long now = System.nanoTime();
        if (!manualPrint && now - lastPrint > 5_000_000_000L && samples > 0) print(null, now);
    }

    /** DevShot 的 A/B 量測：不定時印，每一段量完由呼叫端印（label = null：只清掉，不印）。 */
    public static boolean manualPrint;
    /** Vulkan：完整屏障、render pass、寫緩衝的次數（mixin 累加），印的時候換算成每幀平均。 */
    public static long barriers, renderPasses, bufferWrites;
    private static long countFrames;
    /** 畫了幾個索引、幾次繪製：0..2 = Sodium 的實心、剪裁、半透明層，3 = 其他（含陰影貼圖） */
    public static int sodiumPass = -1;
    private static final long[] indices = new long[4], draws = new long[4];

    public static void countIndices(long n, int drawCount) {
        int k = sodiumPass >= 0 && sodiumPass < 3 ? sodiumPass : 3;
        indices[k] += n;
        draws[k] += drawCount;
    }

    public static void flush(String label) {
        if (!ON || broken) return;
        long now = System.nanoTime();
        if (label != null && samples > 0) print(label, now);
        barriers = renderPasses = bufferWrites = 0;
        java.util.Arrays.fill(indices, 0L);
        java.util.Arrays.fill(draws, 0L);
        dev.s1mp1e.client.real.Occlusion.statTested = 0;
        dev.s1mp1e.client.real.Occlusion.statCulled = 0;
        dev.s1mp1e.client.real.Occlusion.statChecked = 0;
        dev.s1mp1e.client.real.Occlusion.statSuspicious = 0;
        dev.s1mp1e.client.real.Occlusion.statUnculled = 0;
        dev.s1mp1e.client.real.Occlusion.statPinned = 0;
        countFrames = 0;
        perFrame = 0;
        acc.clear();
        totalMs = 0;
        samples = 0;
        lastPrint = now;
    }

    private static void print(String label, long now) {
        {
            StringBuilder sb = new StringBuilder(String.format("[GPUPROF] %sframes=%d total=%.3fms |",
                    label == null ? "" : "<" + label + "> ", samples, totalMs / samples));
            for (Map.Entry<String, double[]> e : acc.entrySet()) {
                sb.append(String.format(" %s=%.3f", e.getKey(), e.getValue()[0] / samples));
            }
            System.out.println(sb);
            // slow vs fast frames (wall > SLOW_MS, default 2 ms = the 1 % low region at ~600 fps): where did the extra time go?
            int m = (int) Math.min(Math.min(RING - FRAMES - 1, perFrame), frame - FRAMES - 1);
            double[] s = new double[12];
            int ns = 0, nf = 0;
            for (int k = 0; k < m; k++) {
                int i = (int) ((frame - FRAMES - 1 - k) % RING);
                if (i < 0 || wallMs[i] <= 0) continue;
                int o = wallMs[i] > SLOW_MS ? 0 : 6;
                s[o] += wallMs[i]; s[o + 1] += cpuMs[i]; s[o + 2] += gpuMs[i];
                s[o + 3] += acqMs[i]; s[o + 4] += presMs[i]; s[o + 5] += waitMs[i];
                if (o == 0) ns++; else nf++;
            }
            if (ns > 0) {
                // 慢幀是誰拖的：CPU（這一幀渲染執行緒的 CPU 時間 ≥ 牆上時間的 75 %）、GPU（GPU 時間 ≥ 75 %）、其他（等交換鏈、等 GPU、排程）；
                // 也看是不是陰影重畫的幀（tag 8）
                int cpuB = 0, gpuB = 0, other = 0, shadowT = 0, tickT = 0, gcT = 0;
                for (int k = 0; k < m; k++) {
                    int i = (int) ((frame - FRAMES - 1 - k) % RING);
                    if (i < 0 || wallMs[i] <= SLOW_MS) continue;
                    if (cpuMs[i] >= 0.75 * wallMs[i] && cpuMs[i] >= gpuMs[i]) cpuB++;
                    else if (gpuMs[i] >= 0.75 * wallMs[i]) gpuB++;
                    else other++;
                    if ((tagRing[i] & 8) != 0) shadowT++;
                    if ((tagRing[i] & 128) != 0) tickT++;
                    if ((tagRing[i] & 256) != 0) gcT++;
                }
                System.out.println(String.format("[GPUPROF] slow frames (> %.1f ms): %d of %d (%.1f%%): cpu-bound %d, gpu-bound %d, other %d; shadow-redraw frames %d; tick frames %d, GC frames %d",
                        SLOW_MS, ns, ns + nf, 100.0 * ns / (ns + nf), cpuB, gpuB, other, shadowT, tickT, gcT));
                // 對照：所有的幀裡有 tick、有 GC 的比例（慢幀裡的比例比這個高很多，就是它們拖的）
                int allTick = 0, allGc = 0, allN = 0;
                for (int k = 0; k < m; k++) {
                    int i = (int) ((frame - FRAMES - 1 - k) % RING);
                    if (i < 0 || wallMs[i] <= 0) continue;
                    allN++;
                    if ((tagRing[i] & 128) != 0) allTick++;
                    if ((tagRing[i] & 256) != 0) allGc++;
                }
                System.out.println(String.format("[GPUPROF] all frames: %d, tick frames %.1f%%, GC frames %.1f%%; client tick %d x mean %.3f ms max %.3f ms", allN,
                        100.0 * allTick / Math.max(1, allN), 100.0 * allGc / Math.max(1, allN), tickN, tickSumNs / 1e6 / Math.max(1, tickN), tickMaxNs / 1e6));
                // 最慢的 1 %（1% low 就是它們）：哪幾種幀、平均的牆上／CPU／GPU／等待時間（對照全部的平均）
                double[] walls = new double[Math.max(1, m)];
                int nw = 0;
                for (int k = 0; k < m; k++) {
                    int i = (int) ((frame - FRAMES - 1 - k) % RING);
                    if (i >= 0 && wallMs[i] > 0) walls[nw++] = wallMs[i];
                }
                if (nw > 200) {
                    java.util.Arrays.sort(walls, 0, nw);
                    double p99 = walls[(int) (nw * 0.99)];
                    int n1 = 0, t1 = 0, pr1 = 0, sh1 = 0, gc1 = 0, prAll = 0;
                    double w1 = 0, c1 = 0, g1 = 0, wt1 = 0, wa = 0, ca = 0, ga = 0, wta = 0;
                    double[] ph1 = new double[4], phA = new double[4];
                    for (int k = 0; k < m; k++) {
                        int i = (int) ((frame - FRAMES - 1 - k) % RING);
                        if (i < 0 || wallMs[i] <= 0) continue;
                        int t = tagRing[i];
                        wa += wallMs[i]; ca += cpuMs[i]; ga += gpuMs[i]; wta += waitMs[i];
                        for (int q = 0; q < 4; q++) phA[q] += cpuPh[q][i];
                        if ((t & 1024) != 0) prAll++;
                        if (wallMs[i] < p99) continue;
                        for (int q = 0; q < 4; q++) ph1[q] += cpuPh[q][i];
                        n1++;
                        if ((t & 128) != 0) t1++;
                        if ((t & 1024) != 0) pr1++;
                        if ((t & 8) != 0) sh1++;
                        if ((t & 256) != 0) gc1++;
                        w1 += wallMs[i]; c1 += cpuMs[i]; g1 += gpuMs[i]; wt1 += waitMs[i];
                    }
                    if (n1 > 0) System.out.println(String.format(
                            "[GPUPROF] worst 1%% (wall >= %.3f ms): %d frames, tick %.0f%%, presented %.0f%% (all %.0f%%), shadow %.0f%%, GC %.0f%%"
                                    + " | mean wall %.3f cpu %.3f gpu %.3f wait %.3f (all: %.3f %.3f %.3f %.3f)",
                            p99, n1, 100.0 * t1 / n1, 100.0 * pr1 / n1, 100.0 * prAll / nw, 100.0 * sh1 / n1, 100.0 * gc1 / n1,
                            w1 / n1, c1 / n1, g1 / n1, wt1 / n1, wa / nw, ca / nw, ga / nw, wta / nw));
                    if (n1 > 0) System.out.println(String.format(
                            "[GPUPROF] worst 1%% render-thread phases (ms): tick+update %.3f extract %.3f record %.3f submit+wait+present %.3f"
                                    + " | all frames: %.3f %.3f %.3f %.3f",
                            ph1[0] / n1, ph1[1] / n1, ph1[2] / n1, ph1[3] / n1, phA[0] / nw, phA[1] / nw, phA[2] / nw, phA[3] / nw));
                }
                StringBuilder tp = new StringBuilder("[GPUPROF] client tick parts (ms per tick):");
                for (int k = 0; k < TICK_PARTS.length; k++) {
                    tp.append(String.format(" %s %.3f", TICK_PARTS[k], TICK_PART_NS[k] / 1e6 / Math.max(1, tickN)));
                    TICK_PART_NS[k] = 0L;
                }
                System.out.println(tp);
                StringBuilder fw = new StringBuilder("[GPUPROF] per-frame work:");
                for (int k = 0; k < FRAME_WORK.length; k++) {
                    fw.append(String.format(" %s total %.1f ms, max %.3f ms, >0.3 ms %d times;", FRAME_WORK[k], FW_SUM[k] / 1e6, FW_MAX[k] / 1e6, FW_BIG[k]));
                    FW_SUM[k] = FW_MAX[k] = FW_BIG[k] = 0L;
                }
                System.out.println(fw);
                tickSumNs = tickMaxNs = tickN = 0;
            }
            if (ns + nf > 0) {
                double a = Math.max(1, ns), b = Math.max(1, nf);
                System.out.println(String.format("[GPUPROF] frames: slow %.0f%% wall/cpu/gpu/acquire/present/wait %.3f/%.3f/%.3f/%.3f/%.3f/%.3f ms"
                                + " | fast %.3f/%.3f/%.3f/%.3f/%.3f/%.3f ms",
                        100.0 * ns / (ns + nf), s[0] / a, s[1] / a, s[2] / a, s[3] / a, s[4] / a, s[5] / a,
                        s[6] / b, s[7] / b, s[8] / b, s[9] / b, s[10] / b, s[11] / b));
            }
            // 每幀 GPU 時間的分佈：低頻 pass 輪流在不同的幀跑（遮蔽、雲霧、泛光、著色率、陰影重畫），平均看不出哪幾幀特別重
            if (m > 8) {
                double[] g = new double[m];
                int ng = 0;
                for (int k = 0; k < m; k++) {
                    int i = (int) ((frame - FRAMES - 1 - k) % RING);
                    if (i >= 0 && gpuMs[i] > 0) g[ng++] = gpuMs[i];
                }
                if (ng > 8) {
                    java.util.Arrays.sort(g, 0, ng);
                    System.out.println(String.format("[GPUPROF] gpu per frame: p50 %.3f p75 %.3f p90 %.3f p95 %.3f p99 %.3f max %.3f ms (%d frames)",
                            g[ng / 2], g[ng * 3 / 4], g[ng * 9 / 10], g[ng * 95 / 100], g[Math.min(ng - 1, ng * 99 / 100)], g[ng - 1], ng));
                }
                // 依幀的種類分：輪替的四個相位（陰影沒重畫的幀）、陰影重畫的幀
                double[] ps = new double[7];
                int[] pn = new int[7];
                double[] qs = new double[2];
                int[] qn = new int[2];
                for (int k = 0; k < m; k++) {
                    int i = (int) ((frame - FRAMES - 1 - k) % RING);
                    if (i < 0 || gpuMs[i] <= 0) continue;
                    int t = tagRing[i];
                    int b = (t & 512) != 0 ? 6 : (t & 8) != 0 ? 5 : (t & 4) != 0 ? (t & 3) : 4;
                    ps[b] += gpuMs[i];
                    pn[b]++;
                    int q = (t & 1024) != 0 ? 1 : 0;   // 送上螢幕的幀（FastSync）
                    qs[q] += gpuMs[i];
                    qn[q]++;
                }
                StringBuilder sb2 = new StringBuilder("[GPUPROF] gpu by phase:");
                String[] lab = {"K0", "K1", "K2", "K3", "nosched", "shadow", "idle"};
                for (int b = 0; b < 7; b++) if (pn[b] > 0) sb2.append(String.format(" %s %.3f (%d)", lab[b], ps[b] / pn[b], pn[b]));
                if (qn[0] > 0 && qn[1] > 0) sb2.append(String.format(" | unpresented %.3f (%d) presented %.3f (%d)", qs[0] / qn[0], qn[0], qs[1] / qn[1], qn[1]));
                System.out.println(sb2);
            }
            if (countFrames > 0) {
                double f = countFrames;
                System.out.println(String.format("[GPUPROF] per frame: barriers %.1f, render passes %.1f, buffer writes %.1f"
                                + " | triangles (k) solid %.0f cutout %.0f translucent %.0f other %.0f | draws %.0f/%.0f/%.0f/%.0f"
                                + " | occlusion tested %.0f culled %.0f, regions unculled early %d, pinned %d | phase 2: boxes %d, visible in own frame %d",
                        barriers / f, renderPasses / f, bufferWrites / f,
                        indices[0] / 3e3 / f, indices[1] / 3e3 / f, indices[2] / 3e3 / f, indices[3] / 3e3 / f,
                        draws[0] / f, draws[1] / f, draws[2] / f, draws[3] / f,
                        dev.s1mp1e.client.real.Occlusion.statTested / f, dev.s1mp1e.client.real.Occlusion.statCulled / f,
                        dev.s1mp1e.client.real.Occlusion.statUnculled, dev.s1mp1e.client.real.Occlusion.statPinned,
                        dev.s1mp1e.client.real.Occlusion.statChecked, dev.s1mp1e.client.real.Occlusion.statSuspicious));
            }
            dev.s1mp1e.client.real.Occlusion.statTested = 0;
            dev.s1mp1e.client.real.Occlusion.statCulled = 0;
            dev.s1mp1e.client.real.Occlusion.statChecked = 0;
            dev.s1mp1e.client.real.Occlusion.statSuspicious = 0;
            dev.s1mp1e.client.real.Occlusion.statUnculled = 0;
            dev.s1mp1e.client.real.Occlusion.statPinned = 0;
            barriers = renderPasses = bufferWrites = 0;
            java.util.Arrays.fill(indices, 0L);
            java.util.Arrays.fill(draws, 0L);
            countFrames = 0;
            perFrame = 0;
            acc.clear();
            totalMs = 0;
            samples = 0;
            lastPrint = now;
        }
    }
}
