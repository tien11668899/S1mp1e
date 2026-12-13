package dev.s1mp1e.client.realmixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.s1mp1e.client.real.Lod;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：遠景簡化（{@link Lod}）在 Sodium 畫方塊模型時——遠景的區塊不畫小草叢；樹葉走原版「快速樹葉」的畫法
 * （{@code ModelBlockRenderer.forceOpaque(cutoutLeaves = false, …)} → 實心材質，不做透明度測試）。Sodium 0.9.2+mc26.3（javap）。
 */
@Mixin(value = BlockRenderer.class, remap = false)
public abstract class RealSodiumLodBlockMixin {
    @org.spongepowered.asm.mixin.Unique
    private final BlockPos.MutableBlockPos s1mp1e$kelpPos = new BlockPos.MutableBlockPos();

    @Inject(method = "renderModel", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$lodSkipGrass(BlockStateModel model, BlockState state, BlockPos pos, BlockPos origin, CallbackInfo ci) {
        if (!Lod.taskFar()) return;
        if (Lod.isGrassy(state)) {
            ci.cancel();
            return;
        }
        // 遠景的海帶：只畫離水面 KELP_DEPTH 格以內的（上面那麼多格還是水就不畫）。測試世界 2/3 是海，遠景 cutout 的三角形
        // 大半是海帶（一根 10 格 40 個四邊形）；深處的海帶從水面上看本來就被水吸收掉（A/B 探測：全拿掉 −0.21 ms）
        int mode = Lod.kelpMode;
        if (mode != 0 && Lod.isKelp(state)) {
            if (mode == 2) {
                ci.cancel();
                return;
            }
            net.caffeinemc.mods.sodium.client.world.LevelSlice slice = ((BlockRenderContextAccessor) (Object) this).s1mp1e$slice();
            if (slice != null && !slice.getBlockState(s1mp1e$kelpPos.set(pos.getX(), pos.getY() + Lod.KELP_DEPTH, pos.getZ())).getFluidState().isEmpty()) ci.cancel();
        }
    }

    @WrapOperation(method = "renderModel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;forceOpaque(ZLnet/minecraft/world/level/block/state/BlockState;)Z"))
    private boolean s1mp1e$lodFastLeaves(boolean cutoutLeaves, BlockState state, Operation<Boolean> original) {
        return original.call(cutoutLeaves && !Lod.taskFar(), state);
    }
}
