package dev.s1mp1e.client.real;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import org.joml.Matrix4f;

/**
 * S1mp1e Real：地形的遮擋剔除（設定「遮擋剔除」）。
 *
 * <p>地形是卡在三角形量（同一次遊戲 A/B：三角形多一半，每個地形 pass 就慢一截），所以完全被前面的地形擋住的區塊乾脆不送去畫。
 * RenderPearl 沒有 compute 著色器，這裡走 CPU：每幀不透明的東西畫完後，GPU 把深度縮成 1/16 解析度的「這一格最遠的深度」
 * （反轉深度取最小）複製回主記憶體；兩幀後資料到了，之後的幀用它測每個區塊——把 16³ 的方塊投到當時的畫面上，
 * 方塊最近的一點如果比那一塊畫面裡最遠的遮擋物還遠，就整個被擋住。
 *
 * <p>資料晚兩幀，所以全部做保守的判斷（寧可多畫，不能少畫）：
 * <ul>
 *   <li>離相機 {@value #NEAR_KEEP} 格內的區塊一律畫；</li>
 *   <li>投影超出當時畫面的（剛轉進畫面、當時沒有深度資料）一律畫；</li>
 *   <li>相機這段時間移動了多少，方塊就往外放大多少（視差可能露出的部分也算在內）；移動超過 16 格就整幀不剔除；</li>
 *   <li>相機附近（48 格內）有區塊剛重建（放、挖方塊）時，暫停剔除 {@value #REBUILD_HOLD_MS} ms，等新的深度回來；</li>
 *   <li>換維度、換解析度時丟掉舊資料。</li>
 * </ul>
 * 陰影貼圖不受影響（被擋住的區塊照樣會投影）。
 */
public final class Occlusion {
    private Occlusion() {
    }

    /** 深度縮小的比例：一格 = 內部解析度的 16x16 像素。 */
    public static final int TILE = 16;
    static final double NEAR_KEEP = 24.0;
    static final long REBUILD_HOLD_MS = 60L;
    private static final double MAX_MOTION = 16.0;

    /** 一次回讀的資料：當時的視角投影（以當時的相機為原點）、相機位置、最遠深度的金字塔。 */
    public static final class Snapshot {
        public final int index;
        final Matrix4f vp = new Matrix4f();
        double camX, camY, camZ;
        int w, h, dimension;
        /** 這次回讀一格是幾個內部解析度的像素（8 或 16，{@link #captureTile}）。 */
        int tile = TILE;
        float[][] mips = new float[0][];
        int[] mw = new int[0], mh = new int[0];
        boolean busy;
        // 實體（生物、掉落物、盔甲座、玩家自己的第三人稱身體…）會動，不能當遮擋物：截圖那一幀它們在畫面上佔的格子
        // （第 0 層的格子座標 x0,y0,x1,y1），回讀後在深度裡挖掉（= 那裡沒有遮擋物）。blind = 有實體貼著相機，整張不用
        int[] holes = new int[5 * 64];
        int holeCount;
        boolean blind;
        /** 自我檢查用：挖洞之前的金字塔（只在 GPUPROF 開著時有）。 */
        float[][] raw = new float[0][];

        Snapshot(int index) {
            this.index = index;
        }
    }

    private static final float[] CLIP = new float[24];   // addHole 用（只在主執行緒）

    /** 這張深度不能用（例如列實體時出錯）：回讀後整張當作沒有遮擋物。 */
    public static void blind(Snapshot s) {
        if (s != null) s.blind = true;
    }

    private static int blindLogged;

    /** GPUPROF：記下前幾次整張深度不用的原因。 */
    public static void logBlind(String why) {
        if (dev.s1mp1e.client.perf.GpuProfiler.ON && blindLogged < 6) {
            blindLogged++;
            System.out.println("[GPUPROF] occlusion depth unused: " + why);
        }
    }

    public static boolean isBlind(Snapshot s) {
        return s != null && s.blind;
    }

