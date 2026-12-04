package dev.s1mp1e.client.real.sodium;

import dev.s1mp1e.client.real.MergeStats;
import dev.s1mp1e.client.real.Real;
import dev.s1mp1e.client.real.RealBlockClass;
import java.util.ArrayList;
import net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.Material;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.builder.ChunkMeshBufferBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;

/**
 * S1mp1e Real：實心地形的貪婪合併（只在寫實光影接手地形時；切換時整個重建區塊，見 {@link Real#terrainMergeOn}）。
 *
 * <p>地形卡在頂點（同一場 A/B：三角形多一半，每個地形 pass 就慢一截；在頂點著色器之後丟掉三角形也不會變快——只有更少的頂點有用）。
 * 一片草原、一面石牆是幾百個一模一樣的一格四邊形：同一個平面、同一張貼圖（擺法也一樣）、頂點顏色、光照、AO 四個角都相同的格子，
 * 在 16x16 的格子上用貪婪法找矩形，每個矩形用「中心點 + 邊上每一個整數點」的扇形輸出（和水面合併一樣：邊上的頂點和鄰居完全對齊，
 * 沒有 T 形接縫的裂縫）。16x16 的整片從 256 個四邊形變成 32 個。
 *
 * <p>貼圖：合併後的大三角形不能照頂點的貼圖座標內插（一張貼圖只鋪一次）。扇形的每個頂點都給貼圖的正中央（內插出來是常數），
 * 材質值的低 3 位（Sodium 的 mipmap + 透明度門檻；實心的方塊永遠是 1）換成「鋪法」的代碼；terrain.fsh 看到代碼，就用世界座標的
 * 小數部分（rf_camFrac 讓它在大座標也準）照同一個鋪法一格一格鋪回去——貼圖集裡貼圖的位置從那個中央點算（只合併 16x16、對齊 16 的貼圖），
 * mip 層照連續的座標算（格線上不會跳）。畫面和沒合併的一模一樣。
 *
 * <p>鋪法：一個方塊面的四個角在面上的座標 (a, b)（Y 面 = (x, z)、Z 面 = (x, y)、X 面 = (z, y)）對到貼圖的四個角，是正方形的 8 種
 * 翻轉 / 旋轉之一（原版方塊常有隨機旋轉、鏡像的變體：草、石頭、泥土、沙）：D 的第 2 位 = 交換 a、b，第 0 位 = u 反過來，第 1 位 = v 反過來。
 * 代碼放得下 7 種（低 3 位除了 1 以外的值）：固定的 D = 0、1、2、3、5、6，和「隨機」（見 {@link #CODE}）。
 *
 * <p>這個類別用到 Sodium 的型別，只從 Sodium 的 mixin 呼叫（沒有 Sodium 時不會載入）。每條建網格的執行緒一份暫存。
 */
public final class TerrainMerge {
    private TerrainMerge() {
    }

    /**
     * 鋪法 D（0..7）→ 材質值的低 3 位（實心的方塊本來是 1）；-1 = 這種固定的鋪法放不下（不合併）。
     * 7 = 隨機：原版有隨機旋轉、鏡像變體的方塊（草、泥土、沙、石頭…）在同一個區塊裡同一張貼圖出現好幾種擺法，照擺法分組的話
     * 一片草原被拆成四組交錯的格子、拼不成矩形；所以這種貼圖的格子不分擺法一起合併，著色器照方塊座標的雜湊每格挑一種
     * （和原版挑的不一樣，但一樣是隨機的，和旁邊沒合併的格子之間看不出界線）。
     */
    private static final int[] CODE = {0, 2, 3, 4, -1, 5, 6, -1};
    private static final int RANDOM = 7;

