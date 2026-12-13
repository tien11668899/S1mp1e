package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.Lod;
import net.caffeinemc.mods.sodium.client.render.model.AbstractBlockRenderContext;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * S1mp1e Real：遠景簡化（{@link Lod}）的樹葉面剔除——遠景區塊裡，樹葉和樹葉相鄰的面都不畫（原版快速樹葉的剔除；
 * 原版那個開關是全域的 LeavesBlock.setCutoutLeaves，這裡只對遠景的區塊）；中景區塊只剔除樹冠深處的面
 * （鄰居是葉子、再過去一格也是葉子或實心方塊）。
 */
@Mixin(value = AbstractBlockRenderContext.class, remap = false)
public abstract class RealSodiumLodCullMixin {
    @Shadow protected BlockAndTintGetter level;
    @Shadow protected BlockState state;
    @Shadow protected BlockPos pos;

    @Inject(method = "shouldDrawSide", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$lodLeafCull(Direction dir, CallbackInfoReturnable<Boolean> cir) {
        if (this.state == null || this.level == null) return;
        boolean far = Lod.taskFar();
        if (!far && !Lod.taskMid()) return;
        if (!Lod.isLeaves(this.state)) return;
        BlockPos n = this.pos.relative(dir);
        if (!Lod.isLeaves(this.level.getBlockState(n))) return;
        if (far) {
            cir.setReturnValue(false);
            return;
        }
        // 中景：再過去一格也是葉子或實心方塊，這一面在樹冠深處（隔著兩層葉子才看得到）
        BlockState beyond = this.level.getBlockState(n.relative(dir));
        if (Lod.isLeaves(beyond) || beyond.isSolidRender()) cir.setReturnValue(false);
    }
}