    /**
     * 截深度的那一幀：一個實體的方塊（世界座標，已經放大過）在當時的畫面上佔哪些格子，回讀後挖掉。
     * 有角落在相機後面或貼著近平面（實體就在相機旁邊）就整張深度不用。
     */
    public static void addHole(Snapshot s, double x0, double y0, double z0, double x1, double y1, double z1) {
        if (s == null || s.blind) return;
        float ax = (float) (x0 - s.camX), ay = (float) (y0 - s.camY), az = (float) (z0 - s.camZ);
        float bx = (float) (x1 - s.camX), by = (float) (y1 - s.camY), bz = (float) (z1 - s.camZ);
        Matrix4f v = s.vp;
        // 八個角的裁切座標；方塊跨過近平面（w = W0）時，在近平面上把它切開（12 條邊和近平面的交點也算進去），
        // 只投影前面那一半——在相機正旁邊的實體投影到畫面外很遠的地方，自然不影響；貼著相機的實體會蓋住大半個畫面
        final float W0 = 0.05F;
        float[] c = CLIP;
        for (int i = 0; i < 8; i++) {
            float x = (i & 1) == 0 ? ax : bx, y = (i & 2) == 0 ? ay : by, z = (i & 4) == 0 ? az : bz;
            c[i * 3] = v.m00() * x + v.m10() * y + v.m20() * z + v.m30();
            c[i * 3 + 1] = v.m01() * x + v.m11() * y + v.m21() * z + v.m31();
            c[i * 3 + 2] = v.m03() * x + v.m13() * y + v.m23() * z + v.m33();
        }
        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY, minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        float nearest = Float.NEGATIVE_INFINITY;   // 方塊最近的一點（反轉深度，越大越近）
        int inFront = 0;
        for (int i = 0; i < 8; i++) {
            float w = c[i * 3 + 2];
            if (w < W0) continue;
            inFront++;
            float px = c[i * 3] / w, py = c[i * 3 + 1] / w;
            float x = (i & 1) == 0 ? ax : bx, y = (i & 2) == 0 ? ay : by, z = (i & 4) == 0 ? az : bz;
            float pz = (v.m02() * x + v.m12() * y + v.m22() * z + v.m32()) / w;
            if (pz > nearest) nearest = pz;
            if (px < minX) minX = px;
            if (px > maxX) maxX = px;
            if (py < minY) minY = py;
            if (py > maxY) maxY = py;
        }
        if (inFront == 0) return;   // 整個在相機後面：不在畫面上
        if (inFront < 8) {
            nearest = Float.POSITIVE_INFINITY;   // 貼著相機：一定看得到
            for (int i = 0; i < 8; i++) {
                for (int bit = 1; bit < 8; bit <<= 1) {
                    int j = i | bit;
                    if (j == i) continue;   // 每條邊只算一次（i 沒有這個位元、j 有）
                    float wi = c[i * 3 + 2], wj = c[j * 3 + 2];
                    if ((wi >= W0) == (wj >= W0)) continue;
                    float t = (W0 - wi) / (wj - wi);
                    float px = (c[i * 3] + t * (c[j * 3] - c[i * 3])) / W0, py = (c[i * 3 + 1] + t * (c[j * 3 + 1] - c[i * 3 + 1])) / W0;
                    if (px < minX) minX = px;
                    if (px > maxX) maxX = px;
                    if (py < minY) minY = py;
                    if (py > maxY) maxY = py;
                }
            }
        }
        if (maxX < -1.0F || minX > 1.0F || maxY < -1.0F || minY > 1.0F) return;   // 不在畫面上
        // 多挖一格（第 0 層一格 = 16 像素）
        int x0i = Math.max(0, (int) Math.floor((minX * 0.5F + 0.5F) * s.w) - 1), x1i = Math.min(s.w - 1, (int) Math.floor((maxX * 0.5F + 0.5F) * s.w) + 1);
        int y0i = Math.max(0, (int) Math.floor((minY * 0.5F + 0.5F) * s.h) - 1), y1i = Math.min(s.h - 1, (int) Math.floor((maxY * 0.5F + 0.5F) * s.h) + 1);
        if (x0i > x1i || y0i > y1i) return;
        if (s.holeCount * HOLE + HOLE > s.holes.length) {
            if (s.holeCount >= 4096) {   // 實體太多：整張不用
                s.blind = true;
                return;
            }
            s.holes = java.util.Arrays.copyOf(s.holes, s.holes.length * 2);
        }
        int o = s.holeCount++ * HOLE;
        s.holes[o] = x0i;
        s.holes[o + 1] = y0i;
        s.holes[o + 2] = x1i;
        s.holes[o + 3] = y1i;
        s.holes[o + 4] = Float.floatToRawIntBits(nearest);
    }

    /** 一個洞的資料：x0, y0, x1, y1（第 0 層格子）、實體最近的深度（float 的位元）。 */
    private static final int HOLE = 5;

    public static final int SLOT_COUNT = 3;
    private static final Snapshot[] SLOTS = {new Snapshot(0), new Snapshot(1), new Snapshot(2)};
    private static boolean orientationLogged;
    private static int nextSlot;
    private static volatile Snapshot latest;

    /** 這一幀要不要剔除（設定開著、資料夠新、相機沒有大跳動、附近沒有剛重建）。 */
    private static boolean active;
    private static double nowX, nowY, nowZ, motion;
    private static int frame;
    private static volatile long lastNearRebuildMs;
    private static volatile double camHintX, camHintY, camHintZ;
    private static int lastDimension = -1;
    // 統計（GPUPROF 用）
    public static long statTested, statCulled;

    // 這一幀每個區塊的結果（一個區塊在實心、剪裁、半透明三層各測一次，只算一次）
    private static final int CACHE = 32768;
    /**
     * 快取的世代（2026-12-04）：遮擋與否只看深度快照、相機的位置、釘住的區塊——轉頭不會讓擋住的東西露出來。這些都沒變時（站著
     * 轉頭、深度快照還沒換）沿用之前的結果，不必每幀重測幾千個盒子（飛行 JFR 裡遮擋測試佔渲染執行緒 18%）。A/B 的 J_occframe = 每幀重測
     */
    private static int cacheGen;
    private static Snapshot genSnap;
    private static double genX = Double.NaN, genY, genZ;
    private static boolean genActive;
    private static final long[] cacheKey = new long[CACHE];
    private static final int[] cacheFrame = new int[CACHE];
    private static final boolean[] cacheVal = new boolean[CACHE];

