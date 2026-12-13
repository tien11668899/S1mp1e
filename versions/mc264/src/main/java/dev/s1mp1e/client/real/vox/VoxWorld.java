package dev.s1mp1e.client.real.vox;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * S1mp1e 體素遠景的世界資料（一個世界的一個維度一份）：六級（0..{@link #LMAX}）的區段，第 L 級一格 = 2^L 方塊、一個區段 16³ 格。
 * <p>
 * 所有修改、存檔都在一條「世界執行緒」上（{@link #post}：有優先順序的工作佇列，數字小的先做）：
 * <ul>
 *   <li>收錄一根區塊柱（{@link #ingestL0}）：換掉第 0 級的區段，再一級一級往上把這根柱子蓋到的粗格子重算（{@link VoxMip}）。
 *       真正載入過的區塊（{@link VoxSection#SRC_REAL}）蓋過背景生成的；生成的不會蓋過真的。</li>
 *   <li>記憶體裡的區段改過就記成「髒的」，閒下來（或離開世界）才寫進磁碟（{@link VoxDisk}）——同一個粗區段在生成時會被改幾十次，
 *       每次都寫會把磁碟寫爆。</li>
 *   <li>區段柱的索引（{@link Col}：哪些 y 有資料、版本號）給渲染執行緒讀（ConcurrentHashMap）；某個區域還沒從磁碟讀過索引時，
 *       渲染端要求 {@link #requestRegion}。</li>
 * </ul>
 */
final class VoxWorld {
    static final int LMAX = 5;
    /**
     * 區塊的狀態：沒有、背景生成、真的載入過、粗略合成（{@code ST_C3/C4/C5}：只有第 3/4/5 級，一格 8/16/32 方塊，遠處用）。
     * 好壞順序見 {@link #rank}：好的不會被差的蓋掉。
     */
    static final byte NONE = 0, ST_GEN = 1, ST_REAL = 2, ST_C3 = 3, ST_C4 = 4, ST_C5 = 5;
    /** 一個區域（32 x 32 個區塊）的狀態表存成一筆紀錄：第 0 級、y = STATUS_Y、區域的第一個區塊。 */
    private static final int STATUS_Y = -2048;
    private static final int MEM_CAP = 60000;

    static int rank(int s) {
        return switch (s) {
            case ST_REAL -> 5;
            case ST_GEN -> 4;
            case ST_C3 -> 3;
            case ST_C4 -> 2;
            case ST_C5 -> 1;
            default -> 0;
        };
    }

    /** 第 level 級要畫得完整，蓋到的區塊至少要有什麼資料：第 0–2 級要真的方塊（生成或載入），第 3/4/5 級粗略合成也可以。 */
    static int needRank(int level) {
        return level <= 2 ? rank(ST_GEN) : level == 3 ? rank(ST_C3) : level == 4 ? rank(ST_C4) : rank(ST_C5);
    }

    final Path dir;
    final VoxPalette pal;
    final int minY, maxY;
    private final VoxDisk disk;
    @SuppressWarnings("unchecked")
    private final Long2ObjectOpenHashMap<VoxSection>[] mem = new Long2ObjectOpenHashMap[LMAX + 1];
    private final LongOpenHashSet[] dirty = new LongOpenHashSet[LMAX + 1];
    private final Long2LongOpenHashMap[] lastUse = new Long2LongOpenHashMap[LMAX + 1];
    private final LongOpenHashSet[] scanned = new LongOpenHashSet[LMAX + 1];
    private long useClock;
    private long lastFlushNs = System.nanoTime(), lastChangeNs;
    /** 區段柱的索引：鍵 = colKey(級, sx, sz)。 */
    final ConcurrentHashMap<Long, Col> cols = new ConcurrentHashMap<>();
    /** 已經從磁碟讀過索引的區域：鍵 = regionKey(級, rx, rz)（渲染端用來決定要不要 requestRegion）。 */
    final java.util.Set<Long> known = ConcurrentHashMap.newKeySet();
    private final java.util.Set<Long> scanAsked = ConcurrentHashMap.newKeySet();
    private final PriorityBlockingQueue<Task> queue = new PriorityBlockingQueue<>();
    private final AtomicLong seq = new AtomicLong();
    private final Thread thread;
    private volatile boolean closed;
    /** 診斷。 */
    volatile int statIngest, statGen, statBuilds, statFlushes, statCoarse;
    volatile long statIngestNs, statBuildNs, statCoarseNs;

    /** 一根區段柱：哪些 y 有東西（第 sy − minSy(L) 位）、版本（每次改了 +1）、來源（第 0 級 = 這個區塊是真的還是生成的）。 */
    static final class Col {
        volatile int version;
        volatile long ymask;
        volatile byte src;
    }

    private static final class Task implements Comparable<Task> {
        final double pri;
        final long order;
        final Runnable run;

        Task(double pri, long order, Runnable run) {
            this.pri = pri;
            this.order = order;
            this.run = run;
        }

        @Override
        public int compareTo(Task o) {
            int c = Double.compare(pri, o.pri);
            return c != 0 ? c : Long.compare(order, o.order);
        }
    }

    VoxWorld(Path dir, int minY, int maxY) {
        this.dir = dir;
        this.minY = minY;
        this.maxY = maxY;
        try {
            Files.createDirectories(dir);
        } catch (Throwable ignored) {
        }
        this.pal = new VoxPalette(dir.resolve("states.txt"));
        this.disk = new VoxDisk(dir);
        for (int l = 0; l <= LMAX; l++) {
            mem[l] = new Long2ObjectOpenHashMap<>();
            dirty[l] = new LongOpenHashSet();
            lastUse[l] = new Long2LongOpenHashMap();
            scanned[l] = new LongOpenHashSet();
        }
        thread = new Thread(this::loop, "S1mp1e voxel far terrain");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        thread.start();
    }

    // ------------------------------------------------------------------------------------------------ 座標

    static long colKey(int level, int sx, int sz) {
        return ((long) level << 58) ^ (((long) sx & 0x1FFFFFFFL) << 29) ^ ((long) sz & 0x1FFFFFFFL);
    }

    static long regionKey(int level, int rx, int rz) {
        return ((long) level << 58) ^ (((long) rx & 0x1FFFFFFFL) << 29) ^ ((long) rz & 0x1FFFFFFFL);
    }

    /** 第 L 級的區段 y 範圍（含）。 */
    int minSy(int level) {
        return Math.floorDiv(minY, 16 << level);
    }

    int maxSy(int level) {
        return Math.floorDiv(maxY - 1, 16 << level);
    }

    Col col(int level, int sx, int sz) {
        return cols.get(colKey(level, sx, sz));
    }

    boolean regionKnown(int level, int sx, int sz) {
        return known.contains(regionKey(level, Math.floorDiv(sx, VoxDisk.REGION), Math.floorDiv(sz, VoxDisk.REGION)));
    }

    /** 渲染端：這個區域的索引還沒讀過 → 排進世界執行緒（很前面）。 */
    void requestRegion(int level, int sx, int sz) {
        int rx = Math.floorDiv(sx, VoxDisk.REGION), rz = Math.floorDiv(sz, VoxDisk.REGION);
        long rk = regionKey(level, rx, rz);
        if (known.contains(rk) || !scanAsked.add(rk)) return;
        post(-1.0e8, () -> scanRegion(level, rx, rz));
    }

    // ------------------------------------------------------------------------------------------------ 執行緒

    void post(double priority, Runnable r) {
        if (!closed) queue.add(new Task(priority, seq.incrementAndGet(), r));
    }

    int queued() {
        return queue.size();
    }

    private void loop() {
        while (!closed) {
            Task t;
            try {
                t = queue.poll(250, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                break;
            }
            try {
                if (t != null) t.run.run();
                maintain(t == null);
            } catch (Throwable e) {
                dev.s1mp1e.client.ErrorOnce.report("voxel far terrain", e);
            }
        }
    }

    /** 閒下來：髒的區段寫進磁碟、記憶體太多時丟掉最久沒用的乾淨區段、新的方塊狀態寫進 states.txt。 */
    private void maintain(boolean idle) {
        long now = System.nanoTime();
        // 閒下來 3 秒寫一次；一直在生成（一直有新資料）的時候每 15 秒寫一次（不然髒的區段一直堆在記憶體裡）
        boolean due = idle ? now - lastFlushNs > 3_000_000_000L && now - lastChangeNs > 1_500_000_000L : now - lastFlushNs > 15_000_000_000L;
        if (!due) return;
        lastFlushNs = now;
        flushAll();
        evict();
    }

    private void flushAll() {
        int n = 0;
        for (int l = 0; l <= LMAX; l++) {
            if (dirty[l].isEmpty()) continue;
            for (long k : dirty[l].toLongArray()) {
                VoxSection s = mem[l].get(k);
                disk.write(l, VoxDisk.keyX(k), VoxDisk.keyY(k), VoxDisk.keyZ(k), s == EMPTY ? null : s);
                n++;
            }
            dirty[l].clear();
        }
        for (long rk : statusDirty.toLongArray()) {
            byte[] a = statusRegions.get(rk);
            if (a == null) continue;
            int rx = (int) (((rk >> 29) << 35) >> 35), rz = (int) ((rk << 35) >> 35);
            disk.writeRaw(0, rx * 32, STATUS_Y, rz * 32, a);
        }
        statusDirty.clear();
        if (n > 0) statFlushes += n;
        pal.save();
    }

    private void evict() {
        int total = 0;
        for (int l = 0; l <= LMAX; l++) total += mem[l].size();
        if (total <= MEM_CAP) return;
        // 最久沒用的先丟（只丟乾淨的：髒的剛剛已經寫回去）
        List<long[]> all = new ArrayList<>(total);
        for (int l = 0; l <= LMAX; l++) {
            for (Long2LongOpenHashMap.Entry e : lastUse[l].long2LongEntrySet()) all.add(new long[] {e.getLongValue(), l, e.getLongKey()});
        }
        all.sort((a, b) -> Long.compare(a[0], b[0]));
        int drop = total - MEM_CAP * 3 / 4;
        for (long[] e : all) {
            if (drop <= 0) break;
            int l = (int) e[1];
            if (dirty[l].contains(e[2])) continue;
            if (mem[l].remove(e[2]) != null) drop--;
            lastUse[l].remove(e[2]);
        }
    }

    void close() {
        if (closed) return;
        post(-1.0e12, () -> {
            flushAll();
            disk.close();
            closed = true;
        });
        try {
            thread.join(8000L);
        } catch (InterruptedException ignored) {
        }
        closed = true;
    }

    // ------------------------------------------------------------------------------------------------ 區段（世界執行緒）

    /** 記憶體裡「確定沒有」的區段（讀過磁碟也沒有）。 */
    private static final VoxSection EMPTY = new VoxSection(new long[64], new long[64], new long[64], new char[0], new byte[0], new short[0], new int[0], (byte) 0);

    /** 世界執行緒：一個區段（記憶體 → 磁碟）；沒有 = null。 */
    VoxSection section(int level, int sx, int sy, int sz) {
        long k = VoxDisk.key(sx, sy, sz);
        VoxSection s = mem[level].get(k);
        if (s == null) {
            // 磁碟上沒有的不放進記憶體（索引查一下就知道，很快）：記憶體只留真的有東西的區段
            s = disk.read(level, sx, sy, sz);
            if (s == null) return null;
            mem[level].put(k, s);
        }
        if (s == EMPTY) return null;
        lastUse[level].put(k, ++useClock);
        return s;
    }

    private void put(int level, int sx, int sy, int sz, VoxSection s) {
        long k = VoxDisk.key(sx, sy, sz);
        VoxSection old = mem[level].get(k);
        if (s == null && (old == null || old == EMPTY)) {
            // 本來就沒有：磁碟上也許有（還沒讀過）——寫一筆刪除
            if (old == null) {
                mem[level].put(k, EMPTY);
                dirty[level].add(k);
            }
        } else {
            mem[level].put(k, s == null ? EMPTY : s);
            dirty[level].add(k);
        }
        lastUse[level].put(k, ++useClock);
        lastChangeNs = System.nanoTime();
        long ck = colKey(level, sx, sz);
        Col c = cols.computeIfAbsent(ck, q -> new Col());
        int bit = sy - minSy(level);
        if (bit >= 0 && bit < 64) {
            if (s != null) c.ymask |= 1L << bit;
            else c.ymask &= ~(1L << bit);
        }
        c.version++;
    }

    /** 讀一個區域的索引（世界執行緒）：哪些區段柱有資料、第 0 級的區塊狀態。 */
    private void scanRegion(int level, int rx, int rz) {
        long rk = regionKey(level, rx, rz);
        if (scanned[level].contains(rk)) {
            known.add(rk);
            return;
        }
        scanned[level].add(rk);
        for (long k : disk.keys(level, rx, rz)) {
            int sx = VoxDisk.keyX(k), sy = VoxDisk.keyY(k), sz = VoxDisk.keyZ(k);
            if (sy < -1024) continue;                        // 狀態表（不是區段）
            Col c = cols.computeIfAbsent(colKey(level, sx, sz), q -> new Col());
            int bit = sy - minSy(level);
            if (bit >= 0 && bit < 64 && (mem[level].get(k) == null || mem[level].get(k) != EMPTY)) c.ymask |= 1L << bit;
            if (c.version == 0) c.version = 1;
        }
        known.add(rk);
    }

    private void ensureScanned(int level, int sx, int sz) {
        int rx = Math.floorDiv(sx, VoxDisk.REGION), rz = Math.floorDiv(sz, VoxDisk.REGION);
        if (!scanned[level].contains(regionKey(level, rx, rz))) scanRegion(level, rx, rz);
    }

    private final Long2ObjectOpenHashMap<byte[]> statusRegions = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet statusDirty = new LongOpenHashSet();

    private byte[] statusArray(int cx, int cz) {
        int rx = Math.floorDiv(cx, 32), rz = Math.floorDiv(cz, 32);
        long rk = regionKey(0, rx, rz);
        byte[] a = statusRegions.get(rk);
        if (a == null) {
            byte[] raw = disk.readRaw(0, rx * 32, STATUS_Y, rz * 32);
            a = raw != null && raw.length == 1024 ? raw : new byte[1024];
            statusRegions.put(rk, a);
        }
        return a;
    }

    /** 這個區塊目前的狀態（NONE / 生成 / 真的 / 粗略）。世界執行緒。 */
    byte status(int cx, int cz) {
        return statusArray(cx, cz)[(Math.floorMod(cz, 32) << 5) | Math.floorMod(cx, 32)];
    }

    /** 只往好的改（真的載入過的永遠蓋掉）。 */
    private void setStatus(int cx, int cz, byte s) {
        byte[] a = statusArray(cx, cz);
        int i = (Math.floorMod(cz, 32) << 5) | Math.floorMod(cx, 32);
        if (a[i] == s || (s != ST_REAL && rank(s) <= rank(a[i]))) return;
        a[i] = s;
        statusDirty.add(regionKey(0, Math.floorDiv(cx, 32), Math.floorDiv(cz, 32)));
        lastChangeNs = System.nanoTime();
    }

    // ------------------------------------------------------------------------------------------------ 收錄

    /**
     * 世界執行緒：一根區塊柱的第 0 級區段（{@link VoxChunk#build}；索引 0 = 區段 y {@code minSy0}），換掉舊的，往上逐級重算。
     * 生成的資料遇到已經是真的區塊就不收。
     */
    void ingestL0(int cx, int cz, int minSy0, VoxSection[] l0, byte src) {
        long t0 = System.nanoTime();
        ensureScanned(0, cx, cz);
        if (src == ST_GEN && rank(status(cx, cz)) >= rank(ST_GEN)) return;
        for (int sy = minSy(0); sy <= maxSy(0); sy++) {
            int i = sy - minSy0;
            VoxSection s = i >= 0 && i < l0.length ? l0[i] : null;
            VoxSection have = section(0, cx, sy, cz);
            if (s == null && have == null) continue;
            put(0, cx, sy, cz, s);
        }
        setStatus(cx, cz, src);
        for (int level = 1; level <= LMAX; level++) mipRegion(level, cx << 4, cz << 4, 16);
        if (src == ST_GEN) statGen++;
        else statIngest++;
        statIngestNs += System.nanoTime() - t0;
    }

    private final VoxSection.Dense parentDense = new VoxSection.Dense();
    private final VoxSection.Dense[] childDense = {new VoxSection.Dense(), new VoxSection.Dense(), new VoxSection.Dense(), new VoxSection.Dense(),
            new VoxSection.Dense(), new VoxSection.Dense(), new VoxSection.Dense(), new VoxSection.Dense()};
    private final VoxSection.Dense[] childUse = new VoxSection.Dense[8];

    /**
     * 第 level 級裡、方塊範圍 [bx, bx + size) x [bz, bz + size) 蓋到的格子全部重算（整根柱子的每一層），從細一級來。
     * 範圍要對齊、而且在同一根第 level 級的區段柱裡（一個區塊、或粗略合成的一整根區段柱）。
     */
    private void mipRegion(int level, int bx, int bz, int size) {
        int vs = 1 << level, span = 16 * vs;
        int sx = Math.floorDiv(bx, span), sz = Math.floorDiv(bz, span);
        int lx = bx - sx * span, lz = bz - sz * span;     // 範圍在這根區段柱裡的起點（方塊）
        int px0 = lx / vs, px1 = (lx + size - 1) / vs, pz0 = lz / vs, pz1 = (lz + size - 1) / vs;
        for (int sy = minSy(level); sy <= maxSy(level); sy++) {
            boolean anyChild = false;
            for (int i = 0; i < 8; i++) childUse[i] = null;
            for (int cy = 0; cy < 2; cy++) {
                for (int ccz = pz0 >> 3; ccz <= pz1 >> 3; ccz++) {
                    for (int ccx = px0 >> 3; ccx <= px1 >> 3; ccx++) {
                        VoxSection ch = section(level - 1, 2 * sx + ccx, 2 * sy + cy, 2 * sz + ccz);
                        if (ch == null) continue;
                        int ci = (cy * 2 + ccz) * 2 + ccx;
                        VoxSection.Dense d = childDense[ci];
                        d.load(ch);
                        childUse[ci] = d;
                        anyChild = true;
                    }
                }
            }
            VoxSection have = section(level, sx, sy, sz);
            if (!anyChild && have == null) continue;
            parentDense.load(have);
            VoxMip.mip(parentDense, childUse, px0, px1, pz0, pz1, pal);
            put(level, sx, sy, sz, VoxSection.fromDense(parentDense, pal));
        }
    }

    // ------------------------------------------------------------------------------------------------ 粗略合成

    /**
     * 世界執行緒：粗略合成的一整根第 level 級區段柱（{@link VoxCoarse}：每一格體素柱一筆）。只寫底下的區塊都還沒有更好資料的那些柱子，
     * 寫完往上一級一級重算，蓋到的區塊標成 code（只往好的改）。
     */
    void ingestCoarse(int level, int sx, int sz, VoxCoarse.Column[] columns, byte code) {
        long t0 = System.nanoTime();
        int vs = 1 << level, span = 16 * vs;
        int need = rank(code);
        // 哪些柱子可以寫：它底下的區塊都比 code 差
        boolean[] ok = new boolean[columns.length];
        boolean any = false;
        for (int i = 0; i < columns.length; i++) {
            VoxCoarse.Column c = columns[i];
            if (c == null) continue;
            int cx0 = Math.floorDiv(c.vx * vs, 16), cz0 = Math.floorDiv(c.vz * vs, 16), n = Math.max(1, vs / 16);
            boolean w = true;
            for (int dz = 0; dz < n && w; dz++) for (int dx = 0; dx < n && w; dx++) if (rank(status(cx0 + dx, cz0 + dz)) >= need) w = false;
            ok[i] = w;
            any |= w;
        }
        if (any) {
            for (int sy = minSy(level); sy <= maxSy(level); sy++) {
                VoxSection have = section(level, sx, sy, sz);
                parentDense.load(have);
                parentDense.src |= VoxSection.SRC_COARSE;
                int baseY = sy * span;
                boolean changed = false;
                for (int i = 0; i < columns.length; i++) {
                    if (!ok[i]) continue;
                    VoxCoarse.Column c = columns[i];
                    int lx = c.vx - sx * 16, lz = c.vz - sz * 16;
                    if (lx < 0 || lx > 15 || lz < 0 || lz > 15) continue;
                    for (int j = 0; j < 16; j++) c.write(parentDense, VoxSection.index(lx, j, lz), baseY + j * vs, vs, pal);
                    changed = true;
                }
                if (changed) put(level, sx, sy, sz, VoxSection.fromDense(parentDense, pal));
            }
            for (int L = level + 1; L <= LMAX; L++) mipRegion(L, sx * span, sz * span, span);
        }
        // 狀態：整根區段柱蓋到的區塊（只往好的改）
        int cn = span / 16;
        for (int dz = 0; dz < cn; dz++) for (int dx = 0; dx < cn; dx++) setStatus(sx * cn + dx, sz * cn + dz, code);
        statCoarse++;
        statCoarseNs += System.nanoTime() - t0;
    }

    // ------------------------------------------------------------------------------------------------ 做磚（世界執行緒）

    /**
     * 這根區段柱蓋到的區塊裡，有幾個還沒有資料（沒生成、沒載入過）——只算離 (ccx, ccz) 不到 rMax 個區塊的（更遠的本來就不會生成）。
     * 單人世界背景生成還在做時，缺了的區塊會讓這一塊看起來破一個洞（隔壁的側面露出來）：渲染端先不畫它。
     */
    int missingChunks(int level, int sx, int sz, int ccx, int ccz, int rMax, int skip) {
        int n = 1 << level, cx0 = sx << level, cz0 = sz << level, miss = 0, need = needRank(level);
        long r2 = (long) rMax * rMax, s2 = (long) skip * skip;
        for (int dz = 0; dz < n; dz++) {
            for (int dx = 0; dx < n; dx++) {
                int cx = cx0 + dx, cz = cz0 + dz;
                long ddx = cx - ccx, ddz = cz - ccz;
                long d2 = ddx * ddx + ddz * ddz;
                if (d2 > r2 || d2 <= s2) continue;   // 太遠（不會生成）、或伺服器會送來（在 Sodium 的範圍裡）
                if (rank(status(cx, cz)) < need) miss++;
            }
        }
        return miss;
    }

    /**
     * 一根區段柱的所有磚（每段一個；空的段沒有）。回傳的 int[][] 和 y 一一對應（null = 沒有東西看得到）。
     */
    int[][] buildColumn(int level, int sx, int sz) {
        long t0 = System.nanoTime();
        int n = maxSy(level) - minSy(level) + 1;
        int[][] out = new int[n][];
        Col c = cols.get(colKey(level, sx, sz));
        long mask = c == null ? 0L : c.ymask;
        for (int i = 0; i < n; i++) {
            if ((mask & (1L << i)) == 0L) continue;
            int sy = minSy(level) + i;
            VoxSection s = section(level, sx, sy, sz);
            if (s == null) continue;
            ensureScanned(level, sx - 1, sz);
            ensureScanned(level, sx + 1, sz);
            ensureScanned(level, sx, sz - 1);
            ensureScanned(level, sx, sz + 1);
            VoxSection[] nb = {section(level, sx - 1, sy, sz), section(level, sx + 1, sy, sz), section(level, sx, sy - 1, sz),
                    section(level, sx, sy + 1, sz), section(level, sx, sy, sz - 1), section(level, sx, sy, sz + 1)};
            out[i] = VoxBrick.build(s, nb, pal, level, sx, sy, sz);
        }
        statBuilds++;
        statBuildNs += System.nanoTime() - t0;
        return out;
    }

    String stats() {
        int m = 0, d = 0;
        for (int l = 0; l <= LMAX; l++) {
            m += mem[l].size();
            d += dirty[l].size();
        }
        return "world mem " + m + " dirty " + d + " cols " + cols.size() + " queue " + queue.size() + " ingest " + statIngest + " gen " + statGen
                + " (" + (statIngestNs / 1_000_000L) + " ms) coarse " + statCoarse + " (" + (statCoarseNs / 1_000_000L) + " ms) builds " + statBuilds + " (" + (statBuildNs / 1_000_000L) + " ms) states " + pal.size()
                + " flushed " + statFlushes;
    }
}
