package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.sodium.IndexedOpaque;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.buffers.BakedChunkModelBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionMeshParts;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * S1mp1e Real：實心地形的本地索引（{@link IndexedOpaque}）——建網格這一側（B1、B2）。
 * <ul>
 *   <li>createMesh 開頭：七個面向的頂點緩衝就地去重、算好索引（createMesh 接著照去重後的頂點數配置、複製）；</li>
 *   <li>createMesh 結尾：照它排好的 slot 順序把索引接成一份，掛在回傳的 BuiltSectionMeshParts 上。</li>
 * </ul>
 * Sodium 0.9.2+mc26.3（javap）：{@code createMesh(TerrainRenderPass, int visibleSlices, boolean forceUnassigned,
 * boolean sliceReordering)}，實心是 (…, false, true)：UNASSIGNED、建網格時看得到的面向、看不到的面向。
 * ChunkBuildBuffers 一條建網格執行緒一份，暫存直接掛在它身上。
 */
@Mixin(value = ChunkBuildBuffers.class, remap = false)
public abstract class RealSodiumIndexedBuffersMixin {
    @Shadow
    @Final
    private Reference2ReferenceOpenHashMap<TerrainRenderPass, BakedChunkModelBuilder> builders;

    @Unique
    private final IndexedOpaque.Scratch s1mp1e$indexScratch = new IndexedOpaque.Scratch();

    @Inject(method = "createMesh(Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;IZZ)Lnet/caffeinemc/mods/sodium/client/render/chunk/data/BuiltSectionMeshParts;",
            at = @At("HEAD"))
    private void s1mp1e$dedupVertices(TerrainRenderPass pass, int visibleSlices, boolean forceUnassigned, boolean sliceReordering,
                                      CallbackInfoReturnable<BuiltSectionMeshParts> cir) {
        IndexedOpaque.Scratch s = this.s1mp1e$indexScratch;
        s.reset();   // 上一次中途丟了例外、沒走到結尾的不算
        if (!IndexedOpaque.wantsMesh(pass)) return;
        IndexedOpaque.beginMesh(s, this.builders.get(pass), forceUnassigned);
    }

    @Inject(method = "createMesh(Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;IZZ)Lnet/caffeinemc/mods/sodium/client/render/chunk/data/BuiltSectionMeshParts;",
            at = @At("RETURN"))
    private void s1mp1e$attachIndices(TerrainRenderPass pass, int visibleSlices, boolean forceUnassigned, boolean sliceReordering,
                                      CallbackInfoReturnable<BuiltSectionMeshParts> cir) {
        IndexedOpaque.finishMesh(this.s1mp1e$indexScratch, cir.getReturnValue());
    }
}
