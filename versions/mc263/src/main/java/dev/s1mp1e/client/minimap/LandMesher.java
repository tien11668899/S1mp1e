package dev.s1mp1e.client.minimap;

import java.nio.ByteBuffer;
import java.util.Arrays;
import org.lwjgl.system.MemoryUtil;

/**
 * 3D 地圖的磚塊網格：64 x 64 格（每格 2^level 方塊）的體素地形——每一格一塊平頂，旁邊比較低的那邊補一道側牆，光照
 * （固定光源的坡度明暗、側面依朝向、旁邊更高的格子的遮蔽）事先烘進頂點顏色。做法參考同類地圖模組（磚塊網格 + 幾何過渡），
 * 自己寫的，不抄任何程式碼。
 *
 * <p>LOD 過渡（不跳動、不裂縫）：每個頂點同時帶「這一級」和「下一級較粗」的高度與顏色（{@code Position.w}、{@code Color2}），
 * 頂點著色器依距離從前者平滑變成後者——較粗那一級換上來時形狀剛好一樣。磚塊邊界另有往下的裙牆，遮住鄰居是不同級時的縫。
 */
final class LandMesher {
    private LandMesher() {}

    static final int CELLS = 64, W = CELLS + 2, PW = CELLS / 2 + 2;
    static final int VERTEX_BYTES = 16;
    static final int MAX_QUADS = 24000;
    static final int TOP_LEVEL = LandLod.LEVELS - 1;
    static final short NONE = LandLod.NONE;

    /** 往光源的方向（西北方高處）。 */
    private static final float LX = -0.602F, LY = 0.622F, LZ = -0.501F;
    /** 側面的亮度：東（+x）、西（-x）、南（+z）、北（-z）；朝光的西、北最亮。 */
    private static final float[] SIDE = {0.60F, 0.95F, 0.68F, 0.86F};

    /** 裙牆往下多深（方塊）：隨格子變大。 */
    static int skirt(int level) {
        return (int) Math.round(6.0 + 6.0 * Math.sqrt(1 << level));
    }

    /** 建好的網格：不在 GPU 上，上傳後 {@link #free}。 */
    static final class Mesh {
        ByteBuffer data;          // 16 bytes / 頂點，4 頂點 / 四邊形
        int quads;
        int minY = 400, maxY = -400;

        void free() {
            if (data != null) { MemoryUtil.memFree(data); data = null; }
        }
    }

    /** 診斷：這個執行緒上一塊讀到幾格已知。 */
    static final ThreadLocal<int[]> LAST = ThreadLocal.withInitial(() -> new int[1]);

    private static final class Scratch {
        int known;
        final short[] h = new short[W * W];
        final int[] c = new int[W * W];
        final int[] lit = new int[W * W];
        final short[] ph = new short[PW * PW];
        final int[] pc = new int[PW * PW];
        final int[] plit = new int[PW * PW];
        ByteBuffer out;
        int quads;

