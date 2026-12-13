package dev.s1mp1e.client.real.sodium;

/**
 * S1mp1e Real：Sodium 的每個 RenderRegion 身上帶的遮擋剔除紀錄（{@code realmixin.RealSodiumRegionCulledMixin} 加上去的欄位）。
 * 以前放在以區域座標為鍵的 map 裡：每幀每個區域查一兩次，查表（快取失誤）占了渲染執行緒的 5%；直接掛在區域物件上就不必查。
 * 內容見 {@link dev.s1mp1e.client.real.Occlusion#culledEntry(long[])}。
 */
public interface CulledRegion {
    long[] s1mp1e$culled();
}
