package dev.s1mp1e.client.real;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;

/**
 * S1mp1e Real 的方塊分類：Sodium 每個頂點有一個 8 位元的「材質」值，只用了最低 3 位（mipmap、透明度門檻），
 * 我們把方塊的類別（0..31）放進第 3..7 位（{@code realmixin} 裡三個 mixin：建網格時記下正在畫哪個方塊或流體，
 * 編碼頂點時 OR 進去）。Sodium 自己的著色器不讀這幾位，所以一直開著、切換渲染器不必重建區塊。
 * 地形著色器用它分出水、樹葉、草花（擺動、透光、不投影）、發光的方塊、玻璃與冰。分類照 Iris 版光影包的 block.properties。
 */
public final class RealBlockClass {
    private RealBlockClass() {
    }

    public static final int WATER = 1, LEAVES = 2, PLANTS = 3, TALL_TOP = 4, EMISSIVE = 5, EMISSIVE_PART = 6, LAVA = 7,
            EMISSIVE_RED = 8, GLASS = 9, ICE = 10,
            // 材質（terrain.fsh 的 materialOf：光滑度、F0 / 金屬、孔隙率）
            POLISHED = 11, METAL = 12, COPPER = 13, PATINA = 14, OBSIDIAN = 15, GEM = 16, SAND = 17, SNOW = 18, WOOD = 19,
            CONCRETE = 20, TERRACOTTA = 21, GLAZED = 22,
            // 流動的水（急流、溪）、往下落的水（瀑布）：水面、側面照水流畫（terrain.fsh 的 shadeWater）；靜止的水是 WATER（水面會合併）
            // 往下落的水 24..29：離瀑布頂端第幾格（0..5）、31：六格以上——著色器照自由落體算這裡的速度、碎成白水的程度
            // 30：瀑布落下的那一池（水柱打進去的地方和旁邊一格）：翻騰的白沫
            WATER_FLOW = 23, WATER_FALL = 24, WATER_FALL_MAX = 5, WATER_FOAM = 30, WATER_FALL_DEEP = 31;

    private static final ThreadLocal<int[]> CURRENT = ThreadLocal.withInitial(() -> new int[1]);
    private static final Map<BlockState, Integer> CACHE = new ConcurrentHashMap<>();

    /** 編碼頂點時：正在畫的方塊的類別（已左移好，可以直接 OR 進材質值）。 */
    public static int currentBits() {
        return CURRENT.get()[0] << 3;
    }

    /** 這個方塊的類別（體素磚 RealBricks 用；和建網格時同一個分類）。 */
    public static int classOf(BlockState state) {
        return state == null ? 0 : CACHE.computeIfAbsent(state, RealBlockClass::classify);
    }

    public static void beginBlock(BlockState state) {
        CURRENT.get()[0] = state == null ? 0 : CACHE.computeIfAbsent(state, RealBlockClass::classify);
    }

    public static void beginFluid(FluidState fluid) {
        beginFluid(fluid, null, null);
    }

    /**
     * 畫流體之前：水分成靜止、流動、往下落（離瀑布頂端第幾格）、瀑布底下的那一池。level / pos 可以是 null（只分大類）。
     * 只往上數幾格、看周圍一圈：Sodium 的 LevelSlice 涵蓋這個區段周圍各一整個區段，不會讀到外面。
     */
    public static void beginFluid(FluidState fluid, BlockGetter level, BlockPos pos) {
        int c = 0, fa = 0;
        if (fluid != null && !fluid.isEmpty()) {
            if (fluid.is(FluidTags.WATER)) {
                if (isFalling(fluid)) {
                    int d = 0;
                    if (level != null && pos != null) {
                        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos(pos.getX(), pos.getY() + 1, pos.getZ());
                        while (d <= WATER_FALL_MAX && isFallingWater(level.getFluidState(m))) {
                            d++;
                            m.move(0, 1, 0);
                        }
                        // 下面還有幾格往下落的水（0 = 最下面一格，水柱在它的底下打進水池或地面）：底部濺起的白水用
                        int below = 0;
                        m.set(pos.getX(), pos.getY() - 1, pos.getZ());
                        while (below < 7 && isFallingWater(level.getFluidState(m))) {
                            below++;
                            m.move(0, -1, 0);
                        }
                        fa = FALL_ALPHA_BASE + below * 16;
                    }
                    c = d > WATER_FALL_MAX ? WATER_FALL_DEEP : WATER_FALL + d;
                } else {
                    c = fluid.isSource() ? WATER : WATER_FLOW;
                    if (level != null && pos != null) {
                        if (nearPlunge(level, pos)) c = WATER_FOAM;
                        else {
                            FluidState below = level.getFluidState(pos.below());
                            // 瀑布的出水口：下面一格就是往下落的水——這一格朝外的側面接著瀑布畫（翻過邊緣的那一段）
                            if (isFallingWater(below)) fa = FALL_ALPHA_LIP;
                            // 直接倒進下面的水裡（一格的小落差落進水池：中間沒有往下落的水柱）：這一格的側面就是整段落水，
                            // 上緣彎下來、最下面濺起白水
                            else if (!fluid.isSource() && !below.isEmpty() && below.is(FluidTags.WATER)) fa = FALL_ALPHA_POUR;
                        }
                    }
                }
            } else if (fluid.is(FluidTags.LAVA)) {
                c = LAVA;
            }
        }
        CURRENT.get()[0] = c;
        FALL_ALPHA.get()[0] = fa;
    }