    private static final class Quad {
        int axis;              // 0 = Y 面、1 = Z 面、2 = X 面
        ModelQuadFacing facing;
        int plane, a, b;       // 平面的座標、格子在面上的位置（0..15）
        int color, light, cls, d, bits;
        int code;              // flush 決定：材質值低 3 位的代碼（固定的鋪法或 RANDOM），-1 = 不合併
        float ao, cu, cv;
        boolean reverse;       // 四個角在 (a, b) 上是順時針
        boolean relaxed;       // 遠景區塊：顏色、AO 不必四個角相同（見 record）
        boolean noMerge;       // 四個角的光照、顏色、AO 不一樣：不能合併，但照樣用鋪法寫（共用頂點：S1MP1E_REAL_INDEXED）
        ChunkMeshBufferBuilder buf;
        final float[] pos = new float[12];
        final float[] uv = new float[8];
        final int[] vColor = new int[4];   // 每個頂點原本的顏色、AO、光照（寫出時照原樣）
        final int[] vLight = new int[4];
        final float[] vAo = new float[4];
        final int[] corner = new int[4];   // 第 i 個頂點是格子的哪個角（la + 2 lb）

        boolean sameGroup(Quad o) {
            return o.facing == facing && o.plane == plane && o.light == light
                    && (relaxed && o.relaxed || (o.color & COLOR_KEY) == (color & COLOR_KEY) && o.ao == ao)
                    && o.cls == cls && o.code == code && o.cu == cu && o.cv == cv && o.reverse == reverse && o.buf == buf && o.bits == bits;
        }

        /** 這一格的 (la, lb) 角（0/1）的頂點編號。 */
        int vertexAt(int la, int lb) {
            int c = la + 2 * lb;
            for (int i = 0; i < 4; i++) if (corner[i] == c) return i;
            return 0;
        }
    }

    private static final class Acc {
        final ArrayList<Quad> quads = new ArrayList<>();
        final ArrayList<Quad> pool = new ArrayList<>();
        final Quad[] cells = new Quad[256];
        final boolean[] used = new boolean[256];
        final float[] ba = new float[64], bb = new float[64];
        final int[] pColor = new int[64];      // 邊上每一點原本的顏色、AO（emitFan）
        final float[] pAo = new float[64];
        final ChunkVertexEncoder.Vertex[] out = ChunkVertexEncoder.Vertex.uninitializedQuad();
        final float[] ca = new float[4], cb = new float[4];
        final int[] su = new int[4], sv = new int[4];
        final java.util.HashMap<Long, Integer> seen = new java.util.HashMap<>();
        // 共用頂點的估計（只在 GPUPROF 時）：這個區塊整格的面的角（去掉重複）、總共幾個角
        final java.util.HashSet<Long> corners = new java.util.HashSet<>();
        long cornerTotal;

        void shareStats() {
            if (cornerTotal > 0) {
                MergeStats.add(MergeStats.SHARE_CORNERS, cornerTotal);
                MergeStats.add(MergeStats.SHARE_UNIQUE, corners.size());
            }
            corners.clear();
            cornerTotal = 0;
        }

        Quad take() {
            return pool.isEmpty() ? new Quad() : pool.remove(pool.size() - 1);
        }

        void clear() {
            pool.addAll(quads);
            quads.clear();
        }
    }

    private static final ThreadLocal<Acc> ACC = ThreadLocal.withInitial(Acc::new);

    /** 一個區塊開始建網格（清掉上一個被取消、沒走到結尾的暫存）。 */
    public static void begin() {
        CutoutShare.reset();
        Acc acc = ACC.get();
        acc.clear();
        acc.corners.clear();
        acc.cornerTotal = 0;
    }

    private static boolean isInt(float f) {
        return f == (float) Math.rint(f);
    }

