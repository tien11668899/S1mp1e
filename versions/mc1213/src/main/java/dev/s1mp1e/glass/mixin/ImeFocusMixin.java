package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.Ime;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.client.gui.widget.EditBoxWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** {@link Ime}: a text box gained or lost focus. TextFieldWidget and EditBoxWidget both call up to this. */
@Mixin(ClickableWidget.class)
public abstract class ImeFocusMixin {
    @Inject(method = "setFocused", at = @At("TAIL"))
    private void s1mp1e$imeFocus(boolean focused, CallbackInfo ci) {
        Object self = this;
        if (self instanceof TextFieldWidget || self instanceof EditBoxWidget) Ime.focused((ClickableWidget) self, focused);
    }
}
