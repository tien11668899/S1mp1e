package dev.s1mp1e.client.real.sodium;

import dev.s1mp1e.client.real.RealBlockClass;
import net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.Material;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.builder.ChunkMeshBufferBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;

/**
 * S1mp1e Real：鏤空（cutout）地形的共用頂點（{@link IndexedOpaque} 的 cutout 那一份）。去重只合併 20 個位元組完全相同的頂點，
 * 鏤空的面在共同的角上貼圖座標不同，本來幾乎合不起來——寫進頂點緩衝之前先把貼圖座標調成「共同的角一模一樣」：
 * <ul>
 *   <li>樹葉的整格面：照角的世界座標奇偶決定那個角取貼圖的哪一邊（偶數格照原本的方向、奇數格左右／上下鏡射）。同一個平面上
 *       相鄰的兩片葉子在共同的角上就是同一個貼圖座標；葉子的貼圖本來就是雜訊，隔一格鏡射看不出來。</li>
 *   <li>草、花（交叉的面）：每個面背面的四個角和正面的位置一樣（雙面），把正面的貼圖座標抄過去，兩面共用四個頂點；
 *       背面看到的貼圖左右相反（草葉看不出來）。</li>
 * </ul>
 * 只在 cutout 的共用頂點打開時（IndexedOpaque.cutoutActive）。風吹的擺動照頂點的位置算，共用的頂點位置一樣，擺得一樣。
 */
public final class CutoutShare {
    private CutoutShare() {}

    /** 這條建網格執行緒最近的幾個草、花的四邊形（找背面：交叉模型的正反面不一定緊接著寫）。 */
    private static final class Last {
        final float[] pos = new float[12];
        final float[] uv = new float[8];
        ChunkMeshBufferBuilder buf;
        boolean valid;
    }

    private static final class Ring {
        final Last[] e = {new Last(), new Last(), new Last(), new Last()};
        int next;
    }

    private static final ThreadLocal<Ring> RING = ThreadLocal.withInitial(Ring::new);

    /** 一個區塊開始建網格（TerrainMerge.begin）：上一個區塊沒配到背面的草不能拿來比（頂點緩衝是同一個、位置是區塊內的）。 */
    public static void reset() {
        for (Last e : RING.get().e) e.valid = false;
    }

    /** BlockRenderer.bufferQuad 寫進頂點緩衝之前（RealSodiumTerrainMergeMixin，TerrainMerge 沒收下的那些）。 */
    public static void apply(ChunkMeshBufferBuilder buf, ChunkVertexEncoder.Vertex[] verts, Material material, ModelQuadFacing facing) {
        if (!IndexedOpaque.cutoutActive() || material == null || material.pass != DefaultTerrainRenderPasses.CUTOUT
                || verts == null || verts.length < 4 || facing == null) return;
        int cls = RealBlockClass.current();
        if (cls == RealBlockClass.LEAVES) {
            if (facing.isAligned()) leaves(verts, facing.getAxis());
            return;
        }
        if (cls != RealBlockClass.PLANTS && cls != RealBlockClass.TALL_TOP) return;
        Ring ring = RING.get();
        for (Last e : ring.e) {
            if (e.valid && e.buf == buf && backOf(e, verts)) {
                e.valid = false;   // 一個正面只配一個背面
                return;
            }
        }
        Last last = ring.e[ring.next];
        ring.next = (ring.next + 1) & 3;
        for (int i = 0; i < 4; i++) {
            ChunkVertexEncoder.Vertex v = verts[i];
            last.pos[i * 3] = v.x;
            last.pos[i * 3 + 1] = v.y;
            last.pos[i * 3 + 2] = v.z;
            last.uv[i * 2] = v.u;
            last.uv[i * 2 + 1] = v.v;
        }
        last.buf = buf;
        last.valid = true;
    }

