package dev.s1mp1e.client.minimap;

/**
 * 遠景地形（{@code real.RealFar}）用的探索過的地圖資料：走過的地方有真正的高度（含樹、建築）與方塊顏色，
 * 蓋掉種子預測的地形——遠處看得到自己的建築，不會只剩光禿禿的預測地形。
 *
 * <p>收集（{@link #collect}）在渲染執行緒（會開始讀檔），算縮小版（{@link Cover#lod}）在背景執行緒。
 */
public final class FarMap {
    private FarMap() {}

    /** 每幀（遠景開著時）：讀完檔的區域放進來。 */
    public static void poll() {
        MapStore.pollLoads();
    }

    /** 一塊遠景磚塊涵蓋的地圖區域（含外圈 2 格）：物件在，或還在讀、或根本沒有。 */
    public static final class Cover {
        final int bx, bz, rw;
        final MapStore.Region[] regs;

        Cover(int bx, int bz, int rw) {
            this.bx = bx;
            this.bz = bz;
            this.rw = rw;
            this.regs = new MapStore.Region[rw * rw];
        }

        /** 這個區域的縮小版（背景執行緒，必要時現在算）；沒資料 null。 */
        public LandLod lod(int rx, int rz) {
            int i = rx - bx, j = rz - bz;
            if (i < 0 || j < 0 || i >= rw || j >= rw) return null;
            MapStore.Region r = regs[j * rw + i];
            return r == null ? null : LandLod.far(r);
        }

        public boolean any() {
            for (MapStore.Region r : regs) if (r != null) return true;
            return false;
        }
    }

    private static int rwOf(int level, int tx, int tz, int[] out) {
        int s = 1 << level;
        int bx0 = Math.floorDiv((tx * 64 - 4) * s, 512), bx1 = Math.floorDiv((tx * 64 + 68) * s, 512);
        int bz0 = Math.floorDiv((tz * 64 - 4) * s, 512), bz1 = Math.floorDiv((tz * 64 + 68) * s, 512);
        out[0] = bx0;
        out[1] = bz0;
        return Math.max(bx1 - bx0, bz1 - bz0) + 1;
    }

    /** 渲染執行緒：收集這一塊要的區域（沒在記憶體、又有檔案的開始讀）。 */
    public static Cover collect(int level, int tx, int tz) {
        int[] b = new int[2];
        int rw = rwOf(level, tx, tz, b);
        Cover c = new Cover(b[0], b[1], rw);
        if (rw > 8) return c;                       // 最粗的磚塊涵蓋太多區域：不看地圖
        for (int j = 0; j < rw; j++) {
            for (int i = 0; i < rw; i++) {
                int rx = b[0] + i, rz = b[1] + j;
                MapStore.Region r = MapStore.mayExist(rx, rz) ? MapStore.region(rx, rz) : MapStore.loaded(rx, rz);
                if (r != null) MapStore.touch(r);
                c.regs[j * rw + i] = r;
            }
        }
        return c;
    }

    /** 診斷：某個世界座標在各級的地圖格（高度 / 顏色旗標）。 */
    public static String debug(int wx, int wz) {
        MapStore.Region r = MapStore.loaded(Math.floorDiv(wx, 512), Math.floorDiv(wz, 512));
        if (r == null) return "region not loaded (mayExist " + MapStore.mayExist(Math.floorDiv(wx, 512), Math.floorDiv(wz, 512)) + ")";
        LandLod l = LandLod.far(r);
        StringBuilder b = new StringBuilder("v" + r.version);
        for (int k = 1; k < LandLod.LEVELS; k++) {
            int n = 512 >> k;
            int o = (Math.floorMod(wz, 512) >> k) * n + (Math.floorMod(wx, 512) >> k);
            b.append(" L").append(k).append('=').append(l.h[k][o]).append('/').append(Integer.toHexString(l.c[k][o]));
        }
        return b.toString();
    }

    /** 渲染執行緒：涵蓋的區域現在的版本合起來（改了就該重建）。 */
    public static long hash(int level, int tx, int tz) {
        int[] b = new int[2];
        int rw = rwOf(level, tx, tz, b);
        if (rw > 8) return 3L;
        long h = 1469598103934665603L;
        for (int j = 0; j < rw; j++) {
            for (int i = 0; i < rw; i++) {
                int rx = b[0] + i, rz = b[1] + j;
                MapStore.Region r = MapStore.loaded(rx, rz);
                long v = r == null ? (MapStore.mayExist(rx, rz) ? 0x77L : 0x11L) : r.version * 2L + 7L;
                h = (h ^ v) * 1099511628211L;
            }
        }
        return h;
    }
}
