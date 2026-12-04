package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.minimap.MinimapData;
import net.minecraft.util.PacketByteBuf;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ClientChunkProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Minimap (1.13.2): {@code ClientPlayNetworkHandler.onChunkData} hands every chunk packet, full or partial, to the
 * unmapped {@code ClientChunkProvider.method_18954(x, z, buf, sectionMask, full)} (Legacy yarn build 604), which reads
 * the sections into the chunk ({@code Chunk.method_3895}, which ends with {@code generateHeightmap}) and returns it. Once
 * it returns the chunk is readable, so queue its tile. One boolean check when the minimap is off.
 */
@Mixin(ClientChunkProvider.class)
public class MinimapChunkMixin {

    @Inject(method = "method_18954", at = @At("RETURN"))
    private void s1mp1e$minimapChunk(int x, int z, PacketByteBuf buf, int sectionMask, boolean full,
                                     CallbackInfoReturnable<Chunk> cir) {
        if (MinimapData.active && cir.getReturnValue() != null) MinimapData.onChunkLoaded(x, z);
    }
}