        void begin() {
            if (out == null) out = MemoryUtil.memAlloc(MAX_QUADS * 4 * VERTEX_BYTES);
            out.clear();
            quads = 0;
        }
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    /**
     * 建一塊。{@code regs / lods}：涵蓋磚塊（外加一圈）的區域，以 (rx, rz) = (rBaseX + i, rBaseZ + j) 排成 {@code rw} 寬；
     * 沒有的是 null。第 0 級讀 {@code regs} 的原始資料，其他級讀 {@code lods}。全部未知就回 null。
     */
    static Mesh build(int level, int tx, int tz, MapStore.Region[] regs, LandLod[] lods, int rBaseX, int rBaseZ, int rw) {
        Scratch s = SCRATCH.get();
        int side = 1 << level;
        int gx0 = tx * CELLS - 1, gz0 = tz * CELLS - 1;
        boolean any = fill(level, gx0, gz0, W, s.h, s.c, regs, lods, rBaseX, rBaseZ, rw);
        LAST.get()[0] = s.known;
        if (!any) return null;
        light(s.h, s.c, s.lit, W, side);
        boolean parents = level < TOP_LEVEL;
        if (parents) {
            int px0 = Math.floorDiv(gx0, 2), pz0 = Math.floorDiv(gz0, 2);
            fill(level + 1, px0, pz0, PW, s.ph, s.pc, regs, lods, rBaseX, rBaseZ, rw);
            light(s.ph, s.pc, s.plit, PW, side * 2);
        }

        s.begin();
        Mesh m = new Mesh();
        int edge = skirt(level) * 8;
        for (int j = 0; j < CELLS; j++) {
            for (int i = 0; i < CELLS; ) {
                int o = (j + 1) * W + i + 1;
                int h = s.h[o];
                if (h == NONE) { i++; continue; }
                if (s.quads > MAX_QUADS - 16) break;
                int y8 = (h + 1) << 3, w8 = y8, col = s.lit[o], col2 = col;
                int p = parents ? parentIndex(gx0 + i + 1, gz0 + j + 1, gx0, gz0) : -1;
                if (p >= 0 && s.ph[p] != NONE) { w8 = (s.ph[p] + 1) << 3; col2 = s.plit[p]; }
                m.minY = Math.min(m.minY, h - (edge >> 3));
                m.maxY = Math.max(m.maxY, h + 1);

                // 平頂：往東合併同高、同色（含過渡後的）的格子
                int end = i + 1;
                while (end < CELLS) {
                    int q = (j + 1) * W + end + 1;
                    if (s.h[q] != h || s.lit[q] != col) break;
                    int pq = parents ? parentIndex(gx0 + end + 1, gz0 + j + 1, gx0, gz0) : -1;
                    int w2 = y8, c2 = col;
                    if (pq >= 0 && s.ph[pq] != NONE) { w2 = (s.ph[pq] + 1) << 3; c2 = s.plit[pq]; }
                    if (w2 != w8 || c2 != col2) break;
                    end++;
                }
                int x0 = i * side, x1 = end * side, z0 = j * side, z1 = z0 + side;
                quad(s, x0, z0, x0, z1, x1, z1, x1, z0, y8, y8, w8, w8, col, col2);

                // 每一格的四道側牆（合併過的平頂上每格各自做）
                for (int k = i; k < end; k++) {
                    int oc = (j + 1) * W + k + 1;
                    walls(s, oc, k, j, side, edge, parents, gx0, gz0, h, y8, w8, col2, m);
                }
                i = end;
            }
        }
        if (s.quads == 0) return null;
        m.quads = s.quads;
        s.out.flip();
        m.data = MemoryUtil.memAlloc(s.out.remaining());
        m.data.put(s.out).flip();
        return m;
    }

    private static int parentIndex(int gx, int gz, int gx0, int gz0) {
        return (Math.floorDiv(gz, 2) - Math.floorDiv(gz0, 2)) * PW + (Math.floorDiv(gx, 2) - Math.floorDiv(gx0, 2));
    }

