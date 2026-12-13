package dev.s1mp1e.client.real;

import java.util.concurrent.atomic.AtomicLongArray;

/**
 * 地形合併（real.sodium.TerrainMerge）的統計：每種被拒絕的原因各幾個、記下來幾個、寫出去幾個。這個類別不碰 Sodium 的型別，
 * Real 在 GPUPROF 開著時印出來（量合併率用）。
 */
public final class MergeStats {
    private MergeStats() {
    }

    public static final String[] NAMES = {"calls", "pass", "facing", "class", "plane", "attr", "coord", "spriteSize", "spriteAlign",
            "corners", "rotation", "recorded", "outQuads", "fanQuads", "singles", "colorTol",
            "farCalls", "farAttr", "farAttrSkyOnly", "farRecorded", "farOut", "shareCorners", "shareUnique"};
    public static final AtomicLongArray C = new AtomicLongArray(NAMES.length);
    public static final int CALLS = 0, PASS = 1, FACING = 2, CLASS = 3, PLANE = 4, ATTR = 5, COORD = 6, SPRITE_SIZE = 7,
            SPRITE_ALIGN = 8, CORNERS = 9, ROTATION = 10, RECORDED = 11, OUT = 12, FAN = 13, SINGLE = 14, COLOR_TOL = 15,
            // 遠景區塊（TerrainMerge 的 relaxed）分開數：呼叫、光照不同被拒（其中只有天空光不同的）、記下、寫出
            FAR_CALLS = 16, FAR_ATTR = 17, FAR_ATTR_SKY = 18, FAR_RECORDED = 19, FAR_OUT = 20,
            // 共用頂點的估計：整格的面（平面、座標是整數）四個角加起來幾個、每個區塊裡去掉重複（位置、顏色、AO、光照、貼圖、方向都一樣）後幾個
            SHARE_CORNERS = 21, SHARE_UNIQUE = 22;
    public static final boolean ON = "1".equals(System.getenv("S1MP1E_GPUPROF"));

    public static void inc(int i) {
        if (ON) C.incrementAndGet(i);
    }

    public static void add(int i, long n) {
        if (ON) C.addAndGet(i, n);
    }

    public static String line() {
        StringBuilder sb = new StringBuilder("[S1mp1e] terrain merge:");
        for (int i = 0; i < NAMES.length; i++) sb.append(' ').append(NAMES[i]).append('=').append(C.get(i));
        long rec = C.get(RECORDED), out = C.get(OUT), calls = C.get(CALLS);
        if (calls > 0) sb.append(String.format(" | recorded %.1f%% of solid quads, written %.1f%% of recorded", 100.0 * rec / calls, rec > 0 ? 100.0 * out / rec : 0.0));
        long sc = C.get(SHARE_CORNERS), su = C.get(SHARE_UNIQUE);
        if (sc > 0) sb.append(String.format(" | shared corners: %d unique of %d (%.1f%%)", su, sc, 100.0 * su / sc));
        return sb.toString();
    }
}
