package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.sodium.IndexedMeshParts;
import net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionMeshParts;
import net.caffeinemc.mods.sodium.client.util.NativeBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * S1mp1e Real：實心地形的本地索引（{@link dev.s1mp1e.client.real.sodium.IndexedOpaque}）——建好的網格身上帶著它的索引
 * （B2，{@link IndexedMeshParts}）。建網格的執行緒寫、渲染執行緒上傳後由 ChunkBuildOutput.destroy 放掉
 * （RealSodiumIndexedOutputMixin；和 Sodium 自己的頂點 NativeBuffer 同一個時間點）。
 */
@Mixin(value = BuiltSectionMeshParts.class, remap = false)
public abstract class RealSodiumIndexedMeshPartsMixin implements IndexedMeshParts {
    @Unique
    private NativeBuffer s1mp1e$indexBuffer;
    @Unique
    private int[] s1mp1e$elements;
    @Unique
    private boolean s1mp1e$hasIndices;

    @Override
    public NativeBuffer s1mp1e$indexData() {
        return this.s1mp1e$indexBuffer;
    }

    @Override
    public int[] s1mp1e$elementCounts() {
        return this.s1mp1e$elements;
    }

    @Override
    public boolean s1mp1e$indexed() {
        return this.s1mp1e$hasIndices;
    }

    @Override
    public void s1mp1e$setIndexData(NativeBuffer data, int[] elementCounts) {
        this.s1mp1e$freeIndexData();
        this.s1mp1e$indexBuffer = data;
        this.s1mp1e$elements = elementCounts;
        this.s1mp1e$hasIndices = true;
    }

    @Override
    public void s1mp1e$freeIndexData() {
        NativeBuffer b = this.s1mp1e$indexBuffer;
        this.s1mp1e$indexBuffer = null;
        if (b != null) b.free();
    }
}
