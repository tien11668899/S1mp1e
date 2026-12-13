package dev.s1mp1e.client.real.vox;

/**
 * S1mp1e 體素遠景：降級——細一級的 2 x 2 x 2 格合成粗一級的一格。
 * <ul>
 *   <li>八格裡有實心 → 實心（保守：粗的地表不會比細的低，兩級交界不會破洞；遠處的房子、樹幹不會不見）。例外：上面那一層有水、
 *       沒有實心（水面底下是海床）→ 水——不然淺海、河、沼澤一降級全變成陸地。</li>
 *   <li>但是「保守」會讓細的東西膨脹（一格寬的白樺樹幹在粗一級變成兩格、四格寬的白柱子；地表一律墊高到格子的頂）。所以另外記
 *       這一格被填滿幾成（2026-12-13）：側面看的（體積的比例）、從上面看的（有東西的柱子佔幾成）。畫的時候照視線的斜度取其中一個，
 *       那個比例的視線停在這一格，其餘穿過去（voxfar.fsh，每幀換一組亂數，時間累積後就是平均）——樹幹照它真的粗細淡進背景，
 *       地表看起來在真正的平均高度。</li>
 *   <li>顏色：頂面 = 每根小柱子最上面那格的頂面顏色平均，側面 = 實心格子的側面顏色平均（線性空間；方塊在遠處的顏色是貼圖的
 *       mip 4 乘生態域的色調）——一格有四成樹冠、六成草地就是兩者混合的顏色，不再挑一種方塊代表整格（遠處森林的棋盤格）。
 *       代表的方塊照舊挑（上層的實心、最多的那種），只用它的旗標（樹葉、發光、岩漿、材質）。</li>
 *   <li>光：露出來的格子的天空光照填滿的比例平均（樹冠下的地面暗一點），方塊光取最大；角落陰影照顏色的權重平均。</li>
 * </ul>
 */
final class VoxMip {
    private VoxMip() {
    }

    /**
     * 重算父區段裡 x px0..px1、z pz0..pz1（全部 16 層 y）的格子。c：八個子區段（子區段 (cx, cy, cz) 在 c[(cy·2 + cz)·2 + cx]），
     * null = 全是空氣。
     */
    static void mip(VoxSection.Dense p, VoxSection.Dense[] c, int px0, int px1, int pz0, int pz1, VoxPalette pal) {
        for (int py = 0; py < 16; py++) {
            int cy = py >> 3, by = (py & 7) << 1;
            for (int pz = pz0; pz <= pz1; pz++) {
                int cz = pz >> 3, bz = (pz & 7) << 1;
                for (int px = px0; px <= px1; px++) {
                    int cx = px >> 3, bx = (px & 7) << 1;
                    VoxSection.Dense d = c[(cy * 2 + cz) * 2 + cx];
                    int pv = (py << 8) | (pz << 4) | px;
                    if (d == null) {
                        p.kind[pv] = VoxPalette.AIR;
                        p.id[pv] = 0;
                        p.light[pv] = 0;
                        p.tint[pv] = 0;
                        p.look[pv] = 0;
                        continue;
                    }
                    combine(d, bx, by, bz, p, pv, pal);
                }
            }
        }
        for (VoxSection.Dense d : c) if (d != null) p.src |= d.src;
    }

    private static final ThreadLocal<int[]> CAND = ThreadLocal.withInitial(() -> new int[8]);
    private static final float[] LIN = new float[64];

