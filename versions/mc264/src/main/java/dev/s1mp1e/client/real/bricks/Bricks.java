package dev.s1mp1e.client.real.bricks;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.s1mp1e.client.perf.GpuProfiler;
import dev.s1mp1e.client.real.Real;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import org.lwjgl.system.MemoryUtil;

/**
 * S1mp1e Real 體素磚（2026-12-04，r27）：離相機 {@link #R} 格以外的區塊不畫 Sodium 的網格（實心、鏤空兩層），改成每個區塊畫一個
 * 緊貼的盒子，片段著色器在盒子裡一格一格走（3D DDA，{@link BrickBuilder} 的表層遮罩），打到的那一格照同一個地形著色器
 * （terrain.fsh 的 REAL_BRICK：同樣的貼圖、材質、光照）打光，寫回真正的深度。
 * <p>
 * 為什麼：地形卡在三角形的量（頂點、圖元組裝），192 格外那一圈佔了實心層的一半三角形（A/B 探測 J_ringskip：192 格外的網格
 * 全部不畫，實心 0.38 → 0.19 ms、鏤空 0.26 → 0.09 ms）。那裡一格方塊只有兩三個像素，一個盒子 12 個三角形取代幾百、幾千個。
 * <p>
 * 流程：Sodium 建一個離相機 {@link #BUILD} 格以外的區塊的網格時，順便用同一份方塊副本做磚（{@link #submit}，建網格的執行緒）；
 * 每幀（Sodium prepare 之前，{@link #update}）上傳新的磚、照相機距離決定哪些磚「接手」（帶遲滯）；Sodium 組實心、鏤空兩層的
 * 繪製清單時跳過接手的區塊（{@link #covers}）；主 pass 畫天空之前畫磚（{@link #draw}）。水、岩漿、玻璃（半透明那一層）照舊是
 * Sodium 的。地底的洞穴區塊不做磚（照不到天空，BrickBuilder 回 null），照舊是網格。只在 Vulkan。
 * <p>
 * S1MP1E_BRICKS=0 關；S1MP1E_BRICK_R 改距離；A/B 的 J_nobricks = 關（同一場比）。
 */
public final class Bricks {
    private Bricks() {
    }

    /** S1MP1E_BRICKS=0 關（預設開，只在 Vulkan）。 */
    private static final boolean ENV_OFF = "0".equals(System.getenv("S1MP1E_BRICKS"));
    /** 磚接手的距離（區塊中心到相機，格）；遲滯 {@link #HYST}。 */
    private static final double ENV_R = envD("S1MP1E_BRICK_R", 192.0);
    public static volatile double R = ENV_R;
    public static final double HYST = 16.0;
    /** 建網格時從這裡起順便做磚（比 R 近，走過去的時候磚已經好了）；比 {@link #DROP} 近的磚丟掉（省記憶體）。 */
    static volatile double BUILD = R - 32.0, DROP = R - 64.0;
    private static final int PAGE = 256, POOL_WORDS = 12 << 20;   // 48 MB
    /** 每幀最多上傳幾個磚。 */
    private static final int UPLOADS = 32;

    private static double envD(String k, double d) {
        try {
            String v = System.getenv(k);
            return v == null || v.isBlank() ? d : Double.parseDouble(v.trim());
        } catch (NumberFormatException e) {
            return d;
        }
    }

    private static volatile boolean broken;

    public static boolean on() {
        return !ENV_OFF && !broken && !Real.abOn("nobricks") && dev.s1mp1e.client.real.RealPipelines.vulkanBackend();
    }

    // ------------------------------------------------------------------ 建網格的執行緒

    /** 已知的區塊：true = 有磚（或正在上傳）、false = 做過、不適合做磚。沒有 = 不知道。 */
    private static final ConcurrentHashMap<Long, Boolean> KNOWN = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<Object[]> READY = new ConcurrentLinkedQueue<>();

    public static long key(int sx, int sy, int sz) {
        return ((long) sx & 0x3FFFFFL) | (((long) sz & 0x3FFFFFL) << 22) | (((long) sy & 0xFFFFFL) << 44);
    }

