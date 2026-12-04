package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.module.FreelookModule;
import net.minecraft.class_4218;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Freelook (1.13.2, javap): there is no Camera object yet. {@code class_4218.method_19084(F)V} (orientCamera, called at
 * the end of applyCameraTransformations) builds the view from the camera entity's {@code yaw} / {@code pitch} and
 * {@code prevYaw} / {@code prevPitch}: the first-person rotations, the third-person rotations and the third-person
 * ray that pulls the camera back (so walls still clip it). For the length of that one call those four fields are set
 * to the freelook angles and put back at its RETURN, the way the 1.8.9 port swaps the reads in its transformCamera, so
 * the third-person camera orbits the player while the player's own rotation, aim and movement never change. Labels
 * and particles keep facing the player's view direction on this version (their orientation is computed elsewhere).
 */
@Mixin(class_4218.class)
public class FreelookCameraMixin {
    @Unique private static Entity s1mp1e$swapped;
    @Unique private static float s1mp1e$yaw, s1mp1e$pitch, s1mp1e$prevYaw, s1mp1e$prevPitch;

    @Inject(method = "method_19084(F)V", at = @At("HEAD"))
    private void s1mp1e$freelookIn(float tickDelta, CallbackInfo ci) {
        FreelookModule.frame();
        if (!FreelookModule.active()) return;
        Entity e = MinecraftClient.getInstance().getCameraEntity();
        if (e == null) return;
        s1mp1e$swapped = e;
        s1mp1e$yaw = e.yaw; s1mp1e$pitch = e.pitch; s1mp1e$prevYaw = e.prevYaw; s1mp1e$prevPitch = e.prevPitch;
        e.yaw = e.prevYaw = FreelookModule.yaw();
        e.pitch = e.prevPitch = FreelookModule.pitch();
    }

    @Inject(method = "method_19084(F)V", at = @At("RETURN"))
    private void s1mp1e$freelookOut(float tickDelta, CallbackInfo ci) {
        Entity e = s1mp1e$swapped;
        if (e == null) return;
        s1mp1e$swapped = null;
        e.yaw = s1mp1e$yaw; e.pitch = s1mp1e$pitch; e.prevYaw = s1mp1e$prevYaw; e.prevPitch = s1mp1e$prevPitch;
    }
}
