package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.Ime;
import net.minecraft.client.gui.widget.TextFieldWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** {@link Ime}: a text field gained or lost focus. Clicks, screens and code all go through {@code setFocused}. */
@Mixin(TextFieldWidget.class)
public abstract class ImeFocusMixin {
    @Inject(method = "setFocused", at = @At("TAIL"))
    private void s1mp1e$imeFocus(boolean focused, CallbackInfo ci) {
        Ime.focused((TextFieldWidget) (Object) this, focused);
    }
}
