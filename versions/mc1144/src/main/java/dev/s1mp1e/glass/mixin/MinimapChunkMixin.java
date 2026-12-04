package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.minimap.MinimapData;
import net.minecraft.client.world.ClientChunkManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.PacketByteBuf;
import net.minecraft.world.World;
import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Minimap (1.14.4): every chunk packet, full or partial, lands in {@code ClientChunkManager.loadChunkFromPacket}; once
 * it returns, the chunk's sections and heightmaps are in place, so queue its tile. One boolean check when the minimap is
 * off. (1.14.4 signature: the world comes first, no biome array, a trailing "full chunk" flag.)
 */
@Mixin(ClientChunkManager.class)
public class MinimapChunkMixin {

    @Inject(method = "loadChunkFromPacket", at = @At("RETURN"))
    private void s1mp1e$minimapChunk(World world, int x, int z, PacketByteBuf buf, CompoundTag tag,
                                     int verticalStripBitmask, boolean complete, CallbackInfoReturnable<WorldChunk> cir) {
        if (MinimapData.active && cir.getReturnValue() != null) MinimapData.onChunkLoaded(x, z);
    }
}
