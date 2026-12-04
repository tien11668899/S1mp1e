package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.TntCountdown;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link TntCountdown}: this frame's camera, so the HUD stage can place the labels over the world. The
 * {@code MatrixStack} handed to {@code WorldRenderer.render} holds the camera rotation (GameRenderer.renderWorld rotates
 * a fresh stack by pitch and yaw + 180 first) and the last argument is the projection with view bobbing.
 */
@Mixin(WorldRenderer.class)
public abstract class TntCameraMixin {
    @Inject(
        method = "render(Lnet/minecraft/client/util/math/MatrixStack;FJZLnet/minecraft/client/render/Camera;Lnet/minecraft/client/render/GameRenderer;Lnet/minecraft/client/render/LightmapTextureManager;Lnet/minecraft/util/math/Matrix4f;)V",
        at = @At("HEAD")
    )
    private void s1mp1e$tntCamera(MatrixStack matrices, float tickDelta, long limitTime, boolean renderBlockOutline,
                                  Camera camera, GameRenderer gameRenderer, LightmapTextureManager lightmapTextureManager,
                                  Matrix4f projectionMatrix, CallbackInfo ci) {
        TntCountdown.camera(projectionMatrix, matrices.peek().getPositionMatrix(), camera.getPos());
    }
}
