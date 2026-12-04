package dev.s1mp1e.client.real;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.lwjgl.system.MemoryUtil;

/**
 * S1mp1e Real — 彩色的方塊光：靈魂火把青藍、紅石火把紅、海燈籠冷白、岩漿橘紅、紫水晶紫、發光地衣黃綠……
 * 原版的方塊光只有亮度（光照等級），顏色一律是火光的暖色。鏡頭周圍 96 x 64 x 96 格裡，照原版的規則（每格降一級、
 * 擋光的方塊照它的 lightDampening 扣、完全不透光的擋住）把每一種顏色的光源各自傳播一次，每一格得到各種顏色的光照等級，
 * 再依各自的亮度（和著色器 blockLightK 同一條曲線）混出那一格「非火光的光」的顏色與比例。亮度照舊用原版的光照圖
 * （平滑光照），這裡只決定顏色：算不到的地方（範圍外、還沒算好）只是顏色退回火光色，不會變亮變暗。
 * <p>
 * 工作執行緒（低優先權）直接讀用戶端世界的區塊（讀方塊狀態的調色盤容器，原版也允許別的執行緒這樣讀）：鏡頭移動到另一個
 * 8 格的格子時，或每 0.75 秒（方塊會被放、挖）重算一次。範圍裡只有火光（大部分的世界）時不必傳播、不必上傳，著色器照舊。
 * 結果是一張 768 x 768 的 RGBA8 貼圖（64 層、每層 96 x 96 格，排成 8 x 8）：rgb = 非火光的顏色 × a（預乘：內插時顏色照
 * 比例混）、a = 非火光的光佔的比例。著色器在 light_volume.glsl。
 */
final class RealLightVolume {
    private RealLightVolume() {
    }

    static final int NX = 96, NY = 64, NZ = 96, ATLAS = NX * 8;
    private static final int CELLS = NX * NY * NZ;

    /** 光源的顏色（線性 RGB、最亮的通道 = 1）。第 0 組是火光（火把、燈籠、營火、火、蠟燭、熔爐…）：著色器的 BLOCKLIGHT_COLOR。 */
    private static final float[][] COLOURS = {
            null,
            {0.22F, 0.72F, 1.0F},    // 1 靈魂火：青藍
            {1.0F, 0.10F, 0.04F},    // 2 紅石火把、發光的紅石礦：紅
            {0.80F, 0.92F, 1.0F},    // 3 海燈籠、終界燭、烽火台、海靈核心：冷白
            {1.0F, 0.34F, 0.06F},    // 4 岩漿、岩漿塊：橘紅
            {1.0F, 0.76F, 0.40F},    // 5 螢石、蕈光體、紅石燈、赭黃蛙光燈：暖黃
            {0.66F, 0.32F, 1.0F},    // 6 紫水晶、哭泣的黑曜石、重生錨、地獄門、終界門、珠光蛙光燈：紫
            {0.62F, 1.0F, 0.52F},    // 7 發光地衣、青翠蛙光燈、海鞘：黃綠
            {0.18F, 0.88F, 0.84F},   // 8 伏聆（sculk）：青綠
            {0.70F, 1.0F, 0.62F},    // 9 銅火把、銅燈籠：綠色的火焰（光偏綠，不必像火焰那麼綠）
    };
    private static final int GROUPS = COLOURS.length;
    private static final ConcurrentHashMap<Block, Integer> GROUP_OF = new ConcurrentHashMap<>();

    static int groupOf(Block b) {
        Integer g = GROUP_OF.get(b);
        if (g != null) return g;
        String id = BuiltInRegistries.BLOCK.getKey(b).getPath();
        int r = 0;
        if (id.contains("soul")) r = 1;
        else if (id.startsWith("redstone_torch") || id.startsWith("redstone_wall_torch") || id.endsWith("redstone_ore")) r = 2;
        else if (id.equals("sea_lantern") || id.equals("end_rod") || id.equals("beacon") || id.equals("conduit")) r = 3;
        else if (id.equals("lava") || id.equals("magma_block") || id.equals("lava_cauldron")) r = 4;
        else if (id.equals("glowstone") || id.equals("shroomlight") || id.equals("redstone_lamp") || id.equals("ochre_froglight")) r = 5;
        else if (id.contains("amethyst") || id.equals("crying_obsidian") || id.equals("respawn_anchor") || id.equals("nether_portal")
                || id.equals("end_portal") || id.equals("end_gateway") || id.equals("pearlescent_froglight")) r = 6;
        else if (id.equals("glow_lichen") || id.equals("verdant_froglight") || id.equals("sea_pickle")) r = 7;
        else if (id.startsWith("sculk")) r = 8;
        else if (id.startsWith("copper_torch") || id.startsWith("copper_wall_torch") || id.endsWith("copper_lantern")) r = 9;
        GROUP_OF.put(b, r);
        return r;
    }

