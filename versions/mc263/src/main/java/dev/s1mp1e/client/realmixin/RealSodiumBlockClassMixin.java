package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.RealBlockClass;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** S1mp1e Real：Sodium 建區塊網格時，記下這條執行緒正在畫哪一個方塊（{@link RealBlockClass}）。 */
@Mixin(value = BlockRenderer.class, remap = false)
public abstract class RealSodiumBlockClassMixin {
    @Inject(method = "renderModel", at = @At("HEAD"))
    private void s1mp1e$realClassBegin(BlockStateModel model, BlockState state, BlockPos pos, BlockPos origin, CallbackInfo ci) {
        RealBlockClass.beginBlock(state);
    }

    @Inject(method = "renderModel", at = @At("RETURN"))
    private void s1mp1e$realClassEnd(BlockStateModel model, BlockState state, BlockPos pos, BlockPos origin, CallbackInfo ci) {
        RealBlockClass.end();
    }
}
