package dev.s1mp1e.client.real.vox;

import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/**
 * S1mp1e 體素遠景：單人世界裡還沒去過的地方，用世界的種子在背景「真的」生成地形——和伺服器生成區塊同一套噪聲、洞穴、地表規則
 * （草、沙、雪、石頭、惡地的陶土…），只是不存進世界、沒有結構與裝飾。樹（裝飾的一部分）照生態域補上簡化的樹（{@link #trees}）：
 * 樹種、密度照生態域，位置照種子雜湊（同一個世界每次一樣）；之後真的走過去，載入的真區塊會蓋掉它。
 * <p>
 * 兩條最低優先權的執行緒；生成好的區塊在這裡就轉成第 0 級的區段（{@link VoxChunk#build}），再交給世界執行緒收錄。
 */
final class VoxGen {
    private final ServerLevel level;
    private final ChunkGenerator gen;
    private final RandomState random;
    private final long zoomSeed, seed;
    private final StructureManager noStructures;
    private final ThreadLocal<BiomeResolver> biomes;
    private final ExecutorService pool;
    private final ConcurrentHashMap<Long, Boolean> inFlight = new ConcurrentHashMap<>();
    final AtomicInteger done = new AtomicInteger();
    volatile long totalNs, terrainNs, treesNs, buildNs;
    private volatile boolean broken, closed;