    /** 建網格的工作：這個區塊要不要順便做磚（用建這個工作時的相機）。 */
    public static boolean wantBuild(int sx, int sy, int sz, double camX, double camY, double camZ) {
        return on() && dist2(sx, sy, sz, camX, camY, camZ) > BUILD * BUILD;
    }

    /** 建網格的工作做完了磚（words = null：不適合做磚）。 */
    public static void submit(int sx, int sy, int sz, int[] words) {
        long k = key(sx, sy, sz);
        KNOWN.put(k, words != null);
        READY.add(new Object[] {k, words, sx, sy, sz});
    }

    /** 建網格的工作：區塊在 BUILD 以內重建了（方塊變了）——舊的磚丟掉。 */
    public static void dropIfAny(int sx, int sy, int sz) {
        long k = key(sx, sy, sz);
        if (KNOWN.remove(k) != null) READY.add(new Object[] {k, null, sx, sy, sz});
    }

    static double farLimit() {
        return Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0 * 1.5 + 64.0;
    }

    /** LodScheduler：看得到、在 BUILD 以外、還不知道能不能做磚的區塊 → 要 Sodium 重建一次（建網格時順便做磚）。 */
    public static boolean needsBuild(int sx, int sy, int sz, double camX, double camY, double camZ) {
        if (!on()) return false;
        double d2 = dist2(sx, sy, sz, camX, camY, camZ);
        if (d2 <= (BUILD + 8.0) * (BUILD + 8.0)) return false;
        double far = farLimit() - 32.0;
        if (d2 > far * far) return false;
        return !KNOWN.containsKey(key(sx, sy, sz));
    }

    static double dist2(int sx, int sy, int sz, double x, double y, double z) {
        double dx = sx * 16.0 + 8.0 - x, dy = sy * 16.0 + 8.0 - y, dz = sz * 16.0 + 8.0 - z;
        return dx * dx + dy * dy + dz * dz;
    }

    // ------------------------------------------------------------------ 渲染執行緒

    private static final class Brick {
        final long key;
        final int sx, sy, sz, addr, words;
        final float x0, y0, z0, x1, y1, z1;   // 世界座標的盒子（相對區塊原點再加原點）
        boolean active;
        int graceFrames;   // 剛交回網格：網格要等 Sodium 重組繪製批次才回來，磚多畫幾幀，不破洞
        Object region;
        int idx;           // 在 LIST 裡的位置

        Brick(long key, int sx, int sy, int sz, int addr, int words, int bb) {
            this.key = key;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.addr = addr;
            this.words = words;
            float ox = sx * 16.0F, oy = sy * 16.0F, oz = sz * 16.0F;
            x0 = ox + (bb & 15);
            y0 = oy + ((bb >> 4) & 15);
            z0 = oz + ((bb >> 8) & 15);
            x1 = ox + ((bb >> 12) & 15) + 1;
            y1 = oy + ((bb >> 16) & 15) + 1;
            z1 = oz + ((bb >> 20) & 15) + 1;
        }
    }

    private static final Long2ObjectOpenHashMap<Brick> BRICKS = new Long2ObjectOpenHashMap<>();
    /** 同一批磚的陣列（走訪比雜湊表的迭代器快）。 */
    private static final ArrayList<Brick> LIST = new ArrayList<>();
    /**
     * 每個 Sodium 區域（8 x 4 x 8 個區塊）一份 256 位元的遮罩：哪些區塊由磚接手（BrickFilter 一個區域查一次，每個區塊一個位元測試；
     * 以前每個區塊查一次雜湊表，飛行時組繪製批次的 5%）。
     */
    private static final Long2ObjectOpenHashMap<long[]> REGION_MASK = new Long2ObjectOpenHashMap<>();
    private static final Long2ObjectOpenHashMap<Object> REGION_OBJ = new Long2ObjectOpenHashMap<>();

