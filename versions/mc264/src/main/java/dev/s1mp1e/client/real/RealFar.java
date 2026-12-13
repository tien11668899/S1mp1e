package dev.s1mp1e.client.real;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.s1mp1e.client.far.FarMesher;
import dev.s1mp1e.client.minimap.FarMap;
import dev.s1mp1e.client.minimap.SeedStore;
import dev.s1mp1e.client.module.RealShadersModule;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.Vec3;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;

/**
 * S1mp1e Real 的遠景地形：載入範圍外的山與海，用世界種子預測的高度圖畫（{@link SeedStore}、{@link FarMesher}）。
 * 載入的區塊只要開到比較短的視距（三角形是 4K 畫面的瓶頸），遠處改成一張平滑的高度圖網格，三角形少很多，又看得到遠山。
 *
 * <p>磚塊依距離選級（近 4 方塊一格，遠 16、32……），每個頂點帶粗一級的表面，頂點著色器依距離平滑變過去，換級不跳。
 * 在天空之前畫（深度測試：被載入的地形擋住的地方早就有深度）；載入範圍的半徑內由片段著色器丟掉，外圈 48 格沉下去一點。
 * 只有主世界、單人世界（有種子）；多人伺服器沒有種子，整個關著。
 */
public final class RealFar {
    private RealFar() {
    }

    /** 第 2 級用到多遠（方塊）；第 L 級 = 這個 x 2^(L-2)。照畫面決定：4 方塊的格子在螢幕上約 7 個像素（見 prepareInner）。 */
    private static double range2 = 880.0;
    private static final double SLIDE_FROM = 0.80;
    private static final int MIN_LEVEL = SeedStore.FINE, TOP = 6;
    private static final int MAX_TILES = 420, MAX_IN_FLIGHT = 6, UPLOADS_A_FRAME = 3;
    /** 載入範圍往內多少格開始沉（外圈和載入的地形重疊的地方不會冒出來）。 */
    static final float RING = 48.0F;

    private static final String ENV = System.getenv("S1MP1E_REAL_FAR");
    private static final String DIST_ENV = System.getenv("S1MP1E_REAL_FARDIST");

    private static final class Tile {
        final int level, tx, tz;
        GpuBuffer vbo;
        int minY, maxY;
        boolean ready, building;
        long builtHash, checkedAt, lastUse, wantedHash, builtAt;
        FarMesher.Mesh pending;
        boolean failed;
        int epoch;
        /** 最細一級：64 x 64 的高度（FarMesher.heightTexels），留著——貼圖上的位置被別的磚塊佔走時可以再上傳。 */
        ByteBuffer heights;

        Tile(int level, int tx, int tz) {
            this.level = level;
            this.tx = tx;
            this.tz = tz;
        }
    }

    private static final Long2ObjectOpenHashMap<Tile> TILES = new Long2ObjectOpenHashMap<>();
    private static final ConcurrentLinkedQueue<Tile> DONE = new ConcurrentLinkedQueue<>();
    private static final ArrayDeque<GpuBuffer> RETIRED = new ArrayDeque<>();
    private static final ArrayDeque<Long> RETIRED_AT = new ArrayDeque<>();
    private static final AtomicInteger IN_FLIGHT = new AtomicInteger();
    private static int epoch;
    private static long frame;
    private static Object context;
    private static boolean broken;
    private static GpuBuffer indices;

