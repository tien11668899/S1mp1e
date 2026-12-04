package dev.s1mp1e.client.real.sodium;

/**
 * S1mp1e Real：Sodium 的 ChunkMeshBufferBuilder（一個面向的頂點緩衝）——去重之後把頂點數縮成去重後的數量
 * （{@code realmixin.RealSodiumIndexedVertexBufferMixin}；見 {@link IndexedOpaque#beginMesh}）。
 */
public interface IndexedVertexBuffer {
    /** 只留前 count 個頂點（0 ≤ count ≤ 目前的頂點數）。 */
    void s1mp1e$truncate(int count);
}
