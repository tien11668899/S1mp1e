package dev.s1mp1e.client.minimap;

import dev.s1mp1e.client.far.SeedTerrain;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

/**
 * 遠景地形（視距之外）的資料：用世界種子預測（{@link SeedTerrain}），每個 512 x 512 格區域一張縮小版：地表高度、水面、依生態域與坡度的顏色。
 * 單人世界才有（多人伺服器沒有種子）。
 *
 * <p>一根柱子要算好幾百微秒，所以先粗後細：遠的區域每 16 格一點（第 4 級），中距離 8 格，離鏡頭近的 4 格（第 2 級）——
 * 一個 4 格的區域約 1.6 萬點。放背景執行緒、一個區域一個工作，近的先算；整個世界／維度期間留著，走遠了才丟。
 */
public final class SeedStore {
    private SeedStore() {}

    /** 最細的一級（4 方塊一格）到最粗的一級（16 方塊一格）。 */
    public static final int FINE = 2, COARSE = 4;

    /** 一個區域的資料：縮小版與它最細到哪一級；version 每次重算都不同（遠景磚塊靠它知道要不要重建）。 */
    public static final class Entry {
        public final LandLod lod;
        public final int base;
        public final int version;

        Entry(LandLod lod, int base, int version) {
            this.lod = lod;
            this.base = base;
            this.version = version;
        }
    }

    private static final ConcurrentHashMap<Long, Entry> READY = new ConcurrentHashMap<>();
    /** 正在算的區域：值 = 要算到的最細級。 */
    private static final ConcurrentHashMap<Long, Integer> PENDING = new ConcurrentHashMap<>();
    private static volatile SeedTerrain.Source source;
    private static Object context;
    private static volatile int epoch;
    private static int versions;
    /** 同時最多幾個工作在排隊（別一次塞滿，近的才會先算）。 */
    private static final int MAX_PENDING = 10;
    private static final int MAX_REGIONS = 700;
    private static long lastSchedule;
    /** 算過的資料存在磁碟上（同一個世界下次進來直接讀，不必再算）；null = 還沒決定（先不存）。 */
    private static volatile Path cacheDir;
    private static final int MAGIC = 0x53314653;   // 2 = 陸地的顏色帶樹冠高度（bit 26–31）
    /** 診斷：算完幾個區域、花的總時間（毫秒）。 */
    public static volatile int doneCount;
    public static volatile long doneMs;

