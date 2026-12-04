package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.knife.CsArm;
import dev.s1mp1e.client.knife.KnifeRenderer;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.item.HeldItemRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Arm;
import net.minecraft.util.Hand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Main-hand sword -> CS2 knife viewmodel (vanilla arm + item skipped only when the knife actually drew). Yarn
 * (1.21.2-1.21.5) form of 26.x's hooks: {@code renderFirstPersonItem} draws one hand's arm and item (26.x
 * {@code submitArmWithItem}), {@code renderItem(float, …, ClientPlayerEntity, int)} draws both hands
 * ({@code submitHandsWithItems}), {@code renderArmHoldingItem} the bare first-person arm ({@code renderPlayerArm}).
 * Priority 900: applied before the default-priority HandPositionMixin, so (as on 26.3, where this mixin comes first) a
 * drawn knife cancels before the HandPosition offset is applied; the knife has its own CS2 viewmodel offsets.
 */
@Mixin(value = HeldItemRenderer.class, priority = 900)
public abstract class KnifeViewmodelMixin {

    @Inject(method = "renderFirstPersonItem", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$knifeViewmodel(AbstractClientPlayerEntity player, float tickDelta, float pitch, Hand hand,
                                       float swingProgress, ItemStack item, float equipProgress, MatrixStack matrices,
                                       VertexConsumerProvider vertexConsumers, int light, CallbackInfo ci) {
        if (hand != Hand.MAIN_HAND || !KnifeRenderer.holdingKnife(player)) return;
        if (KnifeRenderer.render(player, item, matrices, vertexConsumers, light)) ci.cancel();
    }

    /** CS arms everywhere: remember this frame's base hand pose (view bob included) for the arm's rest reference. */
    @Inject(method = "renderItem(FLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider$Immediate;Lnet/minecraft/client/network/ClientPlayerEntity;I)V",
            at = @At("HEAD"))
    private void s1mp1e$csBase(float tickDelta, MatrixStack matrices, VertexConsumerProvider.Immediate vertexConsumers,
                               ClientPlayerEntity player, int light, CallbackInfo ci) {
        CsArm.base(matrices);
    }

    /** Vanilla only draws a first-person arm for an empty hand (and maps); mark that window so CsArmMixin swaps it. */
    @Inject(method = "renderArmHoldingItem", at = @At("HEAD"))
    private void s1mp1e$csArmIn(MatrixStack matrices, VertexConsumerProvider vertexConsumers, int light,
                                float equipProgress, float swingProgress, Arm arm, CallbackInfo ci) {
        CsArm.beginPlayerArm(equipProgress, swingProgress);
    }

    @Inject(method = "renderArmHoldingItem", at = @At("RETURN"))
    private void s1mp1e$csArmOut(MatrixStack matrices, VertexConsumerProvider vertexConsumers, int light,
                                 float equipProgress, float swingProgress, Arm arm, CallbackInfo ci) {
        CsArm.endPlayerArm();
    }
}
