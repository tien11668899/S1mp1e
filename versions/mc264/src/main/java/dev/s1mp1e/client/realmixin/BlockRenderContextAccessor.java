package dev.s1mp1e.client.realmixin;

import net.caffeinemc.mods.sodium.client.render.model.AbstractBlockRenderContext;
import net.caffeinemc.mods.sodium.client.world.LevelSlice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 遠景的海帶（RealSodiumLodBlockMixin）：Sodium 畫方塊時用的方塊副本，查上面幾格還是不是水。 */
@Mixin(value = AbstractBlockRenderContext.class, remap = false)
public interface BlockRenderContextAccessor {
    @Accessor("slice")
    LevelSlice s1mp1e$slice();
}
