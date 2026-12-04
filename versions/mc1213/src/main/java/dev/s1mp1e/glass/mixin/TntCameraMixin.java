package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.TntCountdown;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.render.WorldRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link TntCountdown}: this frame's camera, so the HUD stage can place the labels over the world. 1.21.2-1.21.3 (as
 * {@code NameTagProjectionMixin}): {@code positionMatrix} is the camera rotation entity poses are relative to.
 */
@Mixin(WorldRenderer.class)
public abstract class TntCameraMixin {
    @Inject(
        method = "render(Lnet/minecraft/client/util/ObjectAllocator;Lnet/minecraft/client/render/RenderTickCounter;ZLnet/minecraft/client/render/Camera;Lnet/minecraft/client/render/GameRenderer;Lnet/minecraft/client/render/LightmapTextureManager;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
        at = @At("HEAD")
    )
    private void s1mp1e$tntCamera(net.minecraft.client.util.ObjectAllocator allocator, RenderTickCounter tickCounter,
                                  boolean renderBlockOutline, Camera camera, GameRenderer gameRenderer,
                                  net.minecraft.client.render.LightmapTextureManager lightmap,
                                  Matrix4f positionMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
        TntCountdown.camera(projectionMatrix, positionMatrix, camera.getPos());
    }
}