    // Sodium 把每個區域的繪製批次快取起來，只在可見清單變了才重組——剔除的結果會跟著被快取。
    // 被擋住與否只看相機的「位置」（轉視角不會讓擋住的東西露出來），所以：
    //  - 每個判斷都多留 MARGIN 格的餘量（方塊多放大 MARGIN），相機離判斷時的位置不超過 MARGIN 格，舊的判斷就還是對的；
    //  - 平常每幀只讓 1/SPREAD 的區域重組（輪流），用上新回來的深度、跟上相機的小移動——負擔攤在每一幀，不會每 4 幀
    //    全部重組一次（那樣 CPU 尖峰拉低 1% low）；
    //  - 相機離某一組區域上次重組的位置超過 MARGIN（瞬移、跑太快），才全部重組；剔除開關變了也全部重組。
    static final double MARGIN = 0.5;
    static final int SPREAD = 16;
    /** 相機離某一組區域上次重組的位置超過這麼遠（瞬移）才全部重組；平常靠 uncull 把露出來的補回。 */
    private static final double FULL_MOVE = 4.0;
    private static final double[] phaseX = new double[SPREAD], phaseY = new double[SPREAD], phaseZ = new double[SPREAD];
    private static final long[] phaseSeq = new long[SPREAD];
    private static boolean phasesValid, lastActive;
    private static long snapshotSeq;
    /** -2 = 不重組，-1 = 全部，0..SPREAD-1 = 這一組。 */
    private static int refreshPhase = -2;

    /** Sodium 組繪製批次之前（每幀一次）：這一幀要重組哪些區域的批次（-2 不重組、-1 全部、其他 = {@link #regionPhase} 等於它的）。 */
    public static int takeRefreshPhase() {
        int r = refreshPhase;
        refreshPhase = -2;
        if (active != lastActive) {
            lastActive = active;
            r = -1;
        }
        return r;
    }

    /** 區域（section 座標的原點）屬於哪一組輪流重組。 */
    public static int regionPhase(int rx, int ry, int rz) {
        long key = ((long) rx & 0x3FFFFFL) | (((long) rz & 0x3FFFFFL) << 22) | (((long) ry & 0xFFFFFL) << 44);
        return (int) ((mix(key ^ 0x2545F491L) >>> 11) & (SPREAD - 1));
    }

    private static void decideRefresh() {
        int phase = -2;
        if (active) {
            boolean full = !phasesValid;
            for (int i = 0; i < SPREAD && !full; i++) {
                double dx = nowX - phaseX[i], dy = nowY - phaseY[i], dz = nowZ - phaseZ[i];
                if (dx * dx + dy * dy + dz * dz > FULL_MOVE * FULL_MOVE) full = true;
            }
            if (full) {
                phase = -1;
                for (int i = 0; i < SPREAD; i++) {
                    phaseX[i] = nowX;
                    phaseY[i] = nowY;
                    phaseZ[i] = nowZ;
                    phaseSeq[i] = snapshotSeq;
                }
                phasesValid = true;
            } else {
                int p = frame & (SPREAD - 1);
                double dx = nowX - phaseX[p], dy = nowY - phaseY[p], dz = nowZ - phaseZ[p];
                // 這一組上次重組之後有新的深度、或相機動過，才重組
                if (phaseSeq[p] != snapshotSeq || dx * dx + dy * dy + dz * dz > 1.0E-4) {
                    phase = p;
                    phaseX[p] = nowX;
                    phaseY[p] = nowY;
                    phaseZ[p] = nowZ;
                    phaseSeq[p] = snapshotSeq;
                }
            }
        } else {
            phasesValid = false;
        }
        refreshPhase = phase;
    }

    /** 每幀開頭（世界的相機已知）：決定這一幀能不能剔除。enabled = 設定開著而且渲染器在畫地形。 */
    public static void beginFrame(boolean enabled, double camX, double camY, double camZ, int dimension) {
        try {
            beginFrameInner(enabled, camX, camY, camZ, dimension);
        } finally {
            Snapshot snap = latest;
            if (snap != genSnap || camX != genX || camY != genY || camZ != genZ || active != genActive || !PINNED.isEmpty()
                    || Real.abOn("occframe")) {
                cacheGen++;
                genSnap = snap;
                genX = camX;
                genY = camY;
                genZ = camZ;
                genActive = active;
            }
            decideRefresh();
        }
    }

    private static void beginFrameInner(boolean enabled, double camX, double camY, double camZ, int dimension) {
        frame++;
        frameMs = System.currentTimeMillis();
        nowX = camX;
        nowY = camY;
        nowZ = camZ;
        camHintX = camX;
        camHintY = camY;
        camHintZ = camZ;
        if (dimension != lastDimension) {
            lastDimension = dimension;
            latest = null;
            epoch++;
            PINNED.clear();
        }
        Snapshot s = latest;
        active = false;
        if (!enabled || s == null || s.dimension != dimension) return;
        double dx = camX - s.camX, dy = camY - s.camY, dz = camZ - s.camZ;
        motion = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (motion > MAX_MOTION) return;
        if (System.currentTimeMillis() - lastNearRebuildMs < REBUILD_HOLD_MS) return;
        active = true;
    }