    private static final ExecutorService POOL = Executors.newFixedThreadPool(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 3)), r -> {
        Thread t = new Thread(r, "S1mp1e far terrain");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    /** 渲染執行緒，每幀一次：換世界／維度就清掉。 */
    public static void tick(Minecraft mc) {
        Object key = mc.level == null ? null : java.util.List.of(mc.level.dimension(), System.identityHashCode(mc.getSingleplayerServer()));
        if (key == null ? context != null : !key.equals(context)) {
            context = key;
            epoch++;
            READY.clear();
            PENDING.clear();
            source = key == null ? null : SeedTerrain.source(mc);
            cacheDir = null;
            final SeedTerrain.Source src = source;
            if (src != null) POOL.execute(() -> {
                try {
                    cacheDir = resolveCacheDir(src, mc.gameDirectory.toPath());
                } catch (Throwable t) {
                    dev.s1mp1e.client.ErrorOnce.report("far terrain cache", t);
                }
            });
        }
    }

    /** 有種子（單人世界、一般地形）可以預測嗎。 */
    public static boolean available() {
        return source != null;
    }

    public static int seaLevel() {
        SeedTerrain.Source s = source;
        return s == null ? 63 : s.seaLevel();
    }

    public static int size() {
        return READY.size();
    }

    public static int pending() {
        return PENDING.size();
    }

    static boolean present(int rx, int rz) {
        return READY.containsKey(MapStore.rkey(rx, rz));
    }

    /** 這個區域的資料；還沒算好 null。任何執行緒。 */
    public static Entry get(int rx, int rz) {
        return READY.get(MapStore.rkey(rx, rz));
    }

    /** 渲染執行緒，每幀叫：決定現在要算哪些區域（每 100 毫秒看一次），近的先；fineRange 以內算到 4 格一點，midRange 以內 8 格，再遠 16 格。 */
    public static void schedule(double cx, double cz, double radius, double fineRange, double midRange) {
        SeedTerrain.Source src = source;
        long now = System.nanoTime();
        if (src == null || now - lastSchedule < 100_000_000L) return;
        lastSchedule = now;
        int rx0 = (int) Math.floor((cx - radius) / 512.0), rx1 = (int) Math.floor((cx + radius) / 512.0);
        int rz0 = (int) Math.floor((cz - radius) / 512.0), rz1 = (int) Math.floor((cz + radius) / 512.0);
        List<double[]> want = new ArrayList<>();
        for (int rz = rz0; rz <= rz1; rz++) {
            for (int rx = rx0; rx <= rx1; rx++) {
                double x0 = rx * 512.0, z0 = rz * 512.0;
                double dx = Math.max(Math.max(x0 - cx, cx - (x0 + 512.0)), 0.0), dz = Math.max(Math.max(z0 - cz, cz - (z0 + 512.0)), 0.0);
                double d = Math.sqrt(dx * dx + dz * dz);
                if (d > radius) continue;
                int base = d < fineRange ? FINE : d < midRange ? 3 : COARSE;
                Entry e = READY.get(MapStore.rkey(rx, rz));
                Integer p = PENDING.get(MapStore.rkey(rx, rz));
                int have = e == null ? 99 : e.base;
                if (have <= base || (p != null && p <= base)) continue;
                // 完全沒有的先給最粗的（很快就看得到），有了再補細的
                int first = have == 99 ? COARSE : base;
                want.add(new double[] {have == 99 ? d : d + 4000.0, rx, rz, Math.max(first, base)});
            }
        }
        want.sort((a, b) -> Double.compare(a[0], b[0]));
        for (double[] w : want) {
            if (PENDING.size() >= MAX_PENDING) break;
            submit(src, (int) w[1], (int) w[2], (int) w[3]);
        }
        if (READY.size() > MAX_REGIONS) evict(cx, cz, radius);
    }

    private static void evict(double cx, double cz, double radius) {
        double lim = radius + 1500.0;
        for (Map.Entry<Long, Entry> en : READY.entrySet()) {
            long k = en.getKey();
            int rx = (int) (k >> 32), rz = (int) k;
            double dx = rx * 512.0 + 256.0 - cx, dz = rz * 512.0 + 256.0 - cz;
            if (dx * dx + dz * dz > lim * lim) READY.remove(k);
        }
    }

    private static void submit(SeedTerrain.Source src, int rx, int rz, int base) {
        long k = MapStore.rkey(rx, rz);
        if (PENDING.put(k, base) != null) return;
        int ep = epoch;
        POOL.execute(() -> {
            long t0 = System.nanoTime();
            try {
                Path dir = cacheDir;
                LandLod done = dir == null ? null : load(dir, rx, rz, base);
                boolean fresh = done == null;
                if (fresh) done = compute(src, rx, rz, base);
                if (fresh && (dir = cacheDir) != null) save(dir, rx, rz, base, done);
                if (ep == epoch) {
                    int ver;
                    synchronized (SeedStore.class) {
                        ver = ++versions;
                    }
                    READY.put(k, new Entry(done, base, ver));
                    doneCount++;
                    doneMs += (System.nanoTime() - t0) / 1_000_000L;
                }
            } catch (Throwable t) {
                dev.s1mp1e.client.ErrorOnce.report("far terrain", t);
            } finally {
                PENDING.remove(k);
            }
        });
    }

    // ------------------------------------------------------------------------------------------------ 存檔

    /**
     * 這個世界的快取資料夾：種子、維度、遊戲版本，再加上「地形生成器在幾個固定點算出來的高度與生態域」的指紋——
     * 換了資料包、模組改了地形生成，指紋就不同，不會讀到過時的資料。
     */
    private static Path resolveCacheDir(SeedTerrain.Source src, Path gameDir) throws Exception {
        long h = 1469598103934665603L;
        int[][] pts = {{10000, 10000}, {-30000, 20000}, {123456, -98765}, {-7777, -8888}, {512, 4096}, {60000, 0}};
        for (int[] q : pts) {
            h = (h ^ src.surface(q[0], q[1])) * 1099511628211L;
            h = (h ^ src.floor(q[0], q[1])) * 1099511628211L;
            h = (h ^ src.biome(q[0], 80, q[1]).unwrapKey().map(k -> k.identifier().hashCode()).orElse(0)) * 1099511628211L;
        }
        String version = net.minecraft.SharedConstants.getCurrentVersion().name();
        String key = Long.toHexString(src.level.getSeed()) + "_" + src.level.dimension().identifier().toString().replace(':', '.').replace('/', '.')
                + "_" + version.replace(' ', '_') + "_" + Long.toHexString(h);
        Path dir = gameDir.resolve("s1mp1e").resolve("far").resolve(key);
        Files.createDirectories(dir);
        return dir;
    }

    private static Path file(Path dir, int rx, int rz, int base) {
        return dir.resolve("r." + rx + "." + rz + "." + base + ".bin");
    }

    private static LandLod load(Path dir, int rx, int rz, int base) {
        Path f = file(dir, rx, rz, base);
        if (!Files.isRegularFile(f)) return null;
        int n = 512 >> base;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new InflaterInputStream(Files.newInputStream(f))))) {
            if (in.readInt() != MAGIC || in.readInt() != n) return null;
            short[] h = new short[n * n];
            int[] c = new int[n * n];
            for (int i = 0; i < h.length; i++) h[i] = in.readShort();
            for (int i = 0; i < c.length; i++) c[i] = in.readInt();
            return LandLod.fromBase(base, h, c);
        } catch (Throwable t) {
            return null;                       // 壞掉的檔案：當作沒有，重算
        }
    }

    private static void save(Path dir, int rx, int rz, int base, LandLod lod) {
        int n = 512 >> base;
        Path f = file(dir, rx, rz, base), tmp = dir.resolve(f.getFileName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new DeflaterOutputStream(Files.newOutputStream(tmp), new Deflater(4))))) {
            out.writeInt(MAGIC);
            out.writeInt(n);
            short[] h = lod.h[base];
            int[] c = lod.c[base];
            for (short v : h) out.writeShort(v);
            for (int v : c) out.writeInt(v);
        } catch (Throwable t) {
            return;
        }
        try {
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
        } catch (Throwable ignored) {
        }
    }

    /** base 級的格子（邊長 512 >> base 格）：多算一圈（坡度要鄰格）。 */
    private static LandLod compute(SeedTerrain.Source src, int rx, int rz, int base) {
        int n = 512 >> base, cell = 1 << base, w = n + 2;
        int[] tops = new int[w * w];
        for (int j = 0; j < w; j++) {
            for (int i = 0; i < w; i++) {
                tops[j * w + i] = src.surface(rx * 512 + (i - 1) * cell + cell / 2, rz * 512 + (j - 1) * cell + cell / 2);
            }
        }
        int sea = src.seaLevel();
        short[] h = new short[n * n];
        int[] c = new int[n * n];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                int x = rx * 512 + i * cell + cell / 2, z = rz * 512 + j * cell + cell / 2;
                int t = tops[(j + 1) * w + i + 1];
                // 水：海平面附近以下才可能（省掉陸地的第二次計算）
                int fl = t <= sea + 2 ? src.floor(x, z) : t;
                boolean water = fl < t;
                int y = t - 1;
                int dx = tops[(j + 1) * w + i + 2] - tops[(j + 1) * w + i];
                int dz = tops[(j + 2) * w + i + 1] - tops[j * w + i + 1];
                float slope = (float) Math.sqrt((double) dx * dx + (double) dz * dz) / (2.0F * cell);
                Holder<Biome> b = src.biome(x, y, z);
                String path = b.unwrapKey().map(k -> k.identifier().getPath()).orElse("");
                int o = j * n + i;
                // 森林：高度墊高一片樹冠（有起伏），遠處的林地和近處的高度、顏色接得起來
                int can = water || slope > 1.2F ? 0 : canopy(path, x, z);
                h[o] = (short) (y + can);
                // 陸地：bit 26–31 = 樹冠高出地面幾格 x 4（遠景著色器畫樹）
                c[o] = colour(b, path, x, y, z, slope, water, t, sea, fl, can > 0) | (can > 0 ? Math.min(63, can * 4) << 26 : 0);
            }
        }
        return LandLod.fromBase(base, h, c);
    }

    /** 地面的顏色（sRGB）：雪、岩石、沙、草（生態域的草色）、水（深度越深越暗）。bit24 = 水。 */
    private static int colour(Holder<Biome> b, String path, int x, int y, int z, float slope, boolean water, int surface, int sea, int floor, boolean forest) {
        Biome bi = b.value();
        if (water) {
            // 生態域的水色（不打折；著色器照 water_medium.glsl 算吸收與散射），bit 25–31 = 水底看得到多少（淺水 → 1）
            float depth = Math.max(0, surface - floor);
            int vis = Math.round(127.0F * (float) Math.exp(-depth * 0.22F));
            return (bi.getWaterColor() & 0xFFFFFF) | (1 << 24) | (Math.max(0, Math.min(127, vis)) << 25);
        }
        float temp = bi.getBaseTemperature();
        boolean cold = temp < 0.15F;
        boolean sandy = path.contains("desert") || path.contains("beach") || path.equals("stony_shore") && y < sea + 4;
        if (path.contains("badlands")) {
            // 惡地的岩層：一層一層的陶土色
            int band = Math.floorMod(Math.floorDiv(y, 3) * 7919 + (Math.floorDiv(y, 11) * 31), 5);
            int[] strata = {0xC7733F, 0xA84F2E, 0xD39A5E, 0x9A5A38, 0xB9663C};
            return mixNoise(strata[band], x, z, 0.06F);
        }
        if (path.contains("mushroom")) return 0x6B6068;
        // 陡坡、高山：岩石；寒冷或高山頂：雪
        if (slope > 1.2F && !sandy) return cold ? 0xB9BEC4 : mixNoise(0x7C7A77, x, z, 0.06F);
        if ((cold && !path.contains("ocean")) || y > 190 + (int) (temp * 60)) return 0xF2F5F8;
        if (sandy) return mixNoise(0xDACDA0, x, z, 0.05F);
        int grass = scale(bi.getGrassColor(x, z), 0.62F);     // 草地的貼圖平均亮度約 0.58
        if (forest) grass = lerp(grass, scale(bi.getFoliageColor(), 0.46F), 0.78F);   // 樹冠：深綠（葉子間的陰影多）
        else if (path.contains("swamp") || path.contains("mangrove")) grass = lerp(grass, 0x4A5A2A, 0.35F);
        return mixNoise(grass, x, z, 0.06F);
    }

    /** 這一格的樹冠高出地面幾格（0 = 沒有樹）：生態域的樹高加上每格的起伏，樹林裡偶爾有空地。 */
    private static int canopy(String path, int x, int z) {
        int base;
        float cover;
        if (path.contains("jungle")) { base = 9; cover = 0.95F; }
        else if (path.contains("dark_forest") || path.contains("pale_garden")) { base = 8; cover = 0.97F; }
        else if (path.contains("old_growth")) { base = 11; cover = 0.85F; }
        else if (path.contains("taiga") || path.contains("grove") && !path.contains("cherry")) { base = 7; cover = 0.75F; }
        else if (path.contains("birch")) { base = 6; cover = 0.75F; }
        else if (path.contains("forest") || path.contains("cherry")) { base = 6; cover = 0.75F; }
        else if (path.contains("mangrove") || path.contains("swamp")) { base = 4; cover = 0.55F; }
        else if (path.contains("savanna")) { base = 4; cover = 0.12F; }
        else return 0;
        if (hash01(x >> 2, z >> 2) > cover) return 0;
        return Math.max(1, base + Math.round((hash01((x >> 2) + 977, (z >> 2) - 331) - 0.5F) * 4.0F));
    }

    private static float hash01(int x, int z) {
        int n = (x * 374761393 + z * 668265263) ^ 0x5bd1e995;
        n = (n ^ (n >>> 13)) * 1274126177;
        return ((n ^ (n >>> 16)) & 0xFFFF) / 65535.0F;
    }

    private static int lerp(int a, int b, float k) {
        int r = (int) (((a >> 16) & 0xFF) * (1 - k) + ((b >> 16) & 0xFF) * k), g = (int) (((a >> 8) & 0xFF) * (1 - k) + ((b >> 8) & 0xFF) * k),
                bl = (int) ((a & 0xFF) * (1 - k) + (b & 0xFF) * k);
        return (r << 16) | (g << 8) | bl;
    }

    private static int scale(int rgb, float f) {
        return (Math.min(255, (int) (((rgb >> 16) & 0xFF) * f)) << 16) | (Math.min(255, (int) (((rgb >> 8) & 0xFF) * f)) << 8)
                | Math.min(255, (int) ((rgb & 0xFF) * f));
    }

    /** 大片顏色加一點點看不出週期的深淺（不然一大片平原是同一個數）。 */
    private static int mixNoise(int rgb, int x, int z, float amp) {
        int n0 = (x * 374761393 + z * 668265263) ^ 0x5bd1e995;
        n0 = (n0 ^ (n0 >>> 13)) * 1274126177;
        float n = ((n0 ^ (n0 >>> 16)) & 0xFF) / 255.0F - 0.5F;
        return scale(rgb, 1.0F + n * amp * 2.0F);
    }
}
