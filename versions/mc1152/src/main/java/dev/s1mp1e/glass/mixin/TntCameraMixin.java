package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.TntCountdown;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.util.math.Matrix4f;
import net.minecraft.client.util.math.MatrixStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link TntCountdown}: this frame's camera, so the HUD stage can place the labels over the world. 1.15.2 (as
 * {@code NameTagProjectionMixin}): the camera's pitch and yaw are on the {@code MatrixStack} handed to
 * {@code WorldRenderer.render}, and the last argument is the projection.
 */
@Mixin(WorldRenderer.class)
public abstract class TntCameraMixin {
    @Inject(method = "render(Lnet/minecraft/client/util/math/MatrixStack;FJZLnet/minecraft/client/render/Camera;Lnet/minecraft/client/render/GameRenderer;Lnet/minecraft/client/render/LightmapTextureManager;Lnet/minecraft/client/util/math/Matrix4f;)V",
            at = @At("HEAD"))
    private void s1mp1e$tntCamera(MatrixStack matrices, float tickDelta, long limitTime, boolean renderBlockOutline,
                                  Camera camera, GameRenderer gameRenderer, LightmapTextureManager lightmap,
                                  Matrix4f projection, CallbackInfo ci) {
        TntCountdown.camera(projection, matrices.peek().getModel(), camera.getPos());
    }
}
