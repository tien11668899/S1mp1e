package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.knife.KnifeInput;
import dev.s1mp1e.client.knife.KnifeRenderer;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * CS2 knife input (26.3's {@code KnifeInputMixin}): left / right click start the light / heavy attack animations
 * ({@code doAttack} / {@code doItemUse} are 26.3's {@code startAttack} / {@code startUseItem}), the key-binding pass
 * ({@code handleInputEvents}) turns the swap-hands key into inspect and polls the locker key, and the client tick clears
 * the equip edge. Visual only: nothing here changes what the click does.
 */
@Mixin(MinecraftClient.class)
public abstract class KnifeInputMixin {

    @Inject(method = "doAttack", at = @At("HEAD"))
    private void s1mp1e$knifeAttack(CallbackInfoReturnable<Boolean> cir) {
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

    /** Clear the knife's equip edge each tick when it isn't out, so re-equip draws exactly once. */
    @Inject(method = "tick", at = @At("RETURN"))
    private void s1mp1e$knifeTick(CallbackInfo ci) {
        KnifeRenderer.tickEquipState();
    }
}