    private static long regionKey(int rx, int ry, int rz) {
        return ((long) rx & 0x3FFFFFL) | (((long) rz & 0x3FFFFFL) << 22) | (((long) ry & 0xFFFFFL) << 44);
    }

    private static void setActive(Brick b, boolean a) {
        b.active = a;
        long rk = regionKey(b.sx >> 3, b.sy >> 2, b.sz >> 3);
        int li = net.caffeinemc.mods.sodium.client.render.chunk.LocalSectionIndex.pack(b.sx & 7, b.sy & 3, b.sz & 7);
        long[] m = REGION_MASK.get(rk);
        if (a) {
            if (m == null) REGION_MASK.put(rk, m = new long[4]);
            m[li >>> 6] |= 1L << (li & 63);
        } else if (m != null) {
            m[li >>> 6] &= ~(1L << (li & 63));
            if ((m[0] | m[1] | m[2] | m[3]) == 0L) REGION_MASK.remove(rk);
        }
    }

    /** BrickFilter：這個區域（原點的區塊座標）哪些區塊由磚接手；沒有 = null。 */
    static long[] regionMask(int regionChunkX, int regionChunkY, int regionChunkZ, Object region) {
        if (REGION_MASK.isEmpty()) return null;
        long rk = regionKey(regionChunkX >> 3, regionChunkY >> 2, regionChunkZ >> 3);
        long[] m = REGION_MASK.get(rk);
        if (m != null) REGION_OBJ.put(rk, region);
        return m;
    }

    private static void listAdd(Brick b) {
        b.idx = LIST.size();
        LIST.add(b);
    }

    private static void listRemove(Brick b) {
        int i = b.idx, last = LIST.size() - 1;
        if (i < 0 || i > last || LIST.get(i) != b) return;
        Brick t = LIST.get(last);
        LIST.set(i, t);
        t.idx = i;
        LIST.remove(last);
        b.idx = -1;
    }
    private static GpuBuffer pool;
    private static final BitSet USED = new BitSet(POOL_WORDS / PAGE);
    private static boolean fullLogged;
    private static int statActive, statDrawn, statUploads;
    private static long statWords;

    private static void ensurePool() {
        if (pool != null) return;
        pool = RenderSystem.getDevice().createBuffer(() -> "s1mp1e real bricks", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_COPY_DST,
                (long) POOL_WORDS * 4L);
        System.out.println("[S1mp1e] Real: voxel bricks on (ring " + (int) R + " blocks, pool " + (POOL_WORDS >> 18) + " MB)");
    }

    private static int alloc(int words) {
        int pages = (words + PAGE - 1) / PAGE, total = POOL_WORDS / PAGE;
        int i = USED.nextClearBit(0);
        while (i + pages <= total) {
            int used = USED.nextSetBit(i);
            if (used < 0 || used >= i + pages) {
                USED.set(i, i + pages);
                return i * PAGE;
            }
            i = USED.nextClearBit(used);
        }
        return -1;
    }

    private static void free(Brick b) {
        int p = b.addr / PAGE;
        USED.clear(p, p + (b.words + PAGE - 1) / PAGE);
        statWords -= b.words;
    }

    /** 每幀、Sodium prepare 之前（渲染執行緒）：上傳新的磚、決定哪些磚接手。 */
    private static final boolean BRICK_DEBUG_LOG = System.getenv("S1MP1E_BRICK_DEBUG") != null;
    private static boolean wasOn, everOn;
    private static double lastX = Double.NaN, lastY, lastZ, camNowX, camNowY, camNowZ;
    private static int graceLeft, idleFrames;

    private static Object lastLevel;

