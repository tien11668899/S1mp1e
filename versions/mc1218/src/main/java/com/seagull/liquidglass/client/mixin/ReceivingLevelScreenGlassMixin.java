package com.seagull.liquidglass.client.mixin;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * "Loading terrain…" after joining a server (and after a singleplayer world is generated), in the {@link LoadingCard}
 * look: pure black, the {@link LiquidLoader} drop above the line (vanilla's, at height/2 − 50) and the line in the quiet
 * grey, so the join reads as one black screen from the connect screen to the world.
 *
 * <p>1.21.6–1.21.8 (verified with javap on 1.21.8): {@code renderBackground} switches on the
 * {@link ReceivingLevelScreen.Reason} (OTHER = the blurred, darkened panorama; NETHER_PORTAL / END_PORTAL = the portal
 * art of a dimension change); {@code render} calls {@code super.render} and draws the line through
 * {@code GuiGraphics.drawCenteredString(Font, Component, III)}. Only OTHER, the join, gets the black and the drop; a
 * portal trip keeps vanilla's portal background and text. (1.21.9+ folds this screen into {@code LevelLoadingScreen}.)
 */
@Mixin(ReceivingLevelScreen.class)
public abstract class ReceivingLevelScreenGlassMixin extends Screen {
   @Shadow @Final private ReceivingLevelScreen.Reason reason;

   protected ReceivingLevelScreenGlassMixin(Component title) {
      super(title);
   }

   @Unique
   private boolean lg$joining() {
      return this.reason == ReceivingLevelScreen.Reason.OTHER;
   }

   @Inject(method = "renderBackground", at = @At("HEAD"), cancellable = true)
   private void lg$black(GuiGraphics g, int mouseX, int mouseY, float delta, CallbackInfo ci) {
      if (!lg$joining()) {
         return;
      }
      LoadingCard.black(g, this.width, this.height);
      ci.cancel();
   }

   @Inject(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screens/Screen;render(Lnet/minecraft/client/gui/GuiGraphics;IIF)V",
         shift = At.Shift.AFTER))
   private void lg$drop(GuiGraphics g, int mouseX, int mouseY, float delta, CallbackInfo ci) {
      if (lg$joining()) {
         LiquidLoader.draw(g, this, this.width / 2.0F, this.height / 2 - 50 - LiquidLoader.RISE, -1.0F);
      }
   }

   @ModifyArg(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphics;drawCenteredString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"),
         index = 4)
   private int lg$textGrey(int color) {
      return lg$joining() ? LoadingCard.TEXT_ARGB : color;
   }
}
