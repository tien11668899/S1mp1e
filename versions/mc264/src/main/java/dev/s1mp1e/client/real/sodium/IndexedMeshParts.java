package dev.s1mp1e.client.real.sodium;

import net.caffeinemc.mods.sodium.client.util.NativeBuffer;

/**
 * S1mp1e Real：Sodium 的 BuiltSectionMeshParts（一個區塊、一個 pass 建好的網格）身上帶的實心索引
 * （{@code realmixin.RealSodiumIndexedMeshPartsMixin} 加上去的欄位；見 {@link IndexedOpaque}）。
 */
public interface IndexedMeshParts {
    /** u32 索引（以區塊第一個頂點為 0，照 slot 順序接好）；null = 沒有索引（沒建，或有頂點但沒有完整的四邊形）。 */
    NativeBuffer s1mp1e$indexData();

    /** 每個 slot 的索引數（slot 順序 = getVertexSegments() 的順序，7 個）；沒建時是 null。 */
    int[] s1mp1e$elementCounts();

    /** finishMesh 做完了（索引數可能全是 0）。打開時實心的網格一定要是 true。 */
    boolean s1mp1e$indexed();

    void s1mp1e$setIndexData(NativeBuffer data, int[] elementCounts);

    /** 放掉索引的原生記憶體（ChunkBuildOutput.destroy；可以呼叫兩次）。 */
    void s1mp1e$freeIndexData();
}
