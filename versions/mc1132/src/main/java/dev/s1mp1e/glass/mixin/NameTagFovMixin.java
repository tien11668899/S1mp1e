package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.NameTagFont;
import net.minecraft.class_4218;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Records the vertical FOV of the world projection for {@link NameTagFont}, which needs it to know how big a name tag
 * is drawn on screen. 1.13.2 (javap, legacy yarn): {@code class_4218.method_19086(F)V} (applyCameraTransformations)
 * loads the world projection with {@code Matrix4f.method_19642(method_19062(tickDelta, true), aspect, 0.05, far)}
 * (perspective of getFov) before {@code method_19074} (renderCenter) draws the world and its name tags. The FOV passes
 * through unchanged, after every getFov hook (zoom, steady FOV) has had its say.
 * The same point starts the Glass name tags' frame ({@code NameTagGlass.beginFrame}).
 */
@Mixin(class_4218.class)
public abstract class NameTagFovMixin {
    @ModifyArg(method = "method_19086(F)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/util/math/Matrix4f;method_19642(DFFF)Lnet/minecraft/client/util/math/Matrix4f;"),
            index = 0)
    private double s1mp1e$nameTagFov(double fov) {
        NameTagFont.setFov(fov);
        dev.s1mp1e.client.gui.NameTagGlass.beginFrame();   // the world frame starts: drop tags no HUD pass drew
        return fov;
    }
}
