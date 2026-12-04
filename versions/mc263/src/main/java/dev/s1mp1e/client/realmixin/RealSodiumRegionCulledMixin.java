package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.sodium.CulledRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** 遮擋剔除：每個區域自己帶著被剔除區塊的紀錄（{@link CulledRegion}），不必每幀用區域座標查表。 */
@Mixin(value = RenderRegion.class, remap = false)
public class RealSodiumRegionCulledMixin implements CulledRegion {
    /** [世代號 << 32 | 幀號, 整個區域被剔除(1/0), 256 個區塊的位元 x4]。 */
    @Unique
    private final long[] s1mp1e$culledBits = new long[6];

    @Override
    public long[] s1mp1e$culled() {
        return s1mp1e$culledBits;
    }
}
