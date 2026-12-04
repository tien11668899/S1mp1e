package dev.s1mp1e.client.minimap;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 遠景磚塊（一格 16 方塊以上，{@link LandLod} 第 4 級起）用的粗略資料：每個區域只有 32² + 16² + 8² 格，約 8 KB，
 * 所以可以同時留住幾千個區域，不必把整個區域（探索過的約 3 MB）讀進記憶體擠掉近處要用的。
 *
 * <p>來源：區域在記憶體裡就從它算；不在就直接讀檔（不進 {@link MapStore} 的記憶體上限），背景兩條執行緒；沒有檔案 = 空的。
 * 執行緒：{@link #get} 在網格背景執行緒呼叫。
 */
final class CoarseStore {
    private CoarseStore() {}

    /** 沒探索過的區域：全部未知。 */
    private static final LandLod EMPTY = LandLod.empty();
    private static final int MAX_READY = 6000;
    private static final ConcurrentHashMap<Long, LandLod> READY = new ConcurrentHashMap<>();
    private static final Set<Long> LOADING = ConcurrentHashMap.newKeySet();
    private static final AtomicInteger GEN = new AtomicInteger();

    private static final ExecutorService IO = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "S1mp1e map coarse");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    /** 載入完成幾個了（磚塊的過期雜湊用：有新的就重建）。 */
    static int generation() {
        return GEN.get();
    }

    /** 有資料就給（背景執行緒）；沒有就開始讀，回傳 null。r：區域在記憶體裡就傳它（最新的）。 */
    static LandLod get(int rx, int rz, MapStore.Region r) {
        long k = MapStore.rkey(rx, rz);
        if (r != null) {
            // 記憶體裡的是最新的：縮小版從它來（版本變了就重新取）
            LandLod lod = LandLod.get(rx, rz, r);
            LandLod c = READY.get(k);
            if (c == null || c.version != lod.version) READY.put(k, lod.coarseOnly());   // 快取只留粗的（完整版每個 0.5 MB）
            return lod;
        }
        LandLod c = READY.get(k);
        if (c != null) return c;
        if (LOADING.add(k)) {
            IO.execute(() -> {
                try {
                    MapStore.Region disk = MapStore.readDisk(rx, rz);
                    LandLod lod = disk == null ? EMPTY : LandLod.build(disk).coarseOnly();
                    if (READY.size() > MAX_READY) READY.clear();
                    READY.put(k, lod);
                    GEN.incrementAndGet();
                } catch (Throwable t) {
                    dev.s1mp1e.client.ErrorOnce.report("map coarse", t);
                } finally {
                    LOADING.remove(k);
                }
            });
        }
        return null;
    }

    /** 這個區域的粗略資料在不在（不觸發讀取；磚塊過期雜湊用）。 */
    static boolean present(int rx, int rz) {
        return READY.containsKey(MapStore.rkey(rx, rz));
    }

    static void clear() {
        READY.clear();
        LOADING.clear();
        GEN.incrementAndGet();
    }
}
