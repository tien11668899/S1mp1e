package dev.s1mp1e.client.real.sodium;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.caffeinemc.mods.sodium.client.gpu.arena.PendingUpload;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.BuilderTaskOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.buffers.ChunkModelBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionMeshParts;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataUnsafe;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.builder.ChunkMeshBufferBuilder;
import net.caffeinemc.mods.sodium.client.util.NativeBuffer;
import net.minecraft.client.Minecraft;
import org.lwjgl.system.MemoryUtil;

/**
 * S1mp1e Real：實心地形改用「每個區塊自己的索引」來畫——同一個區塊、同一個面向裡，編碼後 20 位元組完全相同的頂點只留一份，
 * 相鄰的四邊形共用角上的頂點。
 *
 * <p>為什麼：地形卡在頂點著色器跑的次數。Sodium 的實心 pass 每個四邊形有 4 個獨立的頂點，配一份共用的 0,1,2,2,3,0 索引；
 * NVIDIA 一批最多 32 個不同的頂點，所以每個四邊形永遠算 4 次。貼圖照世界座標鋪的面（TerrainMerge 的鋪法）在相鄰格子共用的角上
 * 編碼出一模一樣的頂點，去重後每個四邊形平均只要算 2～3 次（三角形數不變）。
 *
 * <p>流程（Sodium 0.9.2+mc26.3。半透明本來就走「區塊自己的索引」這條路，這裡把實心也接上去）：
 * <ol>
 *   <li>建網格（工作執行緒）：{@code ChunkBuildBuffers.createMesh} 開頭 {@link #beginMesh}——每個面向的頂點緩衝就地去重，
 *       產生 u32 索引（每個四邊形 6 個，Sodium 的 0-2 對角線不變）；結尾 {@link #finishMesh}——照頂點段（slot）的順序把各面向的
 *       索引接成一份、加上前面 slot 的頂點數（= 以區塊第一個頂點為 0 的索引），掛到 BuiltSectionMeshParts 上（{@link IndexedMeshParts}）。</li>
 *   <li>上傳（渲染執行緒）：{@code RenderRegionManager.uploadResults} 結尾 {@link #uploadIndices}——索引傳進區域的索引 arena、
 *       {@code setIndexData}（本地索引旗標）；這種區塊的七個「頂點數」欄位改放每個 slot 的<b>索引數</b>。</li>
 *   <li>畫：實心 pass 綁區域的索引緩衝；{@link #addRuns} 照 slot 順序把連續、看得到的 slot 合成一次繪製，
 *       vertexOffset 一律是區塊的第一個頂點。</li>
 * </ol>
 *
 * <p>開關：{@code S1MP1E_REAL_INDEXED=1} 打開（啟動時讀一次，預設關）；{@code =stats} 只統計（去重率、模擬的頂點著色次數），
 * 網格、上傳、繪製一律不動。哪裡不對勁就 {@link #kill}：關掉並重建地形，直到重新啟動。
 */
public final class IndexedOpaque {
    private IndexedOpaque() {
    }

    private static final String ENV = System.getenv("S1MP1E_REAL_INDEXED");
    /** {@code S1MP1E_REAL_INDEXED=stats}：只統計，不改任何東西。 */
    public static final boolean ENV_STATS = "stats".equalsIgnoreCase(ENV);
    /**
     * 預設開（2026-12-03：正午實心 pass 0.533 → 0.474 ms、整幀 −0.03..−0.07 ms；跑完所有場景、換維度後的截圖沒有亂飛的三角形）。
     * {@code S1MP1E_REAL_INDEXED=0} 關掉。
     */
    public static final boolean ENV_ON = !ENV_STATS && !"0".equals(ENV);

