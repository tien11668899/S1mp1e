package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import dev.s1mp1e.client.gui.TntCountdown;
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
 * {@link TntCountdown}: this frame's camera, so the HUD stage can place the labels over the world. 1.21.6-1.21.8
 * (javap): {@code renderLevel(alloc, delta, outline, camera, frustumMatrix, projectionMatrix, fog, fogColor, sky)};
 * {@code frustumMatrix} is the camera rotation (see {@code NameTagProjectionMixin}).
 */
@Mixin(LevelRenderer.class)
public abstract class TntCameraMixin {
    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void s1mp1e$tntCamera(GraphicsResourceAllocator alloc, DeltaTracker delta, boolean renderBlockOutline,
                                  Camera camera, Matrix4f frustumMatrix, Matrix4f projectionMatrix,
                                  GpuBufferSlice fogBuffer, Vector4f fogColor, boolean sky, CallbackInfo ci) {
        TntCountdown.camera(projectionMatrix, frustumMatrix, camera.position());
    }
}
