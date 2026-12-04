package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import dev.s1mp1e.client.cape.GlassCape;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link GlassCape}: this frame's camera at {@code LevelRenderer.render} HEAD; the cape itself at TAIL, after the frame
 * graph has drawn the whole world (so the glass can bend the finished frame, the player's body included) and before
 * the hand, the post effects and the GUI. 26.2's render takes a DeltaTracker and a projection.
 */
@Mixin(LevelRenderer.class)
public abstract class GlassCapeMixin {
    private static final String RENDER = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V";

    @Inject(method = RENDER, at = @At("HEAD"))
    private void s1mp1e$glassCapeCamera(GraphicsResourceAllocator alloc, DeltaTracker delta, boolean renderBlockOutline,
                                        CameraRenderState cam, Matrix4fc projection, GpuBufferSlice fogBuffer,
                                        Vector4f fogColor, boolean sky, CallbackInfo ci) {
        GlassCape.camera(cam);
    }

    @Inject(method = RENDER, at = @At("TAIL"))
    private void s1mp1e$glassCape(GraphicsResourceAllocator alloc, DeltaTracker delta, boolean renderBlockOutline,
                                  CameraRenderState cam, Matrix4fc projection, GpuBufferSlice fogBuffer,
                                  Vector4f fogColor, boolean sky, CallbackInfo ci) {
        GlassCape.render();
    }
}
