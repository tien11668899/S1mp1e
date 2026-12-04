package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.s1mp1e.client.knife.KnifeRenderer;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Main-hand sword -> CS2 knife viewmodel (vanilla arm+item skipped only when the knife actually drew). 1.21.6-1.21.8
 * draw first-person hands straight into a {@code MultiBufferSource} (1.21.9+ submit them to a
 * {@code SubmitNodeCollector}); the hooks and their order are otherwise the same.
 */
@Mixin(ItemInHandRenderer.class)
public class KnifeViewmodelMixin {

    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$knifeViewmodel(AbstractClientPlayer player, float frameInterp, float xRot,
                                       InteractionHand hand, float attack, ItemStack itemStack, float inverseArmHeight,
                                       PoseStack poseStack, MultiBufferSource buffers, int lightCoords,
                                       CallbackInfo ci) {
        if (hand != InteractionHand.MAIN_HAND || !KnifeRenderer.holdingKnife(player)) return;
        if (KnifeRenderer.render(player, itemStack, poseStack, buffers, lightCoords)) ci.cancel();
    }

    /** CS arms everywhere: remember this frame's base hand pose (view bob included) for the arm's rest reference. */
    @Inject(method = "renderHandsWithItems", at = @At("HEAD"))
    private void s1mp1e$csBase(float frameInterp, PoseStack poseStack, MultiBufferSource.BufferSource buffers,
                               net.minecraft.client.player.LocalPlayer player, int light, CallbackInfo ci) {
        dev.s1mp1e.client.knife.CsArm.base(poseStack);
    }

    /** Vanilla only draws a first-person arm for an empty hand (and maps); mark that window so CsArmMixin swaps it. */
    @Inject(method = "renderPlayerArm", at = @At("HEAD"))
    private void s1mp1e$csArmIn(PoseStack poseStack, MultiBufferSource buffers, int light, float inverseArmHeight,
                                float attack, net.minecraft.world.entity.HumanoidArm arm, CallbackInfo ci) {
        dev.s1mp1e.client.knife.CsArm.beginPlayerArm(inverseArmHeight, attack);
    }

    @Inject(method = "renderPlayerArm", at = @At("RETURN"))
    private void s1mp1e$csArmOut(PoseStack poseStack, MultiBufferSource buffers, int light, float inverseArmHeight,
                                 float attack, net.minecraft.world.entity.HumanoidArm arm, CallbackInfo ci) {
        dev.s1mp1e.client.knife.CsArm.endPlayerArm();
    }
}
