package dev.s1mp1e.client;

import dev.s1mp1e.client.far.SeedTerrain;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * DevShot 全景的「火山口湖」搜尋（{@code S1MP1E_PANO_HUNT=<種子數>}）：找直徑 300 格以上、接近圓形、四周被 Y 200 以上的山
 * 一圈包住的湖。比較上百個種子，寫 {@code pano-hunt.txt}（排好名次，附上拍攝用的 S1MP1E_PANO_SEED / S1MP1E_PANO_SPOT）。
 *
 * <p>粗掃用地形生成器自己的「預估地表高度」（雜訊路由的 chunk_surface_level：大陸度、侵蝕、山脊的樣條，不算鋸齒和 3D 雜訊），
 * 一點只要逐格預測（getBaseHeight）的幾分之一，±8192 格、每 32 格一點一個種子不到一秒：
 * <ol>
 *   <li>海平面以下的格子連成一片 = 一個湖（碰到掃描邊界的、太大的 = 海，不要）；等面積直徑 ≥ 240（預估值有誤差，留餘地）；</li>
 *   <li>從湖心往 48 個方向：到岸的距離（圓不圓 = 最短 / 最長）、岸外 640 格內預估最高的地表；</li>
 *   <li>預估 ≥ 180 的方向（鋸齒會再往上加）夠多的湖，用逐格預測重算：真正的山頂高度（≥ 200 的方向比例 = 包覆度）、真正的岸。</li>
 * </ol>
 */
final class PanoHunt implements Runnable {
    private static final int STEP = 32;
    private static final int AZ = 48;
    /** 預估地表以 8 格為一階（findTopSurface）：≤ 56 才算湖底（湖邊淺的地方會漏掉，直徑之後用逐格預測量）。 */
    private static final float WATER_BELOW = 60.0F;

    final Minecraft mc;
    final long[] seeds;
    final int radius;
    final File dir;
    volatile boolean done, cancel;
    volatile int index;
    volatile String best = "none";
    final AtomicInteger checked = new AtomicInteger();
    /** 診斷：封閉的大湖幾個、快速量過山的幾個、預估地表最高到多少。 */
    final AtomicInteger enclosed = new AtomicInteger(), quick = new AtomicInteger();
    volatile float maxPre;
    /** 每個粗量過一圈的湖（找不到過門檻的時候，最接近的拿來細量）。 */
    List<Lake> quickAll;
    volatile double bestQuick;

    PanoHunt(Minecraft mc, long[] seeds, int radius, File dir) {
        this.mc = mc;
        this.seeds = seeds;
        this.radius = radius;
        this.dir = dir;
    }

    /** 一個湖。 */
    static final class Lake {
        long seed;
        int cx, cz, cells;
        double diameter, round, coarseCover, coarseScore;
        /** 逐格重算之後 */
        boolean refined;
        int water;
        double realDiameter, realRound, cover200, cover180, meanPeak, minPeak, score;
        /** 雪山：山頂 Y ≥ 200 而且那裡冷到會積雪的方向比例（粗量 / 細量）；湖面會不會結冰、湖的生態域 */
        double coarseSnow, snow200;
        boolean frozen;
        String lakeBiome = "?";
        float yaw0;
        final double[] shore = new double[AZ], peak = new double[AZ], peakD = new double[AZ];

        String line() {
            return String.format(Locale.ROOT, "%d %d %d | d %.0f round %.2f | coarse cover %.2f snow %.2f | real: water %d %s%s d %.0f round %.2f cover200 %.2f snow200 %.2f cover180 %.2f peaks mean %.0f min %.0f | score %.4f yaw0 %.1f",
                    seed, cx, cz, diameter, round, coarseCover, coarseSnow, water, lakeBiome, frozen ? " (frozen)" : "", realDiameter, realRound, cover200, snow200, cover180, meanPeak, minPeak, score, yaw0);
        }
    }

    private static double dx(int k) {
        return -Math.sin(Math.toRadians(k * 360.0 / AZ));
    }

