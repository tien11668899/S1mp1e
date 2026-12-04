package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.knife.CsArm;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * "CS arms everywhere": replaces the vanilla first-person player arm with a CS2 gloved arm. {@code renderRightArm} /
 * {@code renderLeftArm} (1.16.5, javap: {@code (MatrixStack, VertexConsumerProvider, int, AbstractClientPlayerEntity)V})
 * is the single geometry entry every first-person arm goes through (empty hand, maps). Inside
 * {@code HeldItemRenderer.renderArmHoldingItem} (empty hand) the CS gloved fists are drawn and the player-skin arm is
 * skipped; other callers (maps) keep the vanilla arm. The knife viewmodel already cancels renderFirstPersonItem
 * upstream, so it never reaches here.
 */
@Mixin(PlayerEntityRenderer.class)
public abstract class CsArmMixin {

    @Inject(method = "renderRightArm", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$csRightArm(MatrixStack matrices, VertexConsumerProvider vertexConsumers, int light,
                                   AbstractClientPlayerEntity player, CallbackInfo ci) {
        if (CsArm.renderPlayerArm(false, matrices, vertexConsumers, light)) ci.cancel();
    }

    @Inject(method = "renderLeftArm", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$csLeftArm(MatrixStack matrices, VertexConsumerProvider vertexConsumers, int light,
                                  AbstractClientPlayerEntity player, CallbackInfo ci) {
        if (CsArm.renderPlayerArm(true, matrices, vertexConsumers, light)) ci.cancel();
    }
}
