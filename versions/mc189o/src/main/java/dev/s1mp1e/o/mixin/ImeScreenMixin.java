package dev.s1mp1e.o.mixin;

import dev.s1mp1e.o.client.Ime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link Ime}: forget the old screen's focus before a screen switch, settle the IME after it (the new screen has
 * focused its text box during init by then), and check once per client tick in case focus moved some other way or
 * F11 made a new window.
 */
@Mixin(Minecraft.class)
public abstract class ImeScreenMixin {
    @Inject(method = "openScreen", at = @At("HEAD"))
    private void s1mp1e$imeScreenChanging(Screen screen, CallbackInfo ci) {
        Ime.screenChanging();
    }

    @Inject(method = "openScreen", at = @At("TAIL"))
    private void s1mp1e$imeScreenChanged(Screen screen, CallbackInfo ci) {
        Ime.update();
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void s1mp1e$imeTick(CallbackInfo ci) {
        Ime.update();
    }
}
