package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import dev.s1mp1e.client.gui.TntCountdown;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** {@link TntCountdown}: this frame's camera, so the HUD stage can place the labels over the world. */
@Mixin(LevelRenderer.class)
public abstract class TntCameraMixin {
    @Inject(
        method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
        at = @At("HEAD")
    )
    private void s1mp1e$tntCamera(GraphicsResourceAllocator alloc, DeltaTracker delta, boolean renderBlockOutline,
                                  CameraRenderState cam, Matrix4fc projection, GpuBufferSlice fogBuffer,
                                  Vector4f fogColor, boolean sky, CallbackInfo ci) {
        TntCountdown.camera(cam);
    }
}
