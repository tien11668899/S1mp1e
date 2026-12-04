package dev.s1mp1e.glass.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.s1mp1e.client.module.FreelookModule;
import net.minecraft.class_4112;
import net.minecraft.entity.player.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Freelook (1.13.2, javap): {@code class_4112.method_18239()} (Mouse.updateMouse) ends in
 * {@code player.method_15558(dx, dy)} (changeLookDirection, offset 242) with the sensitivity, smooth camera and invert
 * options already applied. While freelook holds the camera, that same delta turns the camera instead and the player's
 * rotation is left exactly as it was.
 */
@Mixin(class_4112.class)
public class FreelookMouseMixin {

    @WrapWithCondition(method = "method_18239",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/entity/player/ClientPlayerEntity;method_15558(DD)V"))
    private boolean s1mp1e$freelookTurn(ClientPlayerEntity player, double dx, double dy) {
        if (!FreelookModule.capturing()) return true;
        FreelookModule.turn(dx, dy);
        return false;
    }
}