    public static boolean active() {
        return active;
    }

    /** 這一幀的相機位置（遠景簡化排程重建時用）。 */
    public static double cameraX() {
        return nowX;
    }

    public static double cameraY() {
        return nowY;
    }

    public static double cameraZ() {
        return nowZ;
    }

    /** 每幀一開始（還不知道這一幀是不是我們畫）：先關掉（onProjection 再決定；這一幀沒開的話，批次會在組之前重組回來）。 */
    public static void deactivate() {
        active = false;
    }

    /** 建網格的執行緒：一個區塊重建完了（section 座標）。在相機附近就暫停剔除一下。 */
    public static void noteRebuild(int sx, int sy, int sz) {
        double cx = sx * 16.0 + 8.0 - camHintX, cy = sy * 16.0 + 8.0 - camHintY, cz = sz * 16.0 + 8.0 - camHintZ;
        if (cx * cx + cy * cy + cz * cz < 56.0 * 56.0) lastNearRebuildMs = System.currentTimeMillis();
    }

    // ---------------------------------------------------------------- 回讀

    /** 要截一張深度時：拿一個空著的槽（三個都還在等 GPU 就這一幀不截），記下這一幀的矩陣和相機。 */
    /**
     * 下一次回讀一格是幾個像素（Real 每次回讀前設；預設 16，A/B 的 J_hiz8 = 8）。8 的時候淺埋幾格的區塊也剔得掉，
     * 但同一場 A/B 量不到好處（實心 −0.003 ms，深度 pass +0.005 ms）。
     */
    public static int captureTile = TILE;

    public static Snapshot beginCapture(Matrix4f proj, Matrix4f view, double camX, double camY, double camZ, int w, int h, int dimension) {
        for (int k = 0; k < SLOTS.length; k++) {
            Snapshot s = SLOTS[(nextSlot + k) % SLOTS.length];
            if (s.busy || s == latest) continue;
            nextSlot = (nextSlot + k + 1) % SLOTS.length;
            s.busy = true;
            s.vp.set(proj).mul(view);
            s.camX = camX;
            s.camY = camY;
            s.camZ = camZ;
            s.w = w;
            s.h = h;
            s.tile = captureTile;
            s.dimension = dimension;
            s.holeCount = 0;
            s.blind = false;
            return s;
        }
        return null;
    }

