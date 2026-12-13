package dev.s1mp1e.client.far;

import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * S1mp1e 遠景地形：用世界的種子「預測」視距之外的地形（Distant Horizons + SeedGen 的想法）。
 *
 * <p>單人世界的整合伺服器手上有這個維度的地形生成器（{@link ChunkGenerator}）和種子算出來的雜訊（{@link RandomState}）。
 * 原版找結構位置時就是用 {@link ChunkGenerator#getBaseHeight} 在還沒生成的地方算「這一格的地表大概在幾格高」：
 * 只跑一根柱子的密度函數（沒有地表規則、樹、結構、洞穴裝飾），不用生成區塊、不碰存檔，可以在任何執行緒上同時算。
 * 生態域同理（不帶快取的 {@link BiomeResolver}，氣候雜訊）。所以遠景要的高度與顏色可以完全不經過伺服器的區塊生成。
 *
 * <p>多人伺服器沒有種子：遠景改用玩家探索過、小地圖存下來的資料（{@code minimap.MapStore}），之後接上。
 */
public final class SeedTerrain {
    private SeedTerrain() {
    }

    /** 一個維度的生成器（同一個世界、同一個維度期間不變）。所有方法都可以在任何執行緒上同時呼叫。 */
    public static final class Source {
        public final ServerLevel level;
        public final ChunkGenerator generator;
        public final RandomState random;
        private final net.minecraft.world.level.biome.NoiseBiomeResolver biomes;

        Source(ServerLevel level, ChunkGenerator generator, RandomState random) {
            this.level = level;
            this.generator = generator;
            this.random = random;
            this.biomes = generator.getBiomeSource().createUncachedResolver(random);
        }

        /** 地表（含水面）：生成時的最高非空氣方塊上面一格（{@code WORLD_SURFACE_WG}）。 */
        public int surface(int x, int z) {
            // 26.4 has no getBaseHeight: getFirstFreeHeight (same heights, from the generated column) — slower? measure
            return generator.getFirstFreeHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, level, random);
        }

        /** 地面（不含水）：生成時最高的實心方塊上面一格（{@code OCEAN_FLOOR_WG}）；比 {@link #surface} 低就是水。 */
        public int floor(int x, int z) {
            return generator.getFirstFreeHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, random);
        }

        /** 生態域（4x4x4 一格的氣候雜訊）。 */
        public Holder<Biome> biome(int x, int y, int z) {
            return biomes.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z));
        }

        public int seaLevel() {
            return generator.getSeaLevel();
        }
    }

    /**
     * 現在這個維度、但換成另一個種子的生成器（DevShot 全景比較好幾個種子的地形用）：同一套噪聲地形設定，種子算出來的雜訊換掉。
     * 不是噪聲地形的維度（平坦、除錯世界）、不是單人世界時 null。
     */
    public static Source forSeed(Minecraft mc, long seed) {
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null || mc.level == null) return null;
        ServerLevel sl = server.getLevel(mc.level.dimension());
        if (sl == null) return null;
        ChunkGenerator gen = sl.getChunkSource().getGenerator();
        if (!(gen instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator noise)) return null;
        RandomState rs = RandomState.createForGenerator(server.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.NOISE), seed,
                noise, sl);
        return new Source(sl, gen, rs);
    }

    /** 現在這個維度的生成器；不是單人世界（多人伺服器、還在載入）時 null。 */
    public static Source source(Minecraft mc) {
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null || mc.level == null) return null;
        ServerLevel sl = server.getLevel(mc.level.dimension());
        if (sl == null) return null;
        ServerChunkCache cache = sl.getChunkSource();
        return new Source(sl, cache.getGenerator(), cache.randomState());
    }
}