    public static void update() {
        if (BRICK_DEBUG_LOG) stats();
        // 換世界、換維度：全部丟掉（區塊座標指的是別的世界）
        Object lv = Minecraft.getInstance().level;
        if (lv != lastLevel) {
            lastLevel = lv;
            if (!BRICKS.isEmpty() || !READY.isEmpty()) clearAll();
        }
        // Sodium 的 prepare 每幀會被叫好幾次（陰影貼圖也畫地形）：只在主畫面那一次（Real.inLevel）做事。2026-12-04：以前把
        // 「不是主畫面」當成關掉，每幀清空、再要整個地形重建（正午 1% low 掉到 111）。寫實渲染器整個關掉時 Real.release 會清
        if (!Real.inLevel) return;
        if (!on()) {
            if (!BRICKS.isEmpty() || !READY.isEmpty()) clearAll();
            wasOn = false;
            return;
        }
        // A/B 的 J_brick128：磚從 128 格起接手（試更近的距離；切換時整個地形重建，讓 128..192 的區塊做磚）
        double wantR = Real.abOn("brick128") ? 128.0 : ENV_R;
        if (wantR != R) {
            R = wantR;
            BUILD = R - 32.0;
            DROP = R - 64.0;
            lastX = Double.NaN;
            listDirty = true;
            Minecraft mc = Minecraft.getInstance();
            mc.execute(() -> {
                if (mc.level != null && mc.levelExtractor != null) mc.levelExtractor.allChanged();
            });
        }
        if (!wasOn) {
            wasOn = true;
            // 關掉又打開（A/B 的 J_nobricks）：磚都丟了，遠處的區塊要重建一次才會再做磚（第一次是進世界時本來就在建）
            if (everOn) {
                Minecraft mc = Minecraft.getInstance();
                mc.execute(() -> {
                    if (mc.level != null && mc.levelExtractor != null) mc.levelExtractor.allChanged();
                });
            }
            everOn = true;
        }
        try {
            ensurePool();
            camNowX = dev.s1mp1e.client.real.Occlusion.cameraX();
            camNowY = dev.s1mp1e.client.real.Occlusion.cameraY();
            camNowZ = dev.s1mp1e.client.real.Occlusion.cameraZ();
            CommandEncoder enc = null;
            Object[] r;
            int n = 0;
            while (n < UPLOADS && (r = READY.poll()) != null) {
                long k = (Long) r[0];
                int[] w = (int[]) r[1];
                Brick old = BRICKS.remove(k);
                boolean wasActive = false;
                if (old != null) {
                    free(old);
                    listRemove(old);
                    wasActive = old.active;
                    if (old.active) setActive(old, false);
                    if (wasActive && w == null) clearRegion(old);
                }
                if (old != null) listDirty = true;
                if (w == null) continue;
                int addr = alloc(w.length);
                if (addr < 0) {
                    if (!fullLogged) {
                        fullLogged = true;
                        System.out.println("[S1mp1e] Real: voxel brick pool full (" + BRICKS.size() + " bricks); the rest stay meshes");
                    }
                    KNOWN.put(k, false);
                    if (wasActive) clearRegion(old);
                    continue;
                }
                if (enc == null) enc = RenderSystem.getDevice().createCommandEncoder();
                ByteBuffer bb = MemoryUtil.memAlloc(w.length * 4).order(ByteOrder.nativeOrder());
                try {
                    bb.asIntBuffer().put(w);
                    enc.writeToBuffer(pool.slice((long) addr * 4L, (long) w.length * 4L), bb);
                } finally {
                    MemoryUtil.memFree(bb);
                }
                listDirty = true;
                Brick b = new Brick(k, (Integer) r[2], (Integer) r[3], (Integer) r[4], addr, w.length, w[0]);
                if (old != null) b.region = old.region;
                // 新的磚當場決定接不接手（不必為了它把全部磚再看一遍）
                double d2n = dist2(b.sx, b.sy, b.sz, camNowX, camNowY, camNowZ);
                setActive(b, wasActive ? d2n > (R - HYST) * (R - HYST) : d2n > (R + HYST) * (R + HYST));
                if (wasActive && !b.active) {
                    b.graceFrames = 12;
                    graceLeft++;
                    clearRegion(b);
                }
                BRICKS.put(k, b);
                listAdd(b);
                statWords += w.length;
                statUploads++;
                n++;
            }
            double cx = dev.s1mp1e.client.real.Occlusion.cameraX(), cy = dev.s1mp1e.client.real.Occlusion.cameraY(),
                    cz = dev.s1mp1e.client.real.Occlusion.cameraZ();
            // 接手與否只和相機位置有關：沒移動 1 格、沒有新的磚、沒有正在交回網格的，就不必每幀全部看一遍
            double mx = cx - lastX, my = cy - lastY, mz = cz - lastZ;
            boolean idle = graceLeft == 0 && mx * mx + my * my + mz * mz < 1.0 && (++idleFrames & 15) != 0;
            if (!idle) scanActive(cx, cy, cz);
        } catch (Throwable t) {
            fail("update", t);
        }
        // 要畫的磚的清單（由近到遠：早期深度測試把被擋住的整片丟掉）放在常駐的緩衝裡，只有磚的集合變了、或相機移動 8 格以上
        // 才重排（要在 render pass 外面寫緩衝）。不在 CPU 上做視錐測試（每幀幾千個盒子 0.07 ms，拖慢最差的幀），畫面外的
        // 三角形由顯示卡丟掉
        try {
            double lx = dev.s1mp1e.client.real.Occlusion.cameraX() - listX, ly = dev.s1mp1e.client.real.Occlusion.cameraY() - listY,
                    lz = dev.s1mp1e.client.real.Occlusion.cameraZ() - listZ;
            if (listDirty || !(lx * lx + ly * ly + lz * lz <= 64.0)) {
                rebuildList(dev.s1mp1e.client.real.Occlusion.cameraX(), dev.s1mp1e.client.real.Occlusion.cameraY(), dev.s1mp1e.client.real.Occlusion.cameraZ());
            }
        } catch (Throwable t) {
            fail("list", t);
        }
    }