    private static double dz(int k) {
        return Math.cos(Math.toRadians(k * 360.0 / AZ));
    }

    private static void log(String s) {
        System.out.println("[S1mp1e][DevShot] pano hunt: " + s);
    }

    @Override
    public void run() {
        int threads = Math.max(2, Runtime.getRuntime().availableProcessors() - 3);
        ExecutorService pool = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "s1mp1e-pano-hunt");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });
        List<Lake> all = new ArrayList<>();
        long t0 = System.nanoTime();
        quickAll = java.util.Collections.synchronizedList(new ArrayList<>());
        try {
            for (int s = 0; s < seeds.length && !cancel; s++) {
                index = s;
                long seed = seeds[s];
                try {
                    List<Lake> lakes = huntSeed(seed, pool);
                    all.addAll(lakes);
                    Lake b = lakes.stream().filter(l -> l.refined).max(Comparator.comparingDouble(l -> l.score)).orElse(null);
                    if (b != null) log(String.format(Locale.ROOT, "seed %d (%d/%d): best %s", seed, s + 1, seeds.length, b.line()));
                    if ((s + 1) % 10 == 0) write(new ArrayList<>(all), (System.nanoTime() - t0) / 1e9);
                    if ((s + 1) % 10 == 0) log(String.format(Locale.ROOT, "seed %d/%d (%d s): enclosed lakes %d, ring-checked %d, best quick snow200 %.2f, highest estimate %.0f",
                            s + 1, seeds.length, Math.round((System.nanoTime() - t0) / 1e9), enclosed.get(), quick.get(), bestQuick, maxPre));
                } catch (Throwable t) {
                    log("seed " + seed + " failed: " + t);
                }
            }
            // 沒有一個過門檻時也要知道最接近的是哪些：粗量過的湖裡最好的 8 個（不同種子的重新取生成器）逐格細量
            List<Lake> near = new ArrayList<>(quickAll);
            near.removeIf(l -> l.refined);
            near.sort(Comparator.comparingDouble((Lake l) -> -((l.coarseSnow + 0.3 * l.coarseCover) * (0.5 + l.round) * Math.min(1.0, l.diameter / 300.0))));
            for (Lake l : near.subList(0, Math.min(8, near.size()))) {
                if (cancel) break;
                try {
                    SeedTerrain.Source src = SeedTerrain.forSeed(mc, l.seed);
                    if (src != null) {
                        refine(src, l);
                        all.add(l);
                    }
                } catch (Throwable t) {
                    log("refine " + l.seed + " failed: " + t);
                }
            }
            write(all, (System.nanoTime() - t0) / 1e9);
        } finally {
            pool.shutdownNow();
            done = true;
        }
    }

    private List<Lake> huntSeed(long seed, ExecutorService pool) throws Exception {
        SeedTerrain.Source src = SeedTerrain.forSeed(mc, seed);
        if (src == null || !(src.generator instanceof NoiseBasedChunkGenerator noise)) return List.of();
        final DensitySampler pre = src.random.getSampler(noise.generatorSettings().value().noiseRouter().chunkSurfaceLevel());
        final int r = radius / STEP * STEP, n = 2 * r / STEP + 1, x0 = -r, z0 = -r;
        final float[] h = new float[n * n];
        List<Future<?>> fs = new ArrayList<>();
        int rows = 32;
        for (int j0 = 0; j0 < n; j0 += rows) {
            final int a = j0, b = Math.min(n, j0 + rows);
            fs.add(pool.submit(() -> {
                for (int j = a; j < b; j++) {
                    int z = z0 + j * STEP;
                    for (int i = 0; i < n; i++) h[j * n + i] = pre.sampleValue(SamplerContext.EMPTY_UNCACHED, x0 + i * STEP, 0, z);
                }
            }));
        }
        for (Future<?> f : fs) f.get();
        float mx = -1e9F;
        for (float v : h) mx = Math.max(mx, v);
        maxPre = Math.max(maxPre, mx);
        // 海平面以下連成一片的格子：湖
        int[] comp = new int[n * n];
        Arrays.fill(comp, -1);
        int[] queue = new int[n * n];
        List<Lake> found = new ArrayList<>();
        int id = 0;
        for (int start = 0; start < n * n; start++) {
            if (comp[start] >= 0 || h[start] >= WATER_BELOW) continue;
            int qh = 0, qt = 0;
            queue[qt++] = start;
            comp[start] = id;
            boolean edge = false;
            long sx = 0, sz = 0;
            while (qh < qt) {
                int k = queue[qh++], i = k % n, j = k / n;
                sx += i;
                sz += j;
                if (i == 0 || j == 0 || i == n - 1 || j == n - 1) edge = true;
                int[] nb = {i > 0 ? k - 1 : -1, i < n - 1 ? k + 1 : -1, j > 0 ? k - n : -1, j < n - 1 ? k + n : -1};
                for (int q : nb) {
                    if (q >= 0 && comp[q] < 0 && h[q] < WATER_BELOW) {
                        comp[q] = id;
                        queue[qt++] = q;
                    }
                }
            }
            int cells = qt;
            double d = 2.0 * Math.sqrt(cells * (double) STEP * STEP / Math.PI);
            if (!edge && d >= 200.0 && d <= 1400.0) {
                Lake l = new Lake();
                l.seed = seed;
                l.cells = cells;
                l.diameter = d;
                double ci = sx / (double) cells, cj = sz / (double) cells;
                l.cx = (int) Math.round(x0 + ci * STEP);
                l.cz = (int) Math.round(z0 + cj * STEP);
                coarseRing(l, h, comp, id, n, x0, z0);
                if (l.round >= 0.3) found.add(l);
            }
            id++;
        }
        enclosed.addAndGet(found.size());
        // 山的高度不能用預估（沒有山峰的鋸齒）：每個湖先用逐格預測粗量一圈（24 個方向、每 24 格），夠高的再細量
        found.sort(Comparator.comparingDouble((Lake l) -> -(l.diameter * (0.5 + l.round))));
        List<Lake> cands = new ArrayList<>(found.subList(0, Math.min(10, found.size())));
        List<Future<Double>> qf = new ArrayList<>();
        for (Lake l : cands) qf.add(pool.submit(() -> quickRing(src, l)));
        List<Lake> pass = new ArrayList<>();
        for (int i = 0; i < cands.size(); i++) {
            double cov = qf.get(i).get();
            quick.incrementAndGet();
            quickAll.add(cands.get(i));
            if (cov > bestQuick) bestQuick = cov;
            if (cov >= 0.3) pass.add(cands.get(i));
        }
        checked.addAndGet(pass.size());
        pass.sort(Comparator.comparingDouble((Lake l) -> -l.coarseSnow));
        List<Lake> top = new ArrayList<>(pass.subList(0, Math.min(3, pass.size())));
        List<Future<?>> rf = new ArrayList<>();
        for (Lake l : top) rf.add(pool.submit(() -> {
            refine(src, l);
            return null;
        }));
        for (Future<?> f : rf) f.get();
        return top;
    }

    /** 粗格：48 個方向到岸的距離（圓度）、岸外 640 格內最高的預估地表（≥ 180 的方向比例）。 */
    private static void coarseRing(Lake l, float[] h, int[] comp, int id, int n, int x0, int z0) {
        double minR = 1e9, maxR = 0, sumR = 0;
        int cover = 0;
        double peakSum = 0;
        for (int k = 0; k < AZ; k++) {
            double r = 0;
            // 到岸：沿著方向每半格走，走出這個湖的格子
            for (double d = 0; d < 2000; d += STEP * 0.5) {
                int i = (int) Math.round((l.cx + dx(k) * d - x0) / STEP), j = (int) Math.round((l.cz + dz(k) * d - z0) / STEP);
                if (i < 0 || j < 0 || i >= n || j >= n) { r = d; break; }
                if (comp[j * n + i] != id) { r = d; break; }
                r = d;
            }
            minR = Math.min(minR, r);
            maxR = Math.max(maxR, r);
            sumR += r;
            l.shore[k] = r;
            float best = -1e9F;
            for (double d = r; d <= r + 640; d += STEP) {
                int i = (int) Math.round((l.cx + dx(k) * d - x0) / STEP), j = (int) Math.round((l.cz + dz(k) * d - z0) / STEP);
                if (i < 0 || j < 0 || i >= n || j >= n) break;
                best = Math.max(best, h[j * n + i]);
            }
            l.peak[k] = best;
            if (best >= 180.0F) cover++;
            peakSum += Math.min(best, 260.0F);
        }
        l.round = maxR > 0 ? minR / maxR : 0;
        l.coarseCover = cover / (double) AZ;
        double size = l.diameter < 300 ? l.diameter / 300.0 : l.diameter <= 700 ? 1.0 : Math.max(0.5, 1.0 - (l.diameter - 700) / 800.0);
        l.coarseScore = l.coarseCover * l.coarseCover * (0.5 + 0.5 * l.round) * size * (peakSum / AZ / 200.0);
    }

    /** 粗量一圈：24 個方向、從粗格的岸往外 640 格每 24 格的逐格預測地表，Y ≥ 200 的方向比例（存在 coarseCover）。 */
    private static double quickRing(SeedTerrain.Source src, Lake l) {
        int c200 = 0, cs = 0, sea = src.seaLevel();
        for (int q = 0; q < 24; q++) {
            int k = q * 2;
            double r = l.shore[k];
            int best = -1000, bx = l.cx, bz = l.cz;
            for (double d = Math.max(0, r - 32); d <= r + 640; d += 24) {
                int x = (int) Math.round(l.cx + dx(k) * d), z = (int) Math.round(l.cz + dz(k) * d);
                int y = src.surface(x, z);
                if (y > best) { best = y; bx = x; bz = z; }
            }
            if (best >= 200) {
                c200++;
                if (snowy(src, bx, best, bz, sea)) cs++;
            }
        }
        l.coarseCover = c200 / 24.0;
        l.coarseSnow = cs / 24.0;
        return l.coarseSnow;
    }

    /** 那一點冷到會積雪（生態域的溫度照高度往下調，和遊戲生成時放雪層的判斷一樣）。 */
    private static boolean snowy(SeedTerrain.Source src, int x, int y, int z, int sea) {
        try {
            return src.biome(x, y, z).value().coldEnoughToSnow(net.minecraft.core.BlockPos.containing(x, y, z), sea);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 逐格預測：預估的湖心附近 ±360 格每 8 格掃一張真正的水面圖（巨大化的 3D 起伏讓預估常常失準），挑最大的一片海平面的水
     * 當湖：湖心 = 離岸最遠的水面、直徑 = 等面積的圓、圓度 = 48 個方向到岸的最短 / 最長；再從岸往外 700 格每 8 格找山頂。
     */
    private static void refine(SeedTerrain.Source src, Lake l) {
        final int F = 12, W = 360, m = 2 * W / F + 1, x0 = l.cx - W, z0 = l.cz - W;
        boolean[] wet = new boolean[m * m];
        for (int j = 0; j < m; j++) {
            for (int i = 0; i < m; i++) {
                int x = x0 + i * F, z = z0 + j * F;
                int sf = src.surface(x, z);
                // 水底只在地表就是水面高度的點取（高處一定不是這片湖）
                wet[j * m + i] = sf >= 62 && sf <= 64 && sf - src.floor(x, z) >= 1;
            }
        }
        // 最大的一片（碰到視窗邊的也算：湖可能比視窗大）
        int[] comp = new int[m * m];
        Arrays.fill(comp, -1);
        int[] queue = new int[m * m];
        int bestId = -1, bestSize = 0;
        for (int st = 0, id = 0; st < m * m; st++) {
            if (!wet[st] || comp[st] >= 0) continue;
            int qh = 0, qt = 0;
            queue[qt++] = st;
            comp[st] = id;
            while (qh < qt) {
                int k = queue[qh++], i = k % m, j = k / m;
                int[] nb = {i > 0 ? k - 1 : -1, i < m - 1 ? k + 1 : -1, j > 0 ? k - m : -1, j < m - 1 ? k + m : -1};
                for (int q : nb) {
                    if (q >= 0 && wet[q] && comp[q] < 0) {
                        comp[q] = id;
                        queue[qt++] = q;
                    }
                }
            }
            if (qt > bestSize) { bestSize = qt; bestId = id; }
            id++;
        }
        l.refined = true;
        if (bestId < 0) {
            l.water = -1;
            l.score = 0;
            return;
        }
        // 離岸最遠的水面（兩趟倒角距離）
        double[] dist = new double[m * m];
        final double INF = 1e9, D2 = Math.sqrt(2.0);
        for (int k = 0; k < m * m; k++) dist[k] = comp[k] == bestId ? INF : 0.0;
        for (int j = 0; j < m; j++) {
            for (int i = 0; i < m; i++) {
                int k = j * m + i;
                if (dist[k] == 0.0) continue;
                double d = dist[k];
                if (i > 0) d = Math.min(d, dist[k - 1] + 1);
                if (j > 0) d = Math.min(d, dist[k - m] + 1);
                if (i > 0 && j > 0) d = Math.min(d, dist[k - m - 1] + D2);
                if (i < m - 1 && j > 0) d = Math.min(d, dist[k - m + 1] + D2);
                dist[k] = d;
            }
        }
        int bk0 = -1;
        double bv = -1;
        for (int j = m - 1; j >= 0; j--) {
            for (int i = m - 1; i >= 0; i--) {
                int k = j * m + i;
                if (dist[k] == 0.0) continue;
                double d = dist[k];
                if (i < m - 1) d = Math.min(d, dist[k + 1] + 1);
                if (j < m - 1) d = Math.min(d, dist[k + m] + 1);
                if (i < m - 1 && j < m - 1) d = Math.min(d, dist[k + m + 1] + D2);
                if (i > 0 && j < m - 1) d = Math.min(d, dist[k + m - 1] + D2);
                dist[k] = d;
                if (d > bv) { bv = d; bk0 = k; }
            }
        }
        l.cx = x0 + (bk0 % m) * F;
        l.cz = z0 + (bk0 / m) * F;
        l.water = src.surface(l.cx, l.cz);
        int sea = src.seaLevel();
        try {
            var lb = src.biome(l.cx, l.water - 1, l.cz);
            l.lakeBiome = lb.getRegisteredName().replace("minecraft:", "");
            l.frozen = !lb.value().warmEnoughToRain(net.minecraft.core.BlockPos.containing(l.cx, l.water - 1, l.cz), sea);
        } catch (Throwable ignored) {
        }
        double minR = 1e9, maxR = 0;
        int c200 = 0, c180 = 0, cs = 0;
        double sumPeak = 0, minPeak = 1e9;
        for (int k = 0; k < AZ; k++) {
            // 到岸：在水面圖上走（出了視窗就用逐格預測）
            double r = 0;
            for (double d = 0; d < 1600; d += 4) {
                double wx = l.cx + dx(k) * d, wz = l.cz + dz(k) * d;
                int i = (int) Math.round((wx - x0) / F), j = (int) Math.round((wz - z0) / F);
                boolean inLake;
                if (i >= 0 && j >= 0 && i < m && j < m) inLake = comp[j * m + i] == bestId;
                else {
                    int sf = src.surface((int) Math.round(wx), (int) Math.round(wz));
                    inLake = sf >= 62 && sf <= 64 && sf - src.floor((int) Math.round(wx), (int) Math.round(wz)) >= 1;
                }
                if (!inLake) { r = d; break; }
                r = d;
            }
            l.shore[k] = r;
            minR = Math.min(minR, r);
            maxR = Math.max(maxR, r);
            double best = -1e9, bestD = 0;
            for (double d = r; d <= r + 700; d += 8) {
                int y = src.surface((int) Math.round(l.cx + dx(k) * d), (int) Math.round(l.cz + dz(k) * d));
                if (y > best) { best = y; bestD = d; }
            }
            l.peak[k] = best;
            l.peakD[k] = bestD;
            if (best >= 200) {
                c200++;
                if (snowy(src, (int) Math.round(l.cx + dx(k) * bestD), (int) best, (int) Math.round(l.cz + dz(k) * bestD), sea)) cs++;
            }
            if (best >= 180) c180++;
            sumPeak += best;
            minPeak = Math.min(minPeak, best);
        }
        l.snow200 = cs / (double) AZ;
        l.realDiameter = 2.0 * Math.sqrt(bestSize * (double) F * F / Math.PI);
        l.realRound = maxR > 0 ? minR / maxR : 0;
        l.cover200 = c200 / (double) AZ;
        l.cover180 = c180 / (double) AZ;
        l.meanPeak = sumPeak / AZ;
        l.minPeak = minPeak;
        double size = l.realDiameter < 300 ? Math.pow(l.realDiameter / 300.0, 2) : l.realDiameter <= 800 ? 1.0 : Math.max(0.5, 1.0 - (l.realDiameter - 800) / 800.0);
        boolean isLake = l.water >= 62 && l.water <= 64;
        // 雪山包住的程度最要緊；湖面結冰的扣一點（下雪時也自然，但湖水看得到倒影更好看）
        l.score = (isLake ? 1.0 : 0.0) * Math.pow(l.snow200, 2) * (0.6 + 0.4 * l.cover200) * (0.4 + 0.6 * l.realRound) * size * (l.frozen ? 0.8 : 1.0);
        // 第 0 面朝最高的那 90 度
        int win = AZ / 4, bk = 0;
        double bs = -1;
        for (int k = 0; k < AZ; k++) {
            double sum = 0;
            for (int i = 0; i < win; i++) sum += l.peak[(k + i) % AZ];
            if (sum > bs) { bs = sum; bk = k; }
        }
        l.yaw0 = (float) (Math.round((bk + (win - 1) * 0.5) * 360.0 / AZ * 2.0) / 2.0 % 360.0);
    }

    private void write(List<Lake> all, double secs) {
        List<Lake> ref = new ArrayList<>(all.stream().filter(l -> l.refined).toList());
        ref.sort(Comparator.comparingDouble((Lake l) -> -l.score));
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "# %d seeds, radius %d, step %d, %.0f s; lakes refined %d%n", seeds.length, radius, STEP, secs, ref.size()));
        sb.append("# seed cx cz | coarse | real | score\n");
        for (Lake l : ref) sb.append(l.line()).append('\n');
        sb.append("# capture the best with:\n");
        for (int i = 0; i < Math.min(8, ref.size()); i++) {
            Lake l = ref.get(i);
            sb.append(String.format(Locale.ROOT, "# S1MP1E_PANO_SEED=%d S1MP1E_PANO_SPOT=%d,%d,%.1f  (score %.4f, d %.0f, snow200 %.2f, cover200 %.2f, lake %s%s)%n",
                    l.seed, l.cx, l.cz, l.yaw0, l.score, l.realDiameter, l.snow200, l.cover200, l.lakeBiome, l.frozen ? " frozen" : ""));
        }
        if (!ref.isEmpty()) {
            Lake l = ref.get(0);
            best = String.format(Locale.ROOT, "seed %d spot %d,%d,%.1f score %.4f d %.0f round %.2f cover200 %.2f", l.seed, l.cx, l.cz, l.yaw0, l.score, l.realDiameter, l.realRound, l.cover200);
            sb.append("# per direction of the best (yaw = k * 7.5): shore, peak y at distance\n");
            for (int k = 0; k < AZ; k++) sb.append(String.format(Locale.ROOT, "%5.1f: shore %4.0f  peak %4.0f at %4.0f%n", k * 360.0 / AZ, l.shore[k], l.peak[k], l.peakD[k]));
        }
        try {
            Files.writeString(new File(dir, "pano-hunt.txt").toPath(), sb.toString(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            log("report failed: " + t);
        }
        log("report at " + Math.round(secs) + " s: " + best);
    }
}
