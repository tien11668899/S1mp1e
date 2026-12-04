package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.Ime;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** {@link Ime}: a text box gained or lost focus. EditBox and MultiLineEditBox both call up to this. */
@Mixin(AbstractWidget.class)
public abstract class ImeFocusMixin {
    @Inject(method = "setFocused", at = @At("TAIL"))
    private void s1mp1e$imeFocus(boolean focused, CallbackInfo ci) {
        Object self = this;
        if (self instanceof EditBox || self instanceof MultiLineEditBox) Ime.focused((AbstractWidget) self, focused);
    }
}
