package com.seagull.liquidglass.client.mixin;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Waiting screen in the {@link LoadingCard} look: pure black, the title (vanilla's, at y 80) in the quiet grey with the
 * {@link LiquidLoader} drop above it while the screen waits, and the wrapped message one {@link LoadingCard#GAP} under
 * the title.
 *
 * <p>26.3 (verified with javap): no {@code extractBackground} override, so this mixin adds it; {@code extractRenderState}
 * calls {@code super.extractRenderState} (the button), draws the title through
 * {@code centeredText(Font, Component, III)}, then — while waiting — the "o O o" dots through
 * {@code centeredText(Font, String, III)} at y 120, and the message through {@code MultiLineLabel.visitLines} at y 120
 * (132 under the dots). The dots are dropped in favour of the drop; the message moves up to the row under the title.
 */
@Mixin(net.minecraft.client.gui.screens.GenericWaitingScreen.class)
public abstract class GenericWaitingScreenGlassMixin extends Screen {
   @Unique private static final float TITLE_Y = 80.0F;
   @Shadow @Final private boolean showLoadingDots;

   protected GenericWaitingScreenGlassMixin(Component title) {
      super(title);
   }

   @Override
   public void extractBackground(GuiGraphicsExtractor g) {
       int mouseX = g.mouseX(); int mouseY = g.mouseY(); float delta = g.partialTicks();
      LoadingCard.black(g, this.width, this.height);
   }

   @Inject(method = "extractRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screens/Screen;extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
         shift = At.Shift.AFTER))
   private void lg$drop(GuiGraphicsExtractor g, CallbackInfo ci) {
      int mouseX = g.mouseX(); int mouseY = g.mouseY(); float delta = g.partialTicks();
      if (this.showLoadingDots) {
         LiquidLoader.draw(g, this, this.width / 2.0F, TITLE_Y - LiquidLoader.RISE, -1.0F);
      }
   }

   @ModifyArg(method = "extractRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;centeredText(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"),
         index = 4)
   private int lg$titleGrey(int color) {
      return LoadingCard.TEXT_ARGB;
   }

   /** The "o O o" dots: replaced by the drop (kept when the drop's pipeline is unavailable). */
   @Redirect(method = "extractRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;centeredText(Lnet/minecraft/client/gui/Font;Ljava/lang/String;III)V"))
   private void lg$noDots(GuiGraphicsExtractor g, Font font, String text, int x, int y, int color) {
      if (!LiquidLoader.usable()) {
         g.centeredText(font, text, x, y, color);
      }
   }

   /** Message on the row under the title instead of vanilla's y 120 / 132. */
   @ModifyArg(method = "extractRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/components/MultiLineLabel;visitLines(Lnet/minecraft/client/gui/TextAlignment;IIILnet/minecraft/client/gui/ActiveTextCollector;)I"),
         index = 2)
   private int lg$messageY(int y) {
      return (int) (TITLE_Y + LoadingCard.TEXT_H + LoadingCard.GAP);
   }
}
