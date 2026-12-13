package dev.s1mp1e.client.far;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * 遠景地形的可行性測試（Bench 的 {@code S1MP1E_BENCH=seedtest}）：
 * <ol>
 *   <li>準確度：玩家周圍已載入的區塊裡每 8 格一根柱子，真正的地面（往下略過樹葉、原木、草、雪片）對種子預測的
 *       {@code WORLD_SURFACE_WG}；</li>
 *   <li>速度：單執行緒、多執行緒每秒算幾根柱子（地表、地面、生態域分開量）。</li>
 * </ol>
 * 結果寫進 Bench 的輸出資料夾 seedtest.txt，並印在記錄裡。
 */
public final class SeedTerrainTest {
    private SeedTerrainTest() {
    }

    private static volatile boolean done;
    private static final List<String> lines = new ArrayList<>();

    public static boolean done() {
        return done;
    }

    private static void out(String s) {
        System.out.println("[S1mp1e][SeedTest] " + s);
        synchronized (lines) {
            lines.add(s);
        }
    }

    private static boolean skipForGround(BlockState s) {
        if (!s.getFluidState().isEmpty()) return false;   // 水面算地表（WORLD_SURFACE_WG 也算水）
        return s.isAir() || s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS) || s.canBeReplaced();
    }

    /** 渲染執行緒：收集已載入柱子的真實高度，然後在背景執行緒算預測與量速度。 */
    public static void start(Minecraft mc, File outDir) {
        SeedTerrain.Source src = SeedTerrain.source(mc);
        if (src == null || mc.player == null || mc.level == null) {
            out("no singleplayer terrain source");
            done = true;
            return;
        }
        ClientLevel lvl = mc.level;
        int px = Mth.floor(mc.player.getX()), pz = Mth.floor(mc.player.getZ());
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int max = 129 * 129;
        int[] xs = new int[max], zs = new int[max], ground = new int[max], top = new int[max];
        int n = 0;
        for (int dz = -512; dz <= 512; dz += 8) {
            for (int dx = -512; dx <= 512; dx += 8) {
                int x = px + dx, z = pz + dz;
                LevelChunk ch = lvl.getChunkSource().getChunk(x >> 4, z >> 4, false);
                if (ch == null || ch.isEmpty()) continue;
                int t = ch.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);   // 最高的方塊的 y
                int y = t;
                while (y > lvl.getMinY() && skipForGround(lvl.getBlockState(pos.set(x, y, z)))) y--;
                xs[n] = x;
                zs[n] = z;
                top[n] = t + 1;
                ground[n] = y + 1;
                n++;
            }
        }
        final int count = n;
        out(String.format(Locale.ROOT, "player %d %d, %d loaded columns sampled (every 8 blocks within 512)", px, pz, count));
        Thread t = new Thread(() -> {
            try {
                run(src, px, pz, xs, zs, ground, top, count);
            } catch (Throwable e) {
                out("failed: " + e);
            } finally {
                try (PrintWriter w = new PrintWriter(new FileWriter(new File(outDir, "seedtest.txt")))) {
                    synchronized (lines) {
                        for (String s : lines) w.println(s);
                    }
                } catch (Throwable ignored) {
                }
                done = true;
            }
        }, "S1mp1e seed terrain test");
        t.setDaemon(true);
        t.start();
    }

    private static void report(String what, SeedTerrain.Source src, int[] xs, int[] zs, int[] ground, int n) {
        if (n == 0) {
            out(what + ": no columns");
            return;
        }
        int[] err = new int[n];
        int within1 = 0, within3 = 0, within8 = 0, worst = 0;
        long signed = 0;
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) {
            int p = src.surface(xs[i], zs[i]);
            int e = p - ground[i];
            signed += e;
            err[i] = Math.abs(e);
            if (err[i] <= 1) within1++;
            if (err[i] <= 3) within3++;
            if (err[i] <= 8) within8++;
            worst = Math.max(worst, err[i]);
        }
        long t1 = System.nanoTime();
        int[] sorted = err.clone();
        Arrays.sort(sorted);
        out(String.format(Locale.ROOT, "%s, %d columns: median |err| %d, p90 %d, max %d, mean signed %+.1f; within 1: %.1f %%, within 3: %.1f %%, within 8: %.1f %% (%.0f us per column)",
                what, n, sorted[n / 2], sorted[(int) (n * 0.9)], worst, (double) signed / n, 100.0 * within1 / n, 100.0 * within3 / n,
                100.0 * within8 / n, (t1 - t0) / 1e3 / n));
    }

    /** 伺服器執行緒：用現在這一版的生成器生出一片新的區塊（3 公里外沒人去過的地方），收集真實高度。 */
    private static int[][] freshColumns(SeedTerrain.Source src, int cx0, int cz0, int side) {
        net.minecraft.server.level.ServerLevel sl = src.level;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int max = side * side * 16;
        int[] xs = new int[max], zs = new int[max], ground = new int[max];
        int n = 0;
        for (int cz = cz0; cz < cz0 + side; cz++) {
            for (int cx = cx0; cx < cx0 + side; cx++) {
                LevelChunk ch = sl.getChunk(cx, cz);   // 生成到完整（同步，在伺服器執行緒上）
                for (int lz = 0; lz < 16; lz += 4) {
                    for (int lx = 0; lx < 16; lx += 4) {
                        int x = (cx << 4) + lx, z = (cz << 4) + lz;
                        int t = ch.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz);
                        int y = t;
                        while (y > sl.getMinY() && skipForGround(ch.getBlockState(pos.set(x, y, z)))) y--;
                        xs[n] = x;
                        zs[n] = z;
                        ground[n] = y + 1;
                        n++;
                    }
                }
            }
        }
        return new int[][]{Arrays.copyOf(xs, n), Arrays.copyOf(zs, n), Arrays.copyOf(ground, n)};
    }

    private static void run(SeedTerrain.Source src, int px, int pz, int[] xs, int[] zs, int[] ground, int[] top, int n) throws Exception {
        // ---- 準確度：已經存在的區塊（測試世界是舊版本生成的，可能和現在的生成器不一樣）
        report("old chunks around the player (world made by an older version)", src, xs, zs, ground, n);
        // ---- 準確度：現在這一版剛生成的區塊（真正的比對）
        try {
            int[][] fresh = src.level.getServer().submit(() -> freshColumns(src, (px + 3000) >> 4, (pz + 3000) >> 4, 6)).get();
            report("fresh chunks generated now 3 km away", src, fresh[0], fresh[1], fresh[2], fresh[0].length);
            int[][] fresh2 = src.level.getServer().submit(() -> freshColumns(src, (px - 3000) >> 4, (pz + 1500) >> 4, 6)).get();
            report("fresh chunks generated now, second spot", src, fresh2[0], fresh2[1], fresh2[2], fresh2[0].length);
        } catch (Throwable t) {
            out("fresh chunks: " + t);
        }
        // ---- 速度：單執行緒（暖機後）
        int grid = 32;
        long s0 = System.nanoTime();
        long sum = 0;
        for (int gz = 0; gz < grid; gz++) for (int gx = 0; gx < grid; gx++) sum += src.surface(px + 2048 + gx * 16, pz + gz * 16);
        long s1 = System.nanoTime();
        for (int gz = 0; gz < grid; gz++) for (int gx = 0; gx < grid; gx++) sum += src.floor(px + 2048 + gx * 16, pz + gz * 16);
        long s2 = System.nanoTime();
        for (int gz = 0; gz < grid; gz++) for (int gx = 0; gx < grid; gx++) sum += src.biome(px + 2048 + gx * 16, 64, pz + gz * 16).hashCode() & 1;
        long s3 = System.nanoTime();
        int cols = grid * grid;
        out(String.format(Locale.ROOT, "single thread, %d new columns 2 km away: surface %.1f us, floor %.1f us, biome %.2f us per column (%d)",
                cols, (s1 - s0) / 1e3 / cols, (s2 - s1) / 1e3 / cols, (s3 - s2) / 1e3 / cols, sum & 1));
        // ---- 速度：多執行緒
        int threads = Math.max(1, Math.min(6, Runtime.getRuntime().availableProcessors() / 2));
        AtomicLong total = new AtomicLong();
        Thread[] ts = new Thread[threads];
        long m0 = System.nanoTime();
        for (int k = 0; k < threads; k++) {
            final int ox = px - 4096 - k * 1100;
            ts[k] = new Thread(() -> {
                long s = 0;
                for (int gz = 0; gz < grid; gz++) for (int gx = 0; gx < grid; gx++) s += src.surface(ox + gx * 16, pz + 3000 + gz * 16);
                total.addAndGet(s);
            });
            ts[k].start();
        }
        for (Thread t : ts) t.join();
        long m1 = System.nanoTime();
        double perSec = threads * (double) cols / ((m1 - m0) / 1e9);
        out(String.format(Locale.ROOT, "%d threads: %.0f surface columns per second (%.1f us each per thread) (%d)",
                threads, perSec, (m1 - m0) / 1e3 / cols, total.get() & 1));
        // 一圈 RD 32 到 RD 64 之間（16 格一根）要幾根：面積 / 256
        double ring = Math.PI * (1024.0 * 1024.0 - 512.0 * 512.0) / 256.0;
        out(String.format(Locale.ROOT, "ring 512..1024 blocks at 16-block spacing = %.0f columns = %.2f s on %d threads",
                ring, ring / perSec, threads));
    }
}