    private static final ExecutorService POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "S1mp1e far mesher");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY + 1);
        return t;
    });

    // ------------------------------------------------------------------------------------------------ 高度貼圖
    // 最細一級（4 方塊一格）的高度：10 x 10 個磚塊、世界座標對 2560 取餘數的環狀排列（REPEAT 取樣）。遠景的片段著色器拿它
    // 把平滑的表面切成一格一格的方塊（far.fsh 的 farTrace），海岸線也照真正的地面高度。

    private static final int HTILES = 10, HSIZE = HTILES * FarMesher.N, HWORLD = HTILES * 256;
    private static GpuTexture heightTex;
    static GpuTextureView heightView;
    private static final Tile[] SLOTS = new Tile[HTILES * HTILES];
    private static final ArrayList<Tile> NEED_HEIGHTS = new ArrayList<>();
    private static boolean heightsStale = true;
    /** 切成方塊畫到多遠（方塊）：一格在螢幕上約 1.6 個像素，最多 1000 格（高度貼圖的範圍）。 */
    private static double voxelFar;
    private static final float[] FAR2 = new float[4];

    private static int slot(Tile t) {
        return Math.floorMod(t.tz, HTILES) * HTILES + Math.floorMod(t.tx, HTILES);
    }

    /** 上傳這一幀要用到、貼圖上還不是它的磚塊（一幀最多 3 塊）。任何 render pass 之外。 */
    private static void uploadHeights() {
        GpuDevice dev = RenderSystem.getDevice();
        if (heightTex == null) {
            heightTex = dev.createTexture(() -> "s1mp1e far heights", GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST, GpuFormat.RG16_UNORM, HSIZE, HSIZE, 1, 1);
            heightView = dev.createTextureView(heightTex);
            heightsStale = true;
        }
        if (heightsStale) {                    // 換世界：整張清成 0（y = -128，著色器看得出來沒有資料）
            ByteBuffer zero = org.lwjgl.system.MemoryUtil.memCalloc(HSIZE * HSIZE * 4);
            dev.createCommandEncoder().writeToTexture(heightTex, zero, 0, 0, 0, 0, HSIZE, HSIZE);
            org.lwjgl.system.MemoryUtil.memFree(zero);
            java.util.Arrays.fill(SLOTS, null);
            heightsStale = false;
        }
        int n = 0;
        for (Tile t : NEED_HEIGHTS) {
            if (n++ >= 3) break;
            if (t.heights == null) continue;
            dev.createCommandEncoder().writeToTexture(heightTex, t.heights.duplicate().order(ByteOrder.nativeOrder()), 0, 0,
                    Math.floorMod(t.tx, HTILES) * FarMesher.N, Math.floorMod(t.tz, HTILES) * FarMesher.N, FarMesher.N, FarMesher.N);
            SLOTS[slot(t)] = t;
        }
        NEED_HEIGHTS.clear();
    }

    private static void freeHeights(Tile t) {
        int k = slot(t);
        if (SLOTS[k] == t) SLOTS[k] = null;
        if (t.heights != null) org.lwjgl.system.MemoryUtil.memFree(t.heights);
        t.heights = null;
    }

    /** UBO 的 rf_far2：xy 相機的世界 xz 對 2560 取餘數、z 方塊化畫到多遠（之後淡成平均的樣子）、w 海平面的 y。 */
    static float[] far2() {
        FAR2[0] = (float) (camX - Math.floor(camX / HWORLD) * HWORLD);
        FAR2[1] = (float) (camZ - Math.floor(camZ / HWORLD) * HWORLD);
        FAR2[2] = on && heightView != null ? (float) voxelFar : 0.0F;
        FAR2[3] = SeedStore.seaLevel();
        return FAR2;
    }

    // ------------------------------------------------------------------------------------------------ 設定

    private static boolean settingOn() {
        if ("0".equals(ENV)) return false;
        if ("1".equals(ENV)) return true;
        return RealShadersModule.farTerrain();
    }

    /** 真實地形畫到幾個區塊（0 = 和視距一樣）：有遠景地形時 Sodium 只畫到這裡，再遠的由遠景接手。 */
    public static int capDistance(int renderDistance) {
        int cap = RealShadersModule.realTerrainCap();
        if (cap <= 0 || renderDistance <= cap) return renderDistance;
        Minecraft mc = Minecraft.getInstance();
        // 新的體素遠景（real.vox.VoxFar，2026-12-12）多人世界也有（記錄走過的地方）
        return dev.s1mp1e.client.real.vox.VoxFar.wanted(mc) || SeedStore.available() && wanted(mc) ? Math.max(4, cap) : renderDistance;
    }

    /** 真實地形的半徑（格）。 */
    public static double loadedBlocks(Minecraft mc) {
        return capDistance(mc.options.getEffectiveRenderDistance()) * 16.0;
    }

    /** 看多遠（方塊）。 */
    static double distance() {
        if (DIST_ENV != null && !DIST_ENV.isBlank()) {
            try {
                return Double.parseDouble(DIST_ENV.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return RealShadersModule.farDistance() * 16.0;
    }

    /** 這個世界可以畫遠景嗎（寫實渲染器開著、單人、主世界、設定開著）。 */
    static boolean wanted(Minecraft mc) {
        if (broken || mc.level == null || mc.getSingleplayerServer() == null || !RealShadersModule.enabledNow()) return false;
        if (!settingOn()) return false;
        // 新的體素遠景接手時，舊的高度圖遠景不畫（A/B 的 oldfar 換回舊的）
        if (dev.s1mp1e.client.real.vox.VoxFar.wanted(mc)) return false;
        DimensionType.Skybox sky = mc.level.dimensionType().skybox();
        return sky != DimensionType.Skybox.END && sky != DimensionType.Skybox.NONE;
    }

    /** 相機的遠平面至少要多遠（FarPlaneCameraMixin）；0 = 不改。 */
    public static float farPlane() {
        Minecraft mc = Minecraft.getInstance();
        return wanted(mc) || dev.s1mp1e.client.real.vox.VoxFar.wanted(mc) ? (float) (distance() * 1.35 + 64.0) : 0.0F;
    }

    // ------------------------------------------------------------------------------------------------ 每幀

    private static final List<Tile> DRAW = new ArrayList<>();
    private static final List<float[]> OFF = new ArrayList<>();
    private static final List<double[]> ORDER = new ArrayList<>();
    private static final Matrix4f VP = new Matrix4f();
    private static final FrustumIntersection FRUSTUM = new FrustumIntersection();
    private static double camX, camY, camZ, farDist, rIn, rLoaded;
    private static int missing, missingNear;
    private static boolean on;
    private static float visible;
    private static long lastNanos;

    /** 這一幀遠景有畫（UBO 的 rf_far.y）。 */
    static boolean on() {
        return on;
    }

    /** 遠景的水從多遠開始畫：真正的地形只畫到 loaded 而視距更遠（外面的區塊也載入了）時，真正的水一直到 loaded；不然最外圈的區塊還沒有網格。 */
    static float waterCut(Minecraft mc, float loaded) {
        return mc.options.getEffectiveRenderDistance() * 16.0F > loaded + 8.0F ? loaded : Math.max(1.0F, loaded - 20.0F);
    }

    /** 看得到的最遠距離（合成那邊地形邊緣淡出的距離）：遠景沒準備好時就是載入範圍。 */
    static float visibleRadius(float loaded) {
        if (!on) visible = loaded;
        return Math.max(loaded, visible);
    }

    /** 每幀開始（在任何 render pass 之外）：決定要畫哪些磚塊、上傳建好的網格。 */
    static void prepare(Matrix4f projection, LevelRenderState level) {
        boolean was = on;
        on = false;
        DRAW.clear();
        OFF.clear();
        NEED_HEIGHTS.clear();
        Minecraft mc = Minecraft.getInstance();
        try {
            if (!wanted(mc)) {
                if (was || !TILES.isEmpty()) release();
                return;
            }
            SeedStore.tick(mc);
            if (!SeedStore.available()) return;
            prepareInner(mc, projection, level);
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("far terrain renderer", t);
            broken = true;
            on = false;
            DRAW.clear();
            OFF.clear();
        }
    }

    private static void prepareInner(Minecraft mc, Matrix4f projection, LevelRenderState level) {
        frame++;
        Object key = java.util.List.of(mc.level.dimension(), System.identityHashCode(mc.getSingleplayerServer()));
        if (!key.equals(context)) {
            context = key;
            release();
        }
        Vec3 pos = level.cameraRenderState.pos;
        camX = pos.x;
        camY = pos.y;
        camZ = pos.z;
        rLoaded = loadedBlocks(mc);
        farDist = distance();
        if (farDist < rLoaded + 64.0) return;
        // 霧裡（雨、雪、晨霧）穿透率剩 0.5% 的距離外不畫（Real.farFogLimit）；至少留載入範圍外 64 格
        farDist = Math.min(farDist, Math.max(rLoaded + 64.0, Real.farFogLimit(camY, mc.level != null ? mc.level.getOverworldClockTime() : 6000L)));
        rIn = rLoaded - RING;
        // 一格（4 方塊）在螢幕上 7 個像素的距離：視野越寬、畫面越小，越早換粗的（三角形才不會比像素還多）
        double focal = Math.abs(projection.m11()) * 0.5 * Math.max(1, mc.getWindow().getHeight());
        // 照內部解析度算（渲染比例小於 1 時畫面的像素比較少，三角形也不必那麼密）
        range2 = Math.max(320.0, Math.min(900.0, 4.0 * focal * Math.min(1.0, RealShadersModule.renderScale() * 1.05) / (Real.abOn("farlod") ? 11.0 : 7.0)));
        // 磚塊最外面會超出看得到的距離一整塊（還要一圈鄰格）：那些區域也要有資料，磚塊才建得起來
        int root0 = MIN_LEVEL;
        while (root0 < TOP && rangeOf(root0) < farDist) root0++;
        // （2026-12-02 試過 focal / 2.0：同一場 A/B 量不出差別——遠景的像素大多在那個距離內——還原）
        voxelFar = Math.max(rLoaded + 120.0, Math.min(1000.0, focal / 1.6));
        double fine = Math.max(range2, voxelFar);
        SeedStore.schedule(camX, camZ, farDist + (64L << root0) * 1.5 + 80.0, fine + 500.0, 2.0 * fine + 900.0);
        FarMap.poll();
        drain();
        retire();
        evict();
        VP.set(projection).mul(level.cameraRenderState.viewRotationMatrix);
        FRUSTUM.set(VP);
        missing = missingNear = 0;
        int root = MIN_LEVEL;
        while (root < TOP && rangeOf(root) < farDist) root++;
        double size = 64.0 * (1 << root);
        int tx0 = (int) Math.floor((camX - farDist) / size), tx1 = (int) Math.floor((camX + farDist) / size);
        int tz0 = (int) Math.floor((camZ - farDist) / size), tz1 = (int) Math.floor((camZ + farDist) / size);
        ORDER.clear();
        for (int tz = tz0; tz <= tz1; tz++) for (int tx = tx0; tx <= tx1; tx++) select(root, tx, tz);
        // 由近到遠
        Integer[] idx = new Integer[DRAW.size()];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (a, b) -> Double.compare(ORDER.get(a)[0], ORDER.get(b)[0]));
        List<Tile> d2 = new ArrayList<>(DRAW.size());
        List<float[]> o2 = new ArrayList<>(DRAW.size());
        for (int i : idx) {
            d2.add(DRAW.get(i));
            o2.add(OFF.get(i));
        }
        DRAW.clear();
        DRAW.addAll(d2);
        OFF.clear();
        OFF.addAll(o2);
        if (DRAW.isEmpty()) return;
        // 高度貼圖：這個範圍裡最細一級的磚塊都要有資料（畫的時候用的網格可能比較粗，切成方塊照樣讀細的高度）
        if ((frame & 3) == 0) {
            int hx0 = (int) Math.floor((camX - voxelFar) / 256.0), hx1 = (int) Math.floor((camX + voxelFar) / 256.0);
            int hz0 = (int) Math.floor((camZ - voxelFar) / 256.0), hz1 = (int) Math.floor((camZ + voxelFar) / 256.0);
            for (int hz = hz0; hz <= hz1; hz++) {
                for (int hx = hx0; hx <= hx1; hx++) {
                    double dx = Math.max(Math.max(hx * 256.0 - camX, camX - (hx + 1) * 256.0), 0.0), dz = Math.max(Math.max(hz * 256.0 - camZ, camZ - (hz + 1) * 256.0), 0.0);
                    if (dx * dx + dz * dz > voxelFar * voxelFar) continue;
                    Tile t = get(MIN_LEVEL, hx, hz);
                    if (t.ready && t.heights != null && SLOTS[slot(t)] != t && !NEED_HEIGHTS.contains(t)) NEED_HEIGHTS.add(t);
                }
            }
        }
        uploadHeights();
        on = true;
        // 外圈的磚塊都準備好了才把看得到的距離拉遠（沒準備好之前載入範圍的邊緣照舊淡出），一秒內慢慢拉開
        long now = System.nanoTime();
        float dt = lastNanos == 0L ? 0.0F : Math.min(0.1F, (now - lastNanos) / 1.0E9F);
        lastNanos = now;
        float target = missingNear == 0 ? (float) farDist : (float) rLoaded;
        if (visible < rLoaded) visible = (float) rLoaded;
        float step = (float) (farDist - rLoaded) * dt;
        visible = target > visible ? Math.min(target, visible + step) : Math.max(target, visible - step * 2.0F);
    }

    private static double rangeOf(int level) {
        return range2 * (1 << (level - MIN_LEVEL));
    }

    private static boolean inFrustum(double x0, double y0, double z0, double size, double y1) {
        return FRUSTUM.testAab((float) x0, (float) y0, (float) z0, (float) (x0 + size), (float) y1, (float) (z0 + size));
    }

    /** 這一塊還要不要管：超出看得到的距離、整塊在載入的圈裡、不在視錐體裡 = 不用。 */
    private static boolean irrelevant(double x0, double z0, double size, double y0, double y1) {
        double dx = Math.max(Math.max(x0, -(x0 + size)), 0.0), dz = Math.max(Math.max(z0, -(z0 + size)), 0.0);
        if (dx * dx + dz * dz > farDist * farDist) return true;
        double fx = Math.max(Math.abs(x0), Math.abs(x0 + size)), fz = Math.max(Math.abs(z0), Math.abs(z0 + size));
        if (fx * fx + fz * fz < rIn * rIn) return true;
        return !inFrustum(x0, y0, z0, size, y1);
    }

    private static void select(int level, int tx, int tz) {
        double size = 64L << level;
        double x0 = tx * size - camX, z0 = tz * size - camZ;
        double y0 = -66.0 - camY, y1 = 340.0 - camY;
        Tile known = TILES.get(key(level, tx, tz));
        if (known != null && known.ready && known.vbo != null) {
            y0 = known.minY - camY;
            y1 = known.maxY - camY;
        }
        if (irrelevant(x0, z0, size, y0, y1)) return;
        double dx = Math.max(Math.max(x0, -(x0 + size)), 0.0), dz = Math.max(Math.max(z0, -(z0 + size)), 0.0);
        double dy = Math.max(Math.max(y0, -y1), 0.0);
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (level > MIN_LEVEL && dist < rangeOf(level - 1)) {
            boolean all = true;
            double cs = size * 0.5;
            for (int q = 0; q < 4; q++) {
                int cx = tx * 2 + (q & 1), cz = tz * 2 + (q >> 1);
                double bx0 = cx * cs - camX, bz0 = cz * cs - camZ;
                if (irrelevant(bx0, bz0, cs, -66.0 - camY, 340.0 - camY)) continue;
                Tile c = get(level - 1, cx, cz);
                if (!c.ready) all = false;
            }
            if (all) {
                for (int q = 0; q < 4; q++) select(level - 1, tx * 2 + (q & 1), tz * 2 + (q >> 1));
                return;
            }
        }
        Tile t = get(level, tx, tz);
        if (!t.ready) {
            missing++;
            if (dist < rLoaded + 500.0) missingNear++;
            return;
        }
        if (t.vbo == null) return;
        DRAW.add(t);
        if (level == MIN_LEVEL && t.heights != null && SLOTS[slot(t)] != t) NEED_HEIGHTS.add(t);
        double range = rangeOf(level);
        boolean top = level >= TOP;
        // 整塊都在載入範圍之外：片段不必丟（不丟的管線深度寫入才不用等片段著色器）；外圈裡的水要丟（真正的水在那裡）
        double nx = Math.max(Math.max(x0, -(x0 + size)), 0.0), nz = Math.max(Math.max(z0, -(z0 + size)), 0.0);
        boolean solid = nx * nx + nz * nz > rLoaded * rLoaded;
        OFF.add(new float[] {(float) x0, (float) z0, top ? 0.0F : (float) (range * SLIDE_FROM), top ? 0.0F : (float) (1.0 / (range * (1.0 - SLIDE_FROM))), solid ? 1.0F : 0.0F});
        ORDER.add(new double[] {dist});
    }

    private static long key(int level, int tx, int tz) {
        return ((long) level << 60) ^ ((tx & 0x3FFFFFFFL) << 30) ^ (tz & 0x3FFFFFFFL);
    }

    private static Tile get(int level, int tx, int tz) {
        long k = key(level, tx, tz);
        Tile t = TILES.get(k);
        if (t == null) {
            t = new Tile(level, tx, tz);
            TILES.put(k, t);
        }
        t.lastUse = frame;
        long now = System.nanoTime();
        if (!t.building && (!t.ready || now - t.checkedAt > 700_000_000L)) {
            t.checkedAt = now;
                long hash = FarMesher.coverage(level, tx, tz);
            if (hash != 0L) hash = hash * 31L + FarMap.hash(level, tx, tz);
            // 已經有網格的：探索中的地圖一直在變，最多 3 秒重建一次
            if (hash != 0L && hash != t.builtHash && (!t.ready || now - t.builtAt > 3_000_000_000L)) request(t, hash);
        }
        return t;
    }

    private static void request(Tile t, long hash) {
        if (IN_FLIGHT.get() >= MAX_IN_FLIGHT) return;
        t.building = true;
        t.wantedHash = hash;
        IN_FLIGHT.incrementAndGet();
        int ep = epoch;
        FarMap.Cover map = FarMap.collect(t.level, t.tx, t.tz);
        POOL.execute(() -> {
            FarMesher.Mesh m = null;
            boolean failed = false;
            try {
                m = FarMesher.build(t.level, t.tx, t.tz, map);
            } catch (Throwable e) {
                failed = true;
                dev.s1mp1e.client.ErrorOnce.report("far mesher", e);
            }
            t.pending = m;
            t.failed = failed;
            t.epoch = ep;
            DONE.add(t);
        });
    }

    private static void drain() {
        int n = 0;
        Tile t;
        while (n < UPLOADS_A_FRAME && (t = DONE.poll()) != null) {
            IN_FLIGHT.decrementAndGet();
            t.building = false;
            FarMesher.Mesh m = t.pending;
            t.pending = null;
            if (t.epoch != epoch || TILES.get(key(t.level, t.tx, t.tz)) != t) {
                if (m != null) m.free();
                continue;
            }
            if (m == null) continue;                    // 資料沒齊：下次再試
            GpuBuffer old = t.vbo;
            t.vbo = RenderSystem.getDevice().createBuffer(() -> "s1mp1e far tile", GpuBuffer.USAGE_VERTEX, m.data);
            t.minY = m.minY;
            t.maxY = m.maxY;
            t.ready = true;
            t.builtHash = t.wantedHash;
            t.builtAt = System.nanoTime();
            freeHeights(t);                    // 舊的高度（重建）：位置讓出來，下面換成新的、畫到時再上傳
            t.heights = m.heights;
            org.lwjgl.system.MemoryUtil.memFree(m.data);
            if (old != null) {
                RETIRED.add(old);
                RETIRED_AT.add(frame);
            }
            n++;
        }
    }

    private static void retire() {
        while (!RETIRED.isEmpty() && frame - RETIRED_AT.peek() >= 4) {
            RETIRED_AT.poll();
            RETIRED.poll().close();
        }
    }

    private static void evict() {
        if (TILES.size() <= MAX_TILES) return;
        ArrayList<Tile> idle = new ArrayList<>();
        for (Tile t : TILES.values()) if (!t.building && frame - t.lastUse > 400) idle.add(t);
        idle.sort((a, b) -> Long.compare(a.lastUse, b.lastUse));
        int drop = TILES.size() - MAX_TILES + MAX_TILES / 4;
        for (Tile t : idle) {
            if (drop-- <= 0) break;
            if (t.vbo != null) {
                RETIRED.add(t.vbo);
                RETIRED_AT.add(frame);
            }
            freeHeights(t);
            TILES.remove(key(t.level, t.tx, t.tz));
        }
    }

    private static void release() {
        epoch++;
        for (Tile t : TILES.values()) {
            if (t.vbo != null) {
                RETIRED.add(t.vbo);
                RETIRED_AT.add(frame);
                t.vbo = null;
            }
            freeHeights(t);
        }
        heightsStale = true;
        TILES.clear();
        visible = 0.0F;
        lastNanos = 0L;
    }

    // ------------------------------------------------------------------------------------------------ 畫

    private static final ByteBuffer PUSH = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder());

    /** 主 pass 裡、天空之前。 */
    static void draw(RenderPass pass) {
        if (!on || DRAW.isEmpty() || Real.abOn("nofar")) return;
        GpuFormat format = RealPipelines.sceneFormat();
        RenderPipeline pipe = RealPipelines.far(format, false);
        GpuDevice dev = RenderSystem.getDevice();
        if (indices == null) {
            ByteBuffer b = FarMesher.indices();
            indices = dev.createBuffer(() -> "s1mp1e far indices", GpuBuffer.USAGE_INDEX, b);
            org.lwjgl.system.MemoryUtil.memFree(b);
        }
        RenderPipeline solidPipe = RealPipelines.far(format, true);
        boolean solidNow = false;
        com.seagull.liquidglass.client.render.Rp.bind(pass, pipe);
        Real.bindCommon(pass);
        pass.setIndexBuffer(indices, IndexType.INT);
        ByteBuffer push = PUSH;
        for (int i = 0; i < DRAW.size(); i++) {
            boolean solid = OFF.get(i)[4] > 0.5F;
            if (solid != solidNow) {
                com.seagull.liquidglass.client.render.Rp.bind(pass, solid ? solidPipe : pipe);
                Real.bindCommon(pass);
                pass.setIndexBuffer(indices, IndexType.INT);
                solidNow = solid;
            }
            Tile t = DRAW.get(i);
            if (t.vbo == null) continue;
            float[] o = OFF.get(i);
            push.clear();
            push.putFloat(o[0]).putFloat((float) -camY).putFloat(o[1]).putFloat(t.level <= MIN_LEVEL + 1 ? 1.0F : 0.0F);
            push.putFloat(o[2]).putFloat(o[3]).putFloat(0.0F).putFloat(0.0F);
            push.flip();
            pass.pushConstants(push);
            pass.setVertexBuffer(0, t.vbo.slice());
            pass.drawIndexed(FarMesher.INDICES, 1, 0, 0, 0);
        }
    }

    /** 附近的遠景都備妥（測試等這個）。 */
    public static boolean quiet() {
        return on && missing == 0 && SeedStore.pending() == 0 && IN_FLIGHT.get() == 0;
    }

    /** 診斷：某個世界座標上每一級磚塊的狀態。 */
    public static String debugAt(double wx, double wz) {
        StringBuilder b = new StringBuilder();
        for (int l = MIN_LEVEL; l <= TOP; l++) {
            double size = 64.0 * (1 << l);
            Tile t = TILES.get(key(l, (int) Math.floor(wx / size), (int) Math.floor(wz / size)));
            b.append('L').append(l).append('=').append(t == null ? "none" : (t.ready ? "r" : "-") + " y" + t.minY + ".." + t.maxY + (t.building ? "b" : "")).append(' ');
        }
        return b.toString();
    }

    /** 診斷（DevShot、記錄）：這一幀畫幾塊、缺幾塊、快取、種子資料。 */
    public static String stats() {
        int[] lv = new int[8];
        for (Tile t : DRAW) lv[t.level]++;
        StringBuilder b = new StringBuilder("far ").append(on ? "on" : "off").append(" tiles ");
        for (int i = MIN_LEVEL; i <= TOP; i++) b.append(i).append(':').append(lv[i]).append(' ');
        return b.append("missing ").append(missing).append('/').append(missingNear).append(" cached ").append(TILES.size()).append(" regions ")
                .append(SeedStore.size()).append(" pending ").append(SeedStore.pending()).append(" done ").append(SeedStore.doneCount).append(" ms ")
                .append(SeedStore.doneMs).append(" visible ").append((int) visible).append(" map ").append(FarMesher.mapCells).append('/').append(FarMesher.mapBuilt).toString();
    }
}
