package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.real.Real;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.ShadowFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：生物腳下原版那塊圓形的影子（「實體陰影」選項）——渲染器這一幀畫了真正的影子（{@link Real#entityShadowsWanted}：
 * 太陽或月亮照出來、形狀跟著身體的）時不畫，不然地上一個人形的影子再疊一塊圓形的灰斑。沒有方向光的時候（地獄、陰影關著）照畫。
 */
@Mixin(ShadowFeatureRenderer.class)
public abstract class RealBlobShadowMixin {
    @Inject(method = "buildGroup", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$realNoBlob(FeatureFrameContext context, java.util.List<ShadowFeatureRenderer.Submit> submits, CallbackInfo ci) {
        if (Real.entityShadowsWanted() && !Real.abOn("noentsh")) ci.cancel();
    }
}
