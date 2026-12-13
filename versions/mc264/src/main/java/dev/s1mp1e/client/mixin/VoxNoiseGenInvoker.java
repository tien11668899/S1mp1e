package dev.s1mp1e.client.mixin;

import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * S1mp1e 體素遠景（real.vox.VoxGen）：在我們自己的低優先權執行緒上直接跑原版的地形生成（公開的那個版本會丟到遊戲的背景執行緒池，
 * 和伺服器生成區塊搶同一批執行緒）。
 */
@Mixin(NoiseBasedChunkGenerator.class)
public interface VoxNoiseGenInvoker {
    @Invoker("buildTerrain")
    ChunkAccess s1mp1e$buildTerrain(ChunkAccess chunk, Blender blender, RandomState randomState, StructureManager structureManager,
                                    WorldGenRegion carverBiomeRegion, Set<Holder<Biome>> possibleBiomes, NoiseSettings noiseSettings);
}