    private VoxGen(ServerLevel level) {
        this.level = level;
        this.gen = level.getChunkSource().getGenerator();
        this.random = level.getChunkSource().randomState();
        this.seed = level.getSeed();
        this.zoomSeed = BiomeManager.obfuscateSeed(random.seed());
        // 每條執行緒一個「有快取」的氣候取樣器（同一欄的二維雜訊只算一次）
        this.biomes = ThreadLocal.withInitial(() -> gen.getBiomeSource().createCachingResolver(random));
        MinecraftServer server = level.getServer();
        this.noStructures = new NoStructures(level, server.getWorldGenSettings().options());
        int threads = Math.max(1, Math.min(2, Runtime.getRuntime().availableProcessors() / 4));
        this.pool = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "S1mp1e voxel far terrain gen");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });
    }

    /** 這個維度能不能生成（單人、噪聲地形）；不能 = null。 */
    static VoxGen of(ServerLevel level) {
        if (level == null) return null;
        try {
            if (!(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator)) return null;
            return new VoxGen(level);
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("voxel far terrain generator", t);
            return null;
        }
    }

    int inFlight() {
        return inFlight.size();
    }

    boolean busy(long chunkKey) {
        return inFlight.containsKey(chunkKey);
    }

    /** 排一個區塊；做好了在生成的執行緒上呼叫 sink（第 0 級的區段、它們的起始區段 y）。 */
    void submit(int cx, int cz, VoxWorld world) {
        if (broken || closed) return;
        long k = ChunkPos.pack(cx, cz);
        if (inFlight.putIfAbsent(k, Boolean.TRUE) != null) return;
        pool.execute(() -> {
            try {
                if (closed) return;
                long t0 = System.nanoTime();
                ProtoChunk pc = generate(cx, cz);
                long t1 = System.nanoTime();
                VoxChunk.Copy copy = VoxChunk.ofGenerated(pc);
                VoxSection[] l0 = copy == null ? new VoxSection[0] : VoxChunk.build(copy, world.pal);
                buildNs += System.nanoTime() - t1;
                int minSy = pc.getMinSectionY();
                totalNs += System.nanoTime() - t0;
                done.incrementAndGet();
                world.post(1.0e6, () -> world.ingestL0(cx, cz, minSy, l0, VoxSection.SRC_GEN));
            } catch (Throwable t) {
                if (!broken) {
                    broken = true;
                    System.out.println("[S1mp1e] Real: voxel far terrain generation stopped: " + t);
                    t.printStackTrace();
                }
            } finally {
                inFlight.remove(k);
            }
        });
    }

    void close() {
        closed = true;
        pool.shutdownNow();
        coarsePool.shutdownNow();
    }

    // ------------------------------------------------------------------------------------------------ 粗略合成

    private final ExecutorService coarsePool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "S1mp1e voxel far terrain coarse");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private final ConcurrentHashMap<Long, Boolean> coarseBusy = new ConcurrentHashMap<>();
    final AtomicInteger coarseDone = new AtomicInteger();
    volatile long coarseNs;

    int coarseInFlight() {
        return coarseBusy.size();
    }

    boolean coarseBusy(long key) {
        return coarseBusy.containsKey(key);
    }

    /** 一整根第 level 級區段柱（16 x 16 格體素柱，一柱取樣一次）的粗略合成；做好交給世界執行緒（{@link VoxWorld#ingestCoarse}）。 */
    void submitCoarse(int level, int sx, int sz, VoxWorld world, byte code, double priority) {
        if (broken || closed) return;
        long k = VoxWorld.colKey(level, sx, sz);
        if (coarseBusy.putIfAbsent(k, Boolean.TRUE) != null) return;
        coarsePool.execute(() -> {
            try {
                if (closed) return;
                long t0 = System.nanoTime();
                VoxCoarse.Column[] cols = new VoxCoarse.Column[256];
                int vs = 1 << level;
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        cols[(lz << 4) | lx] = sample(sx * 16 + lx, sz * 16 + lz, vs, world.pal);
                    }
                }
                coarseNs += System.nanoTime() - t0;
                coarseDone.incrementAndGet();
                world.post(priority, () -> {
                    try {
                        world.ingestCoarse(level, sx, sz, cols, code);
                    } finally {
                        coarseBusy.remove(k);
                    }
                });
            } catch (Throwable t) {
                coarseBusy.remove(k);
                if (!broken) {
                    broken = true;
                    System.out.println("[S1mp1e] Real: voxel far terrain coarse synthesis stopped: " + t);
                    t.printStackTrace();
                }
            }
        });
    }

    /** 一格體素柱（這一級的柱座標 vx、vz，一格 vs 方塊）：在柱子中間取樣原版的地形柱，挑地表、樹冠、色調。 */
    private VoxCoarse.Column sample(int vx, int vz, int vs, VoxPalette pal) {
        VoxCoarse.Column c = new VoxCoarse.Column();
        c.vx = vx;
        c.vz = vz;
        int x = vx * vs + vs / 2, z = vz * vs + vs / 2;
        net.minecraft.world.level.NoiseColumn nc = gen.getBaseColumn(x, z, level, random);
        // 26.3 的 NoiseColumn 沒有 findTopSolidBlockY / topBlockY：從世界頂往下找（基本柱只有石頭、液體、空氣）
        int solid = level.getMinY() - 1, top = level.getMinY() - 1;
        for (int y = level.getMinY() + level.getHeight() - 1; y >= level.getMinY(); y--) {
            BlockState s = nc.getBlock(y);
            if (s == null || s.isAir()) continue;
            if (top < level.getMinY()) top = y;
            if (s.getFluidState().isEmpty()) {
                solid = y;
                break;
            }
        }
        if (solid < level.getMinY()) solid = VoxCoarse.NO;
        c.top = solid;
        boolean wet = false;
        if (top > solid && top >= level.getMinY()) {
            BlockState f = nc.getBlock(top);
            if (f != null && !f.getFluidState().isEmpty()) {
                if (f.getFluidState().is(net.minecraft.tags.FluidTags.WATER)) {
                    c.water = top;
                    wet = true;
                } else c.top = top;                           // 岩漿湖：當實心（岩漿的那一筆調色盤會發光）
            }
        }
        int sea = gen.getSeaLevel();
        int sy = c.top == VoxCoarse.NO ? sea : c.top;
        Holder<Biome> b = biomes.get().getNoiseBiome(x >> 2, sy >> 2, z >> 2);
        String name = b.unwrapKey().map(k -> k.identifier().getPath()).orElse("");
        Biome bio = b.value();
        BlockState[] su = surfaceFor(name, c.top, wet, sea, bio, vx * 31 + vz * 17);
        c.surface = pal.id(su[0]);
        c.under = pal.id(su[1]);
        OneBiome g = ONE.get();
        g.biome = bio;
        c.surfaceTint = tint565(su[0], g, x, sy, z);
        c.waterTint = wet ? rgb565(bio.getWaterColor()) : 0;
        // 樹冠：蓋住地面幾成（2026-12-13：照生態域的樹木密度，每一格都有、平均的蓋住比例；以前照機率一格有一格沒有，遠處的森林
        // 變成棋盤格）。一棵樹的樹冠從上面看約 20 格（橡樹 5x5 去掉角），蓋住的比例 = 1 − e^(−每格的樹數 x 20)
        float dens = density(name);
        if (!wet && c.top != VoxCoarse.NO && dens > 0.0F) {
            c.canopy = (float) (1.0 - Math.exp(-dens * 20.0 / 256.0));
            Kind k = kind(name, hash01(vx, vz, 7100 + vs));
            BlockState leaves = k.leaves;
            c.leaves = pal.id(leaves);
            c.leavesTint = tint565(leaves, g, x, c.top + 3, z);
            c.canopyH = k.minH + k.varH / 2 + 2;
        }
        return c;
    }

    /** 惡地的岩層（26.4：染色的陶土是 Blocks.DYED_TERRACOTTA 一組）。 */
    private static final BlockState[] BADLANDS = {Blocks.DYED_TERRACOTTA.orange().defaultBlockState(), Blocks.TERRACOTTA.defaultBlockState(),
            Blocks.DYED_TERRACOTTA.yellow().defaultBlockState(), Blocks.DYED_TERRACOTTA.white().defaultBlockState(),
            Blocks.DYED_TERRACOTTA.red().defaultBlockState(), Blocks.DYED_TERRACOTTA.brown().defaultBlockState()};

    /** 地表、地表下的方塊（遠處一格好幾個方塊：側面多半是岩石）。 */
    private static BlockState[] surfaceFor(String b, int y, boolean wet, int sea, Biome bio, int h) {
        BlockState stone = Blocks.STONE.defaultBlockState();
        if (wet && y < sea - 1) {
            // 水底：深海礫石、其他沙
            return new BlockState[] {(b.contains("deep") || b.contains("frozen")) ? Blocks.GRAVEL.defaultBlockState() : Blocks.SAND.defaultBlockState(), stone};
        }
        if (b.contains("badlands")) {
            BlockState[] bands = BADLANDS;
            BlockState top = y < sea + 12 ? Blocks.RED_SAND.defaultBlockState() : bands[Math.floorMod(Math.floorDiv(y, 3) * 7 + Math.floorDiv(y, 11), bands.length)];
            return new BlockState[] {top, bands[Math.floorMod(Math.floorDiv(y, 5), bands.length)]};
        }
        if (b.equals("desert")) return new BlockState[] {Blocks.SAND.defaultBlockState(), Blocks.SANDSTONE.defaultBlockState()};
        if (b.contains("beach")) return new BlockState[] {b.contains("snowy") ? Blocks.SNOW_BLOCK.defaultBlockState() : Blocks.SAND.defaultBlockState(), Blocks.SANDSTONE.defaultBlockState()};
        if (b.equals("mushroom_fields")) return new BlockState[] {Blocks.MYCELIUM.defaultBlockState(), Blocks.DIRT.defaultBlockState()};
        if (b.equals("stony_peaks") || b.equals("stony_shore")) return new BlockState[] {stone, stone};
        if (b.equals("windswept_gravelly_hills")) return new BlockState[] {Blocks.GRAVEL.defaultBlockState(), stone};
        if (b.contains("snowy") || b.contains("frozen") || b.contains("ice") || b.equals("jagged_peaks") || b.equals("grove")) {
            return new BlockState[] {Blocks.SNOW_BLOCK.defaultBlockState(), stone};
        }
        if (b.equals("mangrove_swamp")) return new BlockState[] {Blocks.MUD.defaultBlockState(), Blocks.MUD.defaultBlockState()};
        if (b.equals("river")) return new BlockState[] {Blocks.SAND.defaultBlockState(), stone};
        // 很高的地方（雪線以上、沒有生態域規則的山頂）：寒冷就積雪
        if (y > 200 && bio.getBaseTemperature() < 0.4F) return new BlockState[] {Blocks.SNOW_BLOCK.defaultBlockState(), stone};
        if (b.contains("old_growth") && b.contains("taiga")) return new BlockState[] {Blocks.PODZOL.defaultBlockState(), stone};
        return new BlockState[] {Blocks.GRASS_BLOCK.defaultBlockState(), stone};
    }

    /** 只有一個生態域的世界（給原版的染色來源問顏色）。 */
    private static final class OneBiome implements net.minecraft.client.renderer.block.BlockAndTintGetter {
        Biome biome;

        @Override
        public net.minecraft.world.level.CardinalLighting cardinalLighting() {
            return net.minecraft.world.level.CardinalLighting.DEFAULT;
        }

        @Override
        public net.minecraft.world.level.lighting.LevelLightEngine getLightEngine() {
            return net.minecraft.world.level.lighting.LevelLightEngine.EMPTY;
        }

        @Override
        public int getBlockTint(net.minecraft.core.BlockPos pos, net.minecraft.world.level.ColorResolver color) {
            return color.getColor(biome, pos.getX(), pos.getZ());
        }

        @Override
        public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(net.minecraft.core.BlockPos pos) {
            return null;
        }

        @Override
        public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
            return Blocks.AIR.defaultBlockState();
        }

        @Override
        public net.minecraft.world.level.material.FluidState getFluidState(net.minecraft.core.BlockPos pos) {
            return net.minecraft.world.level.material.Fluids.EMPTY.defaultFluidState();
        }

        @Override
        public int getHeight() {
            return 384;
        }

        @Override
        public int getMinY() {
            return -64;
        }
    }

    private static final ThreadLocal<OneBiome> ONE = ThreadLocal.withInitial(OneBiome::new);
    private static final ThreadLocal<net.minecraft.core.BlockPos.MutableBlockPos> POS = ThreadLocal.withInitial(net.minecraft.core.BlockPos.MutableBlockPos::new);

    private static short tint565(BlockState st, OneBiome g, int x, int y, int z) {
        try {
            int[] e = BrickPaletteHolder.entry(st);
            if (e.length == 0 || ((e[0] | e[1] | e[2]) & (1 << 24)) == 0) return 0;
            net.minecraft.client.color.block.BlockTintSource src = net.minecraft.client.Minecraft.getInstance().getBlockColors().getTintSource(st, 0);
            if (src == null) return 0;
            return rgb565(src.colorInWorld(st, g, POS.get().set(x, y, z)));
        } catch (Throwable t) {
            return 0;
        }
    }

    private static short rgb565(int rgb) {
        int r = (rgb >> 16) & 0xFF, gg = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        int t = ((r >> 3) << 11) | ((gg >> 2) << 5) | (b >> 3);
        return (short) (t == 0 ? 1 : t);
    }

    /** BrickPalette 的那一筆（看哪幾面吃生態域顏色）。 */
    private static final class BrickPaletteHolder {
        static int[] entry(BlockState st) {
            return dev.s1mp1e.client.real.bricks.BrickPalette.publicOf(st);
        }
    }

    // ------------------------------------------------------------------------------------------------ 生成

    private ProtoChunk generate(int cx, int cz) {
        ProtoChunk pc = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY, level, level.palettedContainerFactory(), null);
        fillBiomesFast(pc, cx, cz);
        // 原版的 ProtoChunk 在「生態域」這一步之前不准問生態域（地表規則、我們種樹都要問）
        pc.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);
        Set<Holder<Biome>> possible = new ObjectOpenHashSet<>();
        pc.collectBiomesInPalette(possible);
        long t0 = System.nanoTime();
        // 26.3：地形（噪聲、地表規則、洞穴）只有非同步的公開版本：交給遊戲的背景執行緒池，這裡等它做完
        gen.buildTerrain(pc, Blender.empty(), random, noStructures, new BiomeManager(pc, zoomSeed), null, possible).join();
        long t1 = System.nanoTime();
        trees(pc, cx, cz);
        terrainNs += t1 - t0;
        treesNs += System.nanoTime() - t1;
        return pc;
    }

    /**
     * 生態域：每個區段只在中間那層、每 4x4 格取一次氣候雜訊（原版是整根柱子每 4x4x4 一格再加上邊界的抖動，一個區塊三千多次，
     * 比地形本身還貴）。遠景只看得到地表：生態域在區段裡上下不變、邊界不抖動，看不出差別。
     */
    private void fillBiomesFast(ProtoChunk pc, int cx, int cz) {
        BiomeResolver nr = biomes.get();
        int qx0 = cx << 2, qz0 = cz << 2;
        LevelChunkSection[] secs = pc.getSections();
        for (int si = 0; si < secs.length; si++) {
            int sy = pc.getMinSectionY() + si;
            int qy = (sy << 2) + 2;
            @SuppressWarnings("unchecked")
            Holder<Biome>[] grid = new Holder[16];
            for (int qz = 0; qz < 4; qz++) for (int qx = 0; qx < 4; qx++) grid[(qz << 2) | qx] = nr.getNoiseBiome(qx0 + qx, qy, qz0 + qz);
            Holder<Biome> first = grid[0];
            boolean same = true;
            for (Holder<Biome> h : grid) if (h != first) {
                same = false;
                break;
            }
            // 26.3：區段照 quart 座標（4 方塊一格）問
            BiomeResolver br = same ? (x, y, z) -> first : (x, y, z) -> grid[((z & 3) << 2) | (x & 3)];
            secs[si].fillBiomesFromNoise(br, cx << 2, sy << 2, cz << 2);
        }
    }

    /** 沒有結構的結構管理員：地形不必為村莊、古城挖平（遠處看不出來），也不會去叫伺服器載入區塊。 */
    private static final class NoStructures extends StructureManager {
        NoStructures(ServerLevel level, net.minecraft.world.level.levelgen.WorldOptions options) {
            super(level, options, null);
        }

        @Override
        public List<StructureStart> startsForStructure(int sectionX, int sectionZ, Predicate<Structure> matcher) {
            return List.of();
        }

        @Override
        public List<StructureStart> startsForStructure(int sectionX, int sectionZ, Structure structure) {
            return List.of();
        }

        @Override
        public java.util.Map<Structure, it.unimi.dsi.fastutil.longs.LongSet> getAllStructuresAt(int x, int y, int z) {
            return java.util.Map.of();
        }
    }

    // ------------------------------------------------------------------------------------------------ 樹

    /** 樹種：原木、樹葉、樹幹高（最少、多幾格）、樹冠的樣子。 */
    private record Kind(BlockState log, BlockState leaves, int minH, int varH, int shape) {
    }

    private static final int BLOB = 0, CONE = 1, WIDE = 2, FLAT = 3;
    private static final Kind OAK = new Kind(Blocks.OAK_LOG.defaultBlockState(), Blocks.OAK_LEAVES.defaultBlockState(), 4, 3, BLOB);
    private static final Kind BIRCH = new Kind(Blocks.BIRCH_LOG.defaultBlockState(), Blocks.BIRCH_LEAVES.defaultBlockState(), 5, 3, BLOB);
    private static final Kind TALL_BIRCH = new Kind(Blocks.BIRCH_LOG.defaultBlockState(), Blocks.BIRCH_LEAVES.defaultBlockState(), 9, 4, BLOB);
    private static final Kind SPRUCE = new Kind(Blocks.SPRUCE_LOG.defaultBlockState(), Blocks.SPRUCE_LEAVES.defaultBlockState(), 6, 4, CONE);
    private static final Kind TALL_SPRUCE = new Kind(Blocks.SPRUCE_LOG.defaultBlockState(), Blocks.SPRUCE_LEAVES.defaultBlockState(), 12, 8, CONE);
    private static final Kind JUNGLE = new Kind(Blocks.JUNGLE_LOG.defaultBlockState(), Blocks.JUNGLE_LEAVES.defaultBlockState(), 6, 8, WIDE);
    private static final Kind DARK_OAK = new Kind(Blocks.DARK_OAK_LOG.defaultBlockState(), Blocks.DARK_OAK_LEAVES.defaultBlockState(), 6, 3, WIDE);
    private static final Kind PALE_OAK = new Kind(Blocks.PALE_OAK_LOG.defaultBlockState(), Blocks.PALE_OAK_LEAVES.defaultBlockState(), 6, 3, WIDE);
    private static final Kind ACACIA = new Kind(Blocks.ACACIA_LOG.defaultBlockState(), Blocks.ACACIA_LEAVES.defaultBlockState(), 5, 2, FLAT);
    private static final Kind CHERRY = new Kind(Blocks.CHERRY_LOG.defaultBlockState(), Blocks.CHERRY_LEAVES.defaultBlockState(), 5, 2, WIDE);
    private static final Kind MANGROVE = new Kind(Blocks.MANGROVE_LOG.defaultBlockState(), Blocks.MANGROVE_LEAVES.defaultBlockState(), 5, 3, BLOB);

    /** 生態域 → 每個區塊平均幾棵樹、哪幾種（照原版各生態域的樹木裝飾大概的數量）。 */
    private static float density(String b) {
        return switch (b) {
            case "forest", "birch_forest", "old_growth_birch_forest", "taiga", "snowy_taiga" -> 10.0F;
            case "flower_forest" -> 6.0F;
            case "dark_forest" -> 16.0F;
            case "pale_garden" -> 14.0F;
            case "old_growth_pine_taiga", "old_growth_spruce_taiga" -> 12.0F;
            case "jungle" -> 22.0F;
            case "bamboo_jungle" -> 10.0F;
            case "sparse_jungle" -> 3.0F;
            case "savanna" -> 1.2F;
            case "savanna_plateau" -> 2.0F;
            case "windswept_savanna" -> 1.0F;
            case "swamp" -> 2.0F;
            case "mangrove_swamp" -> 8.0F;
            case "cherry_grove" -> 6.0F;
            case "windswept_forest" -> 6.0F;
            case "grove" -> 6.0F;
            case "wooded_badlands" -> 5.0F;
            case "windswept_hills", "windswept_gravelly_hills" -> 0.5F;
            case "meadow" -> 0.12F;
            case "plains", "sunflower_plains", "snowy_plains" -> 0.06F;
            default -> 0.0F;
        };
    }

    private static Kind kind(String b, float r) {
        return switch (b) {
            case "forest", "flower_forest", "wooded_badlands", "meadow", "plains", "sunflower_plains" -> r < 0.8F ? OAK : BIRCH;
            case "birch_forest" -> BIRCH;
            case "old_growth_birch_forest" -> TALL_BIRCH;
            case "dark_forest" -> r < 0.85F ? DARK_OAK : OAK;
            case "pale_garden" -> PALE_OAK;
            case "taiga", "snowy_taiga", "grove", "snowy_plains" -> SPRUCE;
            case "old_growth_pine_taiga", "old_growth_spruce_taiga" -> r < 0.6F ? TALL_SPRUCE : SPRUCE;
            case "jungle", "bamboo_jungle", "sparse_jungle" -> r < 0.7F ? JUNGLE : OAK;
            case "savanna", "savanna_plateau", "windswept_savanna" -> r < 0.85F ? ACACIA : OAK;
            case "swamp" -> OAK;
            case "mangrove_swamp" -> MANGROVE;
            case "cherry_grove" -> CHERRY;
            case "windswept_forest", "windswept_hills", "windswept_gravelly_hills" -> r < 0.6F ? SPRUCE : OAK;
            default -> OAK;
        };
    }

    private float hash01(int x, int z, int salt) {
        long h = seed * 6364136223846793005L + x * 0x9E3779B97F4A7C15L + z * 0xC2B2AE3D27D4EB4FL + salt * 0x165667B19E3779F9L;
        h ^= h >>> 31;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 27;
        h *= 0x94D049BB133111EBL;
        h ^= h >>> 31;
        return (h >>> 40) / (float) (1L << 24);
    }

    private void trees(ProtoChunk pc, int cx, int cz) {
        int top = pc.getMaxY();
        int n = 0;
        // 一個區塊最多 24 棵：密度的小數部分照雜湊決定要不要多一棵
        String centre = biomeName(pc, 8, surfaceY(pc, 8, 8), 8);
        float dens = density(centre);
        if (dens <= 0.0F) return;
        int count = (int) dens + (hash01(cx, cz, 1) < dens - (int) dens ? 1 : 0);
        for (int i = 0; i < count && n < 24; i++) {
            int lx = 2 + (int) (hash01(cx, cz, 10 + i) * 12.0F), lz = 2 + (int) (hash01(cx, cz, 50 + i) * 12.0F);
            int y = surfaceY(pc, lx, lz);
            if (y < pc.getMinY() || y + 16 >= top) continue;
            BlockState ground = pc.getSection(pc.getSectionIndex(y)).getBlockState(lx, y & 15, lz);
            if (!soil(ground)) continue;
            Kind k = kind(biomeName(pc, lx, y, lz), hash01(cx, cz, 90 + i));
            int h = k.minH + (int) (hash01(cx, cz, 130 + i) * (k.varH + 1));
            grow(pc, lx, y + 1, lz, h, k, hash01(cx, cz, 170 + i));
            n++;
        }
    }

    private static String biomeName(ProtoChunk pc, int lx, int y, int lz) {
        try {
            Holder<Biome> b = pc.getNoiseBiome(lx >> 2, Math.max(pc.getMinY(), y) >> 2, lz >> 2);
            return b.unwrapKey().map(k -> k.identifier().getPath()).orElse("");
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean soil(BlockState s) {
        Block b = s.getBlock();
        return b == Blocks.GRASS_BLOCK || b == Blocks.DIRT || b == Blocks.PODZOL || b == Blocks.COARSE_DIRT || b == Blocks.MYCELIUM
                || b == Blocks.ROOTED_DIRT || b == Blocks.MUD || b == Blocks.MOSS_BLOCK || b == Blocks.PALE_MOSS_BLOCK;
    }

    /** 這一欄最上面的方塊（不是空氣）的 y；整欄空 = minY − 1。 */
    private static int surfaceY(ProtoChunk pc, int lx, int lz) {
        LevelChunkSection[] secs = pc.getSections();
        for (int si = secs.length - 1; si >= 0; si--) {
            LevelChunkSection s = secs[si];
            if (s == null || s.hasOnlyAir()) continue;
            for (int ly = 15; ly >= 0; ly--) {
                BlockState st = s.getBlockState(lx, ly, lz);
                if (!st.isAir()) return ((pc.getMinSectionY() + si) << 4) + ly;
            }
        }
        return pc.getMinY() - 1;
    }

    private static void set(ProtoChunk pc, int lx, int y, int lz, BlockState st, boolean onlyAir) {
        if (lx < 0 || lx > 15 || lz < 0 || lz > 15 || y < pc.getMinY() || y >= pc.getMaxY()) return;
        LevelChunkSection s = pc.getSection(pc.getSectionIndex(y));
        if (onlyAir && !s.getBlockState(lx, y & 15, lz).isAir()) return;
        s.setBlockState(lx, y & 15, lz, st, false);
    }

    private static void grow(ProtoChunk pc, int lx, int y, int lz, int h, Kind k, float r) {
        int topY = y + h - 1;
        switch (k.shape) {
            case CONE -> {
                // 雲杉：越往上越窄，一層寬一層窄
                int rad = 2;
                for (int dy = h; dy >= 2; dy--) {
                    int yy = y + dy;
                    int layer = h - dy;
                    int rr = layer == 0 ? 0 : layer == 1 ? 1 : (layer % 2 == 0 ? Math.min(rad, 1 + layer / 3) : 1);
                    disc(pc, lx, yy, lz, rr, k.leaves, rr >= 2);
                }
                set(pc, lx, y + h + 1, lz, k.leaves, true);
            }
            case WIDE -> {
                for (int dy = -2; dy <= 1; dy++) disc(pc, lx, topY + dy, lz, dy >= 1 ? 1 : (dy == -2 ? 2 : 3), k.leaves, true);
            }
            case FLAT -> {
                disc(pc, lx, topY, lz, 3, k.leaves, true);
                disc(pc, lx, topY + 1, lz, 2, k.leaves, true);
            }
            default -> {
                for (int dy = -2; dy <= 1; dy++) disc(pc, lx, topY + dy, lz, dy >= 0 ? 1 : 2, k.leaves, dy < 0 || r < 0.5F);
            }
        }
        for (int i = 0; i < h; i++) set(pc, lx, y + i, lz, k.log, false);
    }

    /** 一層樹葉：半徑 rad 的方形（round = 去掉四個角）。 */
    private static void disc(ProtoChunk pc, int cx, int y, int cz, int rad, BlockState leaves, boolean round) {
        for (int dz = -rad; dz <= rad; dz++) {
            for (int dx = -rad; dx <= rad; dx++) {
                if (round && rad > 0 && Math.abs(dx) == rad && Math.abs(dz) == rad) continue;
                set(pc, cx + dx, y, cz + dz, leaves, true);
            }
        }
    }
}
