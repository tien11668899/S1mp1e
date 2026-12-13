package dev.s1mp1e.client.real.vox;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.FilterMode;
import dev.s1mp1e.client.real.Real;
import dev.s1mp1e.client.real.RealPipelines;
import dev.s1mp1e.client.real.bricks.Bricks;
import dev.s1mp1e.client.module.RealShadersModule;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

/**
 * S1mp1e Real 的遠景（2026-12-12 改寫，像 Voxy）：視距外用真正的方塊畫——走過的地方記下來（{@link VoxWorld}），單人世界還沒去過的地方
 * 用種子在背景生成（{@link VoxGen}）。遠處一格體素放大成 2、4、8、16、32 格方塊（離越遠越粗，一格在畫面上約 1.6 個像素），
 * 每一格是那裡真正的方塊（貼圖、草與樹葉的生態域顏色、天空光），和近處的體素磚同一種畫法：每個區段一個盒子，片段著色器在盒子裡
 * 一格一格走（voxfar.fsh），寫回真正的深度。
 * <p>
 * 從 Sodium 結束的地方接上：Sodium 畫的區段（{@link #onSodiumCull} 記下它的圓柱）裡的格子由著色器跳過，不重疊、不破洞。
 * 取代舊的 RealFar（種子預測的高度圖 + 平均色 + 假的樹）；A/B 的 oldfar 換回舊的。S1MP1E_VOX=0 關。
 */
public final class VoxFar {
    private VoxFar() {
    }

    private static final String ENV = System.getenv("S1MP1E_VOX");
    /** 一格體素在畫面上要有幾個像素才換細一級（越小越細、越貴）。 */
    private static final double PX = envD("S1MP1E_VOX_PX", 1.6);
    /**
     * 第 2 級以上（一格 4 方塊以上，離 Sodium 的接縫遠了）一格至少幾個像素：遠景照距離一次著色 2x2（voxfar.vsh），比 2 像素小的格子
     * 本來就被粗著色吃掉，走格子的步數、磚數照它省。第 0、1 級維持 PX（真地形接上遠景的那一圈不變粗）。2026-12-13 farbench（4K、
     * 240 Hz 送畫面）：1.6 → 673 fps、2.4 → 695、2.8 → 710；畫面只有霧裡最遠的山影稍粗。
     * 2026-12-13 改回 1.6（使用者：遠景太假）：2.8 時遠山是一格 6–8 個像素的大方塊。
     */
    private static final double PX_FAR = envD("S1MP1E_VOX_PXFAR", 1.6);
    /** 測試用：看多遠（方塊；S1MP1E_REAL_FARDIST，和舊的遠景同一個變數）；0 = 照設定。 */
    private static final double DIST_ENV = envD("S1MP1E_REAL_FARDIST", 0.0);
    private static final int POOL_WORDS = 40 << 20, PAGE = 256;   // 160 MB（512 個區塊遠約兩萬個磚）
    /**
     * 池子開頭保留的「Sodium 真的畫的區塊」位元圖（2026-12-13）：128 x 128 個區塊（世界區塊座標 & 127），一個區塊一位元。Sodium 只畫
     * 自己和周圍八個區塊都載入了的區塊——視距邊緣那一圈鄰居沒載入，它不畫；遠景以前只看 Sodium 的圓柱，以為那一圈是 Sodium 的而跳過，
     * 水面上破出一塊塊洞（露出遠海的顏色）。
     */
    private static final int CUT_WORDS = 512, CUT_PAGES = (CUT_WORDS + PAGE - 1) / PAGE;
    private static final int UPLOAD_WORDS = 1 << 18;               // 每幀最多上傳 1 MB（一次傳太多會卡一幀）
    private static final int MAX_BUILDS_IN_FLIGHT = 48;

    private static double envD(String k, double d) {
        try {
            String v = System.getenv(k);
            return v == null || v.isBlank() ? d : Double.parseDouble(v.trim());
        } catch (NumberFormatException e) {
            return d;
        }
    }

    private static volatile boolean broken;
    private static boolean on;