    // 頂點顏色的容許誤差：生態域的顏色混合讓草地每個頂點差一兩個色階（看不出來），完全相等才合併的話一片草原拼不起來。
    // 同一組 = 每個通道去掉最低 2 位相同；一個面的四個角每個通道差 3 以內。合併後整塊用帶頭那格的顏色（差 ≤ 3/255）。
    // S1MP1E_REAL_MERGE_EXACT=1：只合併完全相等的
    private static final boolean EXACT = "1".equals(System.getenv("S1MP1E_REAL_MERGE_EXACT"));
    /** 遠景區塊的放寬合併（見 record）；S1MP1E_REAL_FARMERGE=0 關掉。 */
    private static final boolean FAR_RELAX = !"0".equals(System.getenv("S1MP1E_REAL_FARMERGE"));
    private static final int COLOR_KEY = EXACT ? 0xFFFFFFFF : 0xFCFCFCFC;
    /**
     * 共用頂點（S1MP1E_REAL_INDEXED=1，IndexedOpaque）：沒合併的格子也用「鋪法」寫（每個頂點的貼圖座標都是貼圖的正中央、材質值放鋪法的
     * 代碼，terrain.fsh 照世界座標鋪回去）——相鄰、同一張貼圖的面在共同的角上四個值一模一樣，建網格時才能去掉重複的頂點。
     * 四個角的光照、顏色、AO 不同的面（以前直接交回 Sodium）也記下來，當作不合併的單格照樣用鋪法寫
     */
    static final boolean TILE_SINGLES = IndexedOpaque.ENV_ON || IndexedOpaque.ENV_STATS;   // =stats 也鋪：才量得到真正共用得了多少

    private static boolean colorClose(int a, int b) {
        if (a == b) return true;
        if (EXACT) return false;
        for (int s = 0; s < 32; s += 8) {
            if (Math.abs(((a >>> s) & 0xFF) - ((b >>> s) & 0xFF)) > 3) return false;
        }
        return true;
    }

