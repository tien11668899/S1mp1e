package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.NameTagGlass;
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
 * Glass name tags ({@link NameTagGlass}): {@code WorldRenderer.render(MatrixStack, F, J, Z, Camera, GameRenderer,
 * LightmapTextureManager, Matrix4f)} gets this frame's world projection as its last argument (1.15.2, javap; the
 * camera rotation is already on the matrix stack, so the label poses carry it). Stored at HEAD, before any label is
 * drawn, together with a reset of last frame's tags.
 */
@Mixin(WorldRenderer.class)
public abstract class NameTagProjectionMixin {
    @Inject(method = "render(Lnet/minecraft/client/util/math/MatrixStack;FJZLnet/minecraft/client/render/Camera;Lnet/minecraft/client/render/GameRenderer;Lnet/minecraft/client/render/LightmapTextureManager;Lnet/minecraft/client/util/math/Matrix4f;)V",
            at = @At("HEAD"))
    private void s1mp1e$nameTagProjection(MatrixStack matrices, float tickDelta, long limitTime, boolean renderBlockOutline,
                                          Camera camera, GameRenderer gameRenderer, LightmapTextureManager lightmap,
                                          Matrix4f projection, CallbackInfo ci) {
        NameTagGlass.beginFrame(projection);
    }
}
