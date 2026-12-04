package dev.s1mp1e.client.realmixin;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dev.s1mp1e.client.real.Real;
import net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * S1mp1e Real：Sodium 每畫一層地形前都會向 {@code compileProgram} 要管線；我們接手的那幾幀，換成同樣設定、
 * 但用我們的光照著色器、輸出 HDR 的版本（{@link Real#terrainPipeline}）。Sodium 0.9.2+mc26.3（javap）。
 */
@Mixin(value = ShaderChunkRenderer.class, remap = false)
public abstract class RealSodiumProgramMixin {
    @Inject(method = "compileProgram", at = @At("RETURN"), cancellable = true)
    private void s1mp1e$realTerrain(TerrainRenderPass pass, OitStage stage, CallbackInfoReturnable<RenderPipeline> cir) {
        if (Real.inLevel) {
            // 體素磚的管線照 Sodium 實心那一層的設定做（bricks.Bricks）
            if (!pass.isTranslucent() && !pass.supportsFragmentDiscard()) dev.s1mp1e.client.real.bricks.Bricks.sodiumSolid = cir.getReturnValue();
            RenderPipeline mine = Real.terrainPipeline(cir.getReturnValue(), pass.isTranslucent());
            if (mine != null) cir.setReturnValue(mine);
        }
    }
}
