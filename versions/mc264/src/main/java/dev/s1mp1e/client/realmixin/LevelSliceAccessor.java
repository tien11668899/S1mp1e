package dev.s1mp1e.client.realmixin;

import net.caffeinemc.mods.sodium.client.world.LevelSlice;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 遠景簡化第 3 級（Lod3）：Sodium 建網格用的方塊副本（27 個區塊的陣列，這一次建網格專用）。 */
@Mixin(value = LevelSlice.class, remap = false)
public interface LevelSliceAccessor {
    @Accessor("blockArrays")
    BlockState[][] s1mp1e$blockArrays();
}
