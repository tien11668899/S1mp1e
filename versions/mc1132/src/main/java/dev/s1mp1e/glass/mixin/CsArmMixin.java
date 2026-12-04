package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.knife.CsArm;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * "CS arms everywhere": replaces the vanilla first-person player arm with a CS2 gloved arm. {@code renderRightArm} /
 * {@code renderLeftArm} (1.13.2, javap, legacy yarn 1.13.2+build.604: {@code public void
 * renderRightArm(AbstractClientPlayerEntity)}, called from {@code class_4225.method_19133}) is the single geometry
 * entry every first-person arm goes through (empty hand, maps). Inside that empty-hand window the CS gloved fists are
 * drawn and the player-skin arm is skipped (CsArm then leaves the colour / blend state the vanilla arm would); other
 * callers (maps) keep the vanilla arm. The knife viewmodel already cancels the per-hand render upstream, so it never
 * reaches here.
 */
@Mixin(PlayerEntityRenderer.class)
public abstract class CsArmMixin {

    @Inject(method = "renderRightArm", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$csRightArm(AbstractClientPlayerEntity player, CallbackInfo ci) {
        if (CsArm.renderPlayerArm(false)) ci.cancel();
    }

    @Inject(method = "renderLeftArm", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$csLeftArm(AbstractClientPlayerEntity player, CallbackInfo ci) {
        if (CsArm.renderPlayerArm(true)) ci.cancel();
    }
}