    /**
     * 水的頂點顏色的 alpha 拿來放瀑布的資料（水的著色器不用頂點顏色的 alpha；GrassTint.shade 寫進去）：
     * 0 = 沒有；{@link #FALL_ALPHA_LIP} = 瀑布的出水口；{@link #FALL_ALPHA_BASE} + 16 × n = 往下落的水、下面還有 n 格（0..7）。
     */
    public static final int FALL_ALPHA_LIP = 32, FALL_ALPHA_POUR = 48, FALL_ALPHA_BASE = 64;
    private static final ThreadLocal<int[]> FALL_ALPHA = ThreadLocal.withInitial(() -> new int[1]);

    /** 這條執行緒正在畫的水要放進頂點 alpha 的瀑布資料（0 = 沒有）。 */
    public static int fallAlpha() {
        return FALL_ALPHA.get()[0];
    }

    private static boolean isFalling(FluidState f) {
        return !f.isSource() && f.hasProperty(FlowingFluid.FALLING) && f.getValue(FlowingFluid.FALLING);
    }

    private static boolean isFallingWater(FluidState f) {
        return f != null && !f.isEmpty() && f.is(FluidTags.WATER) && isFalling(f);
    }

    /**
     * 瀑布打下來的地方：這一格的水面上方，或周圍一格（同一層、上一層）有往下落的水。被水蓋住的（水裡面的）格子不算。
     * 找到的水柱記在 {@link #PLUNGE}（相對這一格的 dx、dz），編頂點時算每個頂點離最近的水柱多遠（白沫從水柱往外淡出）。
     */
    private static boolean nearPlunge(BlockGetter level, BlockPos pos) {
        float[] pl = PLUNGE.get();
        pl[0] = 0.0F;
        pl[1] = pos.getX() & 15;
        pl[2] = pos.getZ() & 15;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos(pos.getX(), pos.getY() + 1, pos.getZ());
        FluidState up = level.getFluidState(m);
        if (isFallingWater(up)) addPlunge(pl, 0, 0, fallHeight(level, m));
        // 上面還是水：在水裡面（看不到水面）——除非上面那格是流動的水直接倒下來（一格的小落差落進水池）
        else if (!up.isEmpty()) {
            if (isPouring(up)) addPlunge(pl, 0, 0, 0.6F);
            else return false;
        }
        for (int dy = 0; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    m.set(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
                    FluidState f = level.getFluidState(m);
                    if (isFallingWater(f)) {
                        addPlunge(pl, dx, dz, fallHeight(level, m));
                    } else if (dy == 1 && isPouring(f)) {
                        // 旁邊上一層的流動的水，下面是水：從那裡倒下來
                        m.move(0, -1, 0);
                        FluidState under = level.getFluidState(m);
                        if (!under.isEmpty() && under.is(FluidTags.WATER)) addPlunge(pl, dx, dz, 0.6F);
                    }
                }
            }
        }
        return pl[0] > 0.0F;
    }

    /** 流動的水（不是水源、不是往下落的）。 */
    private static boolean isPouring(FluidState f) {
        return f != null && !f.isEmpty() && f.is(FluidTags.WATER) && !f.isSource() && !isFalling(f);
    }

    /** 從 top 這格往上數有幾格往下落的水（含它自己，最多 8）：瀑布有多高，決定底下白沫的範圍。 */
    private static float fallHeight(BlockGetter level, BlockPos top) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos(top.getX(), top.getY(), top.getZ());
        int h = 0;
        while (h < 8 && isFallingWater(level.getFluidState(m))) {
            h++;
            m.move(0, 1, 0);
        }
        return Math.max(h, 1);
    }

    /** 加一根水柱：dx、dz 相對這一格；h = 瀑布的高度（格；直接倒下來的 0.6）——越高，白沫散得越遠。 */
    private static void addPlunge(float[] pl, int dx, int dz, float h) {
        int n = (int) pl[0];
        float s = Math.max(0.4F, Math.min(1.2F, 0.35F + 0.13F * h));
        for (int i = 0; i < n; i++) {
            if (pl[3 + 3 * i] == dx && pl[4 + 3 * i] == dz) {
                pl[5 + 3 * i] = Math.max(pl[5 + 3 * i], s);
                return;
            }
        }
        if (n >= 9) return;
        pl[3 + 3 * n] = dx;
        pl[4 + 3 * n] = dz;
        pl[5 + 3 * n] = s;
        pl[0] = n + 1;
    }

    /** 瀑布池邊的水柱：[0] 個數、[1] [2] 這一格在區段裡的 x、z，之後每三個是一根水柱的 dx、dz、白沫的範圍倍數。 */
    private static final ThreadLocal<float[]> PLUNGE = ThreadLocal.withInitial(() -> new float[3 + 27]);

    /**
     * 瀑布池（WATER_FOAM）的頂點：顏色的 alpha 放這個頂點離最近的水柱中心多遠（0..3 格 → 64..184；terrain.fsh 的白沫從水柱往外淡出，
     * 不會整格方塊一樣白、在方塊邊界被切掉）。x、z：頂點在區段裡的座標。
     */
    public static int foamAlpha(int abgr, float x, float z) {
        float[] pl = PLUNGE.get();
        int n = (int) pl[0];
        float best = 3.0F;
        for (int i = 0; i < n; i++) {
            float cx = pl[1] + pl[3 + 3 * i] + 0.5F, cz = pl[2] + pl[4 + 3 * i] + 0.5F;
            // 離水柱多遠，除以這根水柱的白沫範圍（小落差的白沫只有一小圈）
            float d = (float) Math.sqrt((x - cx) * (x - cx) + (z - cz) * (z - cz)) / pl[5 + 3 * i];
            if (d < best) best = d;
        }
        int a = 64 + Math.round(Math.min(best, 3.0F) / 3.0F * 120.0F);
        return (abgr & 0x00FFFFFF) | (a << 24);
    }

    public static void end() {
        CURRENT.get()[0] = 0;
        FALL_ALPHA.get()[0] = 0;
    }

    /** 這條執行緒正在畫的方塊的類別（0..31）。 */
    public static int current() {
        return CURRENT.get()[0];
    }

    /** 這條執行緒正在畫的是水（流體）。 */
    public static boolean currentIsWater() {
        return CURRENT.get()[0] == WATER;
    }

    /** 直接指定接下來寫的頂點屬於哪一類（水面合併在區塊建完時才寫出，那時已經不在流體的 render 裡）。 */
    public static void setCurrent(int cls) {
        CURRENT.get()[0] = cls;
    }

    // ---------------------------------------------------------------- 分類

    private static final Set<String> PLANT_NAMES = Set.of(
            "short_grass", "fern", "dandelion", "poppy", "blue_orchid", "allium", "azure_bluet", "red_tulip", "orange_tulip",
            "white_tulip", "pink_tulip", "oxeye_daisy", "cornflower", "lily_of_the_valley", "wither_rose", "torchflower",
            "closed_eyeblossom", "open_eyeblossom", "dead_bush", "short_dry_grass", "tall_dry_grass", "bush", "firefly_bush",
            "sweet_berry_bush", "wheat", "carrots", "potatoes", "beetroots", "torchflower_crop", "oak_sapling", "spruce_sapling",
            "birch_sapling", "jungle_sapling", "acacia_sapling", "dark_oak_sapling", "cherry_sapling", "pale_oak_sapling",
            "mangrove_propagule");
    private static final Set<String> TALL_PLANTS = Set.of("tall_grass", "large_fern", "sunflower", "lilac", "rose_bush", "peony",
            "pitcher_plant");
    private static final Set<String> EMISSIVE_NAMES = Set.of("glowstone", "sea_lantern", "shroomlight", "ochre_froglight",
            "verdant_froglight", "pearlescent_froglight", "end_rod", "fire", "soul_fire", "nether_portal");
    private static final Set<String> EMISSIVE_PART_NAMES = Set.of("torch", "wall_torch", "soul_torch", "soul_wall_torch", "lantern",
            "soul_lantern", "jack_o_lantern", "glow_lichen", "amethyst_cluster", "conduit", "beacon");
    private static final Set<String> EMISSIVE_PART_LIT = Set.of("campfire", "soul_campfire", "furnace", "blast_furnace", "smoker");
    private static final Set<String> EMISSIVE_RED_NAMES = Set.of("magma_block", "crying_obsidian", "respawn_anchor");
    private static final Set<String> EMISSIVE_RED_LIT = Set.of("redstone_torch", "redstone_wall_torch", "redstone_ore",
            "deepslate_redstone_ore");

    // 材質
    private static final Set<String> METAL_NAMES = Set.of("iron_block", "gold_block", "netherite_block", "iron_bars", "iron_door",
            "iron_trapdoor", "chain", "iron_chain", "anvil", "chipped_anvil", "damaged_anvil", "cauldron", "water_cauldron",
            "lava_cauldron", "powder_snow_cauldron", "hopper", "heavy_weighted_pressure_plate", "light_weighted_pressure_plate",
            "heavy_core", "bell");
    private static final Set<String> GEM_NAMES = Set.of("diamond_block", "emerald_block", "amethyst_block", "budding_amethyst");
    private static final Set<String> SAND_NAMES = Set.of("sand", "red_sand", "suspicious_sand");
    private static final Set<String> SNOW_NAMES = Set.of("snow", "snow_block", "powder_snow");
    private static final String[] WOOD_TYPES = {"oak_", "spruce_", "birch_", "jungle_", "acacia_", "dark_oak_", "mangrove_", "cherry_",
            "pale_oak_", "bamboo_", "crimson_", "warped_"};

    /** 一般方塊的材質類別（0 = 普通的粗糙表面）。 */
    private static int material(String name) {
        if (METAL_NAMES.contains(name)) return METAL;
        if (name.contains("copper") && !name.endsWith("_ore") && !name.startsWith("raw_") && !name.contains("torch") && !name.contains("lantern")) {
            return name.contains("weathered") || name.contains("oxidized") ? PATINA : COPPER;
        }
        if (name.equals("obsidian")) return OBSIDIAN;
        if (GEM_NAMES.contains(name)) return GEM;
        if (SAND_NAMES.contains(name)) return SAND;
        if (SNOW_NAMES.contains(name)) return SNOW;
        if (name.endsWith("_glazed_terracotta")) return GLAZED;
        if (name.endsWith("terracotta")) return TERRACOTTA;
        if (name.endsWith("_concrete")) return CONCRETE;
        if (name.startsWith("polished_") || name.startsWith("smooth_stone") || name.startsWith("smooth_quartz") || name.startsWith("quartz_")
                || name.equals("chiseled_quartz_block") || name.equals("calcite")) {
            return POLISHED;
        }
        if (name.startsWith("stripped_")) return WOOD;
        for (String w : WOOD_TYPES) {
            if (name.startsWith(w) && !name.endsWith("_sapling") && !name.contains("leaves") && !name.contains("nylium") && !name.contains("fungus")
                    && !name.contains("roots") && !name.contains("wart") && !name.contains("propagule")) {
                return WOOD;
            }
        }
        return 0;
    }

    private static int classify(BlockState state) {
        String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        boolean lit = state.hasProperty(BlockStateProperties.LIT) && state.getValue(BlockStateProperties.LIT);
        if (name.equals("water") || name.equals("bubble_column")) return WATER;
        if (name.equals("lava")) return LAVA;
        if (name.endsWith("_leaves")) return LEAVES;
        if (TALL_PLANTS.contains(name)) {
            boolean upper = state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                    && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER;
            return upper ? TALL_TOP : PLANTS;
        }
        if (PLANT_NAMES.contains(name)) return PLANTS;
        if (EMISSIVE_NAMES.contains(name) || (name.equals("redstone_lamp") && lit)) return EMISSIVE;
        if (EMISSIVE_PART_NAMES.contains(name) || (EMISSIVE_PART_LIT.contains(name) && lit) || (name.endsWith("copper_bulb") && lit)) {
            return EMISSIVE_PART;
        }
        if (name.startsWith("cave_vines") && state.hasProperty(BlockStateProperties.BERRIES) && state.getValue(BlockStateProperties.BERRIES)) {
            return EMISSIVE_PART;
        }
        if (name.equals("sea_pickle") && state.hasProperty(BlockStateProperties.WATERLOGGED) && state.getValue(BlockStateProperties.WATERLOGGED)) {
            return EMISSIVE_PART;
        }
        if (EMISSIVE_RED_NAMES.contains(name) || (EMISSIVE_RED_LIT.contains(name) && lit)) return EMISSIVE_RED;
        if (name.contains("glass")) return GLASS;
        if (name.equals("ice") || name.equals("packed_ice") || name.equals("blue_ice") || name.equals("frosted_ice")) return ICE;
        return material(name);
    }
}
