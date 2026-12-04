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
    // 1.20.1: the annotation processor leaves this inherited setter unmapped (the refmap kept "setFocused" where the game
    // has method_25365), and the game would not start. Both names, unmapped: the named one for dev runs, the
    // intermediary one for the game; one match is enough.
    @Inject(method = {"setFocused(Z)V", "method_25365(Z)V"}, at = @At("TAIL"), remap = false, require = 1)
    private void s1mp1e$imeFocus(boolean focused, CallbackInfo ci) {
        Object self = this;
        if (self instanceof TextFieldWidget || self instanceof EditBoxWidget) Ime.focused((ClickableWidget) self, focused);
    }
}
