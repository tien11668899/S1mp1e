package dev.s1mp1e.client.real.vox;

/**
 * S1mp1e 體素遠景：一個 LOD 區段 → 給 GPU 的磚（一串 uint，放進 texel buffer；voxfar.fsh 照這個讀）。版面和近處的體素磚
 * （bricks.BrickBuilder）幾乎一樣，多了級數：
 * <pre>
 *   [0]      看得到的格子的包圍盒 x0 y0 z0 x1 y1 z1（各 4 位，格子單位）
 *   [1]、[6] 每 4x4 根柱子一組（4 x 4 組）的最高點（2026-12-13）：組 g = (z/4)·4 + x/4，4 位一組（0 = 這組沒有看得到的格子、
 *            否則 min(15, 最高那格 − 包圍盒底 + 1)，15 = 到包圍盒頂）；[1] 是第 0..7 組、[6] 是第 8..15 組。視線幾乎平貼地面時，
 *            一路高過那幾組的就整段跳過，不必一格一格走      [2..4] 區段原點（世界座標，方塊）      [5] 紀錄從哪裡開始
 *   [7]      級數 L（一格 = 2^L 方塊）
 *   [8..135] 看得到的格子的遮罩（4096 位；格子 v = y·256 + z·16 + x，第 v/32 個字的第 v%32 位）
 *   [136..199] 前綴：遮罩第 i 個字之前有幾個 1（兩個 16 位一個字）
 *   [200..]  調色盤（每筆 4 個，VoxPalette.entry）
 *   [紀錄]   每個看得到的格子兩個字：
 *            A = 調色盤編號 | 天空光 &lt;&lt; 8 | 方塊光（水：水深代碼）&lt;&lt; 12 | 色調 RGB565 &lt;&lt; 16（平均色的格子：頂面的平均色）
 *            B = 樣子（VoxSection.look：側面平均色、頂面／側面的角落陰影、填滿幾成、平均色有效）
 * </pre>
 * 看得到 = 實心或水、六個鄰居（跨區段的看鄰區段；沒有資料 = 空氣）至少一個是空氣、而且露出來那面照得到天空
 * （天空光 0 的是洞穴：從遠處看不到）。水把下面的海床蓋住（水當不透明的面畫，水深記在紀錄裡給著色器算顏色）。
 */
final class VoxBrick {
    private VoxBrick() {
    }

    static final int HDR = 8, MASK = 128, PREFIX = 64, PAL = HDR + MASK + PREFIX;

