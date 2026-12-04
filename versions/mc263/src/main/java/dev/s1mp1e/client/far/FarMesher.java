package dev.s1mp1e.client.far;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import dev.s1mp1e.client.minimap.FarMap;
import dev.s1mp1e.client.minimap.LandLod;
import dev.s1mp1e.client.minimap.SeedStore;
import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryUtil;

/**
 * 遠景磚塊的網格（背景執行緒建）：65 x 65 個頂點的平滑高度圖，頂點在格子的角上（角的高度 = 周圍四格的平均），
 * 所以粗一級的網格（每格兩倍大）的角剛好落在細一級的角上；每個頂點同時帶「粗一級的表面在這裡的高度與坡度」，頂點著色器依距離
 * 平滑變過去，換級不跳、接縫對得上。外加四邊往下垂的裙邊，遮住剩下的接縫。
 */
public final class FarMesher {
    private FarMesher() {
    }

    /** 每邊格數、頂點數。 */
    public static final int N = 64, V = N + 1;
    /** 每頂點 16 位元組：x、y·8、z、粗一級的 y·8（short）；顏色（RGBA8，a = 水）；坡度（SNORM8 x 4：自己的 x、z，粗一級的 x、z）。 */
    public static final int VERTEX_BYTES = 16;
    public static final int VERTICES = V * V + 4 * V;
    public static final int INDICES = N * N * 6 + 4 * N * 6;
    /** 坡度的範圍（格／格）。 */
    public static final float SLOPE_RANGE = 4.0F;