    /** 照相機距離決定每個磚接不接手（帶遲滯）；太近的丟掉。 */
    private static void scanActive(double cx, double cy, double cz) {
        {
            lastX = cx;
            lastY = cy;
            lastZ = cz;
            graceLeft = 0;
            double on2 = (R + HYST) * (R + HYST), off2 = (R - HYST) * (R - HYST), drop2 = DROP * DROP;
            // 遠在視距外的（瞬移）也丟掉：不然遠處會留著已經不在的地形。Sodium 的視距是方形的，對角的區塊離相機可以到視距的
            // 1.41 倍——門檻要比它大，不然那些區塊丟了又建、建了又丟（2026-12-04：正午 1% low 掉到 113）
            double far = farLimit(), far2 = far * far;
            ArrayList<Brick> drop = null;
            int act = 0;
            for (int li = 0, ln = LIST.size(); li < ln; li++) {
                Brick b = LIST.get(li);
                double d2 = dist2(b.sx, b.sy, b.sz, cx, cy, cz);
                if (b.graceFrames > 0) {
                    if (--b.graceFrames > 0) graceLeft++;
                    else listDirty = true;
                }
                boolean a = b.active ? d2 > off2 : d2 > on2;
                if (a != b.active) {
                    setActive(b, a);
                    listDirty = true;
                    if (!a) {
                        b.graceFrames = 12;
                        graceLeft++;
                        clearRegion(b);
                    }
                }
                if (a) act++;
                if ((d2 < drop2 && !b.active && b.graceFrames == 0) || d2 > far2) {
                    if (drop == null) drop = new ArrayList<>();
                    drop.add(b);
                }
            }
            if (drop != null) {
                listDirty = true;
                for (Brick b : drop) {
                    if (b.active) {
                        setActive(b, false);
                        clearRegion(b);
                    }
                    listRemove(b);
                    BRICKS.remove(b.key);
                    KNOWN.remove(b.key);
                    free(b);
                }
            }
            statActive = act;
        }
    }

    private static void clearRegion(Brick b) {
        Object r = b.region != null ? b.region : REGION_OBJ.get(regionKey(b.sx >> 3, b.sy >> 2, b.sz >> 3));
        if (r instanceof net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion rr) rr.clearAllCachedBatches();
    }

