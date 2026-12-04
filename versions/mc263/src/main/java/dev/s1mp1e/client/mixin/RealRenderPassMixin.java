package dev.s1mp1e.client.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import dev.s1mp1e.client.real.Real;
import dev.s1mp1e.client.real.RealPipelines;
import java.util.List;
import java.util.Optional;
import org.joml.Vector4fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * S1mp1e Real：世界畫進 RGBA16F 緩衝時，原版 RGBA8 格式的管線在這裡換成 HDR 複本（{@link RealPipelines#adapt}），
 * 不然 RenderPearl 的檢查會因為「附件格式和管線格式不符」直接拋例外（Vulkan 的管線在編譯時就固定了附件格式）。
 * 沒接手時（{@link Real#inLevel} 為 false）只多一個布林判斷。
 */
@Mixin(FrontendRenderPass.class)
public abstract class RealRenderPassMixin {
    @Shadow @Final private List<RenderPassDescriptor.Attachment<Optional<Vector4fc>>> colorAttachments;

    @ModifyVariable(method = "setPipeline", at = @At("HEAD"), argsOnly = true)
    private CompiledRenderPipeline s1mp1e$realAdapt(CompiledRenderPipeline pipeline) {
        if (Real.entityShadowPass) {
            // 實體的影子（Real.drawEntityShadows）：只有深度的 pass，每個管線都換成只寫深度的版本（不投影子的換成什麼都不畫的）
            CompiledRenderPipeline sh = RealPipelines.entityShadow(pipeline);
            if (sh == null) throw new IllegalStateException("s1mp1e real: no entity shadow copy of " + pipeline);
            return sh;
        }
        if (!Real.inLevel) {
            // 第一人稱的手（世界畫完、色調映射之後，畫在 8 位元的主畫面上）：原版的實體著色器換成我們的光照 + 曝光 + AgX
            if (!Real.handPass) return pipeline;
            CompiledRenderPipeline hand = RealPipelines.adaptHand(pipeline);
            if (hand != pipeline) Real.bindForVanilla((RenderPass) (Object) this);
            return hand;
        }
        CompiledRenderPipeline adapted = RealPipelines.adapt(pipeline, this.colorAttachments);
        if (Real.entityPrepass != 0) {
            // 生物的深度預先 pass：第一遍打光的不透明實體換成只寫深度的複本、其他的繪製丟掉；第二遍打光的實體換成 EQUAL 的複本
            CompiledRenderPipeline e = RealPipelines.entityPrepass(adapted, Real.entityPrepass);
            Real.entityPrepassSkip = e == null;
            if (e != null && e != adapted) {
                Real.bindForVanilla((RenderPass) (Object) this);
                return e;
            }
        }
        // HDR 複本要讀曝光（把原版的顏色換算成場景亮度）：設在這個 pass 上，換上管線時一起綁定
        if (adapted != pipeline) Real.bindForVanilla((RenderPass) (Object) this);
        return adapted;
    }
}
