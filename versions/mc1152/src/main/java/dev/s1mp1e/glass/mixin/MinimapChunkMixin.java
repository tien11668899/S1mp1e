package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.minimap.MinimapData;
import net.minecraft.client.world.ClientChunkManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.PacketByteBuf;
import net.minecraft.world.biome.source.BiomeArray;
import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Minimap (1.15.2): every chunk packet, full or partial, lands in {@code ClientChunkManager.loadChunkFromPacket}; once
 * it returns, the chunk's sections and heightmaps are in place, so queue its tile. One boolean check when the minimap is
 * off. (1.15.2 signature: no trailing "complete" flag, {@code util.PacketByteBuf}, {@code CompoundTag}.)
 */
@Mixin(ClientChunkManager.class)
public class MinimapChunkMixin {

    @Inject(method = "loadChunkFromPacket", at = @At("RETURN"))
    private void s1mp1e$minimapChunk(int x, int z, BiomeArray biomes, PacketByteBuf buf, CompoundTag tag,
                                     int verticalStripBitmask, CallbackInfoReturnable<WorldChunk> cir) {
        if (MinimapData.active && cir.getReturnValue() != null) MinimapData.onChunkLoaded(x, z);
    }
}
