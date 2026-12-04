package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.sodium.TerrainMerge;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.Material;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.builder.ChunkMeshBufferBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.caffeinemc.mods.sodium.client.render.model.MutableQuadViewImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * S1mp1e Real：實心地形的貪婪合併（{@link TerrainMerge}）。BlockRenderer.bufferQuad 把填好的四個頂點推進頂點緩衝時，
 * 可以合併的整格面先記下來不寫；區塊建完時由 {@link TerrainMerge#flush}（RealSodiumMeshTaskMixin）合併後寫出
 * （Sodium 0.9.2+mc26.3，javap：bufferQuad 只在不透明、或半透明排序不收的時候呼叫 push）。
 */
@Mixin(value = BlockRenderer.class, remap = false)
public abstract class RealSodiumTerrainMergeMixin {
    @Redirect(method = "bufferQuad", at = @At(value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/builder/ChunkMeshBufferBuilder;push([Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;I)V"))
    private void s1mp1e$mergeTerrain(ChunkMeshBufferBuilder buf, ChunkVertexEncoder.Vertex[] verts, int bits,
                                     MutableQuadViewImpl quad, float[] brightness, Material material) {
        if (!TerrainMerge.record(buf, verts, bits, material, quad.normalFace())) {
            // 鏤空的樹葉、草：調貼圖座標讓共同的角一模一樣（cutout 的共用頂點，CutoutShare）
            dev.s1mp1e.client.real.sodium.CutoutShare.apply(buf, verts, material, quad.normalFace());
            buf.push(verts, bits);
        }
    }
}
