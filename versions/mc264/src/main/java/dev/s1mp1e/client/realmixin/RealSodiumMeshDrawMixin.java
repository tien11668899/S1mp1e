package dev.s1mp1e.client.realmixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import dev.s1mp1e.client.real.RealMesh;
import dev.s1mp1e.client.real.sodium.IndexedOpaque;
import net.caffeinemc.mods.sodium.client.gpu.device.backend.DrawBackend;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.VKMultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.context.DrawContext;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：實心地形用網格著色器畫（{@link RealMesh}）。Sodium 0.9.2+mc26.3 的 DefaultChunkRenderer.render（javap）：
 * <ul>
 *   <li>換管線（RenderSystem.getCompiledPipeline(activeProgram)）：實心那一層、走區塊自己的索引（IndexedOpaque）、Sodium 用
 *       Vulkan multi-draw 時，換成網格版；</li>
 *   <li>每個區域綁索引、頂點緩衝時，同一個緩衝也設成網格著色器讀的 texel buffer；</li>
 *   <li>每個區域的繪製（MultiDrawBatch.draw）交給 {@link RealMesh#draw}（push constant 的區域偏移 Sodium 已經推了）。</li>
 * </ul>
 */
@Mixin(value = DefaultChunkRenderer.class, remap = false)
public abstract class RealSodiumMeshDrawMixin {
    /** 這一層正在用網格版畫（渲染執行緒）。 */
    @Unique
    private static boolean s1mp1e$mesh;
    /** 這個區域的緩衝超過 texel buffer 的上限（不會發生：上限 512 MB）——這個區域不畫，之後的幀換回頂點著色器。 */
    @Unique
    private static boolean s1mp1e$tooBig;

    @WrapOperation(method = "render", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;getCompiledPipeline(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Subpass;)Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline;"))
    private CompiledRenderPipeline s1mp1e$meshPipeline(RenderPipeline pipeline, com.mojang.renderpearl.api.pipeline.RenderPassLayout.Subpass subpass,
                                                      Operation<CompiledRenderPipeline> original, @Local(argsOnly = true) TerrainRenderPass pass) {
        s1mp1e$mesh = false;
        if (!pass.isTranslucent() && !pass.supportsFragmentDiscard() && DrawBackend.BACKEND == DrawBackend.VK_MULTIDRAW
                && IndexedOpaque.isIndexed(pass) && RealMesh.terrainOn()) {
            try {
                CompiledRenderPipeline twin = RealMesh.compiledTwin(pipeline, subpass);
                if (twin != null) {
                    s1mp1e$mesh = true;
                    return twin;
                }
            } catch (Throwable t) {
                RealMesh.kill("mesh pipeline", t);
            }
        }
        return original.call(pipeline, subpass);
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/commands/RenderPass;setIndexBuffer(Lcom/mojang/renderpearl/api/buffers/GpuBuffer;Lcom/mojang/renderpearl/api/pipeline/IndexType;)V"))
    private void s1mp1e$meshIndex(RenderPass rp, GpuBuffer buffer, IndexType type, Operation<Void> original) {
        original.call(rp, buffer, type);
        if (s1mp1e$mesh) {
            if (!RealMesh.fitsTexel(buffer.size())) {
                s1mp1e$tooBig = true;
                RealMesh.kill("index buffer of " + buffer.size() + " bytes is too big for a texel buffer", null);
                return;
            }
            rp.setUniform("RealMeshIdx", buffer);
        }
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/commands/RenderPass;setVertexBuffer(ILcom/mojang/renderpearl/api/buffers/GpuBufferSlice;)V"))
    private void s1mp1e$meshVertex(RenderPass rp, int slot, GpuBufferSlice slice, Operation<Void> original) {
        original.call(rp, slot, slice);
        if (s1mp1e$mesh) {
            if (!RealMesh.fitsTexel(slice.length())) {
                s1mp1e$tooBig = true;
                RealMesh.kill("vertex buffer of " + slice.length() + " bytes is too big for a texel buffer", null);
                return;
            }
            rp.setUniform("RealMeshVerts", slice);
        }
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/gpu/device/batch/MultiDrawBatch;draw(Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;)V"))
    private void s1mp1e$meshDraw(MultiDrawBatch batch, DrawContext ctx, Operation<Void> original) {
        if (!s1mp1e$mesh) {
            original.call(batch, ctx);
            return;
        }
        // 管線已經是網格版：這一批只能用網格著色器畫（畫不了就跳過這個區域，之後的幀換回頂點著色器）
        if (s1mp1e$tooBig) {
            s1mp1e$tooBig = false;
            return;
        }
        if (batch instanceof VKMultiDrawBatch) {
            try {
                RealMesh.draw(ctx.getPass(), ((VKMultiDrawBatchAccessor) batch).s1mp1e$pCommands(), batch.size);
            } catch (Throwable t) {
                RealMesh.kill("mesh draw", t);
            }
        } else {
            RealMesh.kill("unexpected draw batch " + batch.getClass().getSimpleName(), null);
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void s1mp1e$meshDone(CallbackInfo ci) {
        if (s1mp1e$mesh) RealMesh.frameDone();
        s1mp1e$mesh = false;
    }
}
