package dev.s1mp1e.client.real.sodium;

import dev.s1mp1e.client.real.Real;
import dev.s1mp1e.client.real.RealBlockClass;
import java.util.ArrayList;
import net.caffeinemc.mods.sodium.client.model.quad.ModelQuadView;
import net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.buffers.ChunkModelBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.Material;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.TranslucentGeometryCollector;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;

/**
 * S1mp1e Real：合併水面（只在寫實光影接手地形時；切換時整個重建區塊，見 {@link Real#updateWaterMerge}）。
 *
 * <p>Sodium 的水面是一格一個四邊形（從水下看得到時還多一個反面），RD32 看海時每幀五十萬個三角形，地形是卡在三角形量
 * （同一次遊戲 A/B：三角形多一半，每個地形 pass 就慢一截；繪製次數不是瓶頸）。我們的水著色器不讀水的貼圖和頂點色
 * （波浪由世界座標算、顏色由水深的吸收散射算），所以同一個高度、光照、AO、顏色都一樣的水面格子可以合成大塊，畫面不變。
 *
 * <p>做法：建一個區塊網格時，平的、整格大小的水面四邊形先不寫，記下來；區塊的方塊都走完後，每一組（方向、正反面、高度、
 * 光照……都一樣）在 16x16 的格子上用貪婪法找矩形。每個矩形用「中心點 + 邊上每一個整數點」的扇形輸出（每個四邊形是兩個
 * 扇形三角形）：邊上的頂點和鄰居（沒合併的單格或別的矩形）完全對齊，不會有 T 形接縫的裂縫。16x16 的整片海面從 256 個
 * 四邊形變成 32 個；太小、合了反而更多的矩形（(w-1)(h-1) <= 1）照原樣寫。
 *
 * <p>這個類別用到 Sodium 的型別，只從 Sodium 的 mixin 呼叫（沒有 Sodium 時不會載入）。每條建網格的執行緒一份暫存。
 */
public final class WaterMerge {
    private WaterMerge() {
    }

    /** DefaultFluidRenderer（mixin）：照它自己的 writeQuad 寫一個四邊形（頂點順序 i = 0..3，flip 時和原本一樣反轉繞向）。 */
    public interface Host {
        void s1mp1e$emitWaterQuad(ChunkModelBuilder builder, TranslucentGeometryCollector collector, Material material,
                                  ModelQuadFacing facing, boolean flip, TextureAtlasSprite sprite,
                                  float[] pos, int color, float ao, float[] uv, int light);
    }

    private static final class Quad {
        int x, z, corners, light, color;
        float y, ao;
        boolean flip;
        ModelQuadFacing facing;
        Material material;
        TextureAtlasSprite sprite;
        final float[] uv = new float[8];

        boolean sameGroup(Quad o) {
            return o.facing == facing && o.flip == flip && o.y == y && o.light == light && o.ao == ao && o.color == color
                    && o.material == material && o.sprite == sprite && o.corners == corners;
        }
    }

    private static final class Acc {
        final ArrayList<Quad> quads = new ArrayList<>();
        final ArrayList<Quad> pool = new ArrayList<>();
        Host host;
        ChunkModelBuilder builder;
        TranslucentGeometryCollector collector;
        final Quad[] cells = new Quad[256];
        final boolean[] used = new boolean[256];
        final float[] pos = new float[12];
        final float[] uv = new float[8];
        // 扇形的邊界點（矩形最大 16x16：周長 64 點）
        final float[] bx = new float[64], bz = new float[64];

        Quad take() {
            return pool.isEmpty() ? new Quad() : pool.remove(pool.size() - 1);
        }

        void clear() {
            pool.addAll(quads);
            quads.clear();
            host = null;
            builder = null;
            collector = null;
        }
    }

    private static final ThreadLocal<Acc> ACC = ThreadLocal.withInitial(Acc::new);

    /** 一個區塊開始建網格（清掉上一個被取消、沒走到結尾的暫存）。 */
    public static void begin() {
        ACC.get().clear();
    }