    /** verts 的四個角都在 last 的四個角上（同一個面的背面）：照位置把 last 的貼圖座標抄過來。 */
    private static boolean backOf(Last last, ChunkVertexEncoder.Vertex[] verts) {
        int[] match = new int[4];
        for (int i = 0; i < 4; i++) {
            ChunkVertexEncoder.Vertex v = verts[i];
            int m = -1;
            for (int j = 0; j < 4; j++) {
                if (last.pos[j * 3] == v.x && last.pos[j * 3 + 1] == v.y && last.pos[j * 3 + 2] == v.z) {
                    m = j;
                    break;
                }
            }
            if (m < 0) return false;
            match[i] = m;
        }
        for (int i = 0; i < 4; i++) {
            verts[i].u = last.uv[match[i] * 2];
            verts[i].v = last.uv[match[i] * 2 + 1];
        }
        return true;
    }

    /** 樹葉的整格面（axis：0 x、1 y、2 z 是法線的軸）。不是整格、角不在整數上的照舊。 */
    private static void leaves(ChunkVertexEncoder.Vertex[] verts, int axis) {
        float umin = Float.MAX_VALUE, umax = -Float.MAX_VALUE, vmin = Float.MAX_VALUE, vmax = -Float.MAX_VALUE;
        float amin = Float.MAX_VALUE, amax = -Float.MAX_VALUE, bmin = Float.MAX_VALUE, bmax = -Float.MAX_VALUE;
        float[] a = new float[4], b = new float[4];
        for (int i = 0; i < 4; i++) {
            ChunkVertexEncoder.Vertex v = verts[i];
            // 平面裡的兩個軸：法線 x → (y, z)、y → (x, z)、z → (x, y)
            a[i] = axis == 0 ? v.y : v.x;
            b[i] = axis == 2 ? v.y : v.z;
            if (a[i] != (float) Math.rint(a[i]) || b[i] != (float) Math.rint(b[i])) return;
            umin = Math.min(umin, v.u);
            umax = Math.max(umax, v.u);
            vmin = Math.min(vmin, v.v);
            vmax = Math.max(vmax, v.v);
            amin = Math.min(amin, a[i]);
            amax = Math.max(amax, a[i]);
            bmin = Math.min(bmin, b[i]);
            bmax = Math.max(bmax, b[i]);
        }
        if (amax - amin != 1.0F || bmax - bmin != 1.0F || umax <= umin || vmax <= vmin) return;
        float um = (umin + umax) * 0.5F, vm = (vmin + vmax) * 0.5F;
        // u 跟著哪一個軸變（a 或 b）：四個角的「u 在大的那邊」和「a 在大的那邊」一致（或完全相反）就是 a
        int ua = 0, ub = 0, va = 0, vb = 0;
        for (int i = 0; i < 4; i++) {
            boolean uh = verts[i].u > um, vh = verts[i].v > vm, ah = a[i] > amin, bh = b[i] > bmin;
            ua += uh == ah ? 1 : -1;
            ub += uh == bh ? 1 : -1;
            va += vh == ah ? 1 : -1;
            vb += vh == bh ? 1 : -1;
        }
        boolean uOnA;
        if (Math.abs(ua) == 4 && Math.abs(vb) == 4) uOnA = true;
        else if (Math.abs(ub) == 4 && Math.abs(va) == 4) uOnA = false;
        else return;   // 貼圖轉了不是 90 度的倍數：照舊
        // 區塊裡的座標（區塊的原點是 16 的倍數）奇偶和世界座標一樣
        boolean flipU = (((int) Math.floor(uOnA ? amin : bmin)) & 1) != 0;
        boolean flipV = (((int) Math.floor(uOnA ? bmin : amin)) & 1) != 0;
        for (int i = 0; i < 4; i++) {
            ChunkVertexEncoder.Vertex v = verts[i];
            boolean uh = v.u > um, vh = v.v > vm;
            v.u = uh ^ flipU ? umax : umin;
            v.v = vh ^ flipV ? vmax : vmin;
        }
    }
}
