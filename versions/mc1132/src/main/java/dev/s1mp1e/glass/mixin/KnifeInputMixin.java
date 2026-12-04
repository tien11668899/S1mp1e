package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.knife.KnifeInput;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Feeds attack / use / swap-hands input to the CS2 knife animator (observes only; never cancels the action). 1.13.2
 * (javap, legacy yarn 1.13.2+build.604): 26.x's startAttack / startUseItem / handleKeybinds are {@code private void
 * doAttack()}, {@code private void doUse()} and the unmapped {@code private void method_12140()} (the key handler:
 * it polls togglePerspectiveKey first, drains the swap-hands key and calls doAttack / doUse / doPick). The knife's
 * per-tick equip-edge reset runs in ModuleTickMixin.
 */
@Mixin(MinecraftClient.class)
public abstract class KnifeInputMixin {

    @Inject(method = "doAttack", at = @At("HEAD"))
    private void s1mp1e$knifeAttack(CallbackInfo ci) {
        KnifeInput.onAttack();
    }

    @Inject(method = "doUse", at = @At("HEAD"))
    private void s1mp1e$knifeUse(CallbackInfo ci) {
        KnifeInput.onUse();
    }

    @Inject(method = "method_12140()V", at = @At("HEAD"))
    private void s1mp1e$knifeKeys(CallbackInfo ci) {
        KnifeInput.onKeybinds();
    }
}
