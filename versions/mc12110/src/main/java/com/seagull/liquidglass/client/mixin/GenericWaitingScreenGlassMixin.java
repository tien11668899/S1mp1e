package com.seagull.liquidglass.client.mixin;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Waiting screen in the {@link LoadingCard} look: pure black, the title (vanilla's, at y 80) in the quiet grey with the
 * {@link LiquidLoader} drop above it while the screen waits, and the wrapped message one {@link LoadingCard#GAP} under
 * the title once there is one.
 *
 * <p>1.21.10 (verified with javap): no {@code renderBackground} override, so this mixin adds it; {@code render} calls
 * {@code super.render} (the button), draws the title through {@code drawCenteredString(Font, Component, III)}, then
 * EITHER the "o O o" dots through {@code drawCenteredString(Font, String, III)} at y 120 (while there is no message yet)
 * OR the message through {@code MultiLineLabel.render(g, Align.CENTER, x, y, lineHeight, shadow, colour)} at y 120. The
 * drop takes the dots' place (drawn exactly when vanilla would draw them); the message moves up to the row under the
 * title.
 */
@Mixin(net.minecraft.client.gui.screens.GenericWaitingScreen.class)
public abstract class GenericWaitingScreenGlassMixin extends Screen {
   @Unique private static final float TITLE_Y = 80.0F;

   protected GenericWaitingScreenGlassMixin(Component title) {
      super(title);
   }

   @Override
   public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {
      LoadingCard.black(g, this.width, this.height);
   }

   @ModifyArg(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphics;drawCenteredString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"),
         index = 4)
   private int lg$titleGrey(int color) {
      return LoadingCard.TEXT_ARGB;
   }

   /** The "o O o" dots: replaced by the drop above the title (the dots stay when the drop's pipeline is unavailable). */
   @Redirect(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphics;drawCenteredString(Lnet/minecraft/client/gui/Font;Ljava/lang/String;III)V"))
   private void lg$dropForDots(GuiGraphics g, Font font, String text, int x, int y, int color) {
      if (LiquidLoader.usable()) {
         LiquidLoader.draw(g, this, x, TITLE_Y - LiquidLoader.RISE, -1.0F);
      } else {
         g.drawCenteredString(font, text, x, y, color);
      }
   }

   /** Message on the row under the title instead of vanilla's y 120. */
   @ModifyArg(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/components/MultiLineLabel;render(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/gui/components/MultiLineLabel$Align;IIIZI)I"),
         index = 3)
   private int lg$messageY(int y) {
      return (int) (TITLE_Y + LoadingCard.TEXT_H + LoadingCard.GAP);
   }
}
