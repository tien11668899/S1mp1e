package com.seagull.liquidglass.client.mixin;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Connecting screen in the {@link LoadingCard} look: pure black, the {@link LiquidLoader} drop above the status line
 * (vanilla's, centred at height/2 − 50) and the line in the quiet grey. The cancel button (height/4 + 132) stays its own
 * glass button.
 *
 * <p>1.21.6+ (verified with javap): {@code ConnectScreen} does not override {@code renderBackground} (Screen's panorama /
 * blur / menu background), so this mixin adds the override and paints black there; {@code render} calls
 * {@code super.render} (the button) and then draws the status through
 * {@code GuiGraphics.drawCenteredString(Font, Component, III)}.
 */
@Mixin(net.minecraft.client.gui.screens.ConnectScreen.class)
public abstract class ConnectScreenGlassMixin extends Screen {
   protected ConnectScreenGlassMixin(Component title) {
      super(title);
   }

   @Override
   public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {
      LoadingCard.black(g, this.width, this.height);
   }

   @Inject(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screens/Screen;render(Lnet/minecraft/client/gui/GuiGraphics;IIF)V",
         shift = At.Shift.AFTER))
   private void lg$drop(GuiGraphics g, int mouseX, int mouseY, float delta, CallbackInfo ci) {
      LiquidLoader.draw(g, this, this.width / 2.0F, this.height / 2 - 50 - LiquidLoader.RISE, -1.0F);
   }

   @ModifyArg(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphics;drawCenteredString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"),
         index = 4)
   private int lg$statusGrey(int color) {
      return LoadingCard.TEXT_ARGB;
   }
}
