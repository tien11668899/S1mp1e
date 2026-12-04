package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.NameTagFont;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Records the vertical FOV of the world projection for {@link NameTagFont}, which needs it to know how big a name tag
 * is drawn on screen. 1.14.4 (javap): {@code applyCameraTransformations(F)V} loads the world projection with
 * {@code GlStateManager.multMatrix(Matrix4f.method_4929(getFov(camera, tickDelta, true), aspect, 0.05, far))} before
 * renderCenter draws the world and its name tags (the sky and cloud passes rebuild it with the same FOV). The FOV
 * passes through unchanged, after every getFov hook (zoom, steady FOV) has had its say.
 */
@Mixin(GameRenderer.class)
public abstract class NameTagFovMixin {
    @ModifyArg(method = "applyCameraTransformations(F)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/util/math/Matrix4f;method_4929(DFFF)Lnet/minecraft/client/util/math/Matrix4f;"),
            index = 0)
    private double s1mp1e$nameTagFov(double fov) {
        NameTagFont.setFov(fov);
        dev.s1mp1e.client.gui.NameTagGlass.beginFrame();   // the world frame starts: drop tags no HUD pass drew
        return fov;
    }
}
