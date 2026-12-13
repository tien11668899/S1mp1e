package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.commands.RenderPass;
import dev.s1mp1e.client.real.Real;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * S1mp1e Real：生物的深度預先 pass。主 pass 裡原版畫實體的那一段（LevelRenderer.executeSolid 裡的
 * PreparedFrame.executeSolid）連續跑兩遍：第一遍（Real.entityPrepass = 1）打光的不透明實體只做 alpha 測試、寫深度，其他的
 * 繪製丟掉；第二遍（2）打光的實體在深度相等的像素打光（EQUAL、不寫深度），其他照常畫。見 {@link Real#entityPrepassWanted}。
 */
@Mixin(LevelRenderer.class)
public abstract class RealEntityPrepassMixin {
    @WrapOperation(method = "executeSolid", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;executeSolid(Lcom/mojang/renderpearl/api/commands/RenderPass;)V"),
            require = 0)
    private void s1mp1e$entityPrepass(FeatureRenderDispatcher.PreparedFrame frame, RenderPass pass, Operation<Void> original) {
        if (!Real.entityPrepassWanted()) {
            original.call(frame, pass);
            return;
        }
        try {
            Real.entityPrepass = 1;
            original.call(frame, pass);
        } catch (Throwable t) {
            // 第一遍出錯：關掉預先 pass，照原版畫一遍（第一遍已經寫進去的深度和原版的一樣，不影響）
            Real.entityPrepass = 0;
            Real.entityPrepassSkip = false;
            Real.entityPrepassFailed(t);
            original.call(frame, pass);
            return;
        }
        Real.entityPrepass = 2;
        Real.entityPrepassSkip = false;
        try {
            original.call(frame, pass);
        } finally {
            Real.entityPrepass = 0;
            Real.entityPrepassSkip = false;
        }
    }
}
