package dev.s1mp1e.client.real;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * S1mp1e Real：遠景簡化（設定「遠景簡化距離」，0 = 關）。地形卡在三角形量，遠處的區塊建網格時少一點三角形：
 * <ul>
 *   <li>樹葉改用原版「快速樹葉」的畫法：實心、不畫葉子和葉子之間的內部面（遠處本來就看不太穿樹冠）；</li>
 *   <li>不畫矮草、高草、蕨類、枯灌木、海草這類小草叢（花、作物、樹苗照畫，遠方的花海和農田不會消失）。</li>
 * </ul>
 * 只在寫實光影畫地形時有作用。區塊建網格時依「當時的相機」決定遠近（前後差 {@value #HYST} 格的遲滯，不會在邊界上反覆重建）；
 * 相機移動讓區塊跨過距離時，排程重建（{@code real.sodium.LodScheduler}）；改設定、開關光影時全部重建。
 */
public final class Lod {
    private Lod() {
    }

    static final int HYST = 16;

    /**
     * 中景（{@value #MID} 格起到遠景簡化距離）：樹葉照常是透光的剪裁樹葉，只是「深在樹冠裡」的葉子之間的面不畫——
     * 一片葉子朝某個方向的鄰居也是葉子、再過去一格也是葉子（或實心方塊）時，那一面從外面隔著兩層葉子才看得到。
     * 森林裡樹葉的三角形少一大截（Meshelium／MoreCulling 的「深度」剔除）；最近的 4 個區塊不動，站在樹下不會變稀。
     */
    public static final int MID = 64;
    static final int MID_HYST = 8;

    /**
     * 第 3 級「很遠」（{@link dev.s1mp1e.client.real.sodium.Lod3}：建網格前方塊降成 2x2x2 一格）從這個距離（格）起；0 = 關。
     * S1MP1E_REAL_LOD3=<格數> 打開（實驗中，預設關）；A/B 的 J_lod3 打開（距離同上，沒設是 256）。
     */
    private static final int VERY_FAR_ENV = parseVeryFar();
    static final int VF_HYST = 16;

    private static int parseVeryFar() {
        try {
            String v = System.getenv("S1MP1E_REAL_LOD3");
            return v == null || v.isBlank() ? -1 : Math.max(0, Integer.parseInt(v.trim()));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 第 3 級的距離（格；0 = 關）。不比遠景簡化距離近。 */
    private static final boolean LOD3_ON = "1".equals(System.getenv("S1MP1E_REAL_LOD3_ON"));

    public static int veryFar() {
        // 開關：S1MP1E_REAL_LOD3_ON=1 或 A/B 的 J_lod3；距離：S1MP1E_REAL_LOD3（沒設是 256）。
        // wantLevel 對每個遠景區塊都會叫這裡（LodScheduler 一輪好幾萬次）：環境變數只讀一次（Windows 的 getenv 是一次
        // 不分大小寫的樹查找，好幾萬次就是好幾 ms）
        boolean on = LOD3_ON || dev.s1mp1e.client.real.Real.abOn("lod3");
        int v = on ? (VERY_FAR_ENV > 0 ? VERY_FAR_ENV : 256) : 0;
        return v > 0 ? Math.max(v, distance + 2 * HYST) : 0;
    }

    /** 現在生效的距離（格）；0 = 關（中景也關）。建網格的執行緒會讀。 */
    public static volatile int distance;
    /** 中景的深層樹葉剔除開著（效能 A/B 的 nomid 關掉它）。 */
    public static volatile boolean midOn = true;
    /** 遠景的海帶：0 全畫（A/B 的 J_kelpall = 以前）、1 只畫離水面 {@value #KELP_DEPTH} 格以內的（預設）、2 全不畫（J_farkelp）。 */
    public static volatile int kelpMode = 1;
    public static final int KELP_DEPTH = 4;
    /** 中景從 min({@value #MID}, 遠景距離 / 2) 起（A/B 的 J_midhalf 試：遠景距離 60 時中景本來從沒開過）。 */
    public static volatile boolean midHalf;

    /** 以中景（1）或遠景（2）建好的區塊（section 座標打包 → 等級）。建網格的執行緒寫，主執行緒排程重建時讀。 */
    public static final ConcurrentHashMap<Long, Byte> BUILT = new ConcurrentHashMap<>();

    private static final ThreadLocal<int[]> TASK_LEVEL = ThreadLocal.withInitial(() -> new int[1]);

    public static long key(int sx, int sy, int sz) {
        return ((long) sx & 0x3FFFFFL) | (((long) sz & 0x3FFFFFL) << 22) | (((long) sy & 0xFFFFFL) << 44);
    }

    public static int keyX(long k) {
        return (int) (k << 42 >> 42);
    }

    public static int keyZ(long k) {
        return (int) (k << 20 >> 42);
    }

    public static int keyY(long k) {
        return (int) (k >> 44);
    }

    /**
     * 區塊該用哪一級：0 近景（原樣）、1 中景（深層樹葉面不畫）、2 遠景（實心樹葉、不畫小草叢）。依區塊中心到相機的距離，
     * 帶遲滯：已經是那一級的要再近一點才降回來，反之亦然（built = 現在建好的等級）。
     */
    public static int wantLevel(int sx, int sy, int sz, double camX, double camY, double camZ, int built) {
        int d = distance;
        if (d <= 0) return 0;
        double dx = sx * 16.0 + 8.0 - camX, dy = sy * 16.0 + 8.0 - camY, dz = sz * 16.0 + 8.0 - camZ;
        double dist2 = dx * dx + dy * dy + dz * dz;
        double far = built >= 2 ? d - HYST : d + HYST;
        if (dist2 >= far * far) {
            int vf = veryFar();
            if (vf > 0) {
                double v = built >= 3 ? vf - VF_HYST : vf + VF_HYST;
                if (dist2 >= v * v) return 3;
            }
            return 2;
        }
        int midStart = midHalf ? Math.min(MID, d / 2) : MID;
        if (d <= midStart || !midOn) return 0;
        double mid = built >= 1 ? midStart - MID_HYST : midStart + MID_HYST;
        return dist2 >= mid * mid ? 1 : 0;
    }

    public static int builtLevel(long k) {
        Byte b = BUILT.get(k);
        return b == null ? 0 : b;
    }

    /** 建網格的工作開始：決定這個區塊用哪一級，記下來。 */
    public static void beginTask(int sx, int sy, int sz, double camX, double camY, double camZ) {
        long k = key(sx, sy, sz);
        int level = wantLevel(sx, sy, sz, camX, camY, camZ, builtLevel(k));
        if (level > 0) BUILT.put(k, (byte) level);
        else BUILT.remove(k);
        TASK_LEVEL.get()[0] = level;
    }

    public static void endTask() {
        TASK_LEVEL.get()[0] = 0;
    }

    /** 這條執行緒正在建的區塊是遠景。 */
    public static boolean taskFar() {
        return TASK_LEVEL.get()[0] >= 2;
    }

    /** 這條執行緒正在建的區塊是第 3 級（方塊降成 2x2x2，Lod3）。 */
    public static boolean taskVeryFar() {
        return TASK_LEVEL.get()[0] >= 3;
    }

    /** 這條執行緒正在建的區塊是中景（只剔除深層樹葉面）。 */
    public static boolean taskMid() {
        return TASK_LEVEL.get()[0] == 1;
    }

    // ---------------------------------------------------------------- 方塊

    private static final Set<String> GRASSY = Set.of("short_grass", "tall_grass", "fern", "large_fern", "short_dry_grass",
            "tall_dry_grass", "bush", "dead_bush", "seagrass", "tall_seagrass");
    private static final ConcurrentHashMap<BlockState, Boolean> GRASSY_CACHE = new ConcurrentHashMap<>();

    /** 遠景不畫的小草叢。 */
    public static boolean isGrassy(BlockState state) {
        return GRASSY_CACHE.computeIfAbsent(state, s -> GRASSY.contains(BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath()));
    }

    public static boolean isKelp(BlockState state) {
        net.minecraft.world.level.block.Block b = state.getBlock();
        return b == net.minecraft.world.level.block.Blocks.KELP || b == net.minecraft.world.level.block.Blocks.KELP_PLANT;
    }

    public static boolean isLeaves(BlockState state) {
        return state.getBlock() instanceof LeavesBlock;
    }
}
