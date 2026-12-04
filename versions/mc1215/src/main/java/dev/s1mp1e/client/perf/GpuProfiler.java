package dev.s1mp1e.client.perf;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * GPU time per stage of a frame, for finding what the GPU spends a frame on ({@code S1MP1E_GPUPROF=1}; inert
 * otherwise). Port of 26.3's profiler to this line's OpenGL: the timestamps are GL 3.3 timer queries
 * ({@code glQueryCounter(GL_TIMESTAMP)}) instead of renderpearl's query pool. Each {@link #mark} closes the stage that
 * ended there; the results are read back {@value #FRAMES} frames later (no stall), averaged, and printed every 5 s as
 * {@code [GPUPROF] frames=… total=…ms | stage=ms …}, followed by the slow / fast frame split (wall over 1.2 ms) of wall,
 * render-thread CPU and GPU time. The marks are the frame stages ({@code GpuProfileFrameMixin},
 * {@code GpuProfileGameMixin}); 26.3's Vulkan acquire / present / wait columns do not exist on OpenGL and are left out.
 */
public final class GpuProfiler {
    public static final boolean ON = "1".equals(System.getenv("S1MP1E_GPUPROF"));
    private static final int FRAMES = 4;
    private static final int MARKS = 40;

    private static int[] queries;   // FRAMES * MARKS timestamp query objects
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
    private static final java.lang.management.ThreadMXBean MX = java.lang.management.ManagementFactory.getThreadMXBean();
    private static long lastWall, lastCpu;
    private static int perFrame;
    private static final long[] VALUES = new long[MARKS];

    private GpuProfiler() {}

    /** A timestamp: the GPU time since the previous mark is booked under {@code stage}. Render thread only. */
    public static void mark(String stage) {
        if (!ON || broken) return;
        try {
            if (queries == null) {
                GLCapabilities caps = GL.getCapabilities();
                if (!caps.OpenGL33 && !caps.GL_ARB_timer_query) {
                    broken = true;
                    System.out.println("[GPUPROF] disabled: no GL timer queries");
                    return;
                }
                queries = new int[FRAMES * MARKS];
                GL15.glGenQueries(queries);
            }
            int slot = (int) (frame % FRAMES), i = count[slot];
            if (i >= MARKS) return;
            GL33.glQueryCounter(queries[slot * MARKS + i], GL33.GL_TIMESTAMP);
            names[slot][i] = stage;
            count[slot] = i + 1;
        } catch (Throwable t) {
            broken = true;
            System.out.println("[GPUPROF] disabled: " + t);
        }
    }

    /** After the frame's last mark: read the slot written {@value #FRAMES} frames ago, then reuse it. */
    public static void endFrame() {
        if (!ON || broken || queries == null) return;
        long wallNow = System.nanoTime(), cpuNow = MX.getCurrentThreadCpuTime();
        int fi = (int) (frame % RING);
        wallMs[fi] = lastWall == 0 ? 0 : (wallNow - lastWall) / 1e6;
        cpuMs[fi] = lastCpu == 0 ? 0 : (cpuNow - lastCpu) / 1e6;
        lastWall = wallNow;
        lastCpu = cpuNow;
        frame++;
        int slot = (int) (frame % FRAMES), n = count[slot];
        if (n >= 2) {
            try {
                boolean ready = true;
                for (int k = 0; k < n && ready; k++) {
                    int q = queries[slot * MARKS + k];
                    if (GL15.glGetQueryObjecti(q, GL15.GL_QUERY_RESULT_AVAILABLE) == 0) ready = false;
                    else VALUES[k] = GL33.glGetQueryObjecti64(q, GL15.GL_QUERY_RESULT);
                }
                if (ready) {
                    for (int k = 1; k < n; k++) {
                        double[] a = acc.computeIfAbsent(names[slot][k], x -> new double[2]);
                        a[0] += (VALUES[k] - VALUES[k - 1]) / 1e6;
                        a[1]++;
                    }
                    double g = (VALUES[n - 1] - VALUES[0]) / 1e6;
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
        if (now - lastPrint > 5_000_000_000L && samples > 0) {
            StringBuilder sb = new StringBuilder(String.format("[GPUPROF] frames=%d total=%.3fms |", samples, totalMs / samples));
            for (Map.Entry<String, double[]> e : acc.entrySet()) {
                sb.append(String.format(" %s=%.3f", e.getKey(), e.getValue()[0] / samples));
            }
            System.out.println(sb);
            // slow vs fast frames (wall > 1.2 ms): where did the extra time go?
            int m = (int) Math.min(Math.min(RING - FRAMES - 1, perFrame), frame - FRAMES - 1);
            double[] s = new double[6];
            int ns = 0, nf = 0;
            for (int k = 0; k < m; k++) {
                int i = (int) ((frame - FRAMES - 1 - k) % RING);
                if (i < 0 || wallMs[i] <= 0) continue;
                int o = wallMs[i] > 1.2 ? 0 : 3;
                s[o] += wallMs[i]; s[o + 1] += cpuMs[i]; s[o + 2] += gpuMs[i];
                if (o == 0) ns++; else nf++;
            }
            if (ns + nf > 0) {
                double a = Math.max(1, ns), b = Math.max(1, nf);
                System.out.println(String.format("[GPUPROF] frames: slow %.0f%% wall/cpu/gpu %.3f/%.3f/%.3f ms | fast %.3f/%.3f/%.3f ms",
                        100.0 * ns / (ns + nf), s[0] / a, s[1] / a, s[2] / a, s[3] / b, s[4] / b, s[5] / b));
            }
            perFrame = 0;
            acc.clear();
            totalMs = 0;
            samples = 0;
            lastPrint = now;
        }
    }
}
