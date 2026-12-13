package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.sodium.IndexedVertexBuffer;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.builder.ChunkMeshBufferBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * S1mp1e Real：實心地形的本地索引（{@link dev.s1mp1e.client.real.sodium.IndexedOpaque}）——去重是在頂點緩衝原地做的，
 * 做完把頂點數縮成去重後的數量（{@link IndexedVertexBuffer}）。Sodium 0.9.2+mc26.3（javap）：{@code private int vertexCount}；
 * 下一個區塊 {@code start(int)} 會把它歸零。不碰 {@code buffer}（java.lang.foreign.MemorySegment 在 --release 21 是預覽 API），
 * 位址從公開的 {@code slice()} 拿。
 */
@Mixin(value = ChunkMeshBufferBuilder.class, remap = false)
public abstract class RealSodiumIndexedVertexBufferMixin implements IndexedVertexBuffer {
    @Shadow
    private int vertexCount;

    @Override
    public void s1mp1e$truncate(int count) {
        if (count < 0 || count > this.vertexCount) {
            throw new IllegalArgumentException("truncate to " + count + " of " + this.vertexCount + " vertices");
        }
        this.vertexCount = count;
    }
}