    /** 這一格（W 座標的索引 oc，格子座標 k, j）的側牆；磚塊邊界多一道裙牆（不管鄰居高低）。 */
    private static void walls(Scratch s, int oc, int k, int j, int side, int edge, boolean parents, int gx0, int gz0,
                              int h, int y8, int w8, int col2, Mesh m) {
        int col = s.lit[oc];
        int x0 = k * side, x1 = x0 + side, z0 = j * side, z1 = z0 + side;
        for (int d = 0; d < 4; d++) {
            int no, gx, gz;
            switch (d) {
                case 0 -> { no = oc + 1; gx = k + 1; gz = j; }
                case 1 -> { no = oc - 1; gx = k - 1; gz = j; }
                case 2 -> { no = oc + W; gx = k; gz = j + 1; }
                default -> { no = oc - W; gx = k; gz = j - 1; }
            }
            int nh = s.h[no];
            boolean tileEdge = d == 0 ? k == CELLS - 1 : d == 1 ? k == 0 : d == 2 ? j == CELLS - 1 : j == 0;
            int bot = nh == NONE ? y8 - edge : (nh + 1) << 3;
            if (!tileEdge && bot >= y8) continue;           // 鄰居一樣高或更高：沒有側牆
            int wBot = w8;
            if (parents) {
                int np = parentIndex(gx0 + gx + 1, gz0 + gz + 1, gx0, gz0);
                int nph = s.ph[np];
                wBot = nph != NONE ? (nph + 1) << 3 : bot;
            } else wBot = bot;
            if (tileEdge) {
                bot = Math.min(bot, y8) - edge;
                wBot = Math.min(wBot, w8) - edge;
            } else if (nh == NONE) {
                wBot = w8 - edge;
            }
            int cTop = scale(col, SIDE[d]), cBot = scale(col, SIDE[d] * 0.78F);
            int cTop2 = scale(col2, SIDE[d]), cBot2 = scale(col2, SIDE[d] * 0.78F);
            m.minY = Math.min(m.minY, bot >> 3);
            if (s.quads >= MAX_QUADS) return;
            switch (d) {
                case 0 -> vquad(s, x1, z0, x1, z1, y8, bot, w8, wBot, cTop, cBot, cTop2, cBot2);
                case 1 -> vquad(s, x0, z1, x0, z0, y8, bot, w8, wBot, cTop, cBot, cTop2, cBot2);
                case 2 -> vquad(s, x1, z1, x0, z1, y8, bot, w8, wBot, cTop, cBot, cTop2, cBot2);
                default -> vquad(s, x0, z0, x1, z0, y8, bot, w8, wBot, cTop, cBot, cTop2, cBot2);
            }
        }
    }

    /** 一道側牆：上緣 (ax,az)–(bx,bz)。頂、底兩條邊各自的高度與顏色（和過渡後的）。 */
    private static void vquad(Scratch s, int ax, int az, int bx, int bz, int yTop, int yBot, int wTop, int wBot,
                              int cTop, int cBot, int cTop2, int cBot2) {
        put(s, ax, yTop, az, wTop, cTop, cTop2);
        put(s, ax, yBot, az, wBot, cBot, cBot2);
        put(s, bx, yBot, bz, wBot, cBot, cBot2);
        put(s, bx, yTop, bz, wTop, cTop, cTop2);
        s.quads++;
    }

    private static void quad(Scratch s, int ax, int az, int bx, int bz, int cx, int cz, int dx, int dz,
                             int ya, int yb, int wa, int wb, int col, int col2) {
        put(s, ax, ya, az, wa, col, col2);
        put(s, bx, ya, bz, wa, col, col2);
        put(s, cx, ya, cz, wa, col, col2);
        put(s, dx, ya, dz, wa, col, col2);
        s.quads++;
    }

    private static void put(Scratch s, int x, int y, int z, int w, int col, int col2) {
        ByteBuffer b = s.out;
        b.putShort((short) x).putShort((short) clamp16(y)).putShort((short) z).putShort((short) clamp16(w));
        b.put((byte) (col >> 16)).put((byte) (col >> 8)).put((byte) col).put((byte) 255);
        b.put((byte) (col2 >> 16)).put((byte) (col2 >> 8)).put((byte) col2).put((byte) 0);
    }

    private static int clamp16(int v) {
        return Math.max(-32768, Math.min(32767, v));
    }

    /** 顏色乘一個係數（每個頻道夾到 255）。 */
    static int scale(int rgb, float f) {
        int r = Math.min(255, (int) (((rgb >> 16) & 0xFF) * f)), g = Math.min(255, (int) (((rgb >> 8) & 0xFF) * f)),
                b = Math.min(255, (int) ((rgb & 0xFF) * f));
        return (r << 16) | (g << 8) | b;
    }

    // ------------------------------------------------------------------------------------------------ 取樣

