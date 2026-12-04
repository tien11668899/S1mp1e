package dev.s1mp1e.client.minimap;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import net.minecraft.client.Minecraft;

/**
 * 探索過的地圖存到硬碟（全螢幕地圖「記住探索過的地方」，Xaero 世界地圖的核心行為，自己做的）。
 *
 * <p>小地圖每算好一個區塊（{@link MinimapData}），同一份資料（2D 顏色 + 3D 地形，每格 4 + 8 bytes）也放一份到這裡。
 * 以 32 x 32 區塊（512 x 512 格）為一個區域，只存探索過的區塊；區域檔放在
 * {@code <遊戲資料夾>/s1mp1e/maps/<世界>/<維度>/r.<rx>.<rz>.bin}，整個內容用 Deflate 壓縮。
 *
 * <ul>
 *   <li>讀寫都在一條背景執行緒：存檔前在渲染執行緒複製一份（快照），讀檔完成後回到渲染執行緒才放進來。</li>
 *   <li>改過的區域每 {@link #SAVE_INTERVAL_NS} 存一次；換世界／維度、離開世界時全部存。</li>
 *   <li>記憶體：最多 {@link #MAX_REGIONS} 個區域在記憶體裡，最久沒用的（已存好的）先丟。</li>
 * </ul>
 * 只在渲染執行緒呼叫（背景執行緒只碰快照和新建的區域物件）。
 */
public final class MapStore {
    private MapStore() {}

    static final int REGION_CHUNKS = 32;
    private static final int MAGIC = 0x53314D50;   // "S1MP"
    private static final int VERSION = 1;
    private static final int MAX_REGIONS = 320;
    /** 載入的區塊總數上限（每個區塊約 3 KB；一個探索滿的區域 1024 個）：超過才丟最久沒用的區域。 */
    private static final int MAX_CHUNKS = 120_000;
    /** 剛用過（這段時間內）的區域不丟：全螢幕地圖的磚塊一直在用。 */
    private static final long KEEP_NS = 3_000_000_000L;
    private static final long SAVE_INTERVAL_NS = 15_000_000_000L;

    /** 一個區域：探索過的區塊才有陣列（每格 2D 顏色 ABGR、3D 地形 = RGBA16 的四個通道打包成一個 long）。 */
    static final class Region {
        final int rx, rz;
        final int[][] colour = new int[REGION_CHUNKS * REGION_CHUNKS][];
        final long[][] terrain = new long[REGION_CHUNKS * REGION_CHUNKS][];
        boolean dirty;
        long lastUse;
        /** 有資料的區塊數（驅逐時看總數，不用每次掃全部陣列）。 */
        int chunks;
        /** 每次改動 +1（全螢幕地圖看它決定要不要重填）。volatile：3D 地圖的背景執行緒會讀。 */
        volatile int version;
        /** 每個區塊的改動次數（3D 地圖的近磚塊只在涵蓋的區塊變了時重建；區域的 {@link #version} 是全部加起來）。 */
        final int[] chunkVersion = new int[REGION_CHUNKS * REGION_CHUNKS];
        /** 這個區域的縮小版（3D 地圖的遠景，{@link LandLod}；版本跟 {@link #version} 對不上就重算）。 */
        volatile LandLod lod;
        /** 同上，給遠景地形用的（{@link LandLod#far}：真正的方塊顏色、建築標記）。 */
        volatile LandLod farLod;

        Region(int rx, int rz) { this.rx = rx; this.rz = rz; }
    }

    private static String key;      // 世界 + 維度
    private static volatile Path folder;
    private static final Long2ObjectOpenHashMap<Region> REGIONS = new Long2ObjectOpenHashMap<>();
    private static final Long2ObjectOpenHashMap<CompletableFuture<Region>> LOADING = new Long2ObjectOpenHashMap<>();
    /** 區域還在讀檔時算好的區塊：讀完蓋上去。 */
    private static final Long2ObjectOpenHashMap<List<Object[]>> PENDING = new Long2ObjectOpenHashMap<>();
    private static long lastSave;
    /** 每次有區域改動或讀進來 +1。 */
    static int version;

