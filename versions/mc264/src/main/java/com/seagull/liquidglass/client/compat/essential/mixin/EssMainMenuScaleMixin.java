package com.seagull.liquidglass.client.compat.essential.mixin;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** With Essential's main-menu sidebars off on the title screen ({@link EssMainMenuMixin}), it has no reason to rescale that screen. */
@Pseudo
@Mixin(targets = "gg.essential.handlers.PauseMenuDisplay$Companion", remap = false)
public abstract class EssMainMenuScaleMixin {

   @Inject(method = "canRescale(Lnet/minecraft/client/gui/screens/Screen;)Z", at = @At("HEAD"), cancellable = true)
   private void lg$noRescale(Screen screen, CallbackInfoReturnable<Boolean> cir) {
      if (screen instanceof TitleScreen && dev.s1mp1e.client.title.TitleTabs.ownsEssentialMenu()) cir.setReturnValue(false);
   }
}
