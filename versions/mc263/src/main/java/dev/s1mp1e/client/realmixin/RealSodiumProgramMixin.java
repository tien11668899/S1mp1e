package dev.s1mp1e.client.realmixin;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dev.s1mp1e.client.real.Real;
import net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer;
import com.llamalad7.mixinextras.sugar.Local;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * S1mp1e Real：Sodium 每畫一層地形前都會向 {@code compileProgram} 要管線；我們接手的那幾幀，換成同樣設定、
 * 但用我們的光照著色器、輸出 HDR 的版本（{@link Real#terrainPipeline}）。
 * <p>
 * 參數用 {@code @Local(argsOnly = true)} 照型別拿，不寫死整個參數列：Sodium 0.9.2 是 compileProgram(pass, oitStage)，
 * 0.9.3 多了第三個 ShaderCompilationParameters；寫死兩個參數的版本在 0.9.3 會「Invalid descriptor」整個套不上
 * （地形照 Sodium 自己的著色器畫）。
 */
@Mixin(value = ShaderChunkRenderer.class, remap = false)
public abstract class RealSodiumProgramMixin {
    @Inject(method = "compileProgram", at = @At("RETURN"), cancellable = true)
    private void s1mp1e$realTerrain(CallbackInfoReturnable<RenderPipeline> cir, @Local(argsOnly = true) TerrainRenderPass pass) {
        if (Real.inLevel) {
            // 體素磚的管線照 Sodium 實心那一層的設定做（bricks.Bricks）
            if (!pass.isTranslucent() && !pass.supportsFragmentDiscard()) dev.s1mp1e.client.real.bricks.Bricks.sodiumSolid = cir.getReturnValue();
            RenderPipeline mine = Real.terrainPipeline(cir.getReturnValue(), pass.isTranslucent());
            if (mine != null) cir.setReturnValue(mine);
        }
    }
}
