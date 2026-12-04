package dev.s1mp1e.glass.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import dev.s1mp1e.client.gui.NameTagFont;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Records the vertical FOV of the world projection for {@link NameTagFont}, which needs it to know how big a name tag
 * is drawn on screen. 1.15.2 (javap): {@code method_22973(Camera, float, boolean)} (getBasicProjectionMatrix) builds
 * the projection with {@code Matrix4f.viewboxMatrix(getFov(camera, tickDelta, changingFov), aspect, 0.05, far)};
 * renderWorld calls it with {@code changingFov = true} before the world (and its name tags) is drawn, renderHand with
 * {@code false}. The FOV passes through unchanged, after every getFov hook (zoom, steady FOV) has had its say.
 */
@Mixin(GameRenderer.class)
public abstract class NameTagFovMixin {
    @ModifyArg(method = "method_22973", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/util/math/Matrix4f;viewboxMatrix(DFFF)Lnet/minecraft/client/util/math/Matrix4f;"),
            index = 0)
    private double s1mp1e$nameTagFov(double fov, @Local(argsOnly = true) boolean changingFov) {
        if (changingFov) NameTagFont.setFov(fov);
        return fov;
    }
}
