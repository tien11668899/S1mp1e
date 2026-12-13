package dev.s1mp1e.client.minimap;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 3D 地圖的磚塊（{@link LandMesher} 的網格）：快取、背景建、每幀限量上傳、過期重建。HUD 的小地圖和全螢幕地圖共用一份。
 *
 * <p>磚塊 (level, tx, tz) 涵蓋 64 x 64 格、每格 2^level 方塊。它讀的區域（外加一圈格子）有任何改動（探索多了、讀檔完成）就過期，
 * 最多 {@link #REBUILD_NS} 重建一次；建好之前先用舊的。渲染執行緒專用（背景執行緒只做網格）。
 */
final class LandTiles {
    private LandTiles() {}

    static final int MAX_TILES = 420;
    private static final long REBUILD_NS = 320_000_000L;
    private static final int MAX_IN_FLIGHT = 8;
    private static final int UPLOADS_A_FRAME = 5;
    private static final int UPLOAD_BYTES_A_FRAME = 3_000_000;

    static final class Tile {
        final int level, tx, tz;
        GpuBuffer vbo;
        int quads;
        int minY, maxY;
        /** 建好過（網格可能是空的＝整塊沒探索過）。 */
        boolean ready;
        boolean building;
        long builtHash;
        long builtAt;
        long checkAt;
        long lastUse;
        /** 第一次出現的時間（淡入用，納秒）。 */
        long bornAt;
        volatile String dbg = "";
        volatile int requests;
        // ---- 背景執行緒交回來的 ----
        LandMesher.Mesh pending;
        long pendingHash;
        int epoch;

        Tile(int level, int tx, int tz) {
            this.level = level;
            this.tx = tx;
            this.tz = tz;
        }
    }

    private static final Long2ObjectOpenHashMap<Tile> TILES = new Long2ObjectOpenHashMap<>();
    private static final ConcurrentLinkedQueue<Tile> DONE = new ConcurrentLinkedQueue<>();
    private static final ArrayDeque<GpuBuffer> RETIRED = new ArrayDeque<>();
    private static final ArrayDeque<Long> RETIRED_FRAME = new ArrayDeque<>();
    private static final AtomicInteger IN_FLIGHT = new AtomicInteger();
    private static int epoch;
    private static long frame;
    private static int uploaded;

    private static final ExecutorService POOL = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "S1mp1e map mesher");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY + 1);
        return t;
    });

    static long key(int level, int tx, int tz) {
        return ((long) level << 60) ^ ((tx & 0x3FFFFFFFL) << 30) ^ (tz & 0x3FFFFFFFL);
    }

    static String hashOf(int level, int tx, int tz) {
        Tile t = peek(level, tx, tz);
        return t == null ? "none" : Long.toHexString(coverage(t, null));
    }

    static String builtOf(int level, int tx, int tz) {
        Tile t = peek(level, tx, tz);
        return t == null ? "none" : (t.ready ? Long.toHexString(t.builtHash) : "-") + " req " + t.requests + " [" + t.dbg + "]" + " quads " + t.quads + " building " + t.building + " ageMs " + (System.nanoTime() - t.builtAt) / 1_000_000L;
    }

    /** 已經有的磚塊（不建立、不標記使用）；診斷用。 */
    static Tile peek(int level, int tx, int tz) {
        return TILES.get(key(level, tx, tz));
    }

    /** 這一幀的磚塊計數歸零（每幀開始、畫之前叫一次）。 */
    static void beginFrame() {
        frame++;
        uploaded = 0;
        drain();
        retire();
        evict();
    }

    /** 這一塊：還沒有就開始建（在排隊名額內），有但過期就背景重建。回傳一定有物件，畫之前看 {@link Tile#ready}。 */
    static Tile get(int level, int tx, int tz) {
        long k = key(level, tx, tz);
        Tile t = TILES.get(k);
        long now = System.nanoTime();
        if (t == null) {
            t = new Tile(level, tx, tz);
            t.bornAt = now;
            TILES.put(k, t);
        }
        t.lastUse = frame;
        if (!t.building) {
            // 縮遠的磚塊看整個區域的版本（一直在變），1.2 秒查一次就好；最細的看自己涵蓋的區塊
            long interval = t.level == 0 ? REBUILD_NS : 1_200_000_000L;
            if (!t.ready || now - t.checkAt > interval) {
                t.checkAt = now;
                long hash = coverage(t, null);
                if (!t.ready || (hash != t.builtHash && now - t.builtAt > interval)) request(t);
            }
        }
        return t;
    }

    // ------------------------------------------------------------------------------------------------ 建

    private static void request(Tile t) {
        if (t.building || IN_FLIGHT.get() >= MAX_IN_FLIGHT) return;
        Cover c = new Cover(t);
        long covered = coverage(t, c);
        final long hash = t.level == 0 ? chunkHash(t) : covered;
        t.building = true;
        t.requests++;
        int myEpoch = epoch;
        IN_FLIGHT.incrementAndGet();
        final MapStore.Region[] regs = c.regs;
        final int bx = c.rBaseX, bz = c.rBaseZ, rw = c.rw;
        final boolean coarse = t.level >= COARSE_LEVEL;
        POOL.execute(() -> {
            LandMesher.Mesh mesh = null;
            try {
                LandLod[] lods = new LandLod[regs.length];
                for (int j = 0; j < rw; j++) {
                    for (int i = 0; i < rw; i++) {
                        MapStore.Region r = regs[j * rw + i];
                        lods[j * rw + i] = coarse ? CoarseStore.get(bx + i, bz + j, r) : LandLod.get(bx + i, bz + j, r);
                    }
                }
                mesh = LandMesher.build(t.level, t.tx, t.tz, regs, lods, bx, bz, rw);
                t.dbg = "known " + LandMesher.LAST.get()[0] + " regs " + java.util.Arrays.stream(regs).filter(r2 -> r2 != null).count() + "/" + regs.length
                        + (t.level == 0 ? " r0 " + (regs[0] == null ? "null" : "v" + regs[0].version + " id" + System.identityHashCode(regs[0])) : "");
            } catch (Throwable e) {
                dev.s1mp1e.client.ErrorOnce.report("map mesher", e);
            }
            t.pending = mesh;
            t.pendingHash = hash;
            t.epoch = myEpoch;
            DONE.add(t);
        });
    }

    /** 磚塊涵蓋的區域：矩形（左上角區域座標、每邊幾個）與物件。 */
    private static final class Cover {
        int rBaseX, rBaseZ, rw;
        MapStore.Region[] regs;

        Cover(Tile t) {
            int s = 1 << t.level;
            int bx0 = Math.floorDiv((t.tx * 64 - 2) * s, 512), bx1 = Math.floorDiv((t.tx * 64 + 66) * s, 512);
            int bz0 = Math.floorDiv((t.tz * 64 - 2) * s, 512), bz1 = Math.floorDiv((t.tz * 64 + 66) * s, 512);
            rBaseX = bx0;
            rBaseZ = bz0;
            rw = Math.max(bx1 - bx0, bz1 - bz0) + 1;
            regs = new MapStore.Region[rw * rw];
        }
    }

    /** 磚塊涵蓋的區域的版本合起來（沒讀進記憶體的用固定值）；c 給的話順便取得區域物件（會開始讀檔）。 */
    /** 這一級起用 {@link CoarseStore} 的粗略資料（不把整個區域讀進記憶體）。 */
    private static final int COARSE_LEVEL = 4;

    private static long coverage(Tile t, Cover c) {
        int s = 1 << t.level;
        boolean coarse = t.level >= COARSE_LEVEL;
        if (t.level == 0 && c == null) return chunkHash(t);   // 最細的磚塊只看涵蓋的區塊（不會因為同一區別處在探索就整塊重建）
        int bx0 = Math.floorDiv((t.tx * 64 - 2) * s, 512), bx1 = Math.floorDiv((t.tx * 64 + 66) * s, 512);
        int bz0 = Math.floorDiv((t.tz * 64 - 2) * s, 512), bz1 = Math.floorDiv((t.tz * 64 + 66) * s, 512);
        long h = 1469598103934665603L;
        for (int rz = bz0; rz <= bz1; rz++) {
            for (int rx = bx0; rx <= bx1; rx++) {
                // 粗的磚塊不讀整個區域（不觸發讀檔），只看記憶體裡有的
                MapStore.Region r = c != null && !coarse && MapStore.mayExist(rx, rz) ? MapStore.region(rx, rz) : MapStore.loaded(rx, rz);
                if (r != null) MapStore.touch(r);   // 磚塊在用：別丟出記憶體
                if (c != null) c.regs[(rz - c.rBaseZ) * c.rw + (rx - c.rBaseX)] = r;
                // 不在記憶體裡：有檔案（還在讀、或等著讀）和完全沒有要分得開，等檔案清單或讀檔完成才會重建
                LandLod have = r == null ? null : r.lod;
                // 縮小版還沒更新的就不算改了（縮小版最多每 2 秒重算一次，磚塊跟著它）
                long v = r != null ? (have != null ? have.version * 2L + 7L : r.version + 1L) : coarse ? (CoarseStore.present(rx, rz) ? 0x51L : 0x9E37L)
                        : MapStore.mayExist(rx, rz) ? 0x77L : 0x9E37L;
                h = (h ^ v) * 1099511628211L;
            }
        }
        return h;
    }

    /** 第 0 級：涵蓋的區塊（含外圈 2 格）各自的改動次數。 */
    private static long chunkHash(Tile t) {
        int cx0 = Math.floorDiv(t.tx * 64 - 2, 16), cx1 = Math.floorDiv(t.tx * 64 + 66, 16);
        int cz0 = Math.floorDiv(t.tz * 64 - 2, 16), cz1 = Math.floorDiv(t.tz * 64 + 66, 16);
        long h = 1469598103934665603L;
        for (int cz = cz0; cz <= cz1; cz++) {
            for (int cx = cx0; cx <= cx1; cx++) {
                MapStore.Region r = MapStore.loaded(Math.floorDiv(cx, MapStore.REGION_CHUNKS), Math.floorDiv(cz, MapStore.REGION_CHUNKS));
                int ci = Math.floorMod(cz, MapStore.REGION_CHUNKS) * MapStore.REGION_CHUNKS + Math.floorMod(cx, MapStore.REGION_CHUNKS);
                int rx = Math.floorDiv(cx, MapStore.REGION_CHUNKS), rz = Math.floorDiv(cz, MapStore.REGION_CHUNKS);
                long v = r == null ? (MapStore.mayExist(rx, rz) ? 0x77L : 0x9E37L) : r.chunkVersion[ci] * 2L + (r.terrain[ci] == null ? 1L : 2L);
                h = (h ^ v) * 1099511628211L;
            }
        }
        return h;
    }

    // ------------------------------------------------------------------------------------------------ 上傳、淘汰

    /** 背景建好的收回來（每幀限量上傳）。 */
    private static void drain() {
        Tile t;
        int bytes = 0;
        while (uploaded < UPLOADS_A_FRAME && (t = DONE.peek()) != null) {
            int size = t.pending == null ? 0 : t.pending.quads * 4 * LandMesher.VERTEX_BYTES;
            if (uploaded > 0 && bytes + size > UPLOAD_BYTES_A_FRAME) break;
            DONE.poll();
            t.building = false;
            IN_FLIGHT.decrementAndGet();
            if (t.epoch != epoch || TILES.get(key(t.level, t.tx, t.tz)) != t) {
                if (t.pending != null) { t.pending.free(); t.pending = null; }
                continue;
            }
            LandMesher.Mesh m = t.pending;
            t.pending = null;
            retire(t.vbo);
            t.vbo = null;
            t.quads = 0;
            t.ready = true;
            t.builtHash = t.pendingHash;
            t.builtAt = System.nanoTime();
            if (m != null && m.quads > 0) {
                t.vbo = RenderSystem.getDevice().createBuffer(() -> "s1mp1e map tile", GpuBuffer.USAGE_VERTEX, m.data);
                t.quads = m.quads;
                t.minY = m.minY;
                t.maxY = m.maxY;
                uploaded++;
                bytes += size;
                m.free();
            }
        }
    }

    private static void retire(GpuBuffer b) {
        if (b == null) return;
        RETIRED.add(b);
        RETIRED_FRAME.add(frame);
    }

    /** 兩幀前換下來的緩衝（GPU 可能還在讀那一幀）現在關掉。 */
    private static void retire() {
        while (!RETIRED.isEmpty() && frame - RETIRED_FRAME.peek() >= 3) {
            RETIRED_FRAME.poll();
            RETIRED.poll().close();
        }
    }

    private static void evict() {
        if (TILES.size() <= MAX_TILES) return;
        // 最久沒用到、沒在建的：一次清掉多餘的四分之一以上
        java.util.ArrayList<Tile> idle = new java.util.ArrayList<>();
        for (Tile t : TILES.values()) if (!t.building && frame - t.lastUse > 300) idle.add(t);
        idle.sort((a, b) -> Long.compare(a.lastUse, b.lastUse));
        int drop = TILES.size() - MAX_TILES + MAX_TILES / 4;
        for (Tile t : idle) {
            if (drop-- <= 0) break;
            retire(t.vbo);
            TILES.remove(key(t.level, t.tx, t.tz));
        }
    }

    /** 換維度／世界：全部丟掉（正在背景建的結果作廢）。 */
    static void release() {
        epoch++;
        for (Tile t : TILES.values()) {
            if (t.vbo != null) retire(t.vbo);
            t.vbo = null;
        }
        TILES.clear();
    }

    static int size() {
        return TILES.size();
    }

    static int inFlight() {
        return IN_FLIGHT.get();
    }
}
