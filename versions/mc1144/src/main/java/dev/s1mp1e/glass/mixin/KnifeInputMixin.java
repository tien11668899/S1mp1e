package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.knife.KnifeInput;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Feeds attack / use / swap-hands input to the CS2 knife animator (observes only; never cancels the action). 1.14.4
 * (javap, yarn 1.14.4+build.18): 26.x's startAttack / startUseItem / handleKeybinds are {@code private void doAttack()},
 * {@code private void doItemUse()} and {@code private void handleInputEvents()}. The knife's per-tick equip-edge reset
 * runs in the "Module ticks" block of S1mp1eClient.
 */
@Mixin(MinecraftClient.class)
public abstract class KnifeInputMixin {

    @Inject(method = "doAttack", at = @At("HEAD"))
    private void s1mp1e$knifeAttack(CallbackInfo ci) {
        KnifeInput.onAttack();
    }

    @Inject(method = "doItemUse", at = @At("HEAD"))
    private void s1mp1e$knifeUse(CallbackInfo ci) {
        KnifeInput.onUse();
    }

    @Inject(method = "handleInputEvents", at = @At("HEAD"))
    private void s1mp1e$knifeKeys(CallbackInfo ci) {
        KnifeInput.onKeybinds();
    }
}
