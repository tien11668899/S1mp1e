package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.minimap.MinimapData;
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
 * Minimap (1.16.5): every chunk packet, full or partial, lands in {@code ClientChunkManager.loadChunkFromPacket}; once
 * it returns, the chunk's sections and heightmaps are in place, so queue its tile. One boolean check when the minimap is
 * off.
 */
@Mixin(ClientChunkManager.class)
public class MinimapChunkMixin {

    @Inject(method = "loadChunkFromPacket", at = @At("RETURN"))
    private void s1mp1e$minimapChunk(int x, int z, BiomeArray biomes, PacketByteBuf buf, NbtCompound tag,
                                     int verticalStripBitmask, boolean complete, CallbackInfoReturnable<WorldChunk> cir) {
        if (MinimapData.active && cir.getReturnValue() != null) MinimapData.onChunkLoaded(x, z);
    }
}
