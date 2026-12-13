package com.seagull.liquidglass.client.mixin;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.client.gui.GuiGraphicsExtractor;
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
 * <p>26.3 (verified with javap): {@code ConnectScreen} does not override {@code extractBackground} (Screen's panorama /
 * blur / menu background), so this mixin adds the override and paints black there; {@code extractRenderState} calls
 * {@code super.extractRenderState} (the button) and then draws the status through
 * {@code GuiGraphicsExtractor.centeredText(Font, Component, III)}.
 */
@Mixin(net.minecraft.client.gui.screens.ConnectScreen.class)
public abstract class ConnectScreenGlassMixin extends Screen {
   protected ConnectScreenGlassMixin(Component title) {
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
      LiquidLoader.draw(g, this, this.width / 2.0F, this.height / 2 - 50 - LiquidLoader.RISE, -1.0F);
   }

   @ModifyArg(method = "extractRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;centeredText(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"),
         index = 4)
   private int lg$statusGrey(int color) {
      return LoadingCard.TEXT_ARGB;
   }
}