    /** 一個區塊（一個 pass）超過這麼多頂點就不去重，用一般的四邊形索引（不共用頂點）。 */
    public static final int MAX_SECTION_VERTICES = 65535 * 4;
    /** CompactChunkVertex：位置 8、顏色 4、貼圖座標 4、光照與資料 4。別的格式不去重。 */
    public static final int VERTEX_STRIDE = 20;
    private static final int SLOTS = ModelQuadFacing.COUNT;

    /** 每建一個 RenderSectionManager（載入世界、重建地形）鎖一次：= ENV_ON 且沒被 kill。工作執行緒也讀。 */
    private static volatile boolean active;
    private static volatile boolean killed;
    /** cutout（樹葉、草花）也走共用頂點（Real.cutoutIndexOn；latch 時鎖）。 */
    private static volatile boolean cutoutActive;
    /** 帶頭頂點：鋪貼圖的面其他三個角只比位置、顏色、光照、區塊編號（Real.provokeOn、只在 Vulkan；latch 時鎖）。 */
    private static volatile boolean provokeActive;
    private static final AtomicInteger MISSING = new AtomicInteger();
    private static final AtomicInteger DEDUP_ERRORS = new AtomicInteger();

    /** RenderSectionManager 建好時呼叫（RealSodiumIndexedLatchMixin）。之後建的區域、儲存、網格工作都看這個值。 */
    public static void latch() {
        // 只在寫實光影接手地形時（TerrainMerge 用鋪法寫單格，共用得到頂點；Iris、原版的著色器看不懂鋪法）。
        // Real 改了這個狀態會整個重建地形（新的 RenderSectionManager → 再鎖一次）
        boolean on = ENV_ON && !killed && dev.s1mp1e.client.real.Real.terrainMergeOn;
        boolean cut = on && dev.s1mp1e.client.real.Real.cutoutIndexOn;
        if (on || active) System.out.println("[S1mp1e] Real: indexed solid terrain " + (on ? "ON" : "OFF") + (cut ? " (+ cutout)" : ""));
        active = on;
        cutoutActive = cut;
        boolean prov = false;
        try {
            prov = on && dev.s1mp1e.client.real.Real.provokeOn && dev.s1mp1e.client.real.RealPipelines.vulkanBackend();
        } catch (Throwable ignored) {
        }
        provokeActive = prov;
        if (on) System.out.println("[S1mp1e] Real: shared corners across textures " + (prov ? "ON" : "OFF"));
        MISSING.set(0);
    }

    public static boolean active() {
        return active;
    }

    public static boolean cutoutActive() {
        return cutoutActive && active;
    }

    /** 這個 pass 是不是走區塊自己的索引（實心；cutout 在 cutoutActive 時）。 */
    public static boolean isIndexed(TerrainRenderPass pass) {
        return active && (pass == DefaultTerrainRenderPasses.SOLID || pass == DefaultTerrainRenderPasses.CUTOUT && cutoutActive);
    }

    /** createMesh 要不要做事：打開時，或 stats 模式（只算不改）。 */
    public static boolean wantsMesh(TerrainRenderPass pass) {
        return pass == DefaultTerrainRenderPasses.SOLID && (active || ENV_STATS && !killed)
                || pass == DefaultTerrainRenderPasses.CUTOUT && active && cutoutActive;
    }