    private static final class Scratch {
        final long[] vis = new long[64];
        final int[] palIds = new int[256];
        final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap palIndex = new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
        final int[] rec = new int[8192];
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    /** nb：鄰區段（−x, +x, −y, +y, −z, +z），null = 沒有資料（當空氣）。回傳 null = 這一段沒有看得到的格子。 */
    static int[] build(VoxSection s, VoxSection[] nb, VoxPalette pal, int level, int sx, int sy, int sz) {
        Scratch sc = SCRATCH.get();
        java.util.Arrays.fill(sc.vis, 0L);
        sc.palIndex.clear();
        sc.palIndex.defaultReturnValue(-1);
        int n = 0, x0 = 16, y0 = 16, z0 = 16, x1 = -1, y1 = -1, z1 = -1;
        int palN = 0;
        int vs = 1 << level;
        // 只看有紀錄的格子（看得到的一定有紀錄：露出來或在邊上）
        for (int w = 0; w < VoxSection.WORDS; w++) {
            long rw = s.rec[w];
            while (rw != 0L) {
                int b = Long.numberOfTrailingZeros(rw);
                rw &= rw - 1L;
                int v = (w << 6) | b;
                boolean solid = s.isSolid(v);
                if (!solid && !s.isWater(v)) continue;
                int r = s.rank(v);
                int light = s.light[r] & 0xFF;
                if ((light >>> 4) == 0) continue;                 // 洞穴裡（照不到天空）
                int x = v & 15, y = v >>> 8, z = (v >>> 4) & 15;
                if (!exposed(s, nb, x, y, z)) continue;
                int id = s.ids[r];
                int pi = sc.palIndex.get(id);
                if (pi < 0) {
                    if (palN >= 255) continue;                    // 一個區段 255 種以上：多出來的不畫（極少）
                    pi = palN;
                    sc.palIds[palN++] = id;
                    sc.palIndex.put(id, pi);
                }
                int sky = light >>> 4, blk = light & 15;
                if (!solid) blk = waterDepthCode(s, nb, x, y, z, vs);
                int tint = s.tint[r] & 0xFFFF;
                if (tint == 0) tint = 0xFFFF;
                sc.vis[w] |= 1L << b;
                int look = s.look[r];
                sc.rec[2 * n] = pi | (sky << 8) | (blk << 12) | (tint << 16);
                sc.rec[2 * n + 1] = look == 0 ? VoxSection.LOOK_DEFAULT : look;
                n++;
                x0 = Math.min(x0, x);
                y0 = Math.min(y0, y);
                z0 = Math.min(z0, z);
                x1 = Math.max(x1, x);
                y1 = Math.max(y1, y);
                z1 = Math.max(z1, z);
            }
        }
        if (n == 0) return null;
        int recOff = PAL + palN * 4;
        int[] out = new int[recOff + 2 * n];
        out[0] = x0 | (y0 << 4) | (z0 << 8) | (x1 << 12) | (y1 << 16) | (z1 << 20);
        int[] gMax = new int[16];
        java.util.Arrays.fill(gMax, -1);
        for (int w = 0; w < 64; w++) {
            long vw = sc.vis[w];
            while (vw != 0L) {
                int b = Long.numberOfTrailingZeros(vw);
                vw &= vw - 1L;
                int v = (w << 6) | b;
                int g = ((((v >>> 4) & 15) >> 2) << 2) | ((v & 15) >> 2);
                gMax[g] = Math.max(gMax[g], v >>> 8);
            }
        }
        long groups = 0L;
        for (int g = 0; g < 16; g++) {
            long val = gMax[g] < 0 ? 0 : Math.min(15, gMax[g] - y0 + 1);
            groups |= val << (4 * g);
        }
        out[1] = (int) groups;
        out[2] = sx * 16 * vs;
        out[3] = sy * 16 * vs;
        out[4] = sz * 16 * vs;
        out[5] = recOff;
        out[6] = (int) (groups >>> 32);
        out[7] = level;
        int acc = 0;
        for (int i = 0; i < MASK; i++) {
            long lw = sc.vis[i >> 1];
            int word = (i & 1) == 0 ? (int) lw : (int) (lw >>> 32);
            out[HDR + i] = word;
            if ((i & 1) == 0) out[HDR + MASK + (i >> 1)] = acc;
            else out[HDR + MASK + (i >> 1)] |= acc << 16;
            acc += Integer.bitCount(word);
        }
        for (int i = 0; i < palN; i++) System.arraycopy(pal.entry(sc.palIds[i]), 0, out, PAL + i * 4, 4);
        // 紀錄照遮罩的順序（上面就是照 v 由小到大放的）
        System.arraycopy(sc.rec, 0, out, recOff, 2 * n);
        return out;
    }

    /**
     * 這一格有沒有一面露出來。實心：鄰居是空氣、或只填了一部分的實心（水不算：水當成不透明的面畫，海床的顏色記在水面那一格裡——
     * 2026-12-13 試過讓海床也露出來，水磚的盒子變成一路到海底的高盒子，遠景貴了一倍）；水：鄰居是空氣或只填了一部分的實心。
     */
    private static boolean exposed(VoxSection s, VoxSection[] nb, int x, int y, int z) {
        boolean solid = s.isSolid(VoxSection.index(x, y, z));
        return air(s, nb, x - 1, y, z, solid) || air(s, nb, x + 1, y, z, solid) || air(s, nb, x, y - 1, z, solid)
                || air(s, nb, x, y + 1, z, solid) || air(s, nb, x, y, z - 1, solid) || air(s, nb, x, y, z + 1, solid);
    }

    private static boolean air(VoxSection s, VoxSection[] nb, int x, int y, int z, boolean fromSolid) {
        VoxSection t = s;
        if (x < 0) { t = nb[0]; x = 15; }
        else if (x > 15) { t = nb[1]; x = 0; }
        else if (y < 0) { t = nb[2]; y = 15; }
        else if (y > 15) { t = nb[3]; y = 0; }
        else if (z < 0) { t = nb[4]; z = 15; }
        else if (z > 15) { t = nb[5]; z = 0; }
        if (t == null) return true;
        int v = VoxSection.index(x, y, z);
        if (t.isSolid(v)) return !t.isFullSolid(v);
        return !t.isWater(v);
    }

    /** 水面這一格往下有幾格水（到海床），換成 4 位的代碼：水深（方塊）≈ (代碼 / 2)²，最深約 56 格。 */
    private static int waterDepthCode(VoxSection s, VoxSection[] nb, int x, int y, int z, int vs) {
        int cells = 1;
        VoxSection t = s;
        int yy = y - 1;
        while (cells < 32) {
            if (yy < 0) {
                if (t != s) break;                               // 只往下多看一個區段
                t = nb[2];
                if (t == null) break;
                yy = 15;
            }
            if (!t.isWater(VoxSection.index(x, yy, z))) break;
            cells++;
            yy--;
        }
        double blocks = cells * (double) vs;
        return (int) Math.min(15L, Math.round(2.0 * Math.sqrt(blocks)));
    }
}
