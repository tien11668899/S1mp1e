package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.sodium.IndexedMeshParts;
import java.util.Map;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionMeshParts;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：實心地形的本地索引（{@link dev.s1mp1e.client.real.sodium.IndexedOpaque}）——建網格的結果用完（上傳後，
 * 或工作被取消、結果被丟掉）時，Sodium 在 {@code ChunkBuildOutput.destroy()} 放掉每個網格的頂點 NativeBuffer；
 * 索引的 NativeBuffer 跟著一起放（B3）。上傳時資料已經複製進暫存緩衝（BufferArena.tryUpload → StagingBuffer.enqueueCopy）。
 */
@Mixin(value = ChunkBuildOutput.class, remap = false)
public abstract class RealSodiumIndexedOutputMixin {
    @Shadow
    @Final
    public Map<TerrainRenderPass, BuiltSectionMeshParts> meshes;

    @Inject(method = "destroy()V", at = @At("HEAD"))
    private void s1mp1e$freeIndices(CallbackInfo ci) {
        for (BuiltSectionMeshParts mesh : this.meshes.values()) {
            if (mesh != null) ((IndexedMeshParts) mesh).s1mp1e$freeIndexData();
        }
    }
}