    /** 把視窗（左上角格子座標 gx0, gz0，邊長 w）填進高度與顏色；回傳有沒有已知的格子。 */
    private static boolean fill(int level, int gx0, int gz0, int w, short[] h, int[] c, MapStore.Region[] regs, LandLod[] lods,
                                int rBaseX, int rBaseZ, int rw) {
        boolean any = false;
        int known = 0;
        if (level == 0) {
            for (int j = 0; j < w; j++) {
                for (int i = 0; i < w; i++) {
                    int wx = gx0 + i, wz = gz0 + j, o = j * w + i;
                    int rx = wx >> 9, rz = wz >> 9;
                    MapStore.Region r = region(regs, rx - rBaseX, rz - rBaseZ, rw);
                    h[o] = NONE;
                    if (r == null) continue;
                    long[] t = r.terrain[((wz & 511) >> 4) * MapStore.REGION_CHUNKS + ((wx & 511) >> 4)];
                    if (t == null) continue;
                    long v = t[(wz & 15) * 16 + (wx & 15)];
                    if ((v >>> 48) == 0L) continue;
                    h[o] = (short) ((int) (v & 0xFFFF) - 32768);
                    c[o] = LandLod.colourOf(v);
                    any = true;
                    known++;
                }
            }
            SCRATCH.get().known = known;
            return any;
        }
        int n = 512 >> level;
        for (int j = 0; j < w; j++) {
            int gz = gz0 + j, rz = Math.floorDiv(gz, n), lz = Math.floorMod(gz, n);
            for (int i = 0; i < w; i++) {
                int gx = gx0 + i, rx = Math.floorDiv(gx, n), lx = Math.floorMod(gx, n), o = j * w + i;
                h[o] = NONE;
                int ix = rx - rBaseX, iz = rz - rBaseZ;
                if (ix < 0 || iz < 0 || ix >= rw || iz >= rw) continue;
                LandLod lod = lods[iz * rw + ix];
                if (lod == null) continue;
                int q = lz * n + lx;
                short y = lod.h[level][q];
                if (y == NONE) continue;
                h[o] = y;
                c[o] = lod.c[level][q];
                any = true;
            }
        }
        return any;
    }

    private static MapStore.Region region(MapStore.Region[] regs, int ix, int iz, int rw) {
        return ix < 0 || iz < 0 || ix >= rw || iz >= rw ? null : regs[iz * rw + ix];
    }

    // ------------------------------------------------------------------------------------------------ 光照

    /** 烘焙每一格頂面的顏色：坡度（固定光源）、旁邊更高格子的遮蔽；水面不打光。 */
    private static void light(short[] h, int[] c, int[] lit, int w, int side) {
        float grad = 1.0F / (2.0F * side), inv = 1.0F / side;
        Arrays.fill(lit, 0);
        for (int j = 0; j < w; j++) {
            for (int i = 0; i < w; i++) {
                int o = j * w + i;
                int y = h[o];
                if (y == NONE) continue;
                int col = c[o] & 0xFFFFFF;
                if ((c[o] & (1 << 24)) != 0) { lit[o] = col; continue; }
                int e = i + 1 < w && h[o + 1] != NONE ? h[o + 1] : y, ww = i > 0 && h[o - 1] != NONE ? h[o - 1] : y;
                int ss = j + 1 < w && h[o + w] != NONE ? h[o + w] : y, nn = j > 0 && h[o - w] != NONE ? h[o - w] : y;
                float dx = (e - ww) * grad, dz = (ss - nn) * grad;
                float nd = (-dx * LX + LY - dz * LZ) / (float) Math.sqrt(dx * dx + dz * dz + 1.0F);
                float l = 1.0F + (nd / LY - 1.0F) * 0.8F;
                // 旁邊（四邊 + 斜角）更高的格子遮住的天空
                int up = 0;
                for (int b = -1; b <= 1; b++) {
                    for (int a = -1; a <= 1; a++) {
                        if ((a | b) == 0 || i + a < 0 || i + a >= w || j + b < 0 || j + b >= w) continue;
                        int hh = h[o + b * w + a];
                        if (hh == NONE) continue;
                        up = Math.max(up, hh - y - ((a & b) != 0 ? 1 : 0));
                    }
                }
                float ao = 1.0F - Math.min(0.34F, (float) Math.sqrt(up * inv) * 0.11F);
                lit[o] = scale(col, Math.max(0.5F, Math.min(1.22F, l)) * ao);
            }
        }
    }
}
