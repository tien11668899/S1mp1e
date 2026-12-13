package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.RealBlockClass;
import net.caffeinemc.mods.sodium.client.model.color.ColorProvider;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.buffers.ChunkModelBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.DefaultFluidRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.Material;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.TranslucentGeometryCollector;
import net.caffeinemc.mods.sodium.client.world.LevelSlice;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** S1mp1e Real：Sodium 畫流體（水、岩漿）時，記下這條執行緒正在畫哪一種流體（{@link RealBlockClass}）。 */
@Mixin(value = DefaultFluidRenderer.class, remap = false)
public abstract class RealSodiumFluidClassMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void s1mp1e$realFluidBegin(LevelSlice level, BlockState block, FluidState fluid, BlockPos pos, BlockPos origin,
                                       TranslucentGeometryCollector collector, ChunkModelBuilder builder, Material material,
                                       ColorProvider<FluidState> colors, FluidModel model, CallbackInfo ci) {
        RealBlockClass.beginFluid(fluid, level, pos);   // 瀑布離頂端第幾格、瀑布底下的那一池（往上、周圍看幾格）
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void s1mp1e$realFluidEnd(LevelSlice level, BlockState block, FluidState fluid, BlockPos pos, BlockPos origin,
                                     TranslucentGeometryCollector collector, ChunkModelBuilder builder, Material material,
                                     ColorProvider<FluidState> colors, FluidModel model, CallbackInfo ci) {
        RealBlockClass.end();
    }
}
