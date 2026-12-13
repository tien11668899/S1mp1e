package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.s1mp1e.client.cape.GlassCape;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link GlassCape}: this frame's camera at {@code LevelRenderer.render} HEAD; the cape itself at TAIL, after the frame
 * graph has drawn the whole world (so the glass can bend the finished frame, the player's body included) and before
 * the hand, the post effects and the GUI.
 */
@Mixin(LevelRenderer.class)
public abstract class GlassCapeMixin {
    private static final String RENDER = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Z)V";

    @Inject(method = RENDER, at = @At("HEAD"))
    private void s1mp1e$glassCapeCamera(GraphicsResourceAllocator alloc, boolean renderBlockOutline, CameraRenderState cam,
                                        GpuBufferSlice fogBuffer, boolean consistentDepth, CallbackInfo ci) {   // 26.4: no fog colour / sky flag
        GlassCape.camera(cam);
    }

    @Inject(method = RENDER, at = @At("TAIL"))
    private void s1mp1e$glassCape(GraphicsResourceAllocator alloc, boolean renderBlockOutline, CameraRenderState cam,
                                  GpuBufferSlice fogBuffer, boolean consistentDepth, CallbackInfo ci) {   // 26.4: no fog colour / sky flag
        GlassCape.render();
    }
}
