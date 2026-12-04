package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.s1mp1e.client.real.Real;
import dev.s1mp1e.client.real.RealLightning;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.LightningBoltRenderer;
import net.minecraft.client.renderer.entity.state.LightningBoltRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** S1mp1e Real：渲染器接手時，閃電畫成細細的、有分枝的放電通道（{@link RealLightning}），不是原版的方柱。 */
@Mixin(LightningBoltRenderer.class)
public abstract class RealLightningRenderMixin {
    @Inject(method = "submit(Lnet/minecraft/client/renderer/entity/state/LightningBoltRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$realBolt(LightningBoltRenderState state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera,
                                 CallbackInfo ci) {
        if (!Real.drawsWorld()) return;
        long seed = state.seed;
        float y = (float) state.y;
        float pixel = 1.6F / Math.max(480, Minecraft.getInstance().getWindow().getHeight());   // 一個像素大約的張角，不必精確
        collector.submitCustomGeometry(poseStack, RenderTypes.lightning(), (pose, buffer) -> RealLightning.emit(pose.pose(), buffer, seed, y, pixel));
        ci.cancel();
    }
}