    /** DefaultFluidRenderer.writeQuad 之前：可以合併的水面就記下來，回傳 true（這一次不寫）。 */
    public static boolean record(Host host, ChunkModelBuilder builder, TranslucentGeometryCollector collector, Material material,
                                 BlockPos offset, ModelQuadView quad, ModelQuadFacing facing, boolean flip,
                                 int[] colors, float[] ao, int[] light) {
        if (!Real.waterMergeOn || !RealBlockClass.currentIsWater()) return false;
        if (facing != ModelQuadFacing.POS_Y && facing != ModelQuadFacing.NEG_Y) return false;
        if (material == null || !material.isTranslucent() || builder == null) return false;
        // 頂點經 QuadAccess 讀（Sodium 0.9.3 把 ModelQuadView 的 getX 這些改名成 sodium$getX）
        if (!QuadAccess.OK) return false;
        float y = QuadAccess.y(quad, 0);
        int corners = 0;
        for (int i = 0; i < 4; i++) {
            if (QuadAccess.y(quad, i) != y) return false;
            float x = QuadAccess.x(quad, i), z = QuadAccess.z(quad, i);
            int cx = x == 0.0F ? 0 : x == 1.0F ? 1 : -1, cz = z == 0.0F ? 0 : z == 1.0F ? 1 : -1;
            if (cx < 0 || cz < 0) return false;
            corners |= (cx | cz << 1) << (i * 2);
        }
        // 四個角必須剛好是整格的四個角（不重複）
        if (corners != (corners & 0xFF) || ((1 << (corners & 3)) | (1 << ((corners >> 2) & 3)) | (1 << ((corners >> 4) & 3))
                | (1 << ((corners >> 6) & 3))) != 0xF) return false;
        for (int i = 1; i < 4; i++) {
            if (light[i] != light[0] || ao[i] != ao[0] || colors[i] != colors[0]) return false;
        }
        int ox = offset.getX(), oz = offset.getZ();
        if (ox < 0 || ox > 15 || oz < 0 || oz > 15) return false;
        Acc a = ACC.get();
        if (a.builder != null && (a.builder != builder || a.collector != collector || a.host != host)) return false;
        a.host = host;
        a.builder = builder;
        a.collector = collector;
        Quad q = a.take();
        q.x = ox;
        q.z = oz;
        q.y = offset.getY() + y;
        q.facing = facing;
        q.flip = flip;
        q.material = material;
        q.sprite = QuadAccess.sprite(quad);
        q.corners = corners;
        q.light = light[0];
        q.ao = ao[0];
        q.color = colors[0];
        for (int i = 0; i < 4; i++) {
            q.uv[i * 2] = QuadAccess.u(quad, i);
            q.uv[i * 2 + 1] = QuadAccess.v(quad, i);
        }
        a.quads.add(q);
        return true;
    }

    /** 區塊的方塊都走完了（半透明排序資料收尾之前）：合併並寫出記下來的水面。 */
    public static void flush() {
        Acc a = ACC.get();
        try {
            if (a.quads.isEmpty() || a.host == null) return;
            // 頂點的方塊類別是在寫入時從 RealBlockClass 取的（RealSodiumVertexClassMixin）：這裡已經不在流體的 render 裡，
            // 要自己設回「水」，不然合併的水面會被當成玻璃那類的半透明方塊打光（還會進陰影貼圖）
            RealBlockClass.setCurrent(RealBlockClass.WATER);
            ArrayList<Quad> all = a.quads;
            boolean[] done = new boolean[all.size()];
            for (int g = 0; g < all.size(); g++) {
                if (done[g]) continue;
                Quad lead = all.get(g);
                java.util.Arrays.fill(a.cells, null);
                java.util.Arrays.fill(a.used, false);
                for (int k = g; k < all.size(); k++) {
                    Quad q = all.get(k);
                    if (!done[k] && lead.sameGroup(q) && a.cells[q.z * 16 + q.x] == null) {
                        a.cells[q.z * 16 + q.x] = q;
                        done[k] = true;
                    }
                }
                mergeGroup(a, lead);
            }
        } finally {
            RealBlockClass.end();
            a.clear();
        }
    }

