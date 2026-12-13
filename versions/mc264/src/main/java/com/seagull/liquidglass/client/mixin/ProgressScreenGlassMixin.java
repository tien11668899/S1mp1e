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
 * Progress screen in the {@link LoadingCard} look: pure black, the {@link LiquidLoader} drop above the header (y 70)
 * and the header and the stage/percent line (y 90, drawn by vanilla only once there is a stage and some progress) in
 * the quiet grey. The percent stays in its text line; the drop has no determinate look.
 *
 * <p>26.3 (verified with javap): no {@code extractBackground} override, so this mixin adds it; {@code extractRenderState}
 * returns early (closing the screen) once stopped, otherwise calls {@code super.extractRenderState} and draws both lines
 * through {@code GuiGraphicsExtractor.centeredText(Font, Component, III)}.
 */
@Mixin(net.minecraft.client.gui.screens.ProgressScreen.class)
public abstract class ProgressScreenGlassMixin extends Screen {
   protected ProgressScreenGlassMixin(Component title) {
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
      LiquidLoader.draw(g, this, this.width / 2.0F, 70.0F - LiquidLoader.RISE, -1.0F);
   }

   @ModifyArg(method = "extractRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;centeredText(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"),
         index = 4)
   private int lg$textGrey(int color) {
      return LoadingCard.TEXT_ARGB;
   }
}