    static {
        for (int i = 0; i < 64; i++) {
            double c = i / 63.0;
            LIN[i] = (float) (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
        }
    }

    private static float lin8(int c) {
        double x = c / 255.0;
        return (float) (x <= 0.04045 ? x / 12.92 : Math.pow((x + 0.055) / 1.055, 2.4));
    }

    private static int srgb(float lin, int max) {
        double l = Math.max(0.0, Math.min(1.0, lin));
        double c = l <= 0.0031308 ? l * 12.92 : 1.055 * Math.pow(l, 1.0 / 2.4) - 0.055;
        return (int) Math.round(c * max);
    }

    static short to565(float r, float g, float b) {
        int t = (srgb(r, 31) << 11) | (srgb(g, 63) << 5) | srgb(b, 31);
        return (short) (t == 0 ? 1 : t);
    }

    /** RGB565（sRGB）→ 線性，寫進 out[o..o+2]。 */
    static void from565(int t, float[] out, int o) {
        int r5 = (t >>> 11) & 31, g6 = (t >>> 5) & 63, b5 = t & 31;
        out[o] = LIN[(r5 * 63 + 15) / 31];
        out[o + 1] = LIN[g6];
        out[o + 2] = LIN[(b5 * 63 + 15) / 31];
    }

    private static final ThreadLocal<float[]> COL = ThreadLocal.withInitial(() -> new float[6]);

    /**
     * 一格子格子的頂面、側面顏色（線性，寫進 out[0..2]、out[3..5]）。平均過的（LOOK_AVG）直接讀；第 0 級（或舊資料）照方塊：
     * 貼圖在遠處的顏色 × 那一面吃的生態域色調。
     */
    private static void colours(VoxSection.Dense d, int v, VoxPalette pal, float[] out) {
        int look = d.look[v];
        if ((look & VoxSection.LOOK_AVG) != 0) {
            from565(d.tint[v] & 0xFFFF, out, 0);
            from565(look & 0xFFFF, out, 3);
            return;
        }
        int id = d.id[v];
        int[] a = pal.avg(id > 0 ? id : pal.stone);
        int[] e = pal.entry(id > 0 ? id : pal.stone);
        int t = d.tint[v] & 0xFFFF;
        float tr = 1.0F, tg = 1.0F, tb = 1.0F;
        if (t != 0) {
            float[] tt = new float[3];
            from565(t, tt, 0);
            tr = tt[0];
            tg = tt[1];
            tb = tt[2];
        }
        boolean topT = e.length > 0 && (e[0] & (1 << 24)) != 0, sideT = e.length > 1 && (e[1] & (1 << 24)) != 0;
        int ct = a[0], cs = a[1];
        out[0] = lin8((ct >> 16) & 0xFF) * (topT ? tr : 1.0F);
        out[1] = lin8((ct >> 8) & 0xFF) * (topT ? tg : 1.0F);
        out[2] = lin8(ct & 0xFF) * (topT ? tb : 1.0F);
        out[3] = lin8((cs >> 16) & 0xFF) * (sideT ? tr : 1.0F);
        out[4] = lin8((cs >> 8) & 0xFF) * (sideT ? tg : 1.0F);
        out[5] = lin8(cs & 0xFF) * (sideT ? tb : 1.0F);
    }

    /** 子格子的側面填滿（0..1）、從上面看的填滿（0..1）。沒紀錄的實心（埋著的）當成滿的。 */
    private static float covSide(VoxSection.Dense d, int v) {
        int l = d.look[v];
        return l == 0 ? 1.0F : VoxSection.cov(l) / 15.0F;
    }

    private static float covTop(VoxSection.Dense d, int v) {
        int l = d.look[v];
        return l == 0 ? 1.0F : VoxSection.covTop(l) / 7.0F;
    }

    private static void combine(VoxSection.Dense d, int bx, int by, int bz, VoxSection.Dense p, int pv, VoxPalette pal) {
        int ns = 0, nw = 0;
        boolean topSolid = false, topWater = false;
        for (int dy = 0; dy < 2; dy++) {
            for (int dz = 0; dz < 2; dz++) {
                int row = ((by + dy) << 8) | ((bz + dz) << 4) | bx;
                for (int dx = 0; dx < 2; dx++) {
                    int v = row + dx;
                    byte k = d.kind[v];
                    if (k == VoxPalette.SOLID) {
                        ns++;
                        if (dy == 1) topSolid = true;
                    } else if (k == VoxPalette.WATER) {
                        nw++;
                        if (dy == 1) topWater = true;
                    }
                }
            }
        }
        byte kind;
        if (ns == 0) kind = nw > 0 ? VoxPalette.WATER : VoxPalette.AIR;
        else if (nw > 0 && topWater && !topSolid) kind = VoxPalette.WATER;
        else kind = VoxPalette.SOLID;
        p.kind[pv] = kind;
        if (kind == VoxPalette.AIR) {
            p.id[pv] = 0;
            p.light[pv] = 0;
            p.tint[pv] = 0;
            p.look[pv] = 0;
            return;
        }
        // 代表的方塊：上層優先，同一層裡最多的那種
        int id = kind == VoxPalette.SOLID ? -1 : -2;
        int[] cand = CAND.get();
        for (int dy = 1; dy >= 0 && id < 0; dy--) {
            int n = 0;
            for (int dz = 0; dz < 2; dz++) {
                int row = ((by + dy) << 8) | ((bz + dz) << 4) | bx;
                for (int dx = 0; dx < 2; dx++) {
                    int v = row + dx;
                    if (d.kind[v] == kind && d.id[v] > 0) cand[n++] = d.id[v];
                }
            }
            if (n == 0) continue;
            int best = cand[0], bestN = 0;
            for (int i = 0; i < n; i++) {
                int c = 0;
                for (int j = 0; j < n; j++) if (cand[j] == cand[i]) c++;
                if (c > bestN) {
                    bestN = c;
                    best = cand[i];
                }
            }
            id = best;
        }
        p.id[pv] = id;
        if (kind == VoxPalette.WATER) {
            // 水：光取最大、色調（水色）平均
            int sky = 0, blk = 0, r = 0, g = 0, b = 0, n = 0;
            for (int i = 0; i < 8; i++) {
                int v = ((by + (i >> 2)) << 8) | ((bz + ((i >> 1) & 1)) << 4) | (bx + (i & 1));
                if (d.kind[v] != VoxPalette.WATER) continue;
                int l = d.light[v] & 0xFF;
                sky = Math.max(sky, l >>> 4);
                blk = Math.max(blk, l & 15);
                int t = d.tint[v] & 0xFFFF;
                if (t == 0) continue;
                r += t >>> 11;
                g += (t >>> 5) & 63;
                b += t & 31;
                n++;
            }
            p.light[pv] = (byte) ((sky << 4) | blk);
            p.tint[pv] = n == 0 ? 0 : (short) (((r / n) << 11) | ((g / n) << 5) | (b / n));
            // 海床顏色（有記的水格子平均，線性空間）
            float[] bc = COL.get();
            float br = 0, bg2 = 0, bb2 = 0;
            int bn = 0;
            for (int i = 0; i < 8; i++) {
                int v = ((by + (i >> 2)) << 8) | ((bz + ((i >> 1) & 1)) << 4) | (bx + (i & 1));
                if (d.kind[v] != VoxPalette.WATER || (d.look[v] & VoxSection.LOOK_AVG) == 0) continue;
                from565(d.look[v] & 0xFFFF, bc, 0);
                br += bc[0];
                bg2 += bc[1];
                bb2 += bc[2];
                bn++;
            }
            p.look[pv] = bn == 0 ? VoxSection.LOOK_DEFAULT
                    : VoxSection.LOOK_DEFAULT | (to565(br / bn, bg2 / bn, bb2 / bn) & 0xFFFF) | VoxSection.LOOK_AVG;
            return;
        }
        // ---- 實心：顏色、填滿、光、角落陰影
        float[] col = COL.get();
        float tr = 0, tg = 0, tb = 0, tw = 0, aoT = 0;
        float sr = 0, sg = 0, sb = 0, sw = 0, aoS = 0;
        float skyW = 0, skyS = 0;
        int blk = 0;
        float covS = 0.0F, covT = 0.0F;
        // 每根小柱子（從上面看）
        for (int dz = 0; dz < 2; dz++) {
            for (int dx = 0; dx < 2; dx++) {
                int vTop = ((by + 1) << 8) | ((bz + dz) << 4) | (bx + dx), vBot = (by << 8) | ((bz + dz) << 4) | (bx + dx);
                float cTop = d.kind[vTop] == VoxPalette.SOLID ? covTop(d, vTop) : 0.0F;
                float cBot = d.kind[vBot] == VoxPalette.SOLID ? covTop(d, vBot) : 0.0F;
                covT += 1.0F - (1.0F - cTop) * (1.0F - cBot);
                // 從上面看到的：上面那格（沒擋滿的話下面那格補上剩下的）
                float wTop = cTop, wBot = (1.0F - cTop) * cBot;
                if (wTop > 0.0F && d.id[vTop] > 0) {
                    colours(d, vTop, pal, col);
                    tr += col[0] * wTop;
                    tg += col[1] * wTop;
                    tb += col[2] * wTop;
                    aoT += VoxSection.aoTop(d.look[vTop]) / 15.0F * wTop;
                    tw += wTop;
                }
                if (wBot > 0.0F && d.id[vBot] > 0) {
                    colours(d, vBot, pal, col);
                    tr += col[0] * wBot;
                    tg += col[1] * wBot;
                    tb += col[2] * wBot;
                    aoT += VoxSection.aoTop(d.look[vBot]) / 15.0F * wBot;
                    tw += wBot;
                }
            }
        }
        // 八格（側面、光）
        for (int i = 0; i < 8; i++) {
            int v = ((by + (i >> 2)) << 8) | ((bz + ((i >> 1) & 1)) << 4) | (bx + (i & 1));
            if (d.kind[v] != VoxPalette.SOLID) continue;
            float c = covSide(d, v);
            covS += c;
            if (d.id[v] <= 0) continue;                      // 埋著的：看不到，不算顏色、光
            colours(d, v, pal, col);
            sr += col[3] * c;
            sg += col[4] * c;
            sb += col[5] * c;
            aoS += VoxSection.aoSide(d.look[v]) / 15.0F * c;
            sw += c;
            int l = d.light[v] & 0xFF;
            skyS += (l >>> 4) * c;
            skyW += c;
            blk = Math.max(blk, l & 15);
        }
        // 露出來的子格子一個都沒有（粗一級剛好在邊上、底下都埋著）：天空光當成照得到（它只會在視線穿過上面那格只填一部分的格子時被看到）
        int sky = skyW > 0.0F ? Math.round(skyS / skyW) : 15;
        p.light[pv] = (byte) ((Math.min(15, sky) << 4) | blk);
        if (tw <= 0.0F && sw > 0.0F) {
            tr = sr; tg = sg; tb = sb; tw = sw;
            aoT = aoS;
        }
        if (sw <= 0.0F && tw > 0.0F) {
            sr = tr; sg = tg; sb = tb; sw = tw;
            aoS = aoT;
        }
        if (tw <= 0.0F) {
            // 子格子全都埋著：照代表的方塊
            colours(d, firstSolid(d, bx, by, bz), pal, col);
            tr = col[0]; tg = col[1]; tb = col[2]; tw = 1.0F;
            sr = col[3]; sg = col[4]; sb = col[5]; sw = 1.0F;
            aoT = aoS = 1.0F;
        }
        short top = to565(tr / tw, tg / tw, tb / tw), side = to565(sr / sw, sg / sw, sb / sw);
        int cs = Math.max(1, Math.round(covS / 8.0F * 15.0F)), ct = Math.max(1, Math.round(covT / 4.0F * 7.0F));
        // 有水的格子（岸邊、淺灘的沙洲）：剩下的部分是水不是空氣——讓視線穿過去會看到沒有水蓋著的海床（一塊塊乾的灰色平台），整格照舊畫
        if (nw > 0) {
            cs = 15;
            ct = 7;
        }
        p.tint[pv] = top;
        p.look[pv] = VoxSection.look(side, Math.round(aoT / tw * 15.0F), Math.round(aoS / sw * 15.0F), cs, ct, true);
    }

    private static int firstSolid(VoxSection.Dense d, int bx, int by, int bz) {
        for (int i = 7; i >= 0; i--) {
            int v = ((by + (i >> 2)) << 8) | ((bz + ((i >> 1) & 1)) << 4) | (bx + (i & 1));
            if (d.kind[v] == VoxPalette.SOLID) return v;
        }
        return (by << 8) | (bz << 4) | bx;
    }
}