    static {
        // 直接關遊戲（沒有先離開世界）：還沒寫回磁碟的區段寫回去
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            VoxWorld w = VoxFar.world;
            if (w != null) w.close();
        }, "S1mp1e voxel far terrain save"));
    }

    /** 新的遠景要不要接手（寫實渲染器、設定的遠景地形開著、有天空的維度、Vulkan）。 */
    public static boolean wanted(Minecraft mc) {
        if (broken || "0".equals(ENV) || mc.level == null) return false;
        if (!RealShadersModule.enabledNow() || !RealShadersModule.farTerrain() || Real.abOn("oldfar")) return false;
        if (!RealPipelines.vulkanBackend()) return false;
        DimensionType.Skybox sky = mc.level.dimensionType().skybox();
        return sky != DimensionType.Skybox.END && sky != DimensionType.Skybox.NONE;
    }

    /** 這一幀有畫（UBO、舊遠景讓位用）。 */
    public static boolean active() {
        return on;
    }

    // ------------------------------------------------------------------------------------------------ 世界

    private static VoxWorld world;
    private static VoxGen gen;
    private static Object context;

    private static void ensureWorld(Minecraft mc) {
        ClientLevel lv = mc.level;
        MinecraftServer server = mc.getSingleplayerServer();
        Object key = java.util.List.of(lv.dimension(), server == null ? "mp" : System.identityHashCode(server), System.identityHashCode(lv));
        if (key.equals(context)) return;
        release();
        context = key;
        String dim = lv.dimension().identifier().toString().replace(':', '_').replace('/', '_');
        String id;
        ServerLevel sl = null;
        if (server != null) {
            sl = server.getLevel(lv.dimension());
            Path root = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
            String name = root.getFileName() != null ? root.getFileName().toString() : "world";
            if (".".equals(name) && root.getParent() != null) name = root.getParent().getFileName().toString();
            long seed = sl != null ? sl.getSeed() : 0L;
            id = "sp_" + safe(name) + "_" + Long.toHexString(seed);
        } else {
            var sd = mc.getCurrentServer();
            id = "mp_" + safe(sd != null ? sd.ip : "unknown");
        }
        Path dir = mc.gameDirectory.toPath().resolve("s1mp1e").resolve("vox").resolve(id).resolve(dim);
        world = new VoxWorld(dir, lv.getMinY(), lv.getMaxY() + 1);
        gen = sl != null ? VoxGen.of(sl) : null;
        System.out.println("[S1mp1e] Real: voxel far terrain for " + id + " " + dim + (gen != null ? " (seed generation on)" : ""));
        // 已經載入的區塊排進去（換維度、重新打開遠景）
        PENDING.clear();
        int rd = mc.options.getEffectiveRenderDistance() + 2;
        int pcx = mc.player != null ? mc.player.getBlockX() >> 4 : 0, pcz = mc.player != null ? mc.player.getBlockZ() >> 4 : 0;
        long due = System.nanoTime() + 500_000_000L;
        for (int z = pcz - rd; z <= pcz + rd; z++) {
            for (int x = pcx - rd; x <= pcx + rd; x++) {
                if (lv.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) != null) PENDING.put(ChunkPos.pack(x, z), due);
            }
        }
    }

    private static String safe(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && b.length() < 48; i++) {
            char c = s.charAt(i);
            b.append(Character.isLetterOrDigit(c) || c == '-' || c == '.' ? c : '_');
        }
        return b.toString();
    }

    /** 換世界、關掉：資料寫回磁碟、GPU 的東西還掉。 */
    public static void release() {
        if (gen != null) gen.close();
        gen = null;
        if (world != null) {
            VoxWorld w = world;
            world = null;
            w.post(-1.0e13, COARSE_DONE::clear);
            w.close();
        }
        context = null;
        NODES.clear();
        USED.clear();
        cutMapValid = false;
        DONE.clear();
        PENDING.clear();
        drawCount = 0;
        listDirty = true;
        on = false;
    }

    // ------------------------------------------------------------------------------------------------ 區塊進出

    /** 區塊載入（渲染執行緒）：過 2.5 秒（光照算好）再記。鍵 → 到期的時間。 */
    private static final Long2LongOpenHashMap PENDING = new Long2LongOpenHashMap();

    public static void onChunkLoaded(int cx, int cz) {
        if (world == null) return;
        PENDING.put(ChunkPos.pack(cx, cz), System.nanoTime() + 2_500_000_000L);
    }

    /** 區塊卸載前（渲染執行緒）：現在就複製一份記下（玩家改過的東西）。 */
    public static void onChunkDropped(int cx, int cz) {
        if (world == null) return;
        PENDING.remove(ChunkPos.pack(cx, cz));
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        LevelChunk ch = mc.level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
        if (ch != null) ingestLoaded(ch, mc.level);
    }

    private static void ingestLoaded(LevelChunk ch, ClientLevel lv) {
        VoxWorld w = world;
        if (w == null) return;
        try {
            VoxChunk.Copy c = VoxChunk.copyLoaded(ch, lv.getLightEngine(), VoxSection.SRC_REAL);
            int cx = ch.getPos().x(), cz = ch.getPos().z(), minSy = ch.getMinSectionY();
            w.post(-1.0e7, () -> {
                VoxSection[] l0 = c == null ? new VoxSection[0] : VoxChunk.build(c, w.pal);
                w.ingestL0(cx, cz, minSy, l0, VoxSection.SRC_REAL);
            });
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("voxel far terrain ingest", t);
        }
    }

    private static void drainPending(Minecraft mc) {
        if (PENDING.isEmpty() || mc.level == null) return;
        long now = System.nanoTime();
        int n = 0;
        long[] keys = null;
        for (Long2LongOpenHashMap.Entry e : PENDING.long2LongEntrySet()) {
            if (e.getLongValue() > now) continue;
            if (keys == null) keys = new long[12];
            keys[n++] = e.getLongKey();
            if (n == keys.length) break;
        }
        for (int i = 0; i < n; i++) {
            long k = keys[i];
            PENDING.remove(k);
            LevelChunk ch = mc.level.getChunkSource().getChunk(ChunkPos.getX(k), ChunkPos.getZ(k), ChunkStatus.FULL, false);
            if (ch != null) ingestLoaded(ch, mc.level);
        }
    }

    // ------------------------------------------------------------------------------------------------ Sodium 的圓柱

    private static volatile int cutX, cutY, cutZ;
    private static volatile float cutFx, cutFy, cutFz, cutR = -1.0F;

    /** RealSodiumCullCaptureMixin：Sodium 找可見區段時的鏡頭（整數 + 小數）與搜尋半徑。 */
    public static void onSodiumCull(int ix, int iy, int iz, float fx, float fy, float fz, float r) {
        cutX = ix;
        cutY = iy;
        cutZ = iz;
        cutFx = fx;
        cutFy = fy;
        cutFz = fz;
        cutR = r;
    }

    // ------------------------------------------------------------------------------------------------ Sodium 真的畫的區塊

    private static final int[] CUT_MAP = new int[CUT_WORDS], CUT_SENT = new int[CUT_WORDS];
    private static boolean cutMapValid;
    private static long cutMapFrame;

    /** 每 4 幀：Sodium 的圓柱附近每個區塊，它和周圍八個是不是都載入了（Sodium 只畫這些）。變了才上傳。 */
    private static void updateCutMap(Minecraft mc, CommandEncoder[] enc) {
        if (pool == null || mc.level == null || cutR <= 0.0F) return;
        if (cutMapValid && frame - cutMapFrame < 4) return;
        cutMapFrame = frame;
        int ccx = cutX >> 4, ccz = cutZ >> 4;
        int r = Math.min(62, (int) Math.ceil(cutR / 16.0) + 2);
        java.util.Arrays.fill(CUT_MAP, 0);
        var src = mc.level.getChunkSource();
        // 先記哪些區塊載入了（r + 1 的範圍），再看九宮格
        int side = 2 * r + 3;
        boolean[] loaded = new boolean[side * side];
        for (int dz = -r - 1; dz <= r + 1; dz++) {
            for (int dx = -r - 1; dx <= r + 1; dx++) {
                loaded[(dz + r + 1) * side + (dx + r + 1)] = src.getChunk(ccx + dx, ccz + dz, ChunkStatus.FULL, false) != null;
            }
        }
        for (int dz = -r; dz <= r; dz++) {
            for (int dx = -r; dx <= r; dx++) {
                boolean all = true;
                for (int ez = -1; ez <= 1 && all; ez++) for (int ex = -1; ex <= 1 && all; ex++) all = loaded[(dz + ez + r + 1) * side + (dx + ex + r + 1)];
                if (!all) continue;
                int bi = (((ccz + dz) & 127) << 7) | ((ccx + dx) & 127);
                CUT_MAP[bi >> 5] |= 1 << (bi & 31);
            }
        }
        if (cutMapValid && java.util.Arrays.equals(CUT_MAP, CUT_SENT)) return;
        System.arraycopy(CUT_MAP, 0, CUT_SENT, 0, CUT_WORDS);
        if (enc[0] == null) enc[0] = RenderSystem.getDevice().createCommandEncoder();
        ByteBuffer bb = MemoryUtil.memAlloc(CUT_WORDS * 4).order(ByteOrder.nativeOrder());
        try {
            bb.asIntBuffer().put(CUT_MAP);
            enc[0].writeToBuffer(pool.slice(0L, (long) CUT_WORDS * 4L), bb);
        } finally {
            MemoryUtil.memFree(bb);
        }
        cutMapValid = true;
    }

    // ------------------------------------------------------------------------------------------------ 節點（一根區段柱的磚）

    private static final class Node {
        final int level, sx, sz;
        int built = -1, building = -1;
        long builtAt, used, triedAt;
        int[] addr = new int[0], len = new int[0];
        int count;
        double dist;
        /** 選取用的快取：這根柱子的索引（找到之後不會換物件）、區域的索引讀過了沒、四個子節點、上次問索引的時間。 */
        VoxWorld.Col col;
        boolean known;
        long colAt;
        Node[] kids;

        Node(int level, int sx, int sz) {
            this.level = level;
            this.sx = sx;
            this.sz = sz;
        }

        Node kid(int q) {
            if (kids == null) kids = new Node[4];
            Node k = kids[q];
            if (k == null) kids[q] = k = node(level - 1, sx * 2 + (q & 1), sz * 2 + (q >> 1));
            return k;
        }
    }

    /** 區域的索引還沒讀過（世界執行緒在讀）。 */
    private static final VoxWorld.Col UNKNOWN = new VoxWorld.Col();

    /** 節點的索引（快取）：區域還沒讀過 = UNKNOWN；沒有資料 = null（一秒後再問一次）。 */
    private static VoxWorld.Col colOf(VoxWorld w, Node n, long now) {
        if (n.col != null) return n.col;
        if (!n.known) {
            if (!w.regionKnown(n.level, n.sx, n.sz)) {
                w.requestRegion(n.level, n.sx, n.sz);
                return UNKNOWN;
            }
            n.known = true;
        }
        if (n.colAt == 0L || now - n.colAt > 1_000_000_000L) {
            n.colAt = now;
            n.col = w.col(n.level, n.sx, n.sz);
        }
        return n.col;
    }

    private static final Long2ObjectOpenHashMap<Node> NODES = new Long2ObjectOpenHashMap<>();
    private static final ConcurrentLinkedQueue<Object[]> DONE = new ConcurrentLinkedQueue<>();
    private static int inFlight;

    private static Node node(int level, int sx, int sz) {
        long k = VoxWorld.colKey(level, sx, sz);
        Node n = NODES.get(k);
        if (n == null) {
            n = new Node(level, sx, sz);
            NODES.put(k, n);
        }
        return n;
    }

    private static void request(Node n, VoxWorld.Col col, double dist, long now) {
        if (n.building >= 0 || inFlight >= MAX_BUILDS_IN_FLIGHT) return;
        // 生成時同一根柱子一直在變（還沒生成完的也一樣）：一秒半最多重做一次
        if (n.triedAt != 0L && now - n.triedAt < 1_500_000_000L) return;
        VoxWorld w = world;
        int ver = col.version;
        n.building = ver;
        n.triedAt = now;
        inFlight++;
        final int level = n.level, sx = n.sx, sz = n.sz;
        // 單人世界還在背景生成：這一塊蓋到的區塊有還沒生成的就先不畫（不然隔壁的側面露出來，像一個洞）
        final boolean gate = gen != null;
        final int gcx = (int) Math.floor(camX) >> 4, gcz = (int) Math.floor(camZ) >> 4, gr = (int) Math.ceil(genRadius(level) / 16.0) + 1, gs = genSkip(Minecraft.getInstance());
        w.post(dist, () -> {
            int[][] b = null;
            try {
                if (gate && w.missingChunks(level, sx, sz, gcx, gcz, gr, gs) > 0) {
                    DONE.add(new Object[] {w, VoxWorld.colKey(level, sx, sz), ver, null, Boolean.FALSE});
                    return;
                }
                b = w.buildColumn(level, sx, sz);
            } catch (Throwable t) {
                dev.s1mp1e.client.ErrorOnce.report("voxel far terrain bricks", t);
            }
            DONE.add(new Object[] {w, VoxWorld.colKey(level, sx, sz), ver, b, Boolean.TRUE});
        });
    }

    // ------------------------------------------------------------------------------------------------ GPU

    private static GpuBuffer pool, listBuf;
    private static int listCap, drawCount;
    private static boolean listDirty = true, fullLogged;
    private static final BitSet USED = new BitSet(POOL_WORDS / PAGE);

    private static int alloc(int words) {
        int pages = (words + PAGE - 1) / PAGE, total = POOL_WORDS / PAGE;
        int i = USED.nextClearBit(CUT_PAGES);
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

    private static void free(Node n) {
        for (int i = 0; i < n.addr.length; i++) {
            int p = n.addr[i] / PAGE;
            USED.clear(p, p + (n.len[i] + PAGE - 1) / PAGE);
        }
        n.addr = new int[0];
        n.len = new int[0];
        n.count = 0;
    }

    /** 池子滿了：最久沒選到的節點讓出來。 */
    private static boolean evictFor(int words) {
        ArrayList<Node> idle = new ArrayList<>();
        for (Node n : NODES.values()) if (n.count > 0 && frame - n.used > 60) idle.add(n);
        idle.sort((a, b) -> Long.compare(a.used, b.used));
        int freed = 0;
        for (Node n : idle) {
            for (int l : n.len) freed += l;
            free(n);
            n.built = -1;
            if (freed >= words * 4) break;
        }
        return freed > 0;
    }

    private static void upload(CommandEncoder[] enc) {
        int budget = UPLOAD_WORDS;
        Object[] r;
        while (budget > 0 && (r = DONE.poll()) != null) {
            inFlight = Math.max(0, inFlight - 1);
            if (r[0] != world) continue;
            Node n = NODES.get((Long) r[1]);
            int ver = (Integer) r[2];
            int[][] bricks = (int[][]) r[3];
            if (n == null) continue;
            n.building = -1;
            if (r.length > 4 && r[4] == Boolean.FALSE) {
                statIncomplete++;
                continue;                                          // 還沒生成完：照舊（沒畫過的不畫）
            }
            if (bricks == null) continue;
            int need = 0, cnt = 0;
            for (int[] b : bricks) if (b != null) {
                need += b.length;
                cnt++;
            }
            free(n);
            int[] addr = new int[cnt], len = new int[cnt];
            int k = 0;
            boolean ok = true;
            for (int[] b : bricks) {
                if (b == null) continue;
                int a = alloc(b.length);
                if (a < 0 && evictFor(b.length)) a = alloc(b.length);
                if (a < 0) {
                    if (!fullLogged) {
                        fullLogged = true;
                        System.out.println("[S1mp1e] Real: voxel far terrain pool full (" + NODES.size() + " columns)");
                    }
                    ok = false;
                    break;
                }
                if (enc[0] == null) enc[0] = RenderSystem.getDevice().createCommandEncoder();
                ByteBuffer bb = MemoryUtil.memAlloc(b.length * 4).order(ByteOrder.nativeOrder());
                try {
                    bb.asIntBuffer().put(b);
                    enc[0].writeToBuffer(pool.slice((long) a * 4L, (long) b.length * 4L), bb);
                } finally {
                    MemoryUtil.memFree(bb);
                }
                addr[k] = a;
                len[k] = b.length;
                k++;
            }
            n.addr = java.util.Arrays.copyOf(addr, k);
            n.len = java.util.Arrays.copyOf(len, k);
            n.count = k;
            n.built = ok ? ver : -1;
            n.builtAt = System.nanoTime();
            budget -= need;
            selectDirty = true;
        }
    }

    // ------------------------------------------------------------------------------------------------ 每幀

    private static long frame, lastSelectNs, lastGenNs;
    private static double selX = Double.NaN, selY, selZ;
    private static boolean selectDirty = true;
    private static double camX, camY, camZ, farDist, rCut;
    private static final double[] D = new double[VoxWorld.LMAX + 1];
    private static final ArrayList<Node> DRAW = new ArrayList<>();
    private static int statMissing, statIncomplete;
    private static double selectMs;
    /** 最近一次排生成時還有區塊要生成（DevShot 等遠景好了再拍）。 */
    private static volatile boolean genPending;

    /** 每幀開始（任何 render pass 之外）。 */
    public static void prepare(Matrix4f projection, LevelRenderState level) {
        Minecraft mc = Minecraft.getInstance();
        boolean was = on;
        on = false;
        try {
            if (!wanted(mc)) {
                if (was || world != null) release();
                return;
            }
            ensureWorld(mc);
            frame++;
            Vec3 pos = level.cameraRenderState.pos;
            camX = pos.x;
            camY = pos.y;
            camZ = pos.z;
            drainPending(mc);
            if (pool == null) {
                pool = RenderSystem.getDevice().createBuffer(() -> "s1mp1e voxel far terrain", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_COPY_DST,
                        (long) POOL_WORDS * 4L);
                System.out.println("[S1mp1e] Real: voxel far terrain on (pool " + (POOL_WORDS >> 18) + " MB, " + PX + " px per voxel)");
            }
            CommandEncoder[] enc = {null};
            upload(enc);
            updateCutMap(mc, enc);
            // 距離
            float loaded = (float) dev.s1mp1e.client.real.RealFar.loadedBlocks(mc);
            rCut = cutR > 0.0F ? cutR : loaded;
            double want = DIST_ENV > 0.0 ? DIST_ENV : RealShadersModule.farDistance() * 16.0;
            farDist = Math.min(want, Math.max(rCut + 64.0, Real.farFogLimit(camY, mc.level.getOverworldClockTime())));
            // A/B 探測：遠景只畫到 500 / 1000 / 1500 格（量成本集中在多遠）
            if (Real.abOn("fcapa")) farDist = Math.min(farDist, 500.0);
            else if (Real.abOn("fcapb")) farDist = Math.min(farDist, 1000.0);
            else if (Real.abOn("fcapc")) farDist = Math.min(farDist, 1500.0);
            double focal = Math.abs(projection.m11()) * 0.5 * Math.max(1, mc.getWindow().getHeight()) * Math.min(1.0, RealShadersModule.renderScale());
            double pxFar = Real.abOn("pxfar28") ? 2.8 : PX_FAR;   // A/B：以前的 2.8
            double px = Real.abOn("pxa20") ? 2.0 : Real.abOn("pxa24") ? 2.4 : PX;   // A/B：第 0、1 級也放大
            pxFar = Math.max(pxFar, px);
            for (int l = 0; l <= VoxWorld.LMAX; l++) D[l] = focal * (1 << l) / (l >= 2 ? Math.max(px, pxFar) : px);
            long now = System.nanoTime();
            // 背景生成：每 0.4 秒排一批（世界執行緒上由近到遠找還沒有資料的區塊）
            if (gen != null && now - lastGenNs > 400_000_000L) {
                lastGenNs = now;
                scheduleGen(mc);
            }
            double mx = camX - selX, my = camY - selY, mz = camZ - selZ;
            long since = now - lastSelectNs;
            if (!(mx * mx + my * my + mz * mz < 16.0) || (selectDirty && since > 100_000_000L) || since > 1_000_000_000L) {
                selectDirty = false;
                lastSelectNs = now;
                selX = camX;
                selY = camY;
                selZ = camZ;
                long s0 = System.nanoTime();
                select(now);
                writeList(enc);
                selectMs = selectMs * 0.8 + (System.nanoTime() - s0) / 1e6 * 0.2;
            }
            on = drawCount > 0 || world != null;
        } catch (Throwable t) {
            fail("prepare", t);
        }
    }

    private static void select(long now) {
        DRAW.clear();
        statMissing = 0;
        VoxWorld w = world;
        int top = VoxWorld.LMAX;
        double size = 16.0 * (1 << top);
        int x0 = (int) Math.floor((camX - farDist) / size), x1 = (int) Math.floor((camX + farDist) / size);
        int z0 = (int) Math.floor((camZ - farDist) / size), z1 = (int) Math.floor((camZ + farDist) / size);
        for (int sz = z0; sz <= z1; sz++) for (int sx = x0; sx <= x1; sx++) visit(w, node(top, sx, sz), now);
        listDirty = true;
    }

    /** 和 Sodium 同一個判斷：這一整塊（xz 方形）都在 Sodium 的圓柱裡（最遠的角離鏡頭也不到 R − 17）。 */
    private static boolean insideCut(double x0, double z0, double size) {
        if (rCut <= 0.0) return false;
        double fx = Math.max(Math.abs(x0 - camX), Math.abs(x0 + size - camX)), fz = Math.max(Math.abs(z0 - camZ), Math.abs(z0 + size - camZ));
        double r = rCut - 17.0;
        return r > 0.0 && fx * fx + fz * fz < r * r;
    }

    private static void visit(VoxWorld w, Node n, long now) {
        int level = n.level;
        double size = 16.0 * (1 << level);
        double x0 = n.sx * size, z0 = n.sz * size;
        double dx = Math.max(Math.max(x0 - camX, camX - (x0 + size)), 0.0), dz = Math.max(Math.max(z0 - camZ, camZ - (z0 + size)), 0.0);
        double dxz = Math.sqrt(dx * dx + dz * dz);
        if (dxz > farDist) return;
        if (insideCut(x0, z0, size)) return;
        VoxWorld.Col col = colOf(w, n, now);
        if (col == UNKNOWN) {
            statMissing++;
            if (level == 0) return;
            col = null;
        }
        boolean has = col != null && col.ymask != 0L;
        if (level > 0 && dxz < D[level - 1]) {
            boolean ok = true;
            double cs = size * 0.5;
            for (int q = 0; q < 4; q++) {
                Node c = n.kid(q);
                double cx0 = c.sx * cs, cz0 = c.sz * cs;
                if (insideCut(cx0, cz0, cs)) continue;
                VoxWorld.Col cc = colOf(w, c, now);
                if (cc == UNKNOWN) {
                    ok = false;
                    continue;
                }
                if (cc == null || cc.ymask == 0L) {
                    // 細一級在這裡還沒有資料（遠處只有粗略合成、或還在生成）：不換細，整塊照這一級畫，不會破洞
                    if (has) ok = false;
                    continue;
                }
                c.used = frame;
                if (c.built < 0) {
                    double ddx = Math.max(Math.max(cx0 - camX, camX - (cx0 + cs)), 0.0), ddz = Math.max(Math.max(cz0 - camZ, camZ - (cz0 + cs)), 0.0);
                    request(c, cc, Math.sqrt(ddx * ddx + ddz * ddz), now);
                    ok = false;
                }
            }
            if (ok || !has) {
                for (int q = 0; q < 4; q++) visit(w, n.kid(q), now);
                return;
            }
        }
        if (!has) return;
        n.used = frame;
        n.dist = dxz;
        if (n.built != col.version) request(n, col, dxz, now);
        if (n.built < 0) statMissing++;
        if (n.count > 0) DRAW.add(n);
    }

    private static final int BUCKETS = 256;
    private static final int[] BUCKET_N = new int[BUCKETS + 1];

    private static boolean logBuckets;

    /** 距離（方塊）→ 桶：64 個等寬的桶；或（logBuckets）32 格以內一個桶，再遠照 log2 每倍 32 個桶（32 → 8192 剛好 256 個）。 */
    private static int bucketOf(double dist) {
        if (!logBuckets) return Math.min(63, (int) (dist * 64.0 / Math.max(1.0, farDist)));
        if (dist <= 32.0) return 0;
        return Math.min(BUCKETS - 1, (int) (Math.log(dist / 32.0) * (32.0 / Math.log(2.0))));
    }

    private static void writeList(CommandEncoder[] enc) {
        if (!listDirty) return;
        listDirty = false;
        int cnt = 0;
        for (Node n : DRAW) cnt += n.count;
        drawCount = cnt;
        if (cnt == 0) return;
        if (listBuf == null || listCap < cnt) {
            if (listBuf != null) listBuf.close();
            listCap = cnt + (cnt >> 1) + 1024;
            listBuf = RenderSystem.getDevice().createBuffer(() -> "s1mp1e voxel far terrain list", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_COPY_DST,
                    4L * listCap);
        }
        ByteBuffer bb = MemoryUtil.memAlloc(4 * cnt).order(ByteOrder.nativeOrder());
        try {
            // 由近到遠（早期深度測試把被擋住的整片丟掉）：照距離分 64 個桶，不必整個排序（A/B 的 J_logbucket：照距離的對數分 256 個桶）
            logBuckets = Real.abOn("logbucket");
            int[] bucketN = BUCKET_N;
            java.util.Arrays.fill(bucketN, 0);
            for (Node n : DRAW) bucketN[1 + bucketOf(n.dist)] += n.count;
            for (int b = 1; b <= BUCKETS; b++) bucketN[b] += bucketN[b - 1];
            for (Node n : DRAW) {
                int b = bucketOf(n.dist);
                for (int k = 0; k < n.count; k++) bb.putInt(4 * bucketN[b]++, n.addr[k]);
            }
            if (enc[0] == null) enc[0] = RenderSystem.getDevice().createCommandEncoder();
            enc[0].writeToBuffer(listBuf.slice(0L, 4L * cnt), bb);
        } finally {
            MemoryUtil.memFree(bb);
        }
    }

    /** 伺服器一定會送來的區塊：視距少一格的圓裡面（再外面、角落的區塊不一定會載入：沒載入就生成）。 */
    private static int genSkip(Minecraft mc) {
        return Math.max(0, mc.options.getEffectiveRenderDistance() - 1);
    }

    /**
     * 第 level 級要用到多遠（方塊）：這個範圍裡的區塊要有那一級的資料（第 0–2 級要真的生成，第 3/4/5 級粗略合成）。
     * 比換級的距離 D 多一個節點的對角線（節點最遠的角也在範圍裡）。
     */
    static double genRadius(int level) {
        return switch (level) {
            case 0, 1, 2 -> Math.min(farDist, D[2] + 96.0);
            case 3 -> Math.min(farDist, D[3] + 192.0);
            case 4 -> Math.min(farDist, D[4] + 384.0);
            default -> farDist;
        };
    }

    private static volatile boolean schedPosted;
    /** 世界執行緒：粗略合成已經做完（底下的區塊都至少是那一級）的區段柱。 */
    private static final it.unimi.dsi.fastutil.longs.LongOpenHashSet COARSE_DONE = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    /**
     * 生成的排程（每 0.4 秒，世界執行緒上）：
     * <ol>
     *   <li>粗略合成：第 5 級整片（看多遠就多遠）、第 4、3 級近一點的範圍；一次一整根區段柱。由近到遠、粗的稍微優先——
     *       整片很快就有地（之後再細）。</li>
     *   <li>真的生成：近處（第 0–2 級的範圍）還沒有真資料、也沒載入的區塊，由近到遠。</li>
     * </ol>
     */
    /** 測試用：S1MP1E_VOX_GEN=0 不排新的生成（量幀率時只用存好的資料，背景執行緒不搶 CPU）。 */
    private static final boolean GEN_OFF = "0".equals(System.getenv("S1MP1E_VOX_GEN"));

    private static void scheduleGen(Minecraft mc) {
        VoxWorld w = world;
        VoxGen g = gen;
        if (w == null || g == null || schedPosted || GEN_OFF) return;
        final double cx = camX, cz = camZ, rG = genRadius(2), r3 = genRadius(3), r4 = genRadius(4), rF = genRadius(5);
        final int skip = genSkip(mc);
        final ClientLevel lv = mc.level;
        schedPosted = true;
        w.post(5.0e5, () -> {
            try {
                boolean more = false;
                if (g.coarseInFlight() < 6) {
                    ArrayList<double[]> cand = new ArrayList<>();
                    coarseCandidates(cand, w, g, 5, cx, cz, rF);
                    coarseCandidates(cand, w, g, 4, cx, cz, r4);
                    coarseCandidates(cand, w, g, 3, cx, cz, r3);
                    cand.sort((a, b) -> Double.compare(a[0], b[0]));
                    for (double[] c : cand) {
                        if (g.coarseInFlight() >= 6) break;
                        int level = (int) c[1];
                        byte code = level == 3 ? VoxWorld.ST_C3 : level == 4 ? VoxWorld.ST_C4 : VoxWorld.ST_C5;
                        g.submitCoarse(level, (int) c[2], (int) c[3], w, code, 4.0e5 + c[0]);
                    }
                    more = !cand.isEmpty();
                }
                int ccx = (int) Math.floor(cx) >> 4, ccz = (int) Math.floor(cz) >> 4;
                int rMax = (int) Math.ceil(rG / 16.0) + 1;
                int want = 12 - g.inFlight();
                boolean any = false;
                for (int r = 0; r <= rMax && want > 0; r++) {
                    for (int i = -r; i <= r && want > 0; i++) {
                        for (int side = 0; side < 4 && want > 0; side++) {
                            int x, z;
                            switch (side) {
                                case 0 -> { x = ccx + i; z = ccz - r; }
                                case 1 -> { x = ccx + i; z = ccz + r; }
                                case 2 -> { if (i == -r || i == r) continue; x = ccx - r; z = ccz + i; }
                                default -> { if (i == -r || i == r) continue; x = ccx + r; z = ccz + i; }
                            }
                            int ddx = x - ccx, ddz = z - ccz;
                            if (ddx * ddx + ddz * ddz > rMax * rMax) continue;
                            if (ddx * ddx + ddz * ddz <= skip * skip) continue;
                            if (g.busy(ChunkPos.pack(x, z))) continue;
                            if (VoxWorld.rank(w.status(x, z)) >= VoxWorld.rank(VoxWorld.ST_GEN)) continue;
                            if (lv.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) != null) continue;
                            any = true;
                            g.submit(x, z, w);
                            want--;
                        }
                    }
                }
                genPending = more || any || g.inFlight() > 0 || g.coarseInFlight() > 0;
            } finally {
                schedPosted = false;
            }
        });
    }

    /** 這一級、在 radius 以內、還沒合成完的區段柱（世界執行緒）。key = 距離 − 級數 x 200（粗的稍微優先）。 */
    private static void coarseCandidates(ArrayList<double[]> out, VoxWorld w, VoxGen g, int level, double cx, double cz, double radius) {
        double span = 16.0 * (1 << level);
        int need = VoxWorld.rank(level == 3 ? VoxWorld.ST_C3 : level == 4 ? VoxWorld.ST_C4 : VoxWorld.ST_C5);
        int x0 = (int) Math.floor((cx - radius) / span), x1 = (int) Math.floor((cx + radius) / span);
        int z0 = (int) Math.floor((cz - radius) / span), z1 = (int) Math.floor((cz + radius) / span);
        int cn = (int) (span / 16.0);
        for (int sz = z0; sz <= z1; sz++) {
            for (int sx = x0; sx <= x1; sx++) {
                double bx = sx * span, bz = sz * span;
                double dx = Math.max(Math.max(bx - cx, cx - (bx + span)), 0.0), dz = Math.max(Math.max(bz - cz, cz - (bz + span)), 0.0);
                double d = Math.sqrt(dx * dx + dz * dz);
                if (d > radius) continue;
                long k = VoxWorld.colKey(level, sx, sz);
                if (COARSE_DONE.contains(k) || g.coarseBusy(k)) continue;
                boolean done = true;
                for (int qz = 0; qz < cn && done; qz++) for (int qx = 0; qx < cn && done; qx++) if (VoxWorld.rank(w.status(sx * cn + qx, sz * cn + qz)) < need) done = false;
                if (done) {
                    COARSE_DONE.add(k);
                    continue;
                }
                out.add(new double[] {d - level * 200.0, level, sx, sz});
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ 畫

    private static final ByteBuffer PUSH = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder());

    /** 主 pass 裡、天空之前（Real.drawSky）。 */
    public static void draw(RenderPass pass) {
        if (!on || drawCount == 0 || listBuf == null || pool == null || Real.abOn("nofar")) return;
        if (Bricks.sodiumAtlas == null || Bricks.sodiumAtlas.isClosed()) return;
        try {
            GpuFormat format = RealPipelines.sceneFormat();
            RenderPipeline pipe = RealPipelines.voxFar(format);
            com.seagull.liquidglass.client.render.Rp.bind(pass, pipe);
            Real.bindCommonPublic(pass);
            pass.setUniform("RealVoxPool", pool.slice());
            pass.setUniform("RealVoxList", listBuf.slice(0L, 4L * drawCount));
            pass.setUniform("u_BlockTex", Bricks.sodiumAtlas,
                    Bricks.sodiumSampler != null ? Bricks.sodiumSampler : RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            // Sodium 的圓柱：鏡頭（整數、小數）與半徑；沒記到就用我們的鏡頭與載入範圍
            ByteBuffer p = PUSH;
            p.clear();
            boolean have = cutR > 0.0F;
            p.putInt(have ? cutX : (int) Math.floor(camX)).putInt(have ? cutY : (int) Math.floor(camY)).putInt(have ? cutZ : (int) Math.floor(camZ)).putInt(0);
            p.putFloat(have ? cutFx : (float) (camX - Math.floor(camX))).putFloat(have ? cutFy : (float) (camY - Math.floor(camY)))
                    .putFloat(have ? cutFz : (float) (camZ - Math.floor(camZ))).putFloat((float) rCut);
            p.putFloat((float) farDist).putFloat(cutMapValid ? 1.0F : 0.0F).putFloat(0.0F).putFloat(0.0F);
            p.flip();
            pass.pushConstants(p);
            pass.draw(36 * drawCount, 1, 0, 0);
        } catch (Throwable t) {
            fail("draw", t);
        }
    }

    private static void fail(String what, Throwable t) {
        if (broken) return;
        broken = true;
        System.out.println("[S1mp1e] Real: voxel far terrain disabled (" + what + "): " + t);
        t.printStackTrace();
        on = false;
    }

    // ------------------------------------------------------------------------------------------------ 給別人的

    /** UBO 的 rf_far.x：看得到的最遠距離。 */
    public static float visibleRadius() {
        return (float) farDist;
    }

    /** UBO 的 rf_far.y / z：Sodium 畫到哪裡（近處的水不把那裡以外的遠景水面當水底）。 */
    public static float cutRadius() {
        return (float) rCut;
    }

    /** 附近的遠景都準備好了（DevShot 等這個）。 */
    public static boolean quiet() {
        VoxWorld w = world;
        return on && w != null && statMissing == 0 && inFlight == 0 && DONE.isEmpty() && w.queued() == 0 && (gen == null || gen.inFlight() == 0 && !genPending);
    }

    public static String stats() {
        VoxWorld w = world;
        int used = USED.cardinality() * PAGE;
        return "vox " + (on ? "on" : "off") + " draw " + drawCount + " bricks, nodes " + NODES.size() + " missing " + statMissing + " inflight " + inFlight
                + " pool " + (used >> 18) + " MB" + (w != null ? " | " + w.stats() : "") + (gen != null ? " | gen " + gen.done.get() + " (" + (gen.totalNs / 1_000_000L) + " ms: terrain " + (gen.terrainNs / 1_000_000L) + " trees " + (gen.treesNs / 1_000_000L) + " build " + (gen.buildNs / 1_000_000L) + ") busy " + gen.inFlight() + (genPending ? " more" : "") : "")
                + (gen != null ? " coarse " + gen.coarseDone.get() + " (" + (gen.coarseNs / 1_000_000L) + " ms) cbusy " + gen.coarseInFlight() : "")
                + " incomplete " + statIncomplete + " | cut " + (int) rCut + " far " + (int) farDist + " D " + (int) D[0] + "/" + (int) D[1] + "/" + (int) D[2] + "/" + (int) D[3] + "/" + (int) D[4]
                + " sel " + String.format(java.util.Locale.ROOT, "%.2f", selectMs) + " ms";
    }
}
