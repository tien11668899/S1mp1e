package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.cape.GlassCape;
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
 * {@link GlassCape}: this frame's camera at {@code WorldRenderer.render} HEAD ({@code positionMatrix} is the camera
 * rotation, as in {@code TntCameraMixin}); the cape itself at TAIL, after the frame graph has drawn the whole world (so
 * the glass can bend the finished frame, the player's body included) and before the hand and the GUI.
 */
@Mixin(WorldRenderer.class)
public abstract class GlassCapeMixin {
    private static final String RENDER = "render(Lnet/minecraft/client/util/ObjectAllocator;Lnet/minecraft/client/render/RenderTickCounter;ZLnet/minecraft/client/render/Camera;Lnet/minecraft/client/render/GameRenderer;Lnet/minecraft/client/render/LightmapTextureManager;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V";

    @Inject(method = RENDER, at = @At("HEAD"))
    private void s1mp1e$glassCapeCamera(net.minecraft.client.util.ObjectAllocator allocator, RenderTickCounter tickCounter,
                                        boolean renderBlockOutline, Camera camera, GameRenderer gameRenderer,
                                        net.minecraft.client.render.LightmapTextureManager lightmap,
                                        Matrix4f positionMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
        GlassCape.camera(projectionMatrix, positionMatrix, camera.getPos());
    }

    @Inject(method = RENDER, at = @At("TAIL"))
    private void s1mp1e$glassCape(net.minecraft.client.util.ObjectAllocator allocator, RenderTickCounter tickCounter,
                                  boolean renderBlockOutline, Camera camera, GameRenderer gameRenderer,
                                  net.minecraft.client.render.LightmapTextureManager lightmap,
                                  Matrix4f positionMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
        GlassCape.render();
    }
}
