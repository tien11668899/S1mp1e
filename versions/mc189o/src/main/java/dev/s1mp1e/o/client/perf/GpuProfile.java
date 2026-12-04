package dev.s1mp1e.o.client.perf;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import net.minecraft.client.Minecraft;
import net.minecraft.util.profiler.Profiler;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL33C;

/**
 * Benchmark-only GPU timeline (S1MP1E_BENCH_GPUPROF=1): where the GPU's time goes in a frame, by the vanilla profiler's
 * own sections (sky, terrain, entities, translucent, hand, gui, the final blit, the buffer swap, ...).
 *
 * <p>Every push/pop of the client profiler (a mixin on {@link Profiler}, client instance only; vanilla calls them
 * whether or not the profiler is on) drops a GL_TIMESTAMP query, and the GPU time between two consecutive stamps is
 * charged to the section the first one opened. A segment that starts on a pop is named with a trailing "^" (back in
 * the parent). 1.8.9's runGame leaves the profiler empty between the render and the swap: the gap there is named
 * "blit" (the toast pass and the main target's draw to the window), the second "root" session (the buffer swap,
 * stream) is prefixed "B:", and "B:between frames" runs to the next frame's first stamp. Our own spots are marked with
 * {@link #pushOwn}/{@link #popOwn}. Queries are read six frames later (no stall). GPU time between two stamps includes
 * time the GPU sat idle waiting for the CPU, so a bubble shows up in the section where the GPU ran dry. Off (the
 * default), every entry point is one check of a constant.
 */
public final class GpuProfile {

    public static final boolean ON = "1".equals(System.getenv("S1MP1E_BENCH_GPUPROF"));

    private static final int FRAMES = 6, MAX = 128;
    private static int[][] ids;
    private static final String[][] labels = new String[FRAMES][MAX];
    private static final int[] count = new int[FRAMES];
    private static final boolean[] valid = new boolean[FRAMES];
    private static int slot;

    /** The client profiler's section stack, kept here (the profiler keeps its own only while it is profiling). */
    private static final List<String> stack = new ArrayList<String>();
    private static final StringBuilder path = new StringBuilder();
    /** Frame state: a frame is open; its "gameRenderer" section was seen; it is in the second (swap) session. */
    private static boolean frameOpen, seenRender, sessionB;

    private static boolean active;
    private static final Map<String, long[]> acc = new HashMap<String, long[]>();   // label -> {ns, frames seen}
    private static long frames, dropped, frameNs;
    private static final long[] t = new long[MAX];

    private GpuProfile() {}

    /** Start accumulating (the Bench's measuring window). */
    public static void begin() {
        if (!ON) return;
        acc.clear();
        frames = dropped = frameNs = 0;
        active = true;
    }

    /** Stop and return the breakdown: one line per section, µs per frame, largest first. */
    public static List<String> end() {
        List<String> out = new ArrayList<String>();
        if (!ON) return out;
        active = false;
        if (frames == 0) { out.add("no GPU frames"); return out; }
        List<Map.Entry<String, long[]>> e = new ArrayList<Map.Entry<String, long[]>>(acc.entrySet());
        e.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        out.add(String.format(Locale.ROOT, "GPU frame %.1f us avg over %d frames (%d dropped)",
                frameNs / 1e3 / frames, frames, dropped));
        for (Map.Entry<String, long[]> x : e) {
            double us = x.getValue()[0] / 1e3 / frames;
            if (us < 0.5) continue;
            out.add(String.format(Locale.ROOT, "%8.1f us  %5.1f%%  %s", us, 100.0 * x.getValue()[0] / Math.max(1, frameNs), x.getKey()));
        }
        return out;
    }

    // ---- profiler hooks (ProfilerGpuMixin) ---------------------------------------------------------------------

    public static void push(Profiler p, String name) {
        if (!ON || !client(p)) return;
        if (stack.isEmpty()) {
            if (frameOpen && seenRender && !sessionB) {
                sessionB = true;                       // the swap session of the same frame
            } else {
                frameStart();
                frameOpen = true; seenRender = false; sessionB = false;
            }
        }
        if ("gameRenderer".equals(name)) seenRender = true;
        stack.add(name);
        rebuild();
        mark(label(path.toString()));
    }

    public static void pop(Profiler p) {
        if (!ON || !client(p) || stack.isEmpty()) return;
        stack.remove(stack.size() - 1);
        rebuild();
        if (!stack.isEmpty()) mark(label(path + "^"));
        else mark(sessionB ? "B:between frames" : (seenRender ? "blit (toast + main target to window)" : "A:end"));
    }

    /** A section of our own inside the current one ("s1:grab", ...). */
    public static void pushOwn(String name) {
        if (!ON || stack.isEmpty()) return;
        stack.add(name);
        rebuild();
        mark(label(path.toString()));
    }

    public static void popOwn() {
        if (!ON || stack.size() < 2) return;
        stack.remove(stack.size() - 1);
        rebuild();
        mark(label(path + "^"));
    }

    private static String label(String p) { return sessionB ? "B:" + p : p; }

    private static boolean client(Profiler p) {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && p == mc.profiler;
    }

    private static void rebuild() {
        path.setLength(0);
        for (int i = 0; i < stack.size(); i++) {
            if (i > 0) path.append('.');
            path.append(stack.get(i));
        }
    }

    // ---- queries ---------------------------------------------------------------------------------------------------

    private static void mark(String label) {
        if (ids == null || !valid[slot]) return;
        int n = count[slot];
        if (n >= MAX) return;
        GL33C.glQueryCounter(ids[slot][n], GL33C.GL_TIMESTAMP);
        labels[slot][n] = label;
        count[slot] = n + 1;
    }

    /** A new frame: read the slot written {@link #FRAMES} frames ago, then reuse it (only while measuring). */
    private static void frameStart() {
        if (ids == null) {
            ids = new int[FRAMES][MAX];
            for (int f = 0; f < FRAMES; f++) for (int i = 0; i < MAX; i++) ids[f][i] = GL15C.glGenQueries();
        }
        slot = (slot + 1) % FRAMES;
        if (valid[slot]) collect(slot);
        valid[slot] = active;
        count[slot] = 0;
    }

    private static void collect(int s) {
        int n = count[s];
        valid[s] = false;
        if (n < 2) return;
        if (GL15C.glGetQueryObjecti(ids[s][n - 1], GL15C.GL_QUERY_RESULT_AVAILABLE) == 0) { dropped++; return; }
        for (int i = 0; i < n; i++) t[i] = GL33C.glGetQueryObjecti64(ids[s][i], GL15C.GL_QUERY_RESULT);
        // the frame runs from its first stamp to the next frame's first stamp (the next slot, still unread)
        int next = (s + 1) % FRAMES;
        long end = -1L;
        if (valid[next] && count[next] > 0
                && GL15C.glGetQueryObjecti(ids[next][0], GL15C.GL_QUERY_RESULT_AVAILABLE) != 0) {
            end = GL33C.glGetQueryObjecti64(ids[next][0], GL15C.GL_QUERY_RESULT);
        }
        if (end <= t[n - 1]) { dropped++; return; }   // no closing stamp: skip the frame rather than undercount it
        for (int i = 0; i + 1 < n; i++) add(labels[s][i], t[i + 1] - t[i]);
        add(labels[s][n - 1], end - t[n - 1]);
        frameNs += end - t[0];
        frames++;
    }

    private static void add(String label, long ns) {
        if (ns <= 0) return;
        long[] a = acc.get(label);
        if (a == null) acc.put(label, a = new long[2]);
        a[0] += ns;
        a[1]++;
    }
}
