package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.Ime;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * {@link Ime}: a text field gained or lost focus. Clicks and code go through {@code setTextFieldFocused}; Tab and a
 * screen's initial focus go through {@code changeFocus}, which flips the field without calling it.
 */
@Mixin(TextFieldWidget.class)
public abstract class ImeFocusMixin {
    @Inject(method = "setTextFieldFocused", at = @At("TAIL"))
    private void s1mp1e$imeFocus(boolean focused, CallbackInfo ci) {
        Ime.focused((ClickableWidget) (Object) this, focused);
    }

    @Inject(method = "changeFocus", at = @At("RETURN"))
    private void s1mp1e$imeTabFocus(boolean lookForwards, CallbackInfoReturnable<Boolean> cir) {
        ClickableWidget self = (ClickableWidget) (Object) this;
        Ime.focused(self, self.isFocused());
    }
}
