package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.knife.CsArm;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Arm;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * "CS arms everywhere" (26.3's {@code CsArmMixin} on {@code AvatarRenderer}): inside {@code renderArmHoldingItem} (the
 * empty hand, marked by {@code KnifeViewmodelMixin}) the player-skin arm becomes the CS2 gloved arm. Other callers
 * (maps) keep the vanilla arm, because {@link CsArm#renderPlayerArm} only draws inside that window.
 */
@Mixin(PlayerEntityRenderer.class)
public class CsArmMixin {

    @Inject(method = "renderRightArm", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$csRightArm(MatrixStack matrices, VertexConsumerProvider vertexConsumers, int light,
                                   AbstractClientPlayerEntity player, CallbackInfo ci) {
        if (CsArm.renderPlayerArm(Arm.RIGHT, vertexConsumers, light)) ci.cancel();
    }

    @Inject(method = "renderLeftArm", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$csLeftArm(MatrixStack matrices, VertexConsumerProvider vertexConsumers, int light,
                                  AbstractClientPlayerEntity player, CallbackInfo ci) {
        if (CsArm.renderPlayerArm(Arm.LEFT, vertexConsumers, light)) ci.cancel();
    }
}
