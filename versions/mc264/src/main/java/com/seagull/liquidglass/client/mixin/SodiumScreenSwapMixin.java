package com.seagull.liquidglass.client.mixin;

import com.seagull.liquidglass.client.compat.sodium.SodiumScreens;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Opens the iPad-style Sodium settings ({@link SodiumScreens}) wherever Sodium's video settings screen is opened. */
@Mixin(Gui.class)
public abstract class SodiumScreenSwapMixin {
    @ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true)
    private Screen s1mp1e$sodiumScreen(Screen screen) {
        return SodiumScreens.wrap(screen);
    }
}