    /** 光照等級 → 亮度（著色器 lighting.glsl 的 blockLightK：平方反比加一點線性項）。 */
    private static final float[] K = new float[16];

    static {
        for (int i = 0; i < 16; i++) {
            float l = i / 15.0F, d = 15.0F * (1.0F - l);
            K[i] = 12.0F * Math.max(1.0F / ((d + 1.0F) * (d + 1.0F)) - 1.0F / 256.0F, 0.0F) + 0.15F * l * l;
        }
    }

    private static final class Result {
        int ox, oy, oz;
        boolean coloured;
        ByteBuffer pixels;
        long hash;   // 內容的雜湊：和上次上傳的一樣（同一個範圍、方塊沒變）就不必再傳 2.4 MB
        // 方塊光的方向（方塊光陰影、圓形的衰減；gtao.fsh 的 blockShadow）：每格「最亮的那個光源」在哪、它多亮、這格的光照等級、
        // 這格擋不擋光。範圍裡有任何光源就有
        boolean lit;
        ByteBuffer dirPixels;
        long dirHash;
        // 圓形的衰減（computeRound）：每格「直線距離算的亮度 ÷ 原版光照等級的亮度」（r：0..255 → 1..3 倍，可以線性內插）；
        // g = 熱場（computeHeat：岩漿、火往上冒的熱空氣，0..1，finalize.glsl 的熱浪）
        ByteBuffer roundPixels;
        boolean heat;
        final int[] heatBox = new int[6];   // 熱場不是 0 的格子的範圍（光場座標，含）：x0 y0 z0 x1 y1 z1
    }

    private static long frontHash, frontDirHash;
    /** 每幀傳幾列（三張貼圖各 ROWS 列，約 0.5 MB）：一組 768 列約 12 幀傳完。 */
    private static final int ROWS = 64;
    private static final GpuTexture[] colTex = new GpuTexture[2], dirTexB = new GpuTexture[2], rndTex = new GpuTexture[2];
    private static final GpuTextureView[] colView = new GpuTextureView[2], dirViewB = new GpuTextureView[2], rndView = new GpuTextureView[2];
    /** 著色器讀的那一組（0/1）；另一組是正在傳的。 */
    private static int front;
    private static Result pend;
    private static int pendRow;
    /** 上一幀的長度（update 之間的時間，最多算 20 ms）。 */
    private static long lastUpdate, frameNs;

