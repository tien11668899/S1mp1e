package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.module.ToggleSprintModule;
import net.minecraft.client.options.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * ToggleSprint (1.14.4, no vanilla toggle options yet): {@code KeyBinding.isPressed()} returns the raw {@code pressed}
 * flag; a sprint / sneak key latched by {@link ToggleSprintModule} reads as held on top of it. Every vanilla reader of
 * those two keys (KeyboardInput's sneak, ClientPlayerEntity's sprint) goes through this method.
 */
@Mixin(KeyBinding.class)
public abstract class KeyBindingToggleMixin {
    @Inject(method = "isPressed", at = @At("RETURN"), cancellable = true)
    private void s1mp1e$toggleHeld(CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && ToggleSprintModule.held((KeyBinding) (Object) this)) cir.setReturnValue(true);
    }
}