    /** 關掉（直到重新啟動），並在渲染執行緒重建整個地形（新的 RenderSectionManager 會鎖成關）。可以在任何執行緒呼叫。 */
    public static void kill(String why, Throwable error) {
        if (killed) return;
        killed = true;
        System.out.println("[S1mp1e] Real: indexed solid terrain switched OFF until restart: " + why);
        if (error != null) error.printStackTrace();
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.level != null && mc.levelExtractor != null) mc.levelExtractor.allChanged();
        });
    }

    // ------------------------------------------------------------------------------------------------
    // 建網格（工作執行緒；每個 ChunkBuildBuffers 一份 Scratch，不會被兩條執行緒同時用）

    /** 一條建網格執行緒的暫存（掛在 ChunkBuildBuffers 上，見 RealSodiumIndexedBuffersMixin）。只會長大、不縮。 */
    public static final class Scratch {
        final int[][] idx = new int[SLOTS][];
        final int[] idxLen = new int[SLOTS];
        /** 每個面向（ordinal）在 createMesh 看到的頂點數（去重後）。 */
        final int[] vertices = new int[SLOTS];
        final int[] quad = new int[4];
        /** beginMesh 做完、等 finishMesh 接手（stats 模式不設）。 */
        boolean pending;
        /** forceUnassigned（只有半透明會）：slot 不是一個面向一段 → 結尾照 slot 的頂點數產生一般的四邊形索引。 */
        boolean slotPlain;
        int[] table = new int[0];
        long[] w0 = new long[0], w1 = new long[0];
        int[] w2 = new int[0];
        int[] stamp = new int[0];
        int gen;
        long[] order = new long[0];

        long[] orderArray(int n) {
            if (order.length < n) order = new long[Math.max(n, order.length + (order.length >> 1))];
            return order;
        }

        /** createMesh 開頭先清：上一次 createMesh 中途丟了例外、沒走到結尾時，別把舊的索引掛到下一個 pass 的網格上。 */
        public void reset() {
            pending = false;
        }

        int[] indexArray(int facing, int length) {
            int[] a = idx[facing];
            if (a == null || a.length < length) idx[facing] = a = new int[Math.max(length, a == null ? 1536 : a.length + (a.length >> 1))];
            return a;
        }

        int[] clearedTable(int size) {
            if (table.length < size) table = new int[size];
            else Arrays.fill(table, 0, size, 0);
            return table;
        }

        void ensureWork(int n) {
            if (w0.length < n) {
                int c = Math.max(n, w0.length + (w0.length >> 1));
                w0 = new long[c];
                w1 = new long[c];
                w2 = new int[c];
            }
        }

        int[] stamps(int n) {
            if (stamp.length < n) {
                stamp = new int[Math.max(n, stamp.length + (stamp.length >> 1))];
                gen = 0;
            }
            return stamp;
        }

        int nextGen() {
            if (++gen == Integer.MAX_VALUE) {
                Arrays.fill(stamp, 0);
                gen = 1;
            }
            return gen;
        }
    }

    /**
     * createMesh 開頭：每個面向的頂點就地去重（打開時）或只統計（stats 模式），算好每個面向的索引。
     *
     * @param builder         這個 pass 的 BakedChunkModelBuilder（七個面向各一個頂點緩衝）
     * @param forceUnassigned createMesh 的同名參數（實心永遠是 false；是 true 時全部改走一般四邊形索引）
     */
    public static void beginMesh(Scratch s, ChunkModelBuilder builder, boolean forceUnassigned) {
        s.pending = false;
        if (builder == null) return;
        boolean write = active;   // stats 模式：只算，不改頂點緩衝
        s.slotPlain = forceUnassigned;
        long total = 0;
        for (int f = 0; f < SLOTS; f++) total += builder.getVertexBuffer(ModelQuadFacing.VALUES[f]).count();
        boolean dedup = !forceUnassigned && total <= MAX_SECTION_VERTICES;
        long quads = 0, unique = 0, shaded = 0;
        for (int f = 0; f < SLOTS; f++) {
            ChunkMeshBufferBuilder buf = builder.getVertexBuffer(ModelQuadFacing.VALUES[f]);
            int n = buf.count();
            s.idxLen[f] = 0;
            s.vertices[f] = n;
            if (n <= 0) continue;
            int u = dedup ? dedupFacing(s, buf, f, n, write) : -1;
            if (u < 0) {
                plainFacing(s, f, n);
                u = (n >> 2) << 2;
            } else if (write) {
                // 緩衝前 u 個頂點 = 去重後的頂點；不成四邊形的尾巴（n 不是 4 的倍數）一起丟掉（Sodium 本來也不畫）
                if (u != n) ((IndexedVertexBuffer) buf).s1mp1e$truncate(u);
                s.vertices[f] = u;
            }
            quads += n >> 2;
            unique += u;
            if (!write) shaded += simulate(s, s.idx[f], s.idxLen[f], Math.max(u, n));   // 模擬只在 stats 模式（每個索引一次，打開時省下這份 CPU）
        }
        s.pending = write;
        record(quads, unique, shaded);
    }

    /** createMesh 結尾：照 slot 順序把各面向的索引接成一份（加上前面 slot 的頂點數），掛到網格上。 */
    public static void finishMesh(Scratch s, BuiltSectionMeshParts mesh) {
        if (!s.pending) return;
        s.pending = false;
        if (mesh == null) return;   // 這個 pass 沒有頂點
        IndexedMeshParts parts = (IndexedMeshParts) mesh;
        int[] seg = mesh.getVertexSegments();   // [頂點數, 面向 ordinal] x 7，slot 順序（UNASSIGNED、建網格時看得到的、看不到的）
        int slots = Math.min(SLOTS, seg.length >> 1);
        int[] elements = new int[SLOTS];
        long total = 0;
        for (int i = 0; i < slots; i++) {
            int count = seg[i << 1];
            if (count <= 0) continue;
            int e;
            if (s.slotPlain) {
                e = (count >> 2) * 6;
            } else {
                int f = seg[(i << 1) + 1];
                if (f < 0 || f >= SLOTS || count != s.vertices[f]) {
                    kill("mesh layout mismatch (slot " + i + ": " + count + " vertices, facing " + f + ")", null);
                    return;
                }
                e = s.idxLen[f];
            }
            elements[i] = e;
            total += e;
        }
        if (total == 0) {
            parts.s1mp1e$setIndexData(null, elements);   // 有頂點但沒有完整的四邊形：什麼都不畫
            return;
        }
        if (total > Integer.MAX_VALUE / 4) {
            kill("too many indices in one section: " + total, null);
            return;
        }
        NativeBuffer buffer = new NativeBuffer((int) total * 4);
        try {
            long dst = MemoryUtil.memAddress(buffer.getDirectBuffer());
            int base = 0;
            for (int i = 0; i < slots; i++) {
                int count = seg[i << 1];
                if (count <= 0) continue;
                if (s.slotPlain) {
                    for (int q = 0, n = count >> 2; q < n; q++, dst += 24) {
                        int v = base + (q << 2);
                        MemoryUtil.memPutInt(dst, v);
                        MemoryUtil.memPutInt(dst + 4, v + 1);
                        MemoryUtil.memPutInt(dst + 8, v + 2);
                        MemoryUtil.memPutInt(dst + 12, v + 2);
                        MemoryUtil.memPutInt(dst + 16, v + 3);
                        MemoryUtil.memPutInt(dst + 20, v);
                    }
                } else {
                    int f = seg[(i << 1) + 1];
                    int[] src = s.idx[f];
                    for (int k = 0, len = s.idxLen[f]; k < len; k++, dst += 4) MemoryUtil.memPutInt(dst, src[k] + base);
                }
                base += count;
            }
            parts.s1mp1e$setIndexData(buffer, elements);
        } catch (RuntimeException e) {
            buffer.free();
            kill("index build failed", e);
        }
    }

    /**
     * 一個面向就地去重：回傳去重後的頂點數（索引寫進 s.idx[f]）；失敗（格式不對、例外）回傳 -1，頂點緩衝原封不動。
     * write = false（stats 模式）只算索引，不寫回。
     */
    private static int dedupFacing(Scratch s, ChunkMeshBufferBuilder buf, int f, int n, boolean write) {
        try {
            ByteBuffer data = buf.slice();
            if (data.remaining() != n * VERTEX_STRIDE) return -1;
            long base = MemoryUtil.memAddress(data);
            int quads = n >> 2;
            int[] out = s.indexArray(f, quads * 6);
            int size = 64;
            while (size < n * 2) size <<= 1;   // 開放定址，負載 ≤ 50%
            int[] table = s.clearedTable(size);
            int mask = size - 1;
            s.ensureWork(n);
            long[] w0 = s.w0, w1 = s.w1;
            int[] w2 = s.w2, id = s.quad;
            int unique = 0, k = 0;
            // 先排四邊形的順序（Real.quadSortOn）：同一個平面的放一起、平面裡照 4x4 格、格子裡照 Morton。Sodium 照 y、z、x 的順序走
            // 方塊，±X 的面前後相鄰的四邊形常在不同的平面上，共用的角隔很遠才再出現——顯示卡的頂點快取（一批 32 個不同的頂點）
            // 早就把它換掉了，同一個頂點又算一次。排過之後頂點的編號也照第一次出現的順序，比較連續。
            // 位置只看 CompactChunkVertex 第一個 int（每軸 20 位元定點的高 10 位：1/32 格，0 = -8 格）。key 的低 32 位是原本的
            // 順序：同一個位置的四邊形（疊在一起的那種）先後不變
            long[] order = null;
            if (dev.s1mp1e.client.real.Real.quadSortOn && quads > 1) {
                order = s.orderArray(quads);
                ModelQuadFacing facing = ModelQuadFacing.VALUES[f];
                int axis = facing.isAligned() ? facing.getAxis() : -1;
                long qp = base;
                for (int q = 0; q < quads; q++, qp += 4L * VERTEX_STRIDE) {
                    int h0 = MemoryUtil.memGetInt(qp), h2 = MemoryUtil.memGetInt(qp + 2L * VERTEX_STRIDE);
                    int x = ((h0 & 1023) + (h2 & 1023)) >> 1, y = (((h0 >>> 10) & 1023) + ((h2 >>> 10) & 1023)) >> 1,
                        z = (((h0 >>> 20) & 1023) + ((h2 >>> 20) & 1023)) >> 1;
                    long key;
                    if (axis < 0) {
                        key = (1L << 20) | morton3(x >> 5, y >> 5, z >> 5);
                    } else {
                        int plane = axis == 0 ? x : axis == 1 ? y : z;
                        int u = (axis == 0 ? y : x) >> 5, v = (axis == 2 ? y : z) >> 5;
                        key = ((long) plane << 10) | ((u >> 2) << 7) | ((v >> 2) << 4) | morton2(u & 3, v & 3);
                    }
                    order[q] = key << 32 | q;
                }
                Arrays.sort(order, 0, quads);
            }
            boolean provoke = provokeActive && write;
            for (int qi = 0; qi < quads; qi++) {
                int q = order != null ? (int) order[qi] : qi;
                long p = base + (long) q * 4L * VERTEX_STRIDE;
                // 帶頭頂點（provokeActive）：鋪貼圖的面（材質的低 3 位不是 1）、不會擺動的類別（樹葉、草花除外），第 1..3 個角只比
                // 位置、顏色（含 AO）、方塊光、天空光、區塊編號——貼圖座標（位元組 12..15）和材質（位元組 18）歸零，不同貼圖的相鄰面
                // 也共用；第 0 個角（三角形的第一個頂點 = Vulkan 的 flat 來源）照舊完整比對。著色器的貼圖中央、類別、鋪法都從它拿
                boolean share = false;
                if (provoke) {
                    int mat = (MemoryUtil.memGetInt(p + 16) >>> 16) & 0xFF, cls = mat >>> 3;
                    share = (mat & 7) != 1 && cls != dev.s1mp1e.client.real.RealBlockClass.LEAVES
                            && cls != dev.s1mp1e.client.real.RealBlockClass.PLANTS && cls != dev.s1mp1e.client.real.RealBlockClass.TALL_TOP;
                }
                for (int c = 0; c < 4; c++, p += VERTEX_STRIDE) {
                    long a = MemoryUtil.memGetLong(p), b = MemoryUtil.memGetLong(p + 8);
                    int d = MemoryUtil.memGetInt(p + 16);
                    if (share && c != 0) {
                        b &= 0xFFFFFFFFL;
                        d &= 0xFF00FFFF;
                    }
                    int slot = hash(a, b, d) & mask, e;
                    while ((e = table[slot]) != 0) {
                        int t = e - 1;
                        if (w0[t] == a && w1[t] == b && w2[t] == d) break;
                        slot = (slot + 1) & mask;
                    }
                    if (e == 0) {
                        w0[unique] = a;
                        w1[unique] = b;
                        w2[unique] = d;
                        e = ++unique;   // 表裡放編號 + 1（0 = 空）
                        table[slot] = e;
                    }
                    id[c] = e - 1;
                }
                // 兩個三角形 0,1,2 和 0,2,3（Sodium 的 0,1,2,2,3,0 同一條對角線、同樣的繞向，只是第二個三角形從 0 開始）：
                // 第 0 個頂點是兩個三角形的第一個頂點（Vulkan 的 flat 從它來）
                out[k++] = id[0];
                out[k++] = id[1];
                out[k++] = id[2];
                out[k++] = id[0];
                out[k++] = id[2];
                out[k++] = id[3];
            }
            if (write) {
                // 全部讀完才寫回（讀寫不重疊，中途出錯緩衝也沒被動過）
                long dst = base;
                for (int u = 0; u < unique; u++, dst += VERTEX_STRIDE) {
                    MemoryUtil.memPutLong(dst, w0[u]);
                    MemoryUtil.memPutLong(dst + 8, w1[u]);
                    MemoryUtil.memPutInt(dst + 16, w2[u]);
                }
            }
            s.idxLen[f] = k;
            return unique;
        } catch (RuntimeException e) {
            if (DEDUP_ERRORS.getAndIncrement() == 0) {
                System.out.println("[S1mp1e] Real: vertex dedup failed, plain quad indices for that facing: " + e);
                e.printStackTrace();
            }
            return -1;
        }
    }

    /** 不去重：一般的四邊形索引（4q + 0,1,2,2,3,0），頂點不動；n 不是 4 的倍數時尾巴不畫。 */
    private static void plainFacing(Scratch s, int f, int n) {
        int quads = n >> 2;
        int[] out = s.indexArray(f, quads * 6);
        int k = 0;
        for (int q = 0, v = 0; q < quads; q++, v += 4) {
            out[k++] = v;
            out[k++] = v + 1;
            out[k++] = v + 2;
            out[k++] = v + 2;
            out[k++] = v + 3;
            out[k++] = v;
        }
        s.idxLen[f] = k;
        s.vertices[f] = n;
    }

    private static int morton2(int a, int b) {
        return (a & 1) | ((b & 1) << 1) | ((a & 2) << 1) | ((b & 2) << 2);
    }

    private static int morton3(int a, int b, int c) {
        int m = 0;
        for (int i = 0; i < 5; i++) m |= ((a >> i) & 1) << (3 * i) | ((b >> i) & 1) << (3 * i + 1) | ((c >> i) & 1) << (3 * i + 2);
        return m;
    }

    private static int hash(long a, long b, int c) {
        long h = a * 0x9E3779B97F4A7C15L + b * 0xC2B2AE3D27D4EB4FL + (c & 0xFFFFFFFFL) * 0x165667B19E3779F9L;
        h ^= h >>> 32;
        h *= 0xD6E8FEB86659FD93L;
        h ^= h >>> 32;
        return (int) h;
    }

    // ------------------------------------------------------------------------------------------------
    // 統計：去重率、照 NVIDIA 的批次（最多 32 個不同頂點 / 96 個索引）模擬的頂點著色次數

    private static final AtomicLong ST_SECTIONS = new AtomicLong(), ST_QUADS = new AtomicLong(),
            ST_UNIQUE = new AtomicLong(), ST_SHADED = new AtomicLong();

    private static long simulate(Scratch s, int[] idx, int len, int vertexCount) {
        if (len <= 0 || vertexCount <= 0) return 0;
        int[] stamp = s.stamps(vertexCount);
        int gen = s.nextGen(), unique = 0, used = 0;
        long shaded = 0;
        for (int i = 0; i + 2 < len; i += 3) {
            int a = idx[i], b = idx[i + 1], c = idx[i + 2];
            int fresh = fresh(stamp, gen, a, b, c);
            if (unique + fresh > 32 || used + 3 > 96) {
                gen = s.nextGen();
                unique = 0;
                used = 0;
                fresh = fresh(stamp, gen, a, b, c);
            }
            stamp[a] = gen;
            stamp[b] = gen;
            stamp[c] = gen;
            unique += fresh;
            shaded += fresh;
            used += 3;
        }
        return shaded;
    }

    private static int fresh(int[] stamp, int gen, int a, int b, int c) {
        int n = stamp[a] != gen ? 1 : 0;
        if (b != a && stamp[b] != gen) n++;
        if (c != a && c != b && stamp[c] != gen) n++;
        return n;
    }

    private static void record(long quads, long unique, long shaded) {
        ST_QUADS.addAndGet(quads);
        ST_UNIQUE.addAndGet(unique);
        ST_SHADED.addAndGet(shaded);
        long n = ST_SECTIONS.incrementAndGet();
        if ((n & 511) == 0) {
            long q = Math.max(1, ST_QUADS.get());
            System.out.println(String.format("[S1mp1e] Real: indexed solid %s: %d sections, %d quads, vertices/quad %.2f, simulated shading/quad %.2f (plain 4.00)",
                    active ? "on" : "stats", n, q, ST_UNIQUE.get() / (double) q, ST_SHADED.get() / (double) q));
        }
    }

    // ------------------------------------------------------------------------------------------------
    // 上傳（渲染執行緒；RenderRegionManager.uploadResults 結尾，Sodium 已經傳好頂點）

    private record Entry(int section, int upload, int[] elements) {
    }

    /** 這一批建好的區塊：實心的索引傳進區域的索引 arena，設成本地索引，七個數量欄位改放每個 slot 的索引數。 */
    public static void uploadIndices(RenderRegion region, Collection<BuilderTaskOutput> results) {
        if (!active) return;
        boolean moved = uploadPass(region, results, DefaultTerrainRenderPasses.SOLID);
        if (cutoutActive) moved |= uploadPass(region, results, DefaultTerrainRenderPasses.CUTOUT);
        if (moved) region.onIndexBufferChange();   // 索引緩衝搬家了：所有 pass 的起點重算（RealSodiumIndexedRegionMixin 補上走本地索引的 pass）
    }

    /** 一個 pass 的本地索引上傳（回傳：索引緩衝有沒有搬家）。 */
    private static boolean uploadPass(RenderRegion region, Collection<BuilderTaskOutput> results, TerrainRenderPass pass) {
        if (killed) return false;
        try {
            int passIndex = DefaultTerrainRenderPasses.getPassIndex(pass);
            ArrayList<Entry> entries = null;
            ArrayList<PendingUpload> uploads = null;
            for (BuilderTaskOutput output : results) {
                if (!(output instanceof ChunkBuildOutput build)) continue;
                int section = output.section.getSectionIndex();
                SectionRenderDataStorage storage = region.getStorage(pass);
                if (storage != null) storage.removeIndexData(section);   // 重建了，或這次沒有實心的面
                BuiltSectionMeshParts mesh = build.getMesh(pass);
                if (mesh == null) continue;
                IndexedMeshParts parts = (IndexedMeshParts) mesh;
                if (entries == null) {
                    entries = new ArrayList<>();
                    uploads = new ArrayList<>();
                }
                NativeBuffer data = parts.s1mp1e$indexData();
                if (data == null) {
                    if (!parts.s1mp1e$indexed()) kill(pass + " mesh without index data (section " + section + ")", null);
                    entries.add(new Entry(section, -1, null));
                } else {
                    entries.add(new Entry(section, uploads.size(), parts.s1mp1e$elementCounts()));
                    uploads.add(new PendingUpload(data, RenderRegion.packOwnerIndex(section, passIndex)));
                }
            }
            if (entries == null) return false;
            boolean moved = !uploads.isEmpty() && region.createResources().getIndexAllocator().upload(uploads.stream());
            SectionRenderDataStorage storage = region.createStorage(pass);
            // 照輸出的順序套用：同一個區塊在一批裡出現兩次時，後面的蓋掉前面的（和 Sodium 自己的頂點一樣）
            for (Entry entry : entries) {
                int section = entry.section();
                if (entry.upload() < 0) {
                    storage.removeIndexData(section);
                    long ptr = storage.getDataPointer(section);
                    for (int i = 0; i < SLOTS; i++) SectionRenderDataUnsafe.setVertexCount(ptr, i, 0);
                    SectionRenderDataUnsafe.setSliceMask(ptr, 0);   // 不畫（也不會走到共用索引那條路）
                } else {
                    storage.setIndexData(section, uploads.get(entry.upload()).getResult());   // 本地索引的起點 + 旗標
                    long ptr = storage.getDataPointer(section);
                    int[] e = entry.elements();
                    for (int i = 0; i < SLOTS; i++) SectionRenderDataUnsafe.setVertexCount(ptr, i, e[i]);   // 從此是「索引數」
                }
            }
            region.clearCachedBatchFor(pass);
            return moved;
        } catch (RuntimeException e) {
            kill("index upload failed (" + pass + ")", e);
            return false;
        }
    }

    // ------------------------------------------------------------------------------------------------
    // 畫（渲染執行緒；DefaultChunkRenderer.fillCommandBuffer）

    /**
     * 一個本地索引的實心區塊的繪製指令：slot 照存放順序走，連續、看得到的 slot 合成一次繪製。
     * 七個數量欄位是索引數（{@link #uploadIndices}）；索引以區塊第一個頂點為 0，所以 vertexOffset 一律是 baseVertex。
     */
    public static void addRuns(MultiDrawBatch batch, long pMeshData, int mask) {
        long index = SectionRenderDataUnsafe.getBaseElement(pMeshData);
        int baseVertex = (int) SectionRenderDataUnsafe.getBaseVertex(pMeshData);
        long facings = SectionRenderDataUnsafe.getFacingList(pMeshData);
        int size = batch.size;
        long runStart = 0, run = 0;
        for (int slot = 0; slot < SLOTS; slot++) {
            long count = SectionRenderDataUnsafe.getVertexCount(pMeshData, slot);
            if (count == 0) continue;   // 空的 slot 不打斷連續的一段
            int facing = (int) ((facings >>> (slot << 3)) & 0xFFL);
            if (((mask >>> facing) & 1) != 0) {
                if (run == 0) runStart = index;
                run += count;
            } else if (run != 0) {
                batch.put(size++, (int) run, baseVertex, runStart);
                run = 0;
            }
            index += count;
        }
        if (run != 0) batch.put(size++, (int) run, baseVertex, runStart);
        batch.size = size;
    }

    /** 打開時，實心區塊走到了共用索引那條路（沒有本地索引）：區域的索引緩衝裡沒有共用的四邊形樣式，畫了會是亂的 → 不畫、關掉。 */
    public static void noteMissing(long pMeshData) {
        if (MISSING.getAndIncrement() == 0) {
            kill("solid section without local index data (slice mask " + SectionRenderDataUnsafe.getSliceMask(pMeshData) + ")", null);
        }
    }
}