    /**
     * BlockRenderer.bufferQuad 把一個四邊形推進頂點緩衝之前：可以合併的實心整格面就記下來，回傳 true（這一次不寫）。
     * verts 是 bufferQuad 填好的四個頂點（區塊內的座標、ABGR 顏色、AO × 面亮度、貼圖座標、光照）。
     */
    public static boolean record(ChunkMeshBufferBuilder buf, ChunkVertexEncoder.Vertex[] verts, int bits, Material material,
                                 ModelQuadFacing facing) {
        if (!Real.terrainMergeOn || buf == null || material == null || verts == null || verts.length < 4) return false;
        if (material.pass == null || material.pass.isTranslucent() || (bits & 7) != 1) return false;   // 只合併實心（mip 開、沒有透明度門檻）
        MergeStats.inc(MergeStats.CALLS);
        int axis;
        if (facing == ModelQuadFacing.POS_Y || facing == ModelQuadFacing.NEG_Y) axis = 0;
        else if (facing == ModelQuadFacing.POS_Z || facing == ModelQuadFacing.NEG_Z) axis = 1;
        else if (facing == ModelQuadFacing.POS_X || facing == ModelQuadFacing.NEG_X) axis = 2;
        else { MergeStats.inc(MergeStats.FACING); return false; }
        int W = Real.blockAtlasW, H = Real.blockAtlasH;   // 方塊貼圖集的寬、高（Real 每幀更新；0 = 還不知道 → 不合併）
        if (W <= 0 || H <= 0) return false;
        int cls = RealBlockClass.current();
        // 會擺動、透光的類別不合併。實心 pass 裡的樹葉：遠景簡化建的不透明樹葉（遠景區塊，風在 96 格外就不算了）可以合併；
        // 「快速」畫質的不透明樹葉在近處會擺動（大三角形擺起來會變形）→ 不合併
        if (cls == RealBlockClass.PLANTS || cls == RealBlockClass.TALL_TOP || cls == RealBlockClass.WATER || cls >= RealBlockClass.WATER_FLOW
                || cls == RealBlockClass.LAVA || cls == RealBlockClass.GLASS || cls == RealBlockClass.ICE
                || (cls == RealBlockClass.LEAVES && !dev.s1mp1e.client.real.Lod.taskFar())) {
            MergeStats.inc(MergeStats.CLASS);
            return false;
        }
        Acc acc = ACC.get();
        float[] ca = acc.ca, cb = acc.cb;
        int[] su = acc.su, sv = acc.sv;
        ChunkVertexEncoder.Vertex v0 = verts[0];
        float plane = axis == 0 ? v0.y : axis == 1 ? v0.z : v0.x;
        if (!isInt(plane) || plane < 0.0F || plane > 16.0F) { MergeStats.inc(MergeStats.PLANE); return false; }
        if (MergeStats.ON) {
            // 共用頂點的估計：同一張貼圖（四個角最小的貼圖座標）、同一個方向、同一個位置、顏色、AO、光照的角算一個
            float um = Math.min(Math.min(verts[0].u, verts[1].u), Math.min(verts[2].u, verts[3].u));
            float vm = Math.min(Math.min(verts[0].v, verts[1].v), Math.min(verts[2].v, verts[3].v));
            long sprite = (long) Float.floatToRawIntBits(um) * 31L ^ Float.floatToRawIntBits(vm);
            for (int i = 0; i < 4; i++) {
                ChunkVertexEncoder.Vertex v = verts[i];
                long h = sprite * 1000003L ^ facing.ordinal();
                h = h * 1000003L ^ Math.round(v.x * 16.0F);
                h = h * 1000003L ^ Math.round(v.y * 16.0F);
                h = h * 1000003L ^ Math.round(v.z * 16.0F);
                h = h * 1000003L ^ v.color;
                h = h * 1000003L ^ Float.floatToRawIntBits(v.ao);
                h = h * 1000003L ^ v.light;
                acc.corners.add(h);
            }
            acc.cornerTotal += 4;
        }
        float amin = 1e9F, bmin = 1e9F, umin = 1e9F, umax = -1e9F, vmin = 1e9F, vmax = -1e9F;
        boolean tol = false;
        boolean noMerge = false;   // 角不一樣（只在 TILE_SINGLES 時記下來，當作不合併的單格）
        // 遠景區塊（Lod：載入範圍裡、遠景簡化距離外）：顏色、AO 不必四個角相同——生態域顏色的漸層、台階邊上的 AO 讓八成以上的面
        // 合併不起來。合併後的扇形在邊上每一個整數點照那個角原本的顏色、AO 寫（中心點取四個角的平均、AO 取最亮的：矩形裡面的
        // 角上面四格都是空氣，沒有遮蔽），漸層照樣內插。光照（方塊光、天空光）仍要四個角相同：火把的光圈不會被抹平
        boolean relaxed = FAR_RELAX && dev.s1mp1e.client.real.Lod.taskFar() && Real.farMergeOn;
        if (relaxed) MergeStats.inc(MergeStats.FAR_CALLS);
        for (int i = 0; i < 4; i++) {
            ChunkVertexEncoder.Vertex v = verts[i];
            float p = axis == 0 ? v.y : axis == 1 ? v.z : v.x;
            if (p != plane) { MergeStats.inc(MergeStats.PLANE); return false; }
            if (!noMerge && (v.light != v0.light || !relaxed && (v.ao != v0.ao || !colorClose(v.color, v0.color)))) {
                MergeStats.inc(MergeStats.ATTR);
                if (relaxed && MergeStats.ON) {
                    MergeStats.inc(MergeStats.FAR_ATTR);
                    boolean blockSame = true;
                    for (int k = 1; k < 4; k++) if ((verts[k].light & 0xFFFF) != (v0.light & 0xFFFF)) blockSame = false;
                    if (blockSame) MergeStats.inc(MergeStats.FAR_ATTR_SKY);
                }
                if (!TILE_SINGLES) return false;
                noMerge = true;
            }
            if (v.color != v0.color) tol = true;
            float a = axis == 2 ? v.z : v.x;
            float b = axis == 0 ? v.z : v.y;
            if (!isInt(a) || !isInt(b)) { MergeStats.inc(MergeStats.COORD); return false; }
            ca[i] = a;
            cb[i] = b;
            amin = Math.min(amin, a);
            bmin = Math.min(bmin, b);
            umin = Math.min(umin, v.u);
            umax = Math.max(umax, v.u);
            vmin = Math.min(vmin, v.v);
            vmax = Math.max(vmax, v.v);
        }
        if (amin < 0.0F || amin > 15.0F || bmin < 0.0F || bmin > 15.0F) { MergeStats.inc(MergeStats.COORD); return false; }
        // 貼圖：16x16、對齊 16 的格子（著色器從中央點算出格子的位置）
        double uw = (umax - umin) * (double) W, vh = (vmax - vmin) * (double) H;
        double u0 = umin * (double) W, v0p = vmin * (double) H;
        if (Math.abs(uw - 16.0) > 0.02 || Math.abs(vh - 16.0) > 0.02) { MergeStats.inc(MergeStats.SPRITE_SIZE); return false; }
        if (Math.abs(u0 - Math.rint(u0 / 16.0) * 16.0) > 0.02 || Math.abs(v0p - Math.rint(v0p / 16.0) * 16.0) > 0.02) {
            MergeStats.inc(MergeStats.SPRITE_ALIGN);
            return false;
        }
        // 四個角：正方形的四個角各一次，貼圖座標對到貼圖的四個角
        int seen = 0, d = -1;
        for (int i = 0; i < 4; i++) {
            float la = ca[i] - amin, lb = cb[i] - bmin;
            if ((la != 0.0F && la != 1.0F) || (lb != 0.0F && lb != 1.0F)) { MergeStats.inc(MergeStats.CORNERS); return false; }
            seen |= 1 << ((int) la + 2 * (int) lb);
            ca[i] = la;
            cb[i] = lb;
            float fu = (verts[i].u - umin) / (umax - umin), fv = (verts[i].v - vmin) / (vmax - vmin);
            if (Math.abs(fu - Math.rint(fu)) > 1e-3F || Math.abs(fv - Math.rint(fv)) > 1e-3F) { MergeStats.inc(MergeStats.CORNERS); return false; }
            su[i] = (int) Math.rint(fu);
            sv[i] = (int) Math.rint(fv);
        }
        if (seen != 0xF) { MergeStats.inc(MergeStats.CORNERS); return false; }
        for (int t = 0; t < 8 && d < 0; t++) {
            boolean ok = true;
            for (int i = 0; i < 4 && ok; i++) {
                int sa = (int) ca[i], sb = (int) cb[i];
                if ((t & 4) != 0) { int s = sa; sa = sb; sb = s; }
                if ((t & 1) != 0) sa = 1 - sa;
                if ((t & 2) != 0) sb = 1 - sb;
                ok = sa == su[i] && sb == sv[i];
            }
            if (ok) d = t;
        }
        if (d < 0) { MergeStats.inc(MergeStats.ROTATION); return false; }
        MergeStats.inc(MergeStats.RECORDED);
        if (relaxed) MergeStats.inc(MergeStats.FAR_RECORDED);
        if (tol) MergeStats.inc(MergeStats.COLOR_TOL);
        // 繞向（四個角在 (a, b) 平面上的有號面積）
        float area = 0.0F;
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) & 3;
            area += ca[i] * cb[j] - ca[j] * cb[i];
        }
        Quad q = acc.take();
        q.axis = axis;
        q.facing = facing;
        q.plane = (int) plane;
        q.a = (int) amin;
        q.b = (int) bmin;
        q.color = v0.color;
        q.light = v0.light;
        q.ao = v0.ao;
        q.cls = cls;
        q.d = d;
        q.bits = bits;
        q.cu = (umin + umax) * 0.5F;
        q.cv = (vmin + vmax) * 0.5F;
        q.reverse = area < 0.0F;
        q.relaxed = relaxed;
        q.noMerge = noMerge;
        q.buf = buf;
        for (int i = 0; i < 4; i++) {
            q.pos[i * 3] = verts[i].x;
            q.pos[i * 3 + 1] = verts[i].y;
            q.pos[i * 3 + 2] = verts[i].z;
            q.uv[i * 2] = verts[i].u;
            q.uv[i * 2 + 1] = verts[i].v;
            q.vColor[i] = verts[i].color;
            q.vAo[i] = verts[i].ao;
            q.vLight[i] = verts[i].light;
            q.corner[i] = (int) ca[i] + 2 * (int) cb[i];
        }
        acc.quads.add(q);
        return true;
    }

    /** 區塊的方塊都走完了（半透明排序資料收尾之前，和水面合併同一個時間點）：合併並寫出記下來的面。 */
    public static void flush() {
        Acc acc = ACC.get();
        if (MergeStats.ON) acc.shareStats();
        try {
            if (acc.quads.isEmpty()) return;
            ArrayList<Quad> all = acc.quads;
            // 每張貼圖（同一個方向的面）在這個區塊出現過哪些擺法：兩種以上 = 有隨機變體的方塊 → 不分擺法（RANDOM）
            java.util.HashMap<Long, Integer> seen = acc.seen;
            seen.clear();
            for (Quad q : all) {
                long k = ((long) Float.floatToRawIntBits(q.cu) << 32) ^ ((long) Float.floatToRawIntBits(q.cv) * 31L) ^ q.facing.ordinal();
                seen.merge(k, 1 << q.d, (x, y) -> x | y);
            }
            boolean[] done = new boolean[all.size()];
            for (int k = 0; k < all.size(); k++) {
                Quad q = all.get(k);
                long key = ((long) Float.floatToRawIntBits(q.cu) << 32) ^ ((long) Float.floatToRawIntBits(q.cv) * 31L) ^ q.facing.ordinal();
                int mask = seen.get(key);
                q.code = Integer.bitCount(mask) > 1 ? RANDOM : CODE[q.d];
                if (q.code < 0) {
                    // 這種固定的擺法沒有代碼：照原樣寫
                    RealBlockClass.setCurrent(q.cls);
                    emitSingle(acc, q);
                    done[k] = true;
                }
            }
            for (int g = 0; g < all.size(); g++) {
                if (done[g]) continue;
                Quad lead = all.get(g);
                if (lead.noMerge) {   // 角不一樣的單格：照鋪法寫，不進合併
                    RealBlockClass.setCurrent(lead.cls);
                    emitSingle(acc, lead);
                    done[g] = true;
                    continue;
                }
                java.util.Arrays.fill(acc.cells, null);
                java.util.Arrays.fill(acc.used, false);
                for (int k = g; k < all.size(); k++) {
                    Quad q = all.get(k);
                    if (!done[k] && !q.noMerge && lead.sameGroup(q) && acc.cells[q.b * 16 + q.a] == null) {
                        acc.cells[q.b * 16 + q.a] = q;
                        done[k] = true;
                    }
                }
                // 頂點的方塊類別是寫入時從 RealBlockClass 取的（RealSodiumVertexClassMixin）：這裡已經不在那個方塊的 render 裡
                RealBlockClass.setCurrent(lead.cls);
                mergeGroup(acc, lead);
            }
        } finally {
            RealBlockClass.end();
            acc.clear();
        }
    }

    private static void mergeGroup(Acc acc, Quad lead) {
        Quad[] cells = acc.cells;
        boolean[] used = acc.used;
        for (int b = 0; b < 16; b++) {
            for (int a = 0; a < 16; a++) {
                int i = b * 16 + a;
                if (cells[i] == null || used[i]) continue;
                int w = 1;
                while (a + w < 16 && cells[i + w] != null && !used[i + w]) w++;
                int h = 1;
                grow:
                while (b + h < 16) {
                    for (int k = 0; k < w; k++) {
                        int j = (b + h) * 16 + a + k;
                        if (cells[j] == null || used[j]) break grow;
                    }
                    h++;
                }
                for (int db = 0; db < h; db++) for (int da = 0; da < w; da++) used[(b + db) * 16 + a + da] = true;
                if ((lead.relaxed || Real.midRectOn && dev.s1mp1e.client.real.Lod.taskMid()) && Real.farRectOn && w * h > 1) {
                    emitRect(acc, lead, a, b, w, h);
                } else if ((w - 1) * (h - 1) > 1) {
                    emitFan(acc, lead, a, b, w, h);
                } else {
                    for (int db = 0; db < h; db++) for (int da = 0; da < w; da++) emitSingle(acc, cells[(b + db) * 16 + a + da]);
                }
            }
        }
    }

    /** 沒合併的格子：照原本的四個頂點（顏色、AO 也是每個頂點原本的）、原本的材質值寫。 */
    private static void emitSingle(Acc acc, Quad q) {
        ChunkVertexEncoder.Vertex[] out = acc.out;
        // 共用頂點時用鋪法寫（貼圖正中央 + 代碼）：和旁邊同一張貼圖的格子在共同的角上一模一樣（TILE_SINGLES）
        boolean tile = TILE_SINGLES && q.code >= 0;
        for (int i = 0; i < 4; i++) {
            ChunkVertexEncoder.Vertex v = out[i];
            v.x = q.pos[i * 3];
            v.y = q.pos[i * 3 + 1];
            v.z = q.pos[i * 3 + 2];
            v.color = q.vColor[i];
            v.ao = q.vAo[i];
            v.u = tile ? q.cu : q.uv[i * 2];
            v.v = tile ? q.cv : q.uv[i * 2 + 1];
            v.light = q.vLight[i];
        }
        q.buf.push(out, tile ? (q.bits & ~7) | q.code : q.bits);
        MergeStats.inc(MergeStats.SINGLE);
        MergeStats.inc(MergeStats.OUT);
        if (q.relaxed) MergeStats.inc(MergeStats.FAR_OUT);
    }

    /** 四個顏色每個通道（8 位元）的平均。 */
    private static int avgColor(int c0, int c1, int c2, int c3) {
        int out = 0;
        for (int s = 0; s < 32; s += 8) {
            int m = (((c0 >>> s) & 0xFF) + ((c1 >>> s) & 0xFF) + ((c2 >>> s) & 0xFF) + ((c3 >>> s) & 0xFF) + 2) >> 2;
            out |= m << s;
        }
        return out;
    }

    private static void setPos(ChunkVertexEncoder.Vertex v, Quad lead, float a, float b) {
        switch (lead.axis) {
            case 0 -> { v.x = a; v.y = lead.plane; v.z = b; }
            case 1 -> { v.x = a; v.y = b; v.z = lead.plane; }
            default -> { v.x = lead.plane; v.y = b; v.z = a; }
        }
    }

    private static final float RECT_EPS = 1.0F / 64.0F;

    /**
     * 遠景（放寬合併）的矩形：一個四邊形，四個角用那個角所在格子原本的顏色、AO，往外多蓋 RECT_EPS 蓋住和鄰格的 T 形接縫
     * （128 格外 1/64 格不到半個像素）。邊上中間的漸層（扇形每個整數點都有）沒了，只剩四個角之間的內插。
     */
    private static void emitRect(Acc acc, Quad lead, int a0, int b0, int w, int h) {
        Quad[] cells = acc.cells;
        int bits = (lead.bits & ~7) | lead.code;
        ChunkVertexEncoder.Vertex[] out = acc.out;
        // 逆時針：(a0,b0) → (a0+w,b0) → (a0+w,b0+h) → (a0,b0+h)；原本的面是順時針就反過來
        int[] ka = {0, 1, 1, 0}, kb = {0, 0, 1, 1};
        for (int i = 0; i < 4; i++) {
            int k = lead.reverse ? (4 - i) & 3 : i;
            int pa = a0 + ka[k] * w, pb = b0 + kb[k] * h;
            int cA = Math.min(pa, a0 + w - 1), cB = Math.min(pb, b0 + h - 1);
            Quad c = cells[cB * 16 + cA];
            if (c == null) c = lead;
            int vi = c.vertexAt(pa - cA, pb - cB);
            ChunkVertexEncoder.Vertex v = out[i];
            setPos(v, lead, pa + (ka[k] == 0 ? -RECT_EPS : RECT_EPS), pb + (kb[k] == 0 ? -RECT_EPS : RECT_EPS));
            v.color = c.vColor[vi];
            v.ao = c.vAo[vi];
            v.u = lead.cu;
            v.v = lead.cv;
            v.light = lead.light;
        }
        lead.buf.push(out, bits);
        MergeStats.inc(MergeStats.FAN);
        MergeStats.inc(MergeStats.OUT);
        if (lead.relaxed) MergeStats.inc(MergeStats.FAR_OUT);
    }

    /** 一個 w x h 的矩形：中心點對邊上每一個整數點的扇形，每兩個三角形一個四邊形（中心, B[k], B[k+1], B[k+2]）。 */
    private static void emitFan(Acc acc, Quad lead, int a0, int b0, int w, int h) {
        int n = 0;
        // 沿邊界走一圈：(a0,b0) → +a → +b → -a → -b（在 (a, b) 平面上是逆時針）
        for (int k = 0; k < w; k++) { acc.ba[n] = a0 + k; acc.bb[n] = b0; n++; }
        for (int k = 0; k < h; k++) { acc.ba[n] = a0 + w; acc.bb[n] = b0 + k; n++; }
        for (int k = 0; k < w; k++) { acc.ba[n] = a0 + w - k; acc.bb[n] = b0 + h; n++; }
        for (int k = 0; k < h; k++) { acc.ba[n] = a0; acc.bb[n] = b0 + h - k; n++; }
        float ca = a0 + w * 0.5F, cb = b0 + h * 0.5F;
        int bits = (lead.bits & ~7) | lead.code;
        // 邊上每一點：矩形裡有這個角的那一格（右邊、下邊的點取最後一格）原本的顏色、AO——生態域顏色的漸層、邊上的 AO 照樣內插
        Quad[] cells = acc.cells;
        for (int k = 0; k < n; k++) {
            int pa = (int) acc.ba[k], pb = (int) acc.bb[k];
            int cA = Math.min(pa, a0 + w - 1), cB = Math.min(pb, b0 + h - 1);
            Quad c = cells[cB * 16 + cA];
            if (c == null) c = lead;
            int vi = c.vertexAt(pa - cA, pb - cB);
            acc.pColor[k] = c.vColor[vi];
            acc.pAo[k] = c.vAo[vi];
        }
        // 中心點：四個角的平均顏色；AO 取最亮的（矩形裡面的角上方四格都是空氣，沒有遮蔽）
        int k0 = 0, k1 = w, k2 = w + h, k3 = 2 * w + h;
        int centerColor = avgColor(acc.pColor[k0], acc.pColor[k1], acc.pColor[k2], acc.pColor[k3]);
        float centerAo = Math.max(Math.max(acc.pAo[k0], acc.pAo[k1]), Math.max(acc.pAo[k2], acc.pAo[k3]));
        ChunkVertexEncoder.Vertex[] out = acc.out;
        for (int k = 0; k < n; k += 2) {
            for (int vi = 0; vi < 4; vi++) {
                ChunkVertexEncoder.Vertex v = out[vi];
                if (vi == 0) {
                    setPos(v, lead, ca, cb);
                    v.color = centerColor;
                    v.ao = centerAo;
                } else {
                    int bIdx = k + vi - 1;
                    int idx = lead.reverse ? (n - (bIdx % n)) % n : bIdx % n;
                    setPos(v, lead, acc.ba[idx], acc.bb[idx]);
                    v.color = acc.pColor[idx];
                    v.ao = acc.pAo[idx];
                }
                v.u = lead.cu;
                v.v = lead.cv;
                v.light = lead.light;
            }
            lead.buf.push(out, bits);
            MergeStats.inc(MergeStats.FAN);
            MergeStats.inc(MergeStats.OUT);
            if (lead.relaxed) MergeStats.inc(MergeStats.FAR_OUT);
        }
    }
}
