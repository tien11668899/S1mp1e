package dev.s1mp1e.client.mixin;

import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 網格著色器的繪製（{@link dev.s1mp1e.client.real.RealMesh#draw}）要拿到後端（Vulkan）的 render pass。 */
@Mixin(value = FrontendRenderPass.class, remap = false)
public interface FrontendRenderPassAccessor {
    @Accessor("backend")
    RenderPassBackend s1mp1e$backend();
}
