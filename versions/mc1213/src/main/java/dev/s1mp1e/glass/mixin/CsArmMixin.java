package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.knife.CsArm;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Arm;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * "CS arms everywhere": replaces the vanilla first-person player arm with a CS2 gloved arm. {@code renderRightArm} /
 * {@code renderLeftArm} is the single geometry entry every first-person arm goes through (empty hand, maps). Only the
 * empty-hand path ({@code HeldItemRenderer.renderArmHoldingItem}, marked by {@code KnifeViewmodelMixin}) is swapped;
 * the knife viewmodel already cancels {@code renderFirstPersonItem} upstream, so it never reaches here.
 */
@Mixin(PlayerEntityRenderer.class)
public abstract class CsArmMixin {

    @Inject(method = "renderRightArm", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$csRightHand(MatrixStack matrices, VertexConsumerProvider vertexConsumers, int light,
                                    Identifier skinTexture, boolean sleeveVisible, CallbackInfo ci) {
        if (CsArm.renderPlayerArm(Arm.RIGHT, matrices, vertexConsumers, light)) ci.cancel();
    }

    @Inject(method = "renderLeftArm", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$csLeftHand(MatrixStack matrices, VertexConsumerProvider vertexConsumers, int light,
                                   Identifier skinTexture, boolean sleeveVisible, CallbackInfo ci) {
        if (CsArm.renderPlayerArm(Arm.LEFT, matrices, vertexConsumers, light)) ci.cancel();
    }
}