    public static final VertexFormat FORMAT = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGBA16_SINT)
            .addAttribute("Color", GpuFormat.RGBA8_UNORM)
            .addAttribute("Slope", GpuFormat.RGBA8_SNORM)
            .build();

    /** 一塊建好的網格。 */
    public static final class Mesh {
        public final ByteBuffer data;
        public final int minY, maxY;
        /** 最細一級（4 方塊一格）才有：64 x 64 個角的地面高度（水的地方是水底）與樹冠（RG16），遠景著色器拿它把表面切成方塊。 */
        public final ByteBuffer heights;

        Mesh(ByteBuffer data, int minY, int maxY, ByteBuffer heights) {
            this.data = data;
            this.minY = minY;
            this.maxY = maxY;
            this.heights = heights;
        }

        public void free() {
            MemoryUtil.memFree(data);
            if (heights != null) MemoryUtil.memFree(heights);
        }
    }

    /** 高度貼圖的編碼：R = (y + 128) x 64，G = 樹冠高度（格 x 4）/ 63。 */
    private static ByteBuffer heightTexels(float[] cell, int[] col, int w) {
        float[] g = new float[w * w];
        for (int q = 0; q < g.length; q++) {
            int k = col[q];
            // 水：頂面減去水深（由「水底看得到多少」反推：vis = e^(-0.22 深)）
            g[q] = ((k >>> 24) & 1) != 0 ? cell[q] - Math.max(1.0F, (float) (Math.log(127.0 / Math.max(1, (k >>> 25) & 127)) / 0.22)) : cell[q];
        }
        ByteBuffer t = MemoryUtil.memAlloc(N * N * 4);
        for (int j = 0; j < N; j++) {
            for (int i = 0; i < N; i++) {
                int a = (j - 1 + 2) * w + (i - 1 + 2);
                float y = corner(g, col, a, w);
                int can = 0;
                for (int k : new int[] {col[a], col[a + 1], col[a + w], col[a + w + 1]}) if (((k >>> 24) & 1) == 0 && (k & (1 << 25)) == 0) can += (k >>> 26) & 63;
                t.putShort((short) Math.max(0, Math.min(65535, Math.round((y + 128.0F) * 64.0F))));
                t.putShort((short) Math.max(0, Math.min(65535, Math.round(can * 0.25F / 63.0F * 65535.0F))));
            }
        }
        t.flip();
        return t;
    }

    /** 整塊共用的索引（每一塊的排列一樣）。 */
    public static ByteBuffer indices() {
        ByteBuffer b = MemoryUtil.memAlloc(INDICES * 4);
        for (int j = 0; j < N; j++) {
            for (int i = 0; i < N; i++) {
                int a = j * V + i, e = a + 1, f = a + V + 1, g = a + V;
                // 對角線 a–f：粗一級的四邊形也是同一個方向，奇奇頂點（兩級之間）才對得上
                b.putInt(a).putInt(e).putInt(f).putInt(a).putInt(f).putInt(g);
            }
        }
        int s = V * V;
        for (int side = 0; side < 4; side++) {
            for (int i = 0; i < N; i++) {
                int t0 = edge(side, i), t1 = edge(side, i + 1), d0 = s + side * V + i, d1 = d0 + 1;
                b.putInt(t0).putInt(t1).putInt(d1).putInt(t0).putInt(d1).putInt(d0);
            }
        }
        b.flip();
        return b;
    }

    private static int edge(int side, int i) {
        return switch (side) {
            case 0 -> i;                   // z = 0
            case 1 -> N * V + i;           // z = N
            case 2 -> i * V;               // x = 0
            default -> i * V + N;          // x = N
        };
    }

    /** 要用到的區域是不是都有資料（多粗都行）；同時回傳區域版本合起來的指紋，沒齊就 0。 */
    public static long coverage(int level, int tx, int tz) {
        int r0x = Math.floorDiv(tx * 64 - 2, 512 >> level), r1x = Math.floorDiv(tx * 64 + 65, 512 >> level);
        int r0z = Math.floorDiv(tz * 64 - 2, 512 >> level), r1z = Math.floorDiv(tz * 64 + 65, 512 >> level);
        long hash = 1469598103934665603L;
        for (int rz = r0z; rz <= r1z; rz++) {
            for (int rx = r0x; rx <= r1x; rx++) {
                SeedStore.Entry e = SeedStore.get(rx, rz);
                if (e == null) return 0L;
                hash = (hash ^ (e.version * 31L + rx * 7L + rz)) * 1099511628211L;
            }
        }
        if (level < LandLod.LEVELS - 1) {
            int cs = 512 >> (level + 1);
            int c0x = Math.floorDiv(tx * 32 - 2, cs), c1x = Math.floorDiv(tx * 32 + 33, cs);
            int c0z = Math.floorDiv(tz * 32 - 2, cs), c1z = Math.floorDiv(tz * 32 + 33, cs);
            for (int rz = c0z; rz <= c1z; rz++) {
                for (int rx = c0x; rx <= c1x; rx++) if (SeedStore.get(rx, rz) == null) return 0L;
            }
        }
        return hash == 0L ? 1L : hash;
    }

    // ------------------------------------------------------------------------------------------------ 讀格子

    /**
     * 讀一塊格子（這一級，全球格座標 gx0.. 起 w x w 格）到 h（方塊頂面的 y）與 c；有區域完全沒資料就回 false。
     * 區域的資料比這一級粗（還沒補細、或本來就只算到粗的）就拿那一格蓋到的粗格子（同一份資料，只是重複），磚塊先建得起來。
     */
    /** 診斷：從地圖蓋過的格數、其中是建築的。 */
    public static volatile long mapCells, mapBuilt;

    private static boolean fetch(int level, int gx0, int gz0, int w, float[] h, int[] c, FarMap.Cover map) {
        int shift = 9 - level, mask = (1 << shift) - 1;
        LandLod lod = null, mapLod = null;
        int up = 0;
        int rx0 = Integer.MIN_VALUE, rz0 = Integer.MIN_VALUE;
        for (int j = 0; j < w; j++) {
            int gz = gz0 + j, rz = gz >> shift, lz = gz & mask;
            for (int i = 0; i < w; i++) {
                int gx = gx0 + i, rx = gx >> shift, lx = gx & mask;
                if (rx != rx0 || rz != rz0) {
                    SeedStore.Entry e = SeedStore.get(rx, rz);
                    if (e == null) return false;
                    lod = e.lod;
                    up = Math.max(0, e.base - level);
                    rx0 = rx;
                    rz0 = rz;
                    mapLod = map == null ? null : map.lod(rx, rz);
                    if (mapLod != null && mapLod.h[level] == null) mapLod = null;
                }
                int lv = level + up;
                int o = (lz >> up) * (1 << (shift - up)) + (lx >> up);
                int q = j * w + i;
                h[q] = lod.h[lv][o] + 1.0F;
                c[q] = lod.c[lv][o];
                // 走過的地方：用地圖記下來的真正高度（樹、建築都在裡面）；人工材質連顏色也用，天然地面照舊用種子那邊的生態域顏色
                if (mapLod != null) {
                    int om = lz * (1 << shift) + lx;
                    short mh = mapLod.h[level][om];
                    if (mh != LandLod.NONE) {
                        mapCells++;
                        if ((mapLod.c[level][om] & (1 << 25)) != 0) mapBuilt++;
                        int mc = mapLod.c[level][om];
                        if ((mc & (1 << 24)) != 0) {
                            // 水：高度是水面；顏色用種子那邊的水色（那邊也當水的話），不然預設
                            h[q] = mh + 1.0F;
                            if ((c[q] & (1 << 24)) == 0) c[q] = 0x3F76E4 | (1 << 24) | (20 << 25);
                        } else {
                            h[q] = mh + 1.0F;
                            if ((mc & (1 << 25)) != 0) c[q] = shade(mc, 0.82F) | (1 << 25);   // bit25（陸地）= 建築
                            else if ((c[q] & (1 << 24)) != 0) c[q] = 0xDACDA0;       // 種子說是水，實際是陸地（填海、沙洲）：沙色
                        }
                    }
                }
            }
        }
        return true;
    }

    // ------------------------------------------------------------------------------------------------ 建

    /** 建 (level, tx, tz) 這一塊；資料沒齊回 null。 */
    public static Mesh build(int level, int tx, int tz, FarMap.Cover map) {
        int s = 1 << level;
        int w = 68;                                        // 格子 -2..65
        float[] cell = new float[w * w];
        int[] col = new int[w * w];
        if (!fetch(level, tx * 64 - 2, tz * 64 - 2, w, cell, col, map)) return null;
        // 角的高度：角 (i, j) 周圍四格 (i-1..i, j-1..j) 的平均；角 -1..65
        int cw = 67;
        float[] ch = new float[cw * cw];
        for (int j = -1; j <= 65; j++) {
            for (int i = -1; i <= 65; i++) {
                int a = (j - 1 + 2) * w + (i - 1 + 2);
                ch[(j + 1) * cw + i + 1] = corner(cell, col, a, w);
            }
        }
        // 粗一級：角 -1..33（粗一級的角 = 細一級的偶數角），再從格子平均
        boolean top = level >= LandLod.LEVELS - 1;
        int pw = 35;
        float[] ph = new float[pw * pw];
        if (!top) {
            int qw = 36;                                   // 粗一級的格子 -2..33
            float[] pc = new float[qw * qw];
            int[] pcc = new int[qw * qw];
            if (!fetch(level + 1, tx * 32 - 2, tz * 32 - 2, qw, pc, pcc, map)) return null;
            for (int j = -1; j <= 33; j++) {
                for (int i = -1; i <= 33; i++) {
                    int a = (j - 1 + 2) * qw + (i - 1 + 2);
                    ph[(j + 1) * pw + i + 1] = corner(pc, pcc, a, qw);
                }
            }
        }
        ByteBuffer b = MemoryUtil.memAlloc(VERTICES * VERTEX_BYTES);
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        float inv = 1.0F / (2.0F * s), pinv = 1.0F / (4.0F * s);
        float skirt = 6.0F + 5.0F * (float) Math.sqrt(s);
        for (int pass = 0; pass < 5; pass++) {
            // pass 0 = 網格；1–4 = 四邊的裙邊
            int count = pass == 0 ? V * V : V;
            for (int q = 0; q < count; q++) {
                int i, j;
                if (pass == 0) {
                    i = q % V;
                    j = q / V;
                } else {
                    int e = edge(pass - 1, q);
                    i = e % V;
                    j = e / V;
                }
                int o = (j + 1) * cw + i + 1;
                float y = ch[o];
                float sx = (ch[o + 1] - ch[o - 1]) * inv, sz = (ch[o + cw] - ch[o - cw]) * inv;
                float py = y, psx = sx, psz = sz;
                if (!top) {
                    // 粗一級的表面在這個點的高度：角 (i / 2)、奇數在中間（沿格子的對角線 a–f 內插，同粗一級的三角形）
                    int I = i >> 1, J = j >> 1, oi = i & 1, oj = j & 1;
                    int p00 = (J + 1) * pw + I + 1;
                    float v00 = ph[p00], v10 = ph[p00 + oi], v01 = ph[p00 + oj * pw], v11 = ph[p00 + oi + oj * pw];
                    if (oi == 1 && oj == 1) py = 0.5F * (v00 + v11);
                    else if (oi == 1) py = 0.5F * (v00 + v10);
                    else if (oj == 1) py = 0.5F * (v00 + v01);
                    else py = v00;
                    // 粗一級的坡度：同一個角附近的中央差分
                    psx = (ph[p00 + 1] - ph[p00 - 1]) * pinv;
                    psz = (ph[p00 + pw] - ph[p00 - pw]) * pinv;
                }
                float drop = pass == 0 ? 0.0F : skirt;
                int a = (j - 1 + 2) * w + (i - 1 + 2);
                int c0 = col[a], c1 = col[a + 1], c2 = col[a + w], c3 = col[a + w + 1];
                // 旁邊有建築的角：顏色用建築的（不和草地平均成髒色）
                int[] cc = {c0, c1, c2, c3};
                int bn = 0, br = 0, bg = 0, bb = 0;
                for (int k : cc) {
                    if ((k & (1 << 24)) == 0 && (k & (1 << 25)) != 0) { bn++; br += k >> 16 & 255; bg += k >> 8 & 255; bb += k & 255; }
                }
                if (bn > 0) {
                    int mix = ((br / bn) << 16) | ((bg / bn) << 8) | (bb / bn);
                    for (int z = 0; z < 4; z++) if ((cc[z] & (1 << 24)) == 0 && (cc[z] & (1 << 25)) == 0) cc[z] = mix;
                    c0 = cc[0];
                    c1 = cc[1];
                    c2 = cc[2];
                    c3 = cc[3];
                }
                int water = ((c0 >>> 24) & 1) + ((c1 >>> 24) & 1) + ((c2 >>> 24) & 1) + ((c3 >>> 24) & 1);
                // 顏色只取這個角屬於的那一類（水過半 = 水的格子，不然 = 陸地的格子）：岸邊的陸地才不會染上水的藍色
                int wet = water >= 2 ? 1 : 0, r = 0, g = 0, bl = 0, nc = 0;
                for (int k : new int[] {c0, c1, c2, c3}) {
                    if (((k >>> 24) & 1) != wet) continue;
                    r += k >> 16 & 255;
                    g += k >> 8 & 255;
                    bl += k & 255;
                    nc++;
                }
                r /= nc;
                g /= nc;
                bl /= nc;
                int visSum = 0;
                if (water > 0) {
                    visSum += ((c0 >>> 24) & 1) != 0 ? (c0 >>> 25) & 127 : 0;
                    visSum += ((c1 >>> 24) & 1) != 0 ? (c1 >>> 25) & 127 : 0;
                    visSum += ((c2 >>> 24) & 1) != 0 ? (c2 >>> 25) & 127 : 0;
                    visSum += ((c3 >>> 24) & 1) != 0 ? (c3 >>> 25) & 127 : 0;
                    visSum /= water;
                }
                // （a = 160 + 看得到多少 x 95：和陸地 0 之間內插，過 0.31 才算水；0.63 以上才是純水的顏色）
                int builtN = 0;
                for (int k : new int[] {c0, c1, c2, c3}) if ((k & (1 << 24)) == 0 && (k & (1 << 25)) != 0) builtN++;
                // 建築（bit25）：a = 52（著色器看它決定不要塗成岩石懸崖）；緊鄰水面的建築角還是算建築，牆頂的顏色才不會變成水色
                int can = 0;
                for (int k : new int[] {c0, c1, c2, c3}) if (((k >>> 24) & 1) == 0 && (k & (1 << 25)) == 0) can += (k >>> 26) & 63;
                // 陸地 0；樹林 1–24（樹冠高度，8 格以上就是 24）；建築 52；水 160 以上
                int alpha = builtN > 0 ? 52 : water >= 2 ? 160 + Math.round(visSum / 127.0F * 95.0F) : Math.min(24, Math.round(can * (24.0F / (4.0F * 32.0F))));
                b.putShort((short) (i * s)).putShort(q8(y - drop)).putShort((short) (j * s)).putShort(q8(py - drop));
                b.put((byte) r).put((byte) g).put((byte) bl).put((byte) alpha);
                b.put(sn(sx)).put(sn(sz)).put(sn(psx)).put(sn(psz));
                if (pass == 0) {
                    minY = Math.min(minY, (int) Math.floor(Math.min(y, py)));
                    maxY = Math.max(maxY, (int) Math.ceil(Math.max(y, py)));
                }
            }
        }
        b.flip();
        return new Mesh(b, minY - (int) skirt, maxY + 1, level == SeedStore.FINE ? heightTexels(cell, col, w) : null);
    }

    /** 一個角的高度：周圍四格的平均；有建築的格子（bit25）就取其中最高的——塔樓、房子的牆才是陡的，不會被抹成一座土丘。 */
    private static float corner(float[] h, int[] c, int a, int w) {
        float avg = 0.25F * (h[a] + h[a + 1] + h[a + w] + h[a + w + 1]);
        float top = Float.NEGATIVE_INFINITY;
        int n = 0;
        int[] at = {a, a + 1, a + w, a + w + 1};
        for (int k : at) {
            if ((c[k] & (1 << 24)) == 0 && (c[k] & (1 << 25)) != 0) {
                top = Math.max(top, h[k]);
                n++;
            }
        }
        return n == 0 ? avg : Math.max(avg, top);
    }

    private static int shade(int rgb, float k) {
        return (Math.round(((rgb >> 16) & 0xFF) * k) << 16) | (Math.round(((rgb >> 8) & 0xFF) * k) << 8) | Math.round((rgb & 0xFF) * k);
    }

    private static short q8(float y) {
        return (short) Math.max(-32000, Math.min(32000, Math.round(y * 8.0F)));
    }

    private static byte sn(float v) {
        return (byte) Math.max(-127, Math.min(127, Math.round(v / SLOPE_RANGE * 127.0F)));
    }
}
