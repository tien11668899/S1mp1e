package dev.s1mp1e.client.realmixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.s1mp1e.client.real.RealFar;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 有遠景地形（RealFar）時，Sodium 只畫到「真實地形距離」為止：再遠的由遠景的高度圖接手，三角形少很多。
 * 兩個地方讀視距（建立渲染器、每幀檢查是不是變了要重建），一起改才不會一直重建。
 */
@Mixin(value = SodiumWorldRenderer.class, remap = false)
public abstract class RealSodiumDistanceMixin {
    @ModifyExpressionValue(method = {"setupTerrain", "initRenderer"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Options;getEffectiveRenderDistance()I", remap = false))
    private int s1mp1e$realTerrainDistance(int rd) {
        return RealFar.capDistance(rd);
    }
}
