package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.minimap.MinimapData;
import java.util.BitSet;
import net.minecraft.client.world.ClientChunkManager;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.world.biome.source.BiomeArray;
import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Minimap (1.21.1): every chunk the server sends lands in {@code ClientChunkManager.loadChunkFromPacket}; once it
 * returns the chunk is readable, so queue its tile. One boolean check when the minimap is off.
 *
 * <p>1.17.1 (javap, yarn 1.17.1+build.65): {@code loadChunkFromPacket(int x, int z, BiomeArray, PacketByteBuf,
 * NbtCompound heightmaps, BitSet sections)} — the biome array and the section mask still travel with the packet here
 * (1.18 moved them into {@code ChunkData}); the chunk coordinates are the same first two arguments.
 */
@Mixin(ClientChunkManager.class)
public class MinimapChunkMixin {

    @Inject(method = "loadChunkFromPacket", at = @At("RETURN"))
    private void s1mp1e$minimapChunk(int x, int z, BiomeArray biomes, PacketByteBuf buf, NbtCompound heightmaps,
                                     BitSet sections, CallbackInfoReturnable<WorldChunk> cir) {
        if (MinimapData.active && cir.getReturnValue() != null) MinimapData.onChunkLoaded(x, z);
    }
}
