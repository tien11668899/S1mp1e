package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import dev.s1mp1e.client.cape.GlassCape;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link GlassCape}: this frame's camera at {@code LevelRenderer.renderLevel} HEAD; the cape itself at TAIL, after the
 * frame graph has drawn the whole world (so the glass can bend the finished frame, the player's body included) and
 * before the hand, the post effects and the GUI.
 */
@Mixin(LevelRenderer.class)
public abstract class GlassCapeMixin {
    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void s1mp1e$glassCapeCamera(GraphicsResourceAllocator alloc, DeltaTracker delta, boolean renderBlockOutline,
                                        Camera camera, Matrix4f frustumMatrix, Matrix4f projectionMatrix,
                                        Matrix4f cullingProjection, GpuBufferSlice fogBuffer, Vector4f fogColor, boolean sky,
                                        CallbackInfo ci) {
        GlassCape.camera(projectionMatrix, frustumMatrix, camera.position());
    }

    @Inject(method = "renderLevel", at = @At("TAIL"))
    private void s1mp1e$glassCape(GraphicsResourceAllocator alloc, DeltaTracker delta, boolean renderBlockOutline,
                                  Camera camera, Matrix4f frustumMatrix, Matrix4f projectionMatrix,
                                  Matrix4f cullingProjection, GpuBufferSlice fogBuffer, Vector4f fogColor, boolean sky,
                                  CallbackInfo ci) {
        GlassCape.render();
    }
}
