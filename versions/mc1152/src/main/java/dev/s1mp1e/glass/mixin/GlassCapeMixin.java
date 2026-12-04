package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.cape.GlassCape;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.util.math.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link GlassCape}: this frame's camera at {@code WorldRenderer.render} HEAD (1.15.2, as 1.17.1: the camera rotation is the
 * MatrixStack it is handed, as in {@code TntCameraMixin}); the cape itself at TAIL, after the whole world (and the
 * transparency pass) has been drawn, so the glass can bend the finished frame, the player's body included, and before
 * the hand and the GUI.
 */
@Mixin(WorldRenderer.class)
public abstract class GlassCapeMixin {
    private static final String RENDER = "render(Lnet/minecraft/client/util/math/MatrixStack;FJZLnet/minecraft/client/render/Camera;Lnet/minecraft/client/render/GameRenderer;Lnet/minecraft/client/render/LightmapTextureManager;Lnet/minecraft/client/util/math/Matrix4f;)V";

    @Inject(method = RENDER, at = @At("HEAD"))
    private void s1mp1e$glassCapeCamera(MatrixStack matrices, float tickDelta, long limitTime, boolean renderBlockOutline,
                                        Camera camera, GameRenderer gameRenderer, LightmapTextureManager lightmap,
                                        Matrix4f projectionMatrix, CallbackInfo ci) {
        GlassCape.camera(projectionMatrix, matrices.peek().getModel(), camera.getPos());
    }

    @Inject(method = RENDER, at = @At("TAIL"))
    private void s1mp1e$glassCape(MatrixStack matrices, float tickDelta, long limitTime, boolean renderBlockOutline,
                                  Camera camera, GameRenderer gameRenderer, LightmapTextureManager lightmap,
                                  Matrix4f projectionMatrix, CallbackInfo ci) {
        GlassCape.render();
    }
}
