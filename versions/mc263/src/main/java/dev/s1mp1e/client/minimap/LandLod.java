package dev.s1mp1e.client.minimap;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 探索過的地圖的縮小版（3D 地圖用）：一個 512 x 512 的區域縮成 2、4、8 … 64 方塊一格的高度與顏色，縮遠的磚塊網格
 * （{@link LandMesher}）直接讀它，不必每次從一格一格的方塊加總。在背景執行緒從區域資料算一次、記在區域上（{@link MapStore.Region#lod}）；
 * 區域被丟出記憶體後也留一份（{@link #CACHE}，最多 {@link #MAX_CACHED} 個），因為遠處的磚塊只需要縮小版，不必把整個區域讀回來。
 *
 * <p>格子的高度＝方塊頂面的 y（最高的方塊），沒探索過 = {@link #NONE}；往上一級取 2 x 2 裡最高兩格的平均（小樹、屋頂
 * 還看得到，又不會讓一棵樹把整片地形墊高）；顏色平均。
 */
public final class LandLod {
    public static final int LEVELS = 7;                 // 0（一格一方塊，直接讀區域）… 6（一格 64 方塊）
    public static final short NONE = Short.MIN_VALUE;

    /** 第 k 級（1..6）每邊 512 >> k 格的頂面高度；第 0 級不用（直接讀區域的原始資料）。 */
    public final short[][] h = new short[LEVELS][];
    /** 同樣的格子的顏色：0x00RRGGBB（bit24 = 水）。 */
    public final int[][] c = new int[LEVELS][];
    /** 建的時候區域的版本（區域改了就過期）。 */
    final int version;
    /** 建好的時間（區域一直在變時，最多每 {@link #MIN_INTERVAL_NS} 重建一次）。 */
    final long builtAt = System.nanoTime();
    private static final long MIN_INTERVAL_NS = 2_000_000_000L;

    private LandLod(int version) {
        this.version = version;
    }

    /** 全部未知（沒探索過的區域）。 */
    static LandLod empty() {
        LandLod l = new LandLod(-1);
        for (int k = 1; k < LEVELS; k++) {
            int m = 512 >> k;
            short[] hh = new short[m * m];
            java.util.Arrays.fill(hh, NONE);
            l.h[k] = hh;
            l.c[k] = new int[m * m];
        }
        return l;
    }

    /** 只留第 4 級起（遠景用）：第 1–3 級（大陣列）丟掉。 */
    LandLod coarseOnly() {
        LandLod l = new LandLod(version);
        for (int k = 4; k < LEVELS; k++) {
            l.h[k] = h[k];
            l.c[k] = c[k];
        }
        return l;
    }

    /** 從某一級（base，邊長 512 >> base）的格子做出 base–6 級（遠景種子地形用；更細的沒有）。 */
    static LandLod fromBase(int base, short[] hb, int[] cb) {
        LandLod l = new LandLod(0);
        l.h[base] = hb;
        l.c[base] = cb;
        int[] ry = new int[4];
        int[] rc = new int[4];
        for (int k = base + 1; k < LEVELS; k++) {
            int pn = 512 >> (k - 1), m = 512 >> k;
            short[] ph = l.h[k - 1];
            int[] pc = l.c[k - 1];
            short[] nh = new short[m * m];
            int[] nc = new int[m * m];
            for (int j = 0; j < m; j++) {
                for (int i = 0; i < m; i++) {
                    int cnt = 0;
                    for (int q = 0; q < 4; q++) {
                        int o = (j * 2 + (q >> 1)) * pn + i * 2 + (q & 1);
                        if (ph[o] == NONE) continue;
                        ry[cnt] = ph[o];
                        rc[cnt] = pc[o];
                        cnt++;
                    }
                    reduce(ry, rc, cnt, nh, nc, j * m + i);
                }
            }
            l.h[k] = nh;
            l.c[k] = nc;
        }
        return l;
    }

    // ------------------------------------------------------------------------------------------------ 取得

    private static final int MAX_CACHED = 48;
    /** 區域 → 縮小版（LRU，鍵同 {@link MapStore#rkey}）。 */
    private static final LinkedHashMap<Long, LandLod> CACHE = new LinkedHashMap<>(256, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, LandLod> e) {
            return size() > MAX_CACHED;
        }
    };

    /**
     * 這個區域最新的縮小版（背景執行緒呼叫；過期就在呼叫的執行緒上重算，同一個區域只會算一次）。{@code r} 是 null（區域不在記憶體裡）
     * 就拿快取裡的，沒有就回 null。
     */
    static LandLod get(int rx, int rz, MapStore.Region r) {
        LandLod cur;
        synchronized (CACHE) {
            cur = CACHE.get(MapStore.rkey(rx, rz));
        }
        if (r == null) return cur;
        LandLod lod = r.lod;
        if (lod != null && (lod.version == r.version || System.nanoTime() - lod.builtAt < MIN_INTERVAL_NS)) return lod;
        synchronized (r) {
            lod = r.lod;
            if (lod == null || (lod.version != r.version && System.nanoTime() - lod.builtAt >= MIN_INTERVAL_NS)) {
                lod = build(r);
                r.lod = lod;
            }
        }
        synchronized (CACHE) {
            CACHE.put(MapStore.rkey(rx, rz), lod);
        }
        return lod;
    }

    /**
     * 遠景地形用的縮小版：從區域的原始資料做第 1–6 級。顏色只留「人工材質」的（木頭、羊毛、磚、混凝土…，bit25 = 建築）；
     * 天然的地面（草、沙、石、土、雪、水）顏色由種子那邊的生態域決定，這裡不給。bit24 = 水。背景執行緒。
     */
    static LandLod far(MapStore.Region r) {
        LandLod lod = r.farLod;
        if (lod != null && (lod.version == r.version || System.nanoTime() - lod.builtAt < MIN_INTERVAL_NS)) return lod;
        synchronized (r) {
            lod = r.farLod;
            if (lod == null || (lod.version != r.version && System.nanoTime() - lod.builtAt >= MIN_INTERVAL_NS)) {
                lod = buildFar(r);
                r.farLod = lod;
            }
        }
        return lod;
    }

    private static LandLod buildFar(MapStore.Region r) {
        LandLod l = new LandLod(r.version);
        int n = 256;
        short[] h = new short[n * n];
        int[] c = new int[n * n];
        int[] ry = new int[4];
        int[] rc = new int[4];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                int cnt = 0;
                for (int k = 0; k < 4; k++) {
                    int bx = i * 2 + (k & 1), bz = j * 2 + (k >> 1);
                    long[] t = r.terrain[(bz >> 4) * MapStore.REGION_CHUNKS + (bx >> 4)];
                    if (t == null) continue;
                    long v = t[(bz & 15) * 16 + (bx & 15)];
                    if ((v >>> 48) == 0L) continue;
                    ry[cnt] = (int) (v & 0xFFFF) - 32768;
                    rc[cnt] = farColour(v);
                    cnt++;
                }
                reduceFar(ry, rc, cnt, h, c, j * n + i);
            }
        }
        l.h[1] = h;
        l.c[1] = c;
        for (int k = 2; k < LEVELS; k++) {
            int pn = 512 >> (k - 1), m = 512 >> k;
            short[] ph = l.h[k - 1];
            int[] pc = l.c[k - 1];
            short[] nh = new short[m * m];
            int[] nc = new int[m * m];
            for (int j = 0; j < m; j++) {
                for (int i = 0; i < m; i++) {
                    int cnt = 0;
                    for (int q = 0; q < 4; q++) {
                        int o = (j * 2 + (q >> 1)) * pn + i * 2 + (q & 1);
                        if (ph[o] == NONE) continue;
                        ry[cnt] = ph[o];
                        rc[cnt] = pc[o];
                        cnt++;
                    }
                    reduceFar(ry, rc, cnt, nh, nc, j * m + i);
                }
            }
            l.h[k] = nh;
            l.c[k] = nc;
        }
        return l;
    }

    /** 地圖的一格 → 遠景的顏色：人工材質給真正的顏色（0x00RRGGBB | bit25），天然的地面 0（由種子決定），bit24 = 水。 */
    private static int farColour(long v) {
        int id = (int) ((v >>> 41) & 63L);
        int out = (v >> 40 & 1L) != 0 ? 1 << 24 : 0;
        if (out != 0 || id == 0) return out;
        switch (id) {
            case 1, 2, 5, 7, 8, 9, 10, 11, 12 -> {        // 草、沙、冰、植物、雪、黏土、土、石、水：天然地面
                return 0;
            }
            default -> {
                net.minecraft.world.level.material.MapColor mc = net.minecraft.world.level.material.MapColor.byId(id);
                return (mc.col & 0xFFFFFF) | (1 << 25);
            }
        }
    }

    private static void reduceFar(int[] ry, int[] rc, int cnt, short[] h, int[] c, int o) {
        if (cnt == 0) {
            h[o] = NONE;
            c[o] = 0;
            return;
        }
        int max1 = Integer.MIN_VALUE, max2 = Integer.MIN_VALUE, r = 0, g = 0, b = 0, built = 0, w = 0;
        for (int i = 0; i < cnt; i++) {
            int y = ry[i];
            if (y > max1) { max2 = max1; max1 = y; } else if (y > max2) max2 = y;
            int q = rc[i];
            if ((q & (1 << 25)) != 0) { built++; r += (q >> 16) & 0xFF; g += (q >> 8) & 0xFF; b += q & 0xFF; }
            w += (q >>> 24) & 1;
        }
        int top = cnt == 1 ? max1 : (max1 + max2) >> 1;
        h[o] = (short) Math.max(-32000, Math.min(32000, top));
        c[o] = w * 2 > cnt ? 1 << 24 : built * 2 >= cnt && built > 0 ? ((r / built) << 16) | ((g / built) << 8) | (b / built) | (1 << 25) : 0;
    }

    static void clearCache() {
        synchronized (CACHE) {
            CACHE.clear();
        }
    }

    // ------------------------------------------------------------------------------------------------ 建

    static LandLod build(MapStore.Region r) {
        LandLod l = new LandLod(r.version);
        int n = 256;                                   // 第 1 級：每邊 256 格（一格 2 方塊）
        short[] h = new short[n * n];
        int[] c = new int[n * n];
        int[] ry = new int[4];
        int[] rc = new int[4];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                int cnt = 0;
                for (int k = 0; k < 4; k++) {
                    int bx = i * 2 + (k & 1), bz = j * 2 + (k >> 1);
                    int ci = (bz >> 4) * MapStore.REGION_CHUNKS + (bx >> 4);
                    long[] t = r.terrain[ci];
                    if (t == null) continue;
                    long v = t[(bz & 15) * 16 + (bx & 15)];
                    if ((v >>> 48) == 0L) continue;
                    ry[cnt] = (int) (v & 0xFFFF) - 32768;
                    rc[cnt] = colourOf(v);
                    cnt++;
                }
                reduce(ry, rc, cnt, h, c, j * n + i);
            }
        }
        l.h[1] = h;
        l.c[1] = c;
        for (int k = 2; k < LEVELS; k++) {
            int pn = 512 >> (k - 1), m = 512 >> k;
            short[] ph = l.h[k - 1];
            int[] pc = l.c[k - 1];
            short[] nh = new short[m * m];
            int[] nc = new int[m * m];
            for (int j = 0; j < m; j++) {
                for (int i = 0; i < m; i++) {
                    int cnt = 0;
                    for (int q = 0; q < 4; q++) {
                        int o = (j * 2 + (q >> 1)) * pn + i * 2 + (q & 1);
                        if (ph[o] == NONE) continue;
                        ry[cnt] = ph[o];
                        rc[cnt] = pc[o];
                        cnt++;
                    }
                    reduce(ry, rc, cnt, nh, nc, j * m + i);
                }
            }
            l.h[k] = nh;
            l.c[k] = nc;
        }
        return l;
    }

    /** 地形 long → 0x00RRGGBB（bit24 = 水）。 */
    static int colourOf(long v) {
        int rr = (int) ((v >> 16) & 0xFF), gg = (int) ((v >> 24) & 0xFF), bb = (int) ((v >> 32) & 0xFF);
        return (rr << 16) | (gg << 8) | bb | ((v >> 40 & 1L) != 0 ? 1 << 24 : 0);
    }

    /** 2 x 2 併成一格：高度取最高兩格的平均，顏色平均，水過半就是水。 */
    private static void reduce(int[] ry, int[] rc, int cnt, short[] h, int[] c, int o) {
        if (cnt == 0) {
            h[o] = NONE;
            c[o] = 0;
            return;
        }
        int max1 = Integer.MIN_VALUE, max2 = Integer.MIN_VALUE, r = 0, g = 0, b = 0, w = 0, vis = 0, can = 0;
        for (int i = 0; i < cnt; i++) {
            int y = ry[i];
            if (y > max1) { max2 = max1; max1 = y; } else if (y > max2) max2 = y;
            r += (rc[i] >> 16) & 0xFF;
            g += (rc[i] >> 8) & 0xFF;
            b += rc[i] & 0xFF;
            if (((rc[i] >>> 24) & 1) != 0) { w++; vis += (rc[i] >>> 25) & 127; } else can += (rc[i] >>> 26) & 63;
        }
        int top = cnt == 1 ? max1 : (max1 + max2) >> 1;
        h[o] = (short) Math.max(-32000, Math.min(32000, top));
        // 水：bit 25–31 = 水底看得到多少；陸地：bit 26–31 = 樹冠高度（遠景種子地形用，0 = 沒有；地圖資料一律 0）
        c[o] = ((r / cnt) << 16) | ((g / cnt) << 8) | (b / cnt) | (w * 2 > cnt ? (1 << 24) | ((vis / w) << 25) : w < cnt ? (can / (cnt - w)) << 26 : 0);
    }
}
