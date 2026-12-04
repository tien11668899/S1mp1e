package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.knife.CsArm;
import dev.s1mp1e.client.knife.KnifeRenderer;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.item.HeldItemRenderer;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Arm;
import net.minecraft.util.Hand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Main-hand sword -> CS2 knife viewmodel (vanilla arm + item skipped only when the knife actually drew), plus the two
 * hooks "CS arms everywhere" needs. 1.14.4 (javap, yarn 1.14.4+build.18) has no MatrixStack: the first-person pass is
 * fixed-function, and 26.x's ItemInHandRenderer methods are {@code public void renderFirstPersonItem(
 * AbstractClientPlayerEntity, F, F, Hand, F, ItemStack, F)} (= renderArmWithItem, one hand; it opens its own
 * pushMatrix, so a HEAD cancel leaves the GL matrix stack balanced), {@code public void renderFirstPersonItem(F)}
 * (= renderHandsWithItems, both hands; the GL modelview at its HEAD is the view-bob base pose) and
 * {@code private void renderArmHoldingItem(F, F, Arm)} (= renderPlayerArm, vanilla's bare first-person arm, which then
 * calls PlayerEntityRenderer.renderRightArm / renderLeftArm). Both renderFirstPersonItem overloads are named by full
 * descriptor.
 */
@Mixin(HeldItemRenderer.class)
public abstract class KnifeViewmodelMixin {

    @Inject(method = "renderFirstPersonItem(Lnet/minecraft/client/network/AbstractClientPlayerEntity;FFLnet/minecraft/util/Hand;FLnet/minecraft/item/ItemStack;F)V",
            at = @At("HEAD"), cancellable = true)
    private void s1mp1e$knifeViewmodel(AbstractClientPlayerEntity player, float tickDelta, float pitch, Hand hand,
                                       float swingProgress, ItemStack item, float equipProgress, CallbackInfo ci) {
        if (hand != Hand.MAIN_HAND || !KnifeRenderer.holdingKnife(player)) return;
        if (KnifeRenderer.render(player)) ci.cancel();
    }

    /** CS arms everywhere: remember this frame's base hand pose (view bob included) for the arm's rest reference. */
    @Inject(method = "renderFirstPersonItem(F)V", at = @At("HEAD"))
    private void s1mp1e$csBase(float tickDelta, CallbackInfo ci) {
        CsArm.base();
    }

    /** Vanilla only draws a first-person arm for an empty hand (and maps); mark that window so CsArmMixin swaps it. */
    @Inject(method = "renderArmHoldingItem", at = @At("HEAD"))
    private void s1mp1e$csArmIn(float equipProgress, float swingProgress, Arm arm, CallbackInfo ci) {
        CsArm.beginPlayerArm(equipProgress, swingProgress);
    }

    @Inject(method = "renderArmHoldingItem", at = @At("RETURN"))
    private void s1mp1e$csArmOut(float equipProgress, float swingProgress, Arm arm, CallbackInfo ci) {
        CsArm.endPlayerArm();
    }
}
