package dev.s1mp1e.client.real.vox;

/**
 * S1mp1e 體素遠景的粗略合成（第 3/4/5 級：一格 8/16/32 方塊）：遠處不必生成整個區塊，每一格體素柱只取樣一次地形
 * （{@link VoxGen#submitCoarse}：原版地形生成器的一根柱子，真的地面、海床、水面高度），地表方塊、樹冠照生態域挑。
 * 一個區塊整個生成要十幾毫秒，一根柱子不到半毫秒——512 個區塊遠的整片地也幾分鐘就合成好。
 * 之後走近、真的生成或載入，好的資料蓋掉它（{@link VoxWorld#rank}）。
 * <p>
 * 2026-12-13（遠景要和真的渲染看起來一樣）：地表那一格記「填滿幾成」（真正的地面高度在格子裡的哪裡：畫的時候照這個比例讓視線
 * 穿過去，一格 8、16、32 方塊的階梯看起來在真正的高度）；樹冠不再隨機有或沒有（遠處的森林變成一格有一格沒有的棋盤），
 * 而是每一格都記樹冠蓋住幾成（照生態域的樹木密度），顏色是平均色。
 */
final class VoxCoarse {
    private VoxCoarse() {
    }

    static final int NO = Integer.MIN_VALUE;

    /** 一格體素柱（這一級的柱座標 vx、vz = 方塊 / 2^level）。 */
    static final class Column {
        int vx, vz;
        /** 最上面那個實心方塊的 y；NO = 整柱沒有實心。 */
        int top = NO;
        /** 最上面那格水的 y；NO = 沒有水。 */
        int water = NO;
        /** 方塊編號（VoxPalette）：地表、地表下、樹冠（0 = 沒有樹）。 */
        int surface, under, leaves;
        short surfaceTint, leavesTint, waterTint;
        /** 樹冠蓋住地面幾成（0..1）、樹冠頂離地幾格。 */
        float canopy;
        int canopyH;

        /** 這一柱在高度 [y0, y0 + vs) 的那一格寫進 d 的格子 v。 */
        void write(VoxSection.Dense d, int v, int y0, int vs, VoxPalette pal) {
            int y1 = y0 + vs, half = y0 + vs / 2;
            byte kind;
            int id;
            short tint = 0;
            int look = VoxSection.LOOK_DEFAULT;
            int sky = 15;
            if (top == NO || y0 > top) {
                if (water != NO && y0 <= water) {
                    kind = VoxPalette.WATER;
                    id = pal.water;
                    tint = waterTint;
                    if (top != NO) look = VoxSection.LOOK_DEFAULT | (avg(pal, surface, 0, (short) 0) & 0xFFFF) | VoxSection.LOOK_AVG;
                } else if (leaves != 0 && canopy > 0.02F && water == NO && top != NO && y0 - vs <= top) {
                    // 地面那一格上面一格：樹冠（蓋住地面的比例 = 從上面看的填滿；側面看再乘上樹冠佔這一格的高度）
                    kind = VoxPalette.SOLID;
                    id = leaves;
                    float frac = Math.max(0.0F, Math.min(1.0F, (top + 1 + canopyH - y0) / (float) vs));
                    short c = avg(pal, leaves, 0, leavesTint);
                    tint = c;
                    int cs = Math.max(1, Math.round(canopy * frac * 15.0F)), ct = Math.max(1, Math.round(canopy * 7.0F));
                    look = VoxSection.look(c, 15, 13, cs, ct, true);
                } else {
                    kind = VoxPalette.AIR;
                    id = 0;
                }
            } else {
                boolean topCell = top < y1;
                // 和降級同一個規則：這一格上半是水、沒有實心（淺海的海床）→ 水
                if (topCell && water != NO && top < half && water >= half) {
                    kind = VoxPalette.WATER;
                    id = pal.water;
                    tint = waterTint;
                    look = VoxSection.LOOK_DEFAULT | (avg(pal, surface, 0, (short) 0) & 0xFFFF) | VoxSection.LOOK_AVG;
                } else {
                    kind = VoxPalette.SOLID;
                    id = topCell ? surface : under;
                    short ct = avg(pal, id, 0, topCell ? surfaceTint : 0), cs = avg(pal, id, 1, topCell ? surfaceTint : 0);
                    tint = ct;
                    // 地表那一格：真正的地面在格子裡的高度 = 側面看填滿的比例；樹冠下的地面照不到一部分天空
                    int fill = topCell && (water == NO || water < y0) ? Math.max(1, Math.round((top - y0 + 1) / (float) vs * 15.0F)) : 15;
                    int aoT = topCell && leaves != 0 ? Math.round(15.0F * (1.0F - 0.3F * canopy)) : 15;
                    look = VoxSection.look(cs, aoT, 15, fill, 7, true);
                    if (topCell && leaves != 0) sky = Math.round(15.0F - 3.0F * canopy);
                }
            }
            d.kind[v] = kind;
            d.id[v] = kind == VoxPalette.AIR ? 0 : id;
            d.light[v] = kind == VoxPalette.AIR ? 0 : (byte) (sky << 4);
            d.tint[v] = tint;
            d.look[v] = kind == VoxPalette.AIR ? 0 : look;
        }
    }

    /** 方塊 id 的第 face 面（0 頂、1 側）在遠處的平均色 × 那一面吃的生態域色調（tint565；0 = 不乘）→ RGB565。 */
    static short avg(VoxPalette pal, int id, int face, short tint565) {
        int[] a = pal.avg(id);
        int[] e = pal.entry(id);
        boolean tinted = tint565 != 0 && e.length > face && (e[face] & (1 << 24)) != 0;
        int c = a[face];
        float r = lin((c >> 16) & 0xFF), g = lin((c >> 8) & 0xFF), b = lin(c & 0xFF);
        if (tinted) {
            float[] t = new float[3];
            VoxMip.from565(tint565 & 0xFFFF, t, 0);
            r *= t[0];
            g *= t[1];
            b *= t[2];
        }
        return VoxMip.to565(r, g, b);
    }

    private static float lin(int c) {
        double x = c / 255.0;
        return (float) (x <= 0.04045 ? x / 12.92 : Math.pow((x + 0.055) / 1.055, 2.4));
    }
}
