package com.seagull.liquidglass.client.compat.essential.mixin;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The title screen is S1mp1e's tab page (dev.s1mp1e.client.title): Essential's own main-menu sidebars (the player preview on
 * the left, 主持世界 / 社交 / 衣櫃 / 圖片 / 設定 / 帳號 on the right) are not built there — the same actions sit in the account
 * chip's menu. Only the title screen: the pause menu keeps Essential's sidebar, and its modals (terms, notices) still show.
 */
@Pseudo
@Mixin(targets = "gg.essential.handlers.PauseMenuDisplay", remap = false)
public abstract class EssMainMenuMixin {

   @Inject(method = "initContent(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At("HEAD"), cancellable = true)
   private void lg$s1mp1eTitle(Screen screen, CallbackInfo ci) {
      if (screen instanceof TitleScreen && dev.s1mp1e.client.title.TitleTabs.ownsEssentialMenu()) ci.cancel();
   }
}