    private static void mergeGroup(Acc a, Quad lead) {
        Quad[] cells = a.cells;
        boolean[] used = a.used;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int i = z * 16 + x;
                if (cells[i] == null || used[i]) continue;
                // 矩形模式：邊長最多 8 格（著色率照每個三角形第一個頂點的距離算，矩形太大的話近的那半邊也被當成遠的）
                int cap = Real.waterRectOn ? 8 : 16;
                int w = 1;
                while (x + w < 16 && w < cap && cells[i + w] != null && !used[i + w]) w++;
                int h = 1;
                grow:
                while (z + h < 16 && h < cap) {
                    for (int k = 0; k < w; k++) {
                        int j = (z + h) * 16 + x + k;
                        if (cells[j] == null || used[j]) break grow;
                    }
                    h++;
                }
                for (int dz = 0; dz < h; dz++) for (int dx = 0; dx < w; dx++) used[(z + dz) * 16 + x + dx] = true;
                if (Real.waterRectOn && w * h > 1) {
                    emitRect(a, lead, x, z, w, h);
                } else if ((w - 1) * (h - 1) > 1) {
                    emitFan(a, lead, x, z, w, h);
                } else {
                    for (int dz = 0; dz < h; dz++) for (int dx = 0; dx < w; dx++) emitSingle(a, cells[(z + dz) * 16 + x + dx]);
                }
            }
        }
    }

    private static int cornerX(int corners, int i) {
        return (corners >> (i * 2)) & 1;
    }

    private static int cornerZ(int corners, int i) {
        return (corners >> (i * 2 + 1)) & 1;
    }

    /** 沒合併的格子：照原本的四個頂點寫。 */
    private static void emitSingle(Acc a, Quad q) {
        for (int i = 0; i < 4; i++) {
            a.pos[i * 3] = q.x + cornerX(q.corners, i);
            a.pos[i * 3 + 1] = q.y;
            a.pos[i * 3 + 2] = q.z + cornerZ(q.corners, i);
        }
        a.host.s1mp1e$emitWaterQuad(a.builder, a.collector, q.material, q.facing, q.flip, q.sprite, a.pos, q.color, q.ao, q.uv, q.light);
    }

    /** 矩形往外多蓋的寬度（格）：邊上和鄰格的 T 形接縫不會漏出裂縫。水是不透明的寫入（顏色只看世界座標），重疊的那一條畫兩次也一樣。 */
    private static final float RECT_EPS = 1.0F / 64.0F;

    /**
     * 一個 w x h 的矩形就是一個四邊形（兩個三角形）：四個角照原本那一格的角的順序（繞向、半透明排序的法線不變），往外多蓋 RECT_EPS。
     * 貼圖座標用帶頭那格的（水的著色器不讀）。
     */
    private static void emitRect(Acc a, Quad lead, int x0, int z0, int w, int h) {
        int c = lead.corners;
        for (int i = 0; i < 4; i++) {
            a.pos[i * 3] = cornerX(c, i) == 0 ? x0 - RECT_EPS : x0 + w + RECT_EPS;
            a.pos[i * 3 + 1] = lead.y;
            a.pos[i * 3 + 2] = cornerZ(c, i) == 0 ? z0 - RECT_EPS : z0 + h + RECT_EPS;
        }
        a.host.s1mp1e$emitWaterQuad(a.builder, a.collector, lead.material, lead.facing, lead.flip, lead.sprite, a.pos,
                lead.color, lead.ao, lead.uv, lead.light);
    }

    /** 一個 w x h 的矩形：中心點對邊上每一個整數點的扇形，每兩個三角形一個四邊形（中心, B[k], B[k+1], B[k+2]）。 */
    private static void emitFan(Acc a, Quad lead, int x0, int z0, int w, int h) {
        int n = 0;
        // 沿邊界走一圈：(x0,z0) → +x → +z → -x → -z（在 x-z 平面上是逆時針）
        for (int k = 0; k < w; k++) { a.bx[n] = x0 + k; a.bz[n] = z0; n++; }
        for (int k = 0; k < h; k++) { a.bx[n] = x0 + w; a.bz[n] = z0 + k; n++; }
        for (int k = 0; k < w; k++) { a.bx[n] = x0 + w - k; a.bz[n] = z0 + h; n++; }
        for (int k = 0; k < h; k++) { a.bx[n] = x0; a.bz[n] = z0 + h - k; n++; }
        // 原本的四邊形在 x-z 平面上的繞向（頂點 0..3）：扇形要和它一樣，背面剔除、半透明排序的法線才對
        int c = lead.corners;
        float area = 0.0F;
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) & 3;
            area += cornerX(c, i) * cornerZ(c, j) - cornerX(c, j) * cornerZ(c, i);
        }
        boolean reverse = area < 0.0F;
        float cx = x0 + w * 0.5F, cz = z0 + h * 0.5F;
        // 貼圖座標：水的著色器不讀，但 Sodium 的頂點編碼要合理的值——每個點用最近的那個原始角的座標
        for (int k = 0; k < n; k += 2) {
            for (int v = 0; v < 4; v++) {
                float px, pz;
                if (v == 0) { px = cx; pz = cz; }
                else {
                    int b = k + v - 1;
                    int idx = reverse ? (n - (b % n)) % n : b % n;
                    px = a.bx[idx];
                    pz = a.bz[idx];
                }
                a.pos[v * 3] = px;
                a.pos[v * 3 + 1] = lead.y;
                a.pos[v * 3 + 2] = pz;
                int wantX = px > cx ? 1 : 0, wantZ = pz > cz ? 1 : 0;
                int src = 0;
                for (int i = 0; i < 4; i++) if (cornerX(c, i) == wantX && cornerZ(c, i) == wantZ) src = i;
                a.uv[v * 2] = lead.uv[src * 2];
                a.uv[v * 2 + 1] = lead.uv[src * 2 + 1];
            }
            a.host.s1mp1e$emitWaterQuad(a.builder, a.collector, lead.material, lead.facing, lead.flip, lead.sprite, a.pos,
                    lead.color, lead.ao, a.uv, lead.light);
        }
    }
}
