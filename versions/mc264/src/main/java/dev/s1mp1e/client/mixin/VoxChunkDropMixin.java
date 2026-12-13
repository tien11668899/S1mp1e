package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.real.vox.VoxFar;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e 體素遠景：區塊要被卸載之前再記一次（玩家在這裡蓋的、挖的東西，走遠之後遠景照樣看得到）。
 * 載入時記錄的掛鉤在 {@link MinimapChunkMixin}。
 */
@Mixin(ClientChunkCache.class)
public class VoxChunkDropMixin {
    @Inject(method = "drop(Lnet/minecraft/world/level/ChunkPos;)V", at = @At("HEAD"))
    private void s1mp1e$voxDrop(ChunkPos pos, CallbackInfo ci) {
        VoxFar.onChunkDropped(pos.x(), pos.z());
    }
}