    private static volatile Result ready;
    private static volatile boolean busy, failed;
    private static long lastStart;
    private static int curOx = Integer.MIN_VALUE, curOy, curOz;
    private static ClientLevel lastLevel;
    /** 貼圖可以讀、而且裡面有非火光的光（frame.glsl 的 rf_lightVol.w；Real.terrainFull 換完整的地形管線）。 */
    static boolean coloured;
    /** 貼圖範圍的原點（世界座標，格）。 */
    static int volX, volY, volZ;
    static GpuTextureView view;
    /** 方塊光方向的貼圖可以讀（範圍裡有光源；frame.glsl 的 rf_camFrac.w）。 */
    static boolean lit;
    /** 範圍裡有熱源（岩漿、火…）：熱場（圓形衰減那張的 g）有東西，最後合成做熱浪（rf_invFog.w）。 */
    static boolean heat;
    /** 熱場的包圍盒（光場座標，格）：著色器先和視線求交，沒穿過熱空氣的像素不取樣（rf_heatLo、rf_heatHi）。 */
    static final float[] heatLo = new float[3], heatHi = new float[3];
    static GpuTextureView dirView;
    /** 圓形衰減的倍率（R8、線性內插；gtao.fsh 的 roundRatio）。還沒有時 null（Real 綁佔位，著色器在 rf_camFrac.w = 0 時不讀）。 */
    static GpuTextureView roundView;
    private static final boolean DIR_OFF = "0".equals(System.getenv("S1MP1E_REAL_BLOCK_SHADOW"));
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "S1mp1e Real light colour");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    /** 每幀（渲染執行緒、在任何 render pass 之外）：算好的結果上傳；需要時再交給工作執行緒重算。 */
    static void update(GpuDevice dev, CommandEncoder enc, ClientLevel level, double cx, double cy, double cz, boolean wanted) {
        if (failed) return;
        long now = System.nanoTime();
        frameNs = Math.min(now - lastUpdate, 20_000_000L);
        lastUpdate = now;
        if (level != lastLevel) {
            lastLevel = level;
            coloured = false;
            lit = false;
            heat = false;
            curOx = Integer.MIN_VALUE;
            dropPending();
        }
        // 雙緩衝、分幾幀傳：算好的結果每幀傳 ROWS 列進背面那一組貼圖，傳完才換到前面（著色器讀的一直是完整的一組）。
        // 以前一次傳完：在光源附近移動時每 0.1 秒一幀要複製 5.9 MB（三張 768² 的貼圖），那一幀慢 1–2 ms
        if (pend == null) {
            Result r = ready;
            if (r != null) {
                ready = null;
                curOx = r.ox;
                curOy = r.oy;
                curOz = r.oz;
                if (r.lit == lit && r.coloured == coloured && r.heat == heat && r.dirHash == frontDirHash && r.hash == frontHash) {
                    freeResult(r);   // 和前面那組一模一樣（同一個範圍、方塊沒變）：不必再傳
                } else {
                    pend = r;
                    pendRow = 0;
                }
            }
        }
        if (pend != null) uploadBand(dev, enc);
        if (level == null || !wanted) {
            coloured = false;
            lit = false;
            heat = false;
            return;
        }
        int ox = (((int) Math.floor(cx)) >> 3 << 3) - NX / 2, oy = (((int) Math.floor(cy)) >> 3 << 3) - NY / 2,
                oz = (((int) Math.floor(cz)) >> 3 << 3) - NZ / 2;
        boolean moved = ox != curOx || oy != curOy || oz != curOz;
        if (!busy && ready == null && now - lastStart > (moved ? 100_000_000L : 750_000_000L)) {
            busy = true;
            lastStart = now;
            final ClientLevel lv = level;
            WORKER.execute(() -> {
                try {
                    ready = compute(lv, ox, oy, oz);
                } catch (Throwable t) {
                    failed = true;
                    System.out.println("[S1mp1e] Real: coloured block light disabled: " + t);
                } finally {
                    busy = false;
                }
            });
        }
    }

    // ---- 工作執行緒（只有一條，下面的陣列重複使用）
    private static final byte[] DAMP = new byte[CELLS];
    private static final byte[][] LEVELS = new byte[GROUPS][];
    private static int[] emit = new int[1024];
    private static final int[][] BUCKET = new int[16][];
    private static final int[] BUCKET_N = new int[16];

    private static Result compute(ClientLevel level, int ox, int oy, int oz) {
        Result res = new Result();
        res.ox = ox;
        res.oy = oy;
        res.oz = oz;
        Arrays.fill(DAMP, (byte) 0);
        Arrays.fill(HOT, (byte) 0);
        int ne = 0, nh = 0;
        boolean anyColour = false;
        boolean[] used = new boolean[GROUPS];
        // ---- 讀方塊：擋光多少、光源
        for (int chx = ox >> 4; chx <= (ox + NX - 1) >> 4; chx++) {
            for (int chz = oz >> 4; chz <= (oz + NZ - 1) >> 4; chz++) {
                LevelChunk ch = level.getChunkSource().getChunk(chx, chz, ChunkStatus.FULL, false);
                if (ch == null) continue;
                LevelChunkSection[] secs = ch.getSections();
                int x0 = Math.max(chx << 4, ox), x1 = Math.min((chx << 4) + 15, ox + NX - 1);
                int z0 = Math.max(chz << 4, oz), z1 = Math.min((chz << 4) + 15, oz + NZ - 1);
                for (int sy = oy >> 4; sy <= (oy + NY - 1) >> 4; sy++) {
                    int si = ch.getSectionIndexFromSectionY(sy);
                    if (si < 0 || si >= secs.length) continue;
                    LevelChunkSection s = secs[si];
                    if (s == null || s.hasOnlyAir()) continue;
                    int y0 = Math.max(sy << 4, oy), y1 = Math.min((sy << 4) + 15, oy + NY - 1);
                    for (int y = y0; y <= y1; y++) {
                        for (int z = z0; z <= z1; z++) {
                            int row = ((y - oy) * NZ + (z - oz)) * NX - ox;
                            for (int x = x0; x <= x1; x++) {
                                BlockState st = s.getBlockState(x & 15, y & 15, z & 15);
                                if (st.isAir()) continue;
                                int idx = row + x;
                                int d = st.getLightDampening();
                                if (d > 0) DAMP[idx] = (byte) Math.min(d, 15);
                                float hs = heatOf(st);
                                if (hs > 0.0F) {
                                    if (nh == hotList.length) {
                                        hotList = Arrays.copyOf(hotList, nh * 2);
                                        hotStr = Arrays.copyOf(hotStr, nh * 2);
                                    }
                                    hotList[nh] = idx;
                                    hotStr[nh++] = hs;
                                    HOT[idx] = (byte) (st.getBlock() == Blocks.LAVA ? 1 : 2);
                                }
                                int e = st.getLightEmission();
                                if (e > 0) {
                                    int g = groupOf(st.getBlock());
                                    if (ne == emit.length) emit = Arrays.copyOf(emit, ne * 2);
                                    emit[ne++] = idx | (Math.min(e, 15) << 20) | (g << 24);
                                    used[g] = true;
                                    if (g != 0) anyColour = true;
                                }
                            }
                        }
                    }
                }
            }
        }
        res.heat = computeHeat(nh, res.heatBox);
        if (ne > 0 && !DIR_OFF) computeDir(res, ne);
        if (!anyColour) return res;
        // ---- 每一種顏色各自傳播（原版的規則：由亮到暗一層一層往外）
        for (int g = 0; g < GROUPS; g++) {
            if (!used[g]) continue;
            byte[] lv = LEVELS[g];
            if (lv == null) LEVELS[g] = lv = new byte[CELLS];
            else Arrays.fill(lv, (byte) 0);
            Arrays.fill(BUCKET_N, 0);
            for (int i = 0; i < ne; i++) {
                int e = emit[i];
                if ((e >>> 24) != g) continue;
                int idx = e & 0xFFFFF, l = (e >>> 20) & 15;
                if (l > lv[idx]) {
                    lv[idx] = (byte) l;
                    push(l, idx);
                }
            }
            for (int l = 15; l >= 2; l--) {
                for (int i = 0; i < BUCKET_N[l]; i++) {
                    int idx = BUCKET[l][i];
                    if (lv[idx] != l) continue;   // 之後被更亮的路徑蓋過了
                    int x = idx % NX, rest = idx / NX, z = rest % NZ, y = rest / NZ;
                    if (x > 0) spread(lv, idx - 1, l);
                    if (x < NX - 1) spread(lv, idx + 1, l);
                    if (z > 0) spread(lv, idx - NX, l);
                    if (z < NZ - 1) spread(lv, idx + NX, l);
                    if (y > 0) spread(lv, idx - NX * NZ, l);
                    if (y < NY - 1) spread(lv, idx + NX * NZ, l);
                }
            }
        }
        // ---- 每一格：非火光的顏色（照亮度加權）與比例 → 預乘的 RGBA8
        ByteBuffer px = MemoryUtil.memAlloc(ATLAS * ATLAS * 4);
        MemoryUtil.memSet(px, 0);
        for (int y = 0; y < NY; y++) {
            int tx = (y & 7) * NX, ty = (y >> 3) * NZ;
            for (int z = 0; z < NZ; z++) {
                int base = ((ty + z) * ATLAS + tx) * 4;
                int row = (y * NZ + z) * NX;
                for (int x = 0; x < NX; x++) {
                    int idx = row + x;
                    float wDef = used[0] ? K[LEVELS[0][idx]] : 0.0F;
                    float wCol = 0.0F, r = 0.0F, gr = 0.0F, b = 0.0F;
                    for (int g = 1; g < GROUPS; g++) {
                        if (!used[g]) continue;
                        float w = K[LEVELS[g][idx]];
                        if (w <= 0.0F) continue;
                        wCol += w;
                        r += w * COLOURS[g][0];
                        gr += w * COLOURS[g][1];
                        b += w * COLOURS[g][2];
                    }
                    if (wCol <= 0.0F) continue;
                    float m = Math.max(r, Math.max(gr, b));
                    float a = wCol / (wCol + wDef);
                    int o = base + x * 4;
                    px.put(o, (byte) Math.round(r / m * a * 255.0F));
                    px.put(o + 1, (byte) Math.round(gr / m * a * 255.0F));
                    px.put(o + 2, (byte) Math.round(b / m * a * 255.0F));
                    px.put(o + 3, (byte) Math.round(a * 255.0F));
                }
            }
        }
        // 內容的雜湊（FNV-1a，8 個位元組一組）加上範圍的原點
        long h = 0xcbf29ce484222325L ^ ((long) ox * 73856093L) ^ ((long) oy * 19349663L) ^ ((long) oz * 83492791L);
        for (int i = 0; i < ATLAS * ATLAS * 4; i += 8) h = (h ^ px.getLong(i)) * 0x100000001b3L;
        res.hash = h == 0L ? 1L : h;
        res.pixels = px;
        res.coloured = true;
        return res;
    }

    // ---- 方塊光的方向（不分顏色，所有光源一起傳播）：每格記下照到它最亮的那個光源（傳播時跟著光照等級一起往外帶）
    private static final byte[] ALL = new byte[CELLS];
    private static final int[] SRC = new int[CELLS];

    /**
     * RGBA8，和光色同一種 8 x 8 排法：r = 擋光（第 7 位：完全不透光的方塊）| 到光源的位移 x + 16，g、b = 位移 y、z + 16，
     * a = 這格的光照等級 × 16 + 那個光源的亮度（0 = 沒有光）。著色器（gtao.fsh 的 blockShadow）從表面前面那一格朝光源走，
     * 碰到擋光的格子就是在影子裡；光源的亮度與真正的距離算出圓形的衰減。
     */
    private static void computeDir(Result res, int ne) {
        Arrays.fill(ALL, (byte) 0);
        Arrays.fill(BUCKET_N, 0);
        for (int i = 0; i < ne; i++) {
            int e = emit[i];
            int idx = e & 0xFFFFF, l = (e >>> 20) & 15;
            if (l > ALL[idx]) {
                ALL[idx] = (byte) l;
                SRC[idx] = idx;
                push(l, idx);
            }
        }
        for (int l = 15; l >= 2; l--) {
            for (int i = 0; i < BUCKET_N[l]; i++) {
                int idx = BUCKET[l][i];
                if (ALL[idx] != l) continue;
                int x = idx % NX, rest = idx / NX, z = rest % NZ, y = rest / NZ;
                int s = SRC[idx];
                if (x > 0) spreadAll(idx - 1, l, s);
                if (x < NX - 1) spreadAll(idx + 1, l, s);
                if (z > 0) spreadAll(idx - NX, l, s);
                if (z < NZ - 1) spreadAll(idx + NX, l, s);
                if (y > 0) spreadAll(idx - NX * NZ, l, s);
                if (y < NY - 1) spreadAll(idx + NX * NZ, l, s);
            }
        }
        ByteBuffer px = MemoryUtil.memAlloc(ATLAS * ATLAS * 4);
        for (int y = 0; y < NY; y++) {
            int tx = (y & 7) * NX, ty = (y >> 3) * NZ;
            for (int z = 0; z < NZ; z++) {
                int base = ((ty + z) * ATLAS + tx) * 4;
                int row = (y * NZ + z) * NX;
                for (int x = 0; x < NX; x++) {
                    int idx = row + x;
                    int l = ALL[idx];
                    // 自己發光的方塊（螢石、海燈籠、蕈光體、埋在地板裡的岩漿塊）不算擋光：它擋住別的燈的光，但後面那塊被它自己照亮
                    // （每格只追最亮的那一個光源，算成擋光的話螢石後面會出現一塊黑影）。g 的第 7 位標記「整格實心的光源」
                    // （著色器朝它露出來的那一面走，不朝中心）
                    boolean self = l > 0 && SRC[idx] == idx;
                    boolean full = DAMP[idx] >= 15;
                    int occ = full && !self ? 0x80 : 0, solidEmit = full && self ? 0x80 : 0;
                    int o = base + x * 4;
                    if (l > 0) {
                        int s = SRC[idx];
                        int sx = s % NX, sr = s / NX, sz = sr % NZ, sy = sr / NZ;
                        px.put(o, (byte) (occ | (sx - x + 16)));
                        px.put(o + 1, (byte) (solidEmit | (sy - y + 16)));
                        px.put(o + 2, (byte) (sz - z + 16));
                        px.put(o + 3, (byte) ((l << 4) | ALL[s]));
                    } else {
                        px.put(o, (byte) (occ | 16));
                        px.put(o + 1, (byte) 16);
                        px.put(o + 2, (byte) 16);
                        px.put(o + 3, (byte) 0);
                    }
                }
            }
        }
        long h = 0x84222325cbf29ce4L ^ ((long) res.ox * 73856093L) ^ ((long) res.oy * 19349663L) ^ ((long) res.oz * 83492791L);
        for (int i = 0; i < ATLAS * ATLAS * 4; i += 8) h = (h ^ px.getLong(i)) * 0x100000001b3L;
        res.dirHash = h == 0L ? 1L : h;
        res.dirPixels = px;
        res.roundPixels = computeRound(res.heat);
        res.lit = true;
    }

    /** lighting.glsl 的 blockLightK（光照等級 → 方塊光的照度），CPU 版。 */
    private static float lightK(float lvl) {
        float l = Math.max(0.0F, Math.min(1.0F, lvl / 15.0F));
        float d = 15.0F * (1.0F - l);
        return 12.0F * Math.max(1.0F / ((d + 1.0F) * (d + 1.0F)) - 1.0F / 256.0F, 0.0F) + 0.15F * l * l;
    }

    /**
     * 圓形的衰減：原版的光照等級照方塊步數（曼哈頓距離）遞減，火把照出來的光是菱形的；真的光照直線距離的平方反比，是圓的。
     * 每格（光照等級 ≥ 2）：光是直著傳過來的（這格的等級 = 光源亮度 − 曼哈頓距離，中間沒有繞過牆）時，用「光源亮度 − 直線距離」
     * 換算的亮度除以原版等級的亮度當倍率（斜的方向亮一些）。候選光源是自己的和六個鄰格的（兩個光源的勢力範圍交界處兩邊都看得到
     * 兩個光源，倍率是連續的——以前只看自己那一個，交界處 1.0 → 1.8 地跳，地板上出現階梯）。等級 1–5 慢慢淡回 1：原版的光只到菱形
     * 的邊，邊外是 0，倍率在邊上不能大。0..255 → 1..3 倍（gtao.fsh 的 roundRatio 線性內插）
     */
    private static ByteBuffer computeRound(boolean withHeat) {
        ByteBuffer rp = MemoryUtil.memAlloc(ATLAS * ATLAS * 2);
        for (int y = 0; y < NY; y++) {
            int tx = (y & 7) * NX, ty = (y >> 3) * NZ;
            for (int z = 0; z < NZ; z++) {
                int base = (ty + z) * ATLAS + tx;
                int row = (y * NZ + z) * NX;
                for (int x = 0; x < NX; x++) {
                    int idx = row + x;
                    int l = ALL[idx];
                    byte v = 0;
                    if (l >= 2) {
                        int s = SRC[idx];
                        int e = ALL[s];
                        int sx = s % NX, sr = s / NX, sz = sr % NZ, sy = sr / NZ;
                        int m = Math.abs(sx - x) + Math.abs(sy - y) + Math.abs(sz - z);
                        if (l >= e - m) {
                            float le = e - (float) Math.sqrt((double) ((sx - x) * (sx - x) + (sy - y) * (sy - y) + (sz - z) * (sz - z)));
                            for (int k = 0; k < 6; k++) {
                                int nx = x + (k == 0 ? -1 : k == 1 ? 1 : 0), ny = y + (k == 2 ? -1 : k == 3 ? 1 : 0), nz = z + (k == 4 ? -1 : k == 5 ? 1 : 0);
                                if (nx < 0 || ny < 0 || nz < 0 || nx >= NX || ny >= NY || nz >= NZ) continue;
                                int nb = (ny * NZ + nz) * NX + nx;
                                if (ALL[nb] < 1) continue;
                                int s2 = SRC[nb];
                                if (s2 == s) continue;
                                int e2 = ALL[s2];
                                int x2 = s2 % NX, r2 = s2 / NX, z2 = r2 % NZ, y2 = r2 / NZ;
                                int m2 = Math.abs(x2 - x) + Math.abs(y2 - y) + Math.abs(z2 - z);
                                if (e2 - m2 < l - 2) continue;   // 那個光源照到這格比這格的等級弱很多（被擋、繞路）：不算
                                float d2 = (float) Math.sqrt((double) ((x2 - x) * (x2 - x) + (y2 - y) * (y2 - y) + (z2 - z) * (z2 - z)));
                                le = Math.max(le, e2 - d2);
                            }
                            float ratio = lightK(Math.min(le, 15.0F)) / Math.max(lightK(l), 1e-6F);
                            float w = l >= 5 ? 1.0F : (l - 1) / 4.0F;
                            w = w * w * (3.0F - 2.0F * w);
                            ratio = 1.0F + (Math.max(ratio, 1.0F) - 1.0F) * w;
                            v = (byte) Math.round(Math.min(ratio - 1.0F, 2.0F) * 127.5F);
                        }
                    }
                    rp.put((base + x) * 2, v);
                    rp.put((base + x) * 2 + 1, withHeat ? (byte) Math.round(255.0 * (1.0 - Math.exp(-HEAT[idx] * 0.8))) : (byte) 0);
                }
            }
        }
        return rp;
    }

    // ---- 熱場（finalize.glsl 的熱浪）：岩漿、岩漿塊、火、點著的營火往上冒熱空氣。每個露在外面的熱源（上面一格不是岩漿、
    // 不是實心方塊）往上 PLUME 格加熱，越高越弱、4 格以上往四周散開；碰到實心的天花板就停。整片岩漿湖的上方連成一層熱空氣
    private static final float[] HEAT = new float[CELLS];
    private static final byte[] HOT = new byte[CELLS];   // 1 = 岩漿（判斷上面一格還是不是岩漿）、2 = 其他熱源
    private static int[] hotList = new int[1024];
    private static float[] hotStr = new float[1024];
    private static final int PLUME = 9;
    private static final float[] PLUME_W = new float[PLUME + 1];

    static {
        for (int h = 1; h <= PLUME; h++) PLUME_W[h] = (float) Math.exp(-(h - 1) / 3.0);
    }

    /** 熱源的強度（0 = 不是）。 */
    private static float heatOf(BlockState st) {
        Block b = st.getBlock();
        if (b == Blocks.LAVA) return 1.0F;
        if (b == Blocks.FIRE || b == Blocks.SOUL_FIRE) return 0.8F;
        if (b == Blocks.LAVA_CAULDRON) return 0.6F;
        if (b == Blocks.MAGMA_BLOCK) return 0.45F;
        if ((b == Blocks.CAMPFIRE || b == Blocks.SOUL_CAMPFIRE) && st.hasProperty(CampfireBlock.LIT) && st.getValue(CampfireBlock.LIT)) return 0.6F;
        return 0.0F;
    }

    private static boolean computeHeat(int nh, int[] box) {
        if (nh == 0) return false;
        Arrays.fill(HEAT, 0.0F);
        int layer = NX * NZ;
        boolean any = false;
        int x0 = NX, y0 = NY, z0 = NZ, x1 = -1, y1 = -1, z1 = -1;
        for (int i = 0; i < nh; i++) {
            int idx = hotList[i];
            float s = hotStr[i];
            int x = idx % NX, rest = idx / NX, z = rest % NZ, y = rest / NZ;
            if (y + 1 >= NY) continue;
            int up = idx + layer;
            if (HOT[up] == 1 || DAMP[up] >= 15) continue;   // 不是表面（上面還是岩漿）或被蓋住
            int top = y;
            for (int h = 1; h <= PLUME && y + h < NY; h++) {
                int c = idx + h * layer;
                if (DAMP[c] >= 15) break;   // 熱空氣被擋住
                top = y + h;
                float w = s * PLUME_W[h];
                if (h < 4) {
                    HEAT[c] += w;
                } else {
                    HEAT[c] += w * 0.4F;
                    float side = w * 0.15F;
                    if (x > 0) HEAT[c - 1] += side;
                    if (x < NX - 1) HEAT[c + 1] += side;
                    if (z > 0) HEAT[c - NX] += side;
                    if (z < NZ - 1) HEAT[c + NX] += side;
                }
            }
            if (top > y) {
                any = true;
                x0 = Math.min(x0, x - 1); x1 = Math.max(x1, x + 1);
                z0 = Math.min(z0, z - 1); z1 = Math.max(z1, z + 1);
                y0 = Math.min(y0, y + 1); y1 = Math.max(y1, top);
            }
        }
        if (any) {
            box[0] = Math.max(0, x0); box[1] = Math.max(0, y0); box[2] = Math.max(0, z0);
            box[3] = Math.min(NX - 1, x1); box[4] = Math.min(NY - 1, y1); box[5] = Math.min(NZ - 1, z1);
        }
        return any;
    }

    private static void spreadAll(int n, int l, int s) {
        int d = DAMP[n];
        if (d >= 15) return;
        int nl = l - Math.max(1, d);
        if (nl <= ALL[n]) return;
        ALL[n] = (byte) nl;
        SRC[n] = s;
        if (nl >= 2) push(nl, n);
    }

    private static void spread(byte[] lv, int n, int l) {
        int d = DAMP[n];
        if (d >= 15) return;
        int nl = l - Math.max(1, d);
        if (nl <= lv[n]) return;
        lv[n] = (byte) nl;
        if (nl >= 2) push(nl, n);
    }

    private static void push(int l, int idx) {
        int[] b = BUCKET[l];
        int n = BUCKET_N[l];
        if (b == null) BUCKET[l] = b = new int[4096];
        else if (n == b.length) BUCKET[l] = b = Arrays.copyOf(b, n * 2);
        b[n] = idx;
        BUCKET_N[l] = n + 1;
    }

    /** 傳一段（每張貼圖 ROWS 列）進背面那一組；傳完就換到前面，套用這個結果的範圍與旗標。 */
    private static void uploadBand(GpuDevice dev, CommandEncoder enc) {
        Result r = pend;
        int back = 1 - front;
        try {
            if (pendRow == 0) ensureBack(dev, back);
            // 幀率低時一幀多傳幾段（一組總是約 20–30 ms 內傳完）：60 fps 時兩幀傳完，700 fps 時 12 幀
            int mult = (int) Math.max(1L, Math.min(12L, frameNs / 1_400_000L));
            boolean any = (r.lit && r.dirPixels != null) || (r.coloured && r.pixels != null);
            // A/B 的 J_lvfull = 以前（一幀傳完）
            int rows = any && !Real.abOn("lvfull") ? Math.min(ROWS * mult, ATLAS - pendRow) : ATLAS - pendRow;
            if (r.lit && r.dirPixels != null) {
                enc.writeToTexture(dirTexB[back], MemoryUtil.memSlice(r.dirPixels, pendRow * ATLAS * 4, rows * ATLAS * 4), 0, 0, 0, pendRow, ATLAS, rows);
                if (r.roundPixels != null) {
                    enc.writeToTexture(rndTex[back], MemoryUtil.memSlice(r.roundPixels, pendRow * ATLAS * 2, rows * ATLAS * 2), 0, 0, 0, pendRow, ATLAS, rows);
                }
            }
            if (r.coloured && r.pixels != null) {
                enc.writeToTexture(colTex[back], MemoryUtil.memSlice(r.pixels, pendRow * ATLAS * 4, rows * ATLAS * 4), 0, 0, 0, pendRow, ATLAS, rows);
            }
            pendRow += rows;
            if (pendRow < ATLAS) return;
            front = back;
            lit = r.lit && r.dirPixels != null;
            heat = lit && r.heat && r.roundPixels != null;
            if (heat) {
                for (int k = 0; k < 3; k++) {
                    heatLo[k] = r.heatBox[k] - 1.0F;          // 內插多算一格
                    heatHi[k] = r.heatBox[k + 3] + 2.0F;
                }
            }
            coloured = r.coloured && r.pixels != null;
            if (lit) {
                dirView = dirViewB[front];
                roundView = r.roundPixels != null ? rndView[front] : null;
            }
            if (coloured) view = colView[front];
            volX = r.ox;
            volY = r.oy;
            volZ = r.oz;
            frontHash = r.hash;
            frontDirHash = r.dirHash;
            pend = null;
            freeResult(r);
        } catch (Throwable t) {
            failed = true;
            lit = false;
            coloured = false;
            heat = false;
            System.out.println("[S1mp1e] Real: coloured block light / block light shadows disabled: " + t);
            dropPending();
        }
    }

    private static void ensureBack(GpuDevice dev, int i) {
        int usage = GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST;
        if (dirTexB[i] == null) {
            dirTexB[i] = dev.createTexture(() -> "s1mp1e real / block light direction " + i, usage, GpuFormat.RGBA8_UNORM, ATLAS, ATLAS, 1, 1);
            dirViewB[i] = dev.createTextureView(dirTexB[i]);
        }
        if (rndTex[i] == null) {
            rndTex[i] = dev.createTexture(() -> "s1mp1e real / block light round + heat " + i, usage, GpuFormat.RG8_UNORM, ATLAS, ATLAS, 1, 1);
            rndView[i] = dev.createTextureView(rndTex[i]);
        }
        if (colTex[i] == null) {
            colTex[i] = dev.createTexture(() -> "s1mp1e real / light colour " + i, usage, GpuFormat.RGBA8_UNORM, ATLAS, ATLAS, 1, 1);
            colView[i] = dev.createTextureView(colTex[i]);
        }
    }

    private static void freeResult(Result r) {
        if (r.pixels != null) MemoryUtil.memFree(r.pixels);
        if (r.dirPixels != null) MemoryUtil.memFree(r.dirPixels);
        if (r.roundPixels != null) MemoryUtil.memFree(r.roundPixels);
        r.pixels = r.dirPixels = r.roundPixels = null;
    }

    private static void dropPending() {
        if (pend != null) freeResult(pend);
        pend = null;
        pendRow = 0;
    }

    static void release() {
        dropPending();
        Result r = ready;
        ready = null;
        if (r != null) freeResult(r);
        for (int i = 0; i < 2; i++) {
            try { if (colView[i] != null) colView[i].close(); } catch (Throwable ignored) { }
            try { if (colTex[i] != null) colTex[i].close(); } catch (Throwable ignored) { }
            try { if (dirViewB[i] != null) dirViewB[i].close(); } catch (Throwable ignored) { }
            try { if (dirTexB[i] != null) dirTexB[i].close(); } catch (Throwable ignored) { }
            try { if (rndView[i] != null) rndView[i].close(); } catch (Throwable ignored) { }
            try { if (rndTex[i] != null) rndTex[i].close(); } catch (Throwable ignored) { }
            colView[i] = dirViewB[i] = rndView[i] = null;
            colTex[i] = dirTexB[i] = rndTex[i] = null;
        }
        view = null;
        dirView = null;
        roundView = null;
        frontHash = frontDirHash = 0L;
        coloured = false;
        lit = false;
        heat = false;
        curOx = Integer.MIN_VALUE;
        lastLevel = null;
    }
}