    /** GPU 做完那一幀（RenderPearl 在之後的 submit 裡呼叫）：讀出深度，建金字塔，換成最新的資料。 */
    public static void finishCapture(Snapshot s, ByteBuffer data) {
        try {
            int w = s.w, h = s.h;
            if (data == null || data.remaining() < w * h * 4) return;
            // 金字塔：第 0 層 w x h，每往上一層取 2x2 的最小值（最遠）
            int levels = 1;
            while ((w >> levels) >= 1 && (h >> levels) >= 1 && levels < 8) levels++;
            if (s.mips.length != levels || s.mw.length == 0 || s.mw[0] != w || s.mh[0] != h) {
                s.mips = new float[levels][];
                s.mw = new int[levels];
                s.mh = new int[levels];
                for (int l = 0; l < levels; l++) {
                    s.mw[l] = Math.max(1, (w + (1 << l) - 1) >> l);
                    s.mh[l] = Math.max(1, (h + (1 << l) - 1) >> l);
                    s.mips[l] = new float[s.mw[l] * s.mh[l]];
                }
            }
            FloatBuffer f = data.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
            f.get(s.mips[0], 0, w * h);
            // 自我檢查用的是那一幀真正的深度（實體也算，那一幀它真的擋著）：挖洞之前留一份
            if (CHECK) {
                if (s.raw.length != levels || s.raw[0].length != s.mips[0].length) {
                    s.raw = new float[levels][];
                    for (int l = 0; l < levels; l++) s.raw[l] = new float[s.mips[l].length];
                }
                System.arraycopy(s.mips[0], 0, s.raw[0], 0, w * h);
                buildPyramid(s.raw, s.mw, s.mh);
            }
            // 實體佔的格子挖掉（0 = 反轉深度的最遠 = 那裡沒有遮擋物）。被地形整個擋住的實體（山裡洞穴的蝙蝠）
            // 不在畫面上、不影響深度，不挖——先全部判斷完再挖，判斷用的是還沒挖過的深度
            float[] l0 = s.mips[0];
            if (s.blind) {
                java.util.Arrays.fill(l0, 0, w * h, 0.0F);
            } else {
                int n = s.holeCount;
                for (int i = 0; i < n; i++) {
                    int o = i * HOLE, x0 = s.holes[o], y0 = s.holes[o + 1], x1 = s.holes[o + 2], y1 = s.holes[o + 3];
                    float nearest = Float.intBitsToFloat(s.holes[o + 4]);
                    float farthest = Float.POSITIVE_INFINITY;
                    for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) farthest = Math.min(farthest, l0[y * w + x]);
                    if (nearest * 1.002F + 1.0E-7F < farthest) s.holes[o + 2] = -1;   // 被擋住：不挖
                }
                for (int i = 0; i < n; i++) {
                    int o = i * HOLE, x0 = s.holes[o], y0 = s.holes[o + 1], x1 = s.holes[o + 2], y1 = s.holes[o + 3];
                    if (x1 < 0) continue;
                    for (int y = y0; y <= y1; y++) java.util.Arrays.fill(l0, y * w + x0, y * w + x1 + 1, 0.0F);
                }
            }
            if (!orientationLogged && dev.s1mp1e.client.perf.GpuProfiler.ON) {
                // 檢查上下方向：看著地平線時，第 0 列（畫面最底）應該是地面（深度 > 0），最後一列是天空（0）
                orientationLogged = true;
                double lo = 0.0, hi = 0.0;
                int band = Math.max(1, h / 10);
                for (int y = 0; y < band; y++) for (int x = 0; x < w; x++) {
                    lo += s.mips[0][y * w + x];
                    hi += s.mips[0][(h - 1 - y) * w + x];
                }
                System.out.println(String.format("[GPUPROF] occlusion hi-z %dx%d: mean depth bottom rows %.6f, top rows %.6f", w, h, lo / (band * w), hi / (band * w)));
            }
            buildPyramid(s.mips, s.mw, s.mh);
            latest = s;
            snapshotSeq++;
        } finally {
            s.busy = false;
        }
    }

    /** 金字塔：第 0 層已經填好，每往上一層取 2x2 的最小值（最遠）。 */
    private static void buildPyramid(float[][] mips, int[] mw, int[] mh) {
        for (int l = 1; l < mips.length; l++) {
            float[] src = mips[l - 1], dst = mips[l];
            int sw = mw[l - 1], sh = mh[l - 1], dw = mw[l], dh = mh[l];
            for (int y = 0; y < dh; y++) {
                int y0 = y * 2, y1 = Math.min(y0 + 1, sh - 1);
                for (int x = 0; x < dw; x++) {
                    int x0 = x * 2, x1 = Math.min(x0 + 1, sw - 1);
                    dst[y * dw + x] = Math.min(Math.min(src[y0 * sw + x0], src[y0 * sw + x1]),
                            Math.min(src[y1 * sw + x0], src[y1 * sw + x1]));
                }
            }
        }
    }

    /** 回讀失敗、資源重建時：放掉還在等的槽。 */
    public static void cancelCapture(Snapshot s) {
        if (s != null) s.busy = false;
    }

    /** 換解析度、關掉光影時丟掉舊資料。 */
    public static void reset() {
        latest = null;
        epoch++;
        PINNED.clear();
    }

    // ---------------------------------------------------------------- 被剔除的區塊：解除剔除、第二階段
    // 每個區域記下現在被剔除的區塊。相機移動時用現在的判斷重測（uncull），新的深度到了時拿那一幀自己來看（第二階段，
    // recheck）：那一幀其實看得到的就是破了一個洞（那張深度裡沒有它，只因為它被剔除了），馬上補畫。
    // CHECK（GPUPROF 開著）時另外統計、印出這種情況。

    public static final boolean CHECK = dev.s1mp1e.client.perf.GpuProfiler.ON;
    // 每個區域的紀錄 [世代號 << 32 | 幀號, 整個區域被剔除(1/0), 256 個區塊的位元 x4] 掛在 Sodium 的區域物件上
    // （real.sodium.CulledRegion）。換維度、換解析度時世代號加一：舊的紀錄全部當作沒有（以前是清空一張 map）
    private static int epoch = 1;
    private static long checkSeq = -1, uncullSeq = -1;

    /**
     * 新的深度到了而且相機動過：現在被剔除的區塊要用它重新測一次，現在看得到的（走過牆角、從山後探出來）那個區域
     * 馬上重組，不必等輪到它（{@link #takeRefreshPhase} 那邊最多 SPREAD 幀）。只轉視角時被擋住的東西不會露出來，不必測。
     */
    public static boolean uncullDue() {
        if (!active || latest == null) return false;
        double dx = nowX - uncullX, dy = nowY - uncullY, dz = nowZ - uncullZ;
        double d2 = dx * dx + dy * dy + dz * dz;
        // 新的深度到了而且相機動過；或深度沒來但相機已經走了 MARGIN/2（判斷的餘量快用完了，用舊的深度、放大過的方塊再測）
        boolean fresh = snapshotSeq != uncullSeq;
        if (!(fresh && d2 >= 1.0E-4) && !(d2 > MARGIN * MARGIN * 0.25) && !Double.isNaN(d2)) return false;
        uncullSeq = snapshotSeq;
        uncullX = nowX;
        uncullY = nowY;
        uncullZ = nowZ;
        return true;
    }

    /** 一個方塊（世界座標）用現在的判斷還是被擋住嗎（快速解除剔除用，先測區域裡被剔除區塊的外框）。 */
    public static boolean boxOccluded(double x0, double y0, double z0, double x1, double y1, double z1) {
        statTested++;
        return active && testBox(x0, y0, z0, x1, y1, z1);
    }

    private static double uncullX = Double.NaN, uncullY, uncullZ;
    public static long statChecked, statSuspicious, statUnculled, statPinned;
    private static int suspiciousLogged;

    private static long stamp() {
        return ((long) epoch << 32) | (frame & 0xFFFFFFFFL);
    }

    /** Sodium 這一幀重組這個區域的批次：拿它的剔除紀錄 e（區域物件身上的陣列；這一幀第一次拿時清空）。 */
    public static long[] culledEntry(long[] e) {
        long now = stamp();
        if (e[0] != now) {
            e[0] = now;
            e[1] = 0L;
            e[2] = e[3] = e[4] = e[5] = 0L;
        }
        return e;
    }

    /** 這個區域上次重組時的剔除紀錄；換維度、換解析度之前的（世代號不同）當作沒有。 */
    public static long[] culledLookup(long[] e) {
        return (int) (e[0] >>> 32) == epoch ? e : null;
    }

    // ---- 第二階段：新的深度到了，被剔除的區塊拿它自己那一幀來看（嚴格、不放大）——看得到的（會隨風擺動的海帶、草叢、
    //      樹葉剛好整片蓋住它，下一刻縫露出來；或相機移動後從邊緣露出來）馬上補畫，並且「釘住」一段時間不再剔除，
    //      免得它在擋住／露出之間反覆被剔掉又補回（畫面閃）。GPU 上的兩階段遮擋剔除是同一幀裡做第二階段；我們晚兩幀。

    /** 釘住多久（毫秒）；相機離釘住時的位置超過 PIN_MOVE 格也一起放掉。 */
    private static final long PIN_MS = 8000L;
    private static final double PIN_MOVE = 24.0;
    /** 區塊 key → 釘到幾點（毫秒）；沒釘的是 0。不裝箱的 map（原本 HashMap&lt;Long, Long&gt; 每次查都要裝箱）。 */
    private static final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap PINNED = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
    private static double pinX = Double.NaN, pinY, pinZ;
    /** 這一幀開始時的時間（毫秒）：每次測試都叫 System.currentTimeMillis() 太貴。 */
    private static long frameMs;

    private static long sectionKey(int sx, int sy, int sz) {
        return ((long) sx & 0x3FFFFFL) | (((long) sz & 0x3FFFFFL) << 22) | (((long) sy & 0xFFFFFL) << 44);
    }

    private static boolean pinned(long key) {
        if (PINNED.isEmpty()) return false;
        return PINNED.get(key) > frameMs;
    }

    /** 這個區塊在第二階段被發現看得到：之後一段時間不剔除。 */
    public static void pin(int sx, int sy, int sz) {
        if (PINNED.isEmpty()) {
            pinX = nowX;
            pinY = nowY;
            pinZ = nowZ;
        }
        PINNED.put(sectionKey(sx, sy, sz), System.currentTimeMillis() + PIN_MS);
        statPinned++;
    }

    private static void prunePins() {
        if (PINNED.isEmpty()) return;
        double dx = nowX - pinX, dy = nowY - pinY, dz = nowZ - pinZ;
        if (dx * dx + dy * dy + dz * dz > PIN_MOVE * PIN_MOVE) {
            PINNED.clear();
            return;
        }
        if ((frame & 63) == 0) {
            long now = System.currentTimeMillis();
            PINNED.long2LongEntrySet().removeIf(e -> e.getLongValue() <= now);
        }
    }

    /** 有新的深度還沒拿來做第二階段（整張不用的那種不算）。 */
    public static boolean recheckDue() {
        if (!active || latest == null || snapshotSeq == checkSeq) return false;
        checkSeq = snapshotSeq;
        prunePins();
        return !latest.blind;
    }

    /**
     * 第二階段：一個被剔除的方塊在最新那張深度自己那一幀裡還被擋住嗎（那一幀的相機、不放大、畫面上縮 1 像素——抖動的
     * 半像素差不算）。GPUPROF 時另外用沒挖洞的深度數「確實露出來」的次數。
     */
    public static boolean stillOccludedInSnapshot(double x0, double y0, double z0, double x1, double y1, double z1) {
        Snapshot s = latest;
        if (s == null) return true;
        boolean occ = testBox(s, s.mips, x0, y0, z0, x1, y1, z1, s.camX, s.camY, s.camZ, 0.0, -1.0F);
        if (CHECK) {
            statChecked++;
            if (s.raw.length == s.mips.length && !testBox(s, s.raw, x0, y0, z0, x1, y1, z1, s.camX, s.camY, s.camZ, 0.0, -1.0F)) {
                statSuspicious++;
                if (suspiciousLogged < 8) {
                    suspiciousLogged++;
                    double dx = (x0 + x1) * 0.5 - s.camX, dy = (y0 + y1) * 0.5 - s.camY, dz = (z0 + z1) * 0.5 - s.camZ;
                    System.out.println(String.format("[GPUPROF] occlusion phase 2: culled box %.0f %.0f %.0f..%.0f %.0f %.0f visible in its own frame (distance %.0f, camera moved %.2f since)",
                            x0, y0, z0, x1, y1, z1, Math.sqrt(dx * dx + dy * dy + dz * dz),
                            Math.sqrt((nowX - s.camX) * (nowX - s.camX) + (nowY - s.camY) * (nowY - s.camY) + (nowZ - s.camZ) * (nowZ - s.camZ))));
                }
            }
        }
        return occ;
    }

    // ---------------------------------------------------------------- 測試

    /** 這個區塊（section 座標）完全被擋住了嗎。 */
    public static boolean isOccluded(int sx, int sy, int sz) {
        if (!active) return false;
        long key = ((long) sx & 0x3FFFFFL) | (((long) sz & 0x3FFFFFL) << 22) | (((long) sy & 0xFFFFFL) << 44);
        int slot = (int) (mix(key) & (CACHE - 1));
        for (int probe = 0; probe < 8; probe++) {
            int i = (slot + probe) & (CACHE - 1);
            if (cacheFrame[i] != cacheGen) {
                boolean v = test(sx, sy, sz);
                cacheFrame[i] = cacheGen;
                cacheKey[i] = key;
                cacheVal[i] = v;
                return v;
            }
            if (cacheKey[i] == key) return cacheVal[i];
        }
        return test(sx, sy, sz);
    }

    private static long mix(long k) {
        k ^= k >>> 33;
        k *= 0xff51afd7ed558ccdL;
        k ^= k >>> 33;
        return k;
    }

    // 區域（Sodium 的 8x4x8 個區塊）先整個測一次：整個被擋住就整批跳過，不必一個一個區塊測
    private static final int RCACHE = 1024;
    private static final long[] rcacheKey = new long[RCACHE];
    private static final int[] rcacheFrame = new int[RCACHE];
    private static final boolean[] rcacheVal = new boolean[RCACHE];

    /** 整個區域（section 座標的原點，8x4x8 個區塊）完全被擋住了嗎。 */
    public static boolean isRegionOccluded(int rx, int ry, int rz) {
        if (!active) return false;
        long key = ((long) rx & 0x3FFFFFL) | (((long) rz & 0x3FFFFFL) << 22) | (((long) ry & 0xFFFFFL) << 44);
        int slot = (int) (mix(key ^ 0x5bd1e995L) & (RCACHE - 1));
        for (int probe = 0; probe < 8; probe++) {
            int i = (slot + probe) & (RCACHE - 1);
            if (rcacheFrame[i] != cacheGen) {
                boolean v = testBox(rx * 16.0, ry * 16.0, rz * 16.0, rx * 16.0 + 128.0, ry * 16.0 + 64.0, rz * 16.0 + 128.0);
                rcacheFrame[i] = cacheGen;
                rcacheKey[i] = key;
                rcacheVal[i] = v;
                return v;
            }
            if (rcacheKey[i] == key) return rcacheVal[i];
        }
        return testBox(rx * 16.0, ry * 16.0, rz * 16.0, rx * 16.0 + 128.0, ry * 16.0 + 64.0, rz * 16.0 + 128.0);
    }

    private static boolean test(int sx, int sy, int sz) {
        statTested++;
        if (pinned(sectionKey(sx, sy, sz))) return false;
        boolean occluded = testBox(sx * 16.0, sy * 16.0, sz * 16.0, sx * 16.0 + 16.0, sy * 16.0 + 16.0, sz * 16.0 + 16.0);
        if (occluded) statCulled++;
        return occluded;
    }

    /** 一個世界座標的方塊（x0..x1 …）完全被擋住了嗎（用最新的深度，從現在的相機看）。 */
    private static boolean testBox(double x0, double y0, double z0, double x1, double y1, double z1) {
        Snapshot s = latest;
        if (s == null) return false;
        // 方塊放大相機這段時間的位移（視差）加上重組之前相機還可能再移動的 MARGIN；畫面上再多放 2 像素（TAA 抖動）
        return testBox(s, s.mips, x0, y0, z0, x1, y1, z1, nowX, nowY, nowZ, motion + MARGIN, JITTER_PAD_PX);
    }

    /**
     * 深度是帶著 TAA 抖動（±0.5 像素）畫的，我們投影用的是不抖動的矩陣：方塊剛好在地形輪廓邊上時，判斷會跟著截圖那一幀的抖動
     * 翻來翻去（每 16 幀重組一次時又剛好落在同一個抖動上，就一直剔錯，輪廓邊緣閃一兩個像素）。判斷時方塊在畫面上多放 2 像素。
     */
    private static final float JITTER_PAD_PX = 2.0F;

    /**
     * 方塊放大 m 格之後，在 s 那一幀的深度（mips = 它挖過洞的金字塔，或自我檢查用的原始金字塔）裡完全被擋住了嗎；
     * 離 (nearX, nearY, nearZ) {@value #NEAR_KEEP} 格內的一律不算。
     */
    private static boolean testBox(Snapshot s, float[][] mips, double x0, double y0, double z0, double x1, double y1, double z1,
                                   double nearX, double nearY, double nearZ, double m, float padPx) {
        // 近處一律畫
        double ex = Math.max(Math.max(x0 - nearX, nearX - x1), 0.0);
        double ey = Math.max(Math.max(y0 - nearY, nearY - y1), 0.0);
        double ez = Math.max(Math.max(z0 - nearZ, nearZ - z1), 0.0);
        if (ex * ex + ey * ey + ez * ez < NEAR_KEEP * NEAR_KEEP) return false;
        // 換到當時相機的座標
        float ax = (float) (x0 - m - s.camX), ay = (float) (y0 - m - s.camY), az = (float) (z0 - m - s.camZ);
        float sx = (float) (x1 - x0 + 2.0 * m), sy = (float) (y1 - y0 + 2.0 * m), sz = (float) (z1 - z0 + 2.0 * m);
        Matrix4f v = s.vp;
        // 8 個角 = 最小角 + 三條邊的任意組合：最小角做一次完整的矩陣乘法，三條邊各只要一欄乘一個數，每個角只剩加法
        // （原本每個角各做一次 4x4 乘法；這裡每幀被呼叫幾千次，占了渲染執行緒的一成）
        float bX = v.m00() * ax + v.m10() * ay + v.m20() * az + v.m30();
        float bY = v.m01() * ax + v.m11() * ay + v.m21() * az + v.m31();
        float bZ = v.m02() * ax + v.m12() * ay + v.m22() * az + v.m32();
        float bW = v.m03() * ax + v.m13() * ay + v.m23() * az + v.m33();
        float xX = v.m00() * sx, xY = v.m01() * sx, xZ = v.m02() * sx, xW = v.m03() * sx;
        float yX = v.m10() * sy, yY = v.m11() * sy, yZ = v.m12() * sy, yW = v.m13() * sy;
        float zX = v.m20() * sz, zY = v.m21() * sz, zZ = v.m22() * sz, zW = v.m23() * sz;
        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY, minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        float nearest = Float.NEGATIVE_INFINITY;
        for (int c = 0; c < 8; c++) {
            float X = bX, Y = bY, Z = bZ, W = bW;
            if ((c & 1) != 0) { X += xX; Y += xY; Z += xZ; W += xW; }
            if ((c & 2) != 0) { X += yX; Y += yY; Z += yZ; W += yW; }
            if ((c & 4) != 0) { X += zX; Y += zY; Z += zZ; W += zW; }
            if (W < 0.05F) return false;   // 有角落在相機後面或貼著近平面：不測
            float inv = 1.0F / W;
            float px = X * inv, py = Y * inv, pz = Z * inv;
            if (px < minX) minX = px;
            if (px > maxX) maxX = px;
            if (py < minY) minY = py;
            if (py > maxY) maxY = py;
            if (pz > nearest) nearest = pz;   // 反轉深度：越大越近
        }
        // 超出當時的畫面：那裡沒有深度資料
        if (minX < -1.0F || maxX > 1.0F || minY < -1.0F || maxY > 1.0F) return false;
        // 換成第 0 層的格子座標（第 0 列 = 畫面最底下，和 RenderPearl 的紋理一樣）
        float u0 = (minX * 0.5F + 0.5F) * s.w, u1 = (maxX * 0.5F + 0.5F) * s.w;
        float v0 = (minY * 0.5F + 0.5F) * s.h, v1 = (maxY * 0.5F + 0.5F) * s.h;
        // 畫面上放大（或縮小，自我檢查用）padPx 個內部解析度的像素；一格 = TILE 像素
        float pad = padPx / s.tile;
        u0 -= pad;
        u1 += pad;
        v0 -= pad;
        v1 += pad;
        if (u1 < u0) u0 = u1 = (u0 + u1) * 0.5F;
        if (v1 < v0) v0 = v1 = (v0 + v1) * 0.5F;
        int level = 0;
        while (level + 1 < mips.length && ((u1 - u0) / (1 << level) > 4.0F || (v1 - v0) / (1 << level) > 4.0F)) level++;
        int lw = s.mw[level], lh = s.mh[level];
        float scale = 1.0F / (1 << level);
        int ix0 = Math.max(0, (int) Math.floor(u0 * scale)), ix1 = Math.min(lw - 1, (int) Math.floor(u1 * scale));
        int iy0 = Math.max(0, (int) Math.floor(v0 * scale)), iy1 = Math.min(lh - 1, (int) Math.floor(v1 * scale));
        float[] mip = mips[level];
        // 方塊最近的一點比遮擋物最遠的一點還遠（留一點餘量）→ 整個被擋住。等於「每一格的遮擋物都比方塊近」：只要找到
        // 一格不是（那裡的遮擋物更遠，或是天空），方塊就可能從那裡露出來，馬上回答——看得到的區塊通常第一兩格就結束
        float thr = nearest * 1.002F + 1.0E-7F;
        for (int y = iy0; y <= iy1; y++) {
            int row = y * lw;
            for (int x = ix0; x <= ix1; x++) {
                if (mip[row + x] <= thr) return false;
            }
        }
        return true;
    }
}