    /** 這個世界／維度的資料夾裡有檔案的區域（{@link #rkey}）：沒有檔案的不必載入（3D 地圖的磚塊會問很多沒探索過的地方）。 */
    private static final java.util.Set<Long> EXISTS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "S1mp1e map store");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    static long rkey(int rx, int rz) { return ((long) rx << 32) | (rz & 0xFFFFFFFFL); }

    // ------------------------------------------------------------------------------------------------ 世界

    /** 每幀（小地圖或全螢幕地圖畫之前）：世界或維度變了就把舊的存好、清掉。 */
    static void ensureContext(Minecraft mc) {
        String world = mc.level == null ? null : dev.s1mp1e.client.waypoint.Waypoints.worldKeyOf(mc);
        String dim = mc.level == null ? null : mc.level.dimension().identifier().toString();
        String k = world == null ? null : world + "|" + dim;
        if (k == null ? key == null : k.equals(key)) {
            if (k != null && System.nanoTime() - lastSave > SAVE_INTERVAL_NS) { saveDirty(); lastSave = System.nanoTime(); }
            return;
        }
        flushAll();
        REGIONS.clear();
        LOADING.clear();
        PENDING.clear();
        MapView.release();   // 全螢幕地圖開著時換了維度：舊維度的畫面資料丟掉，下一幀照新維度重填
        LandTiles.release();
        CoarseStore.clear();
        LandLod.clearCache();
        key = k;
        folder = null;
        version++;
        if (k != null) {
            String safeWorld = world.replaceAll("[^\\p{L}\\p{N}._-]", "_");
            String safeDim = dim.replaceAll("[^\\p{L}\\p{N}._-]", "_");
            folder = mc.gameDirectory.toPath().resolve("s1mp1e").resolve("maps").resolve(safeWorld).resolve(safeDim);
            EXISTS.clear();
            Path dirNow = folder;
            IO.execute(() -> {
                try (java.nio.file.DirectoryStream<Path> ds = Files.newDirectoryStream(dirNow, "r.*.bin")) {
                    for (Path f : ds) {
                        String[] a = f.getFileName().toString().split("\\.");
                        try {
                            EXISTS.add(rkey(Integer.parseInt(a[1]), Integer.parseInt(a[2])));
                        } catch (NumberFormatException ignored) { }
                    }
                } catch (IOException ignored) { }   // 還沒有資料夾：沒有任何檔案
            });
            lastSave = System.nanoTime();
        }
    }

    /** 全部存好（換世界、離開世界、關遊戲時）。 */
    static void flushAll() {
        saveDirty();
    }

    private static boolean hooked;

    /**
     * 每個遊戲刻（小地圖開不開都跑）：離開世界時存好、換世界時切換；第一次叫到時登記關遊戲時的存檔
     * （背景執行緒是 daemon，不等它就會丟掉最後十幾秒的探索）。
     */
    public static void tick(Minecraft mc) {
        ensureContext(mc);
        if (!hooked) {
            hooked = true;
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    saveDirty();
                    IO.shutdown();
                    IO.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
                } catch (Throwable ignored) {}
            }, "S1mp1e map store flush"));
        }
    }

    // ------------------------------------------------------------------------------------------------ 寫

    /** 小地圖算好一個區塊：16 x 16 的 2D 顏色（ABGR int）與 3D 地形（每格 8 bytes）緩衝區，各從位置 0 開始。 */
    static void putChunk(int cx, int cz, ByteBuffer colour, ByteBuffer terrain) {
        if (folder == null) return;
        int[] c = new int[256];
        long[] t = new long[256];
        for (int i = 0; i < 256; i++) {
            c[i] = colour.getInt(i * 4);
            t[i] = terrain.getLong(i * 8);
        }
        store(cx, cz, c, t);
    }

    /** 小地圖重算了一格（方塊變動）。 */
    static void putColumn(int wx, int wz, int colour, long terrain) {
        if (folder == null) return;
        int cx = wx >> 4, cz = wz >> 4;
        Region r = REGIONS.get(rkey(Math.floorDiv(cx, REGION_CHUNKS), Math.floorDiv(cz, REGION_CHUNKS)));
        if (r == null) return;   // 還沒在記憶體：等整個區塊下次算好時一起存
        int ci = Math.floorMod(cz, REGION_CHUNKS) * REGION_CHUNKS + Math.floorMod(cx, REGION_CHUNKS);
        if (r.colour[ci] == null) return;
        int i = (wz & 15) * 16 + (wx & 15);
        r.colour[ci][i] = colour;
        r.terrain[ci][i] = terrain;
        r.dirty = true;
        r.chunkVersion[ci]++;
        r.version++;
        version++;
        MapView.markChunk(cx, cz);
    }

    private static void store(int cx, int cz, int[] c, long[] t) {
        int rx = Math.floorDiv(cx, REGION_CHUNKS), rz = Math.floorDiv(cz, REGION_CHUNKS);
        long rk = rkey(rx, rz);
        Region r = region(rx, rz);
        if (r == null) {   // 讀檔中：先放著，讀完再蓋上去
            PENDING.computeIfAbsent(rk, k -> new ArrayList<>()).add(new Object[] { cx, cz, c, t });
            return;
        }
        int ci = Math.floorMod(cz, REGION_CHUNKS) * REGION_CHUNKS + Math.floorMod(cx, REGION_CHUNKS);
        if (r.colour[ci] == null) r.chunks++;
        r.colour[ci] = c;
        r.terrain[ci] = t;
        r.dirty = true;
        r.chunkVersion[ci]++;
        r.version++;
        version++;
        MapView.markChunk(cx, cz);
    }

    // ------------------------------------------------------------------------------------------------ 讀

    /**
     * 一個區域（在記憶體裡就直接給；沒有就開始在背景讀檔、這次回 null；檔案不存在就給一個空的）。
     */
    static Region region(int rx, int rz) {
        if (folder == null) return null;
        long rk = rkey(rx, rz);
        Region r = REGIONS.get(rk);
        if (r != null) { r.lastUse = System.nanoTime(); return r; }
        CompletableFuture<Region> f = LOADING.get(rk);
        if (f == null) {
            Path file = folder.resolve("r." + rx + "." + rz + ".bin");
            f = CompletableFuture.supplyAsync(() -> read(file, rx, rz), IO);
            LOADING.put(rk, f);
            return null;
        }
        if (!f.isDone()) return null;
        LOADING.remove(rk);
        return install(rx, rz, f.getNow(null));
    }

    /** 讀檔完成的區域放進來（每幀一次，全螢幕地圖開著時）：讀檔中算好的區塊蓋上去，全螢幕地圖那一區重填。 */
    static void pollLoads() {
        if (LOADING.isEmpty()) return;
        long[] done = null;
        int n = 0;
        for (Long2ObjectOpenHashMap.Entry<CompletableFuture<Region>> e : LOADING.long2ObjectEntrySet()) {
            if (!e.getValue().isDone()) continue;
            if (done == null) done = new long[LOADING.size()];
            done[n++] = e.getLongKey();
        }
        for (int i = 0; i < n; i++) {
            long rk = done[i];
            CompletableFuture<Region> f = LOADING.remove(rk);
            install((int) (rk >> 32), (int) rk, f.getNow(null));
        }
    }

    private static Region install(int rx, int rz, Region r) {
        long rk = rkey(rx, rz);
        if (r == null) r = new Region(rx, rz);
        List<Object[]> pend = PENDING.remove(rk);
        if (pend != null) {
            for (Object[] o : pend) {
                int ci = Math.floorMod((int) o[1], REGION_CHUNKS) * REGION_CHUNKS + Math.floorMod((int) o[0], REGION_CHUNKS);
                if (r.colour[ci] == null) r.chunks++;
                r.colour[ci] = (int[]) o[2];
                r.terrain[ci] = (long[]) o[3];
                r.chunkVersion[ci]++;
            }
            r.dirty = true;
        }
        r.lastUse = System.nanoTime();
        REGIONS.put(rk, r);
        version++;
        MapView.markRegion(rx, rz);
        evict();
        return r;
    }

    /** 這個區域可能有資料嗎（在記憶體、在讀、或有檔案）。不可能的就不必載入。 */
    static boolean mayExist(int rx, int rz) {
        long k = rkey(rx, rz);
        return REGIONS.containsKey(k) || LOADING.containsKey(k) || EXISTS.contains(k);
    }

    /** 記住剛用過（避免被丟出記憶體）。 */
    static void touch(Region r) {
        r.lastUse = System.nanoTime();
    }

    /** 已經在記憶體裡的區域（不觸發讀檔）。 */
    static Region loaded(int rx, int rz) {
        return REGIONS.get(rkey(rx, rz));
    }

    private static void evict() {
        int chunks = 0;
        for (Region r : REGIONS.values()) chunks += r.chunks;
        if (REGIONS.size() <= MAX_REGIONS && chunks <= MAX_CHUNKS) return;
        // 最久沒用的先丟（還沒存的先存一次再說）；剛用過的不丟
        List<Region> all = new ArrayList<>(REGIONS.values());
        all.sort((a, b) -> Long.compare(a.lastUse, b.lastUse));
        long now = System.nanoTime();
        for (Region r : all) {
            if (REGIONS.size() <= MAX_REGIONS && chunks <= MAX_CHUNKS) break;
            if (now - r.lastUse < KEEP_NS) continue;
            chunks -= r.chunks;
            if (r.dirty) save(r);
            REGIONS.remove(rkey(r.rx, r.rz));
        }
    }

    // ------------------------------------------------------------------------------------------------ 檔案

    private static void saveDirty() {
        if (folder == null) return;
        for (Region r : REGIONS.values()) if (r.dirty) save(r);
    }

    /** 在渲染執行緒做快照，背景執行緒壓縮寫檔（先寫暫存檔再換名）。 */
    private static void save(Region r) {
        r.dirty = false;
        EXISTS.add(rkey(r.rx, r.rz));
        Path dir = folder;
        int n = REGION_CHUNKS * REGION_CHUNKS;
        int[][] c = new int[n][];
        long[][] t = new long[n][];
        for (int i = 0; i < n; i++) {
            if (r.colour[i] != null) {
                c[i] = r.colour[i].clone();
                t[i] = r.terrain[i].clone();
            }
        }
        int rx = r.rx, rz = r.rz;
        IO.execute(() -> write(dir, rx, rz, c, t));
    }

    private static void write(Path dir, int rx, int rz, int[][] c, long[][] t) {
        try {
            Files.createDirectories(dir);
            Path file = dir.resolve("r." + rx + "." + rz + ".bin");
            Path tmp = dir.resolve("r." + rx + "." + rz + ".tmp");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(64 * 1024);
            Deflater def = new Deflater(3);
            try (DataOutputStream out = new DataOutputStream(new DeflaterOutputStream(bytes, def, 64 * 1024))) {
                out.writeInt(MAGIC);
                out.writeInt(VERSION);
                byte[] present = new byte[c.length / 8];
                for (int i = 0; i < c.length; i++) if (c[i] != null) present[i >> 3] |= (byte) (1 << (i & 7));
                out.write(present);
                for (int i = 0; i < c.length; i++) {
                    if (c[i] == null) continue;
                    for (int v : c[i]) out.writeInt(v);
                    for (long v : t[i]) out.writeLong(v);
                }
            } finally {
                def.end();
            }
            try (OutputStream os = Files.newOutputStream(tmp)) {
                bytes.writeTo(os);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            System.out.println("[S1mp1e] map store: could not save r." + rx + "." + rz + ": " + e);
        }
    }

    /** 直接從檔案讀一個區域（背景執行緒；不放進記憶體的上限裡，給遠景的粗略資料用）。沒有檔案就回 null。 */
    static Region readDisk(int rx, int rz) {
        Path f = folder;
        if (f == null) return null;
        Path file = f.resolve("r." + rx + "." + rz + ".bin");
        return Files.isRegularFile(file) ? read(file, rx, rz) : null;
    }

    private static Region read(Path file, int rx, int rz) {
        if (!Files.isRegularFile(file)) return new Region(rx, rz);
        Region r = new Region(rx, rz);
        try (InputStream is = Files.newInputStream(file);
             DataInputStream in = new DataInputStream(new InflaterInputStream(is, new java.util.zip.Inflater(), 64 * 1024))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) return r;
            byte[] present = new byte[r.colour.length / 8];
            in.readFully(present);
            for (int i = 0; i < r.colour.length; i++) {
                if ((present[i >> 3] & (1 << (i & 7))) == 0) continue;
                int[] c = new int[256];
                long[] t = new long[256];
                for (int j = 0; j < 256; j++) c[j] = in.readInt();
                for (int j = 0; j < 256; j++) t[j] = in.readLong();
                r.colour[i] = c;
                r.terrain[i] = t;
                r.chunks++;
            }
        } catch (IOException | RuntimeException e) {
            System.out.println("[S1mp1e] map store: could not read " + file.getFileName() + ": " + e);
        }
        return r;
    }
}