    /** Sodium 組實心、鏤空兩層的繪製清單（渲染執行緒）：這個區塊由磚畫，網格跳過。 */
    public static boolean covers(int sx, int sy, int sz, Object region) {
        if (BRICKS.isEmpty()) return false;
        Brick b = BRICKS.get(key(sx, sy, sz));
        if (b == null || !b.active) return false;
        b.region = region;
        return true;
    }

    // ------------------------------------------------------------------ 畫

    /** Sodium 畫實心那一層時記下的：它的 u_Globals、區塊時間、貼圖集（磚用同一套）。 */
    public static GpuBufferSlice sodiumGlobals;
    public static GpuBuffer sodiumSectionTimes;
    public static GpuTextureView sodiumAtlas;
    public static GpuSampler sodiumSampler;
    /** Sodium 實心那一層的管線（RealSodiumProgramMixin 記下的，我們的磚管線照它的設定做）。 */
    public static volatile RenderPipeline sodiumSolid;
    private static final ByteBuffer PUSH = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder());
    private static final int[] BUCKET_COUNT = new int[64], BUCKET_START = new int[64];
    private static int[] addrsBuf = new int[4096];
    private static byte[] bucketBuf = new byte[4096];

    /** 主 pass 裡、遠景地形與天空之前（Real.drawSky）。 */
    public static void draw(RenderPass pass) {
        // the atlas view is Sodium's from this frame; a reload rebuilds the atlas (a closed view crashes Vulkan)
        if (!on() || BRICKS.isEmpty() || sodiumGlobals == null || sodiumAtlas == null || sodiumAtlas.isClosed() || sodiumSolid == null) return;
        try {
            RenderPipeline pipe = Real.brickPipeline(sodiumSolid);
            if (pipe == null) return;
            com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline compiled = RenderSystem.getCompiledPipelineNullable(pipe, pass.activeSubpass());
            if (compiled == null) return;
            // 清單在 update（render pass 外面）排好
            int cnt = listCount;
            statDrawn = cnt;
            if (cnt == 0 || listBuf == null) return;
            GpuBufferSlice list = listBuf.slice(0L, 4L * cnt);
            pass.setPipeline(compiled);
            Real.bindTerrain(pass);
            pass.setUniform("u_Globals", sodiumGlobals);
            if (sodiumSectionTimes != null) pass.setUniform("u_SectionTimeInfo", sodiumSectionTimes);
            pass.setUniform("u_LightTex", Minecraft.getInstance().gameRenderer.lightmap(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            pass.setUniform("u_BlockTex", sodiumAtlas, sodiumSampler != null ? sodiumSampler : RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.setUniform("RealBrickPool", pool.slice());
            pass.setUniform("RealBrickList", list);
            PUSH.clear();
            for (int i = 0; i < 8; i++) PUSH.putFloat(0.0F);
            PUSH.flip();
            if (pipe.pushConstantSize() > 0) {
                ByteBuffer p = PUSH.duplicate().order(ByteOrder.nativeOrder());
                p.limit(Math.min(p.capacity(), pipe.pushConstantSize()));
                pass.pushConstants(p);
            }
            pass.draw(36 * cnt, 1, 0, 0);
            GpuProfiler.mark("real bricks");
        } catch (Throwable t) {
            fail("draw", t);
        }
    }

    private static volatile boolean buildWarned;

    /** 建網格的執行緒做磚時出錯：這個區塊照舊是網格，只印一次。 */
    public static void buildFailed(RuntimeException e) {
        if (buildWarned) return;
        buildWarned = true;
        System.out.println("[S1mp1e] Real: voxel brick build failed (section stays a mesh): " + e);
        e.printStackTrace();
    }

    private static void fail(String what, Throwable t) {
        if (broken) return;
        broken = true;
        System.out.println("[S1mp1e] Real: voxel bricks disabled (" + what + "): " + t);
        t.printStackTrace();
        clearAll();
    }

    private static GpuBuffer listBuf;
    private static int listCount, listCap;
    private static boolean listDirty = true;
    private static double listX = Double.NaN, listY, listZ;

    private static void rebuildList(double cx, double cy, double cz) {
        listDirty = false;
        listX = cx;
        listY = cy;
        listZ = cz;
        int[] bucketCount = BUCKET_COUNT, start = BUCKET_START;
        java.util.Arrays.fill(bucketCount, 0);
        int nb = BRICKS.size();
        if (addrsBuf.length < nb) {
            addrsBuf = new int[nb + 1024];
            bucketBuf = new byte[nb + 1024];
        }
        int[] addrs = addrsBuf;
        byte[] bucket = bucketBuf;
        int cnt = 0;
        for (int li = 0, ln = LIST.size(); li < ln; li++) {
            Brick b = LIST.get(li);
            if (!b.active && b.graceFrames == 0) continue;
            double d = Math.sqrt(dist2(b.sx, b.sy, b.sz, cx, cy, cz));
            int bk = (int) Math.max(0, Math.min(63, (d - (R - HYST)) / 8.0));
            addrs[cnt] = b.addr;
            bucket[cnt] = (byte) bk;
            bucketCount[bk]++;
            cnt++;
        }
        listCount = cnt;
        if (cnt == 0) return;
        start[0] = 0;
        for (int i = 1; i < 64; i++) start[i] = start[i - 1] + bucketCount[i - 1];
        if (listBuf == null || listCap < cnt) {
            if (listBuf != null) listBuf.close();
            listCap = cnt + (cnt >> 1) + 1024;
            listBuf = RenderSystem.getDevice().createBuffer(() -> "s1mp1e real brick list", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_COPY_DST,
                    4L * listCap);
        }
        ByteBuffer bb = MemoryUtil.memAlloc(4 * cnt).order(ByteOrder.nativeOrder());
        try {
            for (int i = 0; i < cnt; i++) bb.putInt(4 * start[bucket[i]]++, addrs[i]);
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(listBuf.slice(0L, 4L * cnt), bb);
        } finally {
            MemoryUtil.memFree(bb);
        }
    }

    /** 全部丟掉（關掉、換世界、出錯）：網格全部回來。 */
    public static void clearAll() {
        for (Brick b : LIST) if (b.active || b.graceFrames > 0) clearRegion(b);
        BRICKS.clear();
        LIST.clear();
        REGION_MASK.clear();
        REGION_OBJ.clear();
        READY.clear();
        KNOWN.clear();
        USED.clear();
        statWords = 0;
        listDirty = true;
        listCount = 0;
    }

    /** 換世界、關掉寫實渲染器。 */
    public static void release() {
        clearAll();
        if (pool != null) {
            try {
                pool.close();
            } catch (Throwable ignored) {
            }
            pool = null;
        }
        if (listBuf != null) {
            try {
                listBuf.close();
            } catch (Throwable ignored) {
            }
            listBuf = null;
            listCap = 0;
        }
    }

    private static long lastCheck;

    public static String stats() {
        long now = System.nanoTime();
        if (now - lastCheck > 10_000_000_000L) {
            lastCheck = now;
            String sa = "none";
            try {
                if (sodiumAtlas != null) sa = sodiumAtlas.texture().getWidth(0) + "x" + sodiumAtlas.texture().getHeight(0) + " mips " + sodiumAtlas.texture().getMipLevels()
                        + " baseMip " + sodiumAtlas.baseMipLevel() + " label " + sodiumAtlas.texture().getLabel();
            } catch (Throwable t) {
                sa = "? " + t;
            }
            System.out.println("[S1mp1e] Real: brick " + BrickPalette.checkStale() + ", atlas " + Real.blockAtlasW + "x" + Real.blockAtlasH + ", sodium atlas " + sa);
        }
        return "bricks " + BRICKS.size() + " (active " + statActive + ", drawn " + statDrawn + ", " + (statWords >> 18) + " MB, uploads " + statUploads + ")";
    }
}
