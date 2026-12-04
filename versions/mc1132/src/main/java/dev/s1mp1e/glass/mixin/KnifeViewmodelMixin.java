package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.knife.CsArm;
import dev.s1mp1e.client.knife.KnifeRenderer;
import net.minecraft.class_4225;
import net.minecraft.client.gui.screen.options.HandOption;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Hand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Main-hand sword -> CS2 knife viewmodel (vanilla arm + item skipped only when the knife actually drew), plus the two
 * hooks "CS arms everywhere" needs. 1.13.2 (javap, legacy yarn 1.13.2+build.604): the first-person renderer is the
 * unmapped {@code net.minecraft.class_4225} (see HandPositionMixin; {@code HeldItemRenderer} is the GUI item renderer
 * here) and the pass is fixed-function. 26.x's ItemInHandRenderer methods are {@code method_19142(
 * AbstractClientPlayerEntity, F, F, Hand, F, ItemStack, F)} (= renderArmWithItem, one hand; it opens its own
 * pushMatrix, so a HEAD cancel leaves the GL matrix stack balanced), {@code method_19130(F)} (= renderHandsWithItems,
 * both hands: it calls the pitch/yaw light setup, lightmap and sway methods 19131 / 19144 / 19148, then method_19142
 * per hand; the GL modelview at its HEAD is the view-bob base pose) and {@code method_19133(F, F, HandOption)}
 * (= renderPlayerArm; {@code HandOption} is legacy yarn's Arm; it binds the skin, disables culling and calls
 * PlayerEntityRenderer.renderRightArm / renderLeftArm). All three are named by full descriptor.
 */
@Mixin(class_4225.class)
public abstract class KnifeViewmodelMixin {

    @Inject(method = "method_19142(Lnet/minecraft/client/network/AbstractClientPlayerEntity;FFLnet/minecraft/util/Hand;FLnet/minecraft/item/ItemStack;F)V",
            at = @At("HEAD"), cancellable = true)
    private void s1mp1e$knifeViewmodel(AbstractClientPlayerEntity player, float tickDelta, float pitch, Hand hand,
                                       float swingProgress, ItemStack item, float equipProgress, CallbackInfo ci) {
        if (hand != Hand.MAIN_HAND || !KnifeRenderer.holdingKnife(player)) return;
        if (KnifeRenderer.render(player)) ci.cancel();
    }

    /** CS arms everywhere: remember this frame's base hand pose (view bob included) for the arm's rest reference. */
    @Inject(method = "method_19130(F)V", at = @At("HEAD"))
    private void s1mp1e$csBase(float tickDelta, CallbackInfo ci) {
        CsArm.base();
    }

    /** Vanilla only draws a first-person arm for an empty hand (and maps); mark that window so CsArmMixin swaps it. */
    @Inject(method = "method_19133(FFLnet/minecraft/client/gui/screen/options/HandOption;)V", at = @At("HEAD"))
    private void s1mp1e$csArmIn(float equipProgress, float swingProgress, HandOption arm, CallbackInfo ci) {
        CsArm.beginPlayerArm(equipProgress, swingProgress);
    }

    @Inject(method = "method_19133(FFLnet/minecraft/client/gui/screen/options/HandOption;)V", at = @At("RETURN"))
    private void s1mp1e$csArmOut(float equipProgress, float swingProgress, HandOption arm, CallbackInfo ci) {
        CsArm.endPlayerArm();
    }
}
