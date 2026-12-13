package com.seagull.liquidglass.client.mixin;

import dev.s1mp1e.client.gui.BrandIntro;
import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * World-loading screen (the one seen on every world load). On every world load the S1mp1e brand loop plays on pure
 * black in its place. Without the brand loop (its pipeline unavailable), a join gets the {@link LoadingCard} look:
 * pure black, the {@link LiquidLoader} drop above vanilla's "loading terrain" line (height/2 − 50, or above the chunk
 * grid in singleplayer) and the line in the quiet grey; the drop replaces vanilla's 200×2 progress bar.
 *
 * <p>26.3 (verified with javap): {@code extractBackground} switches on the {@link LevelLoadingScreen.Reason} (OTHER =
 * panorama + blur + menu background; NETHER_PORTAL / END_PORTAL = the portal art of a dimension change). Only OTHER, the
 * join, gets the black and the drop; a portal trip keeps vanilla's background, text and bar.
 */
@Mixin(LevelLoadingScreen.class)
public abstract class LevelLoadingScreenGlassMixin {
   @Shadow private LevelLoadingScreen.Reason reason;
   @Unique private boolean lg$drew;
   @Unique private long lg$introStart;

   @Unique
   private boolean lg$joining() {
      return this.reason == LevelLoadingScreen.Reason.OTHER;
   }

   @Inject(method = "extractBackground", at = @At("HEAD"), cancellable = true)
   private void lg$black(GuiGraphicsExtractor g, CallbackInfo ci) {
      int mouseX = g.mouseX(); int mouseY = g.mouseY(); float delta = g.partialTicks();
      if (!lg$joining()) {
         return;
      }
      Screen self = (Screen) (Object) this;
      LoadingCard.black(g, self.width, self.height);
      ci.cancel();
   }

   @Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true)
   private void lg$brandLoop(GuiGraphicsExtractor g, CallbackInfo ci) {
      int mouseX = g.mouseX(); int mouseY = g.mouseY(); float delta = g.partialTicks();
      this.lg$drew = false;
      // World entry: the seamless brand loop ("S1mp1e" melts into the mark and back, forever) on pure black, in place
      // of the status line + chunk grid. It runs for exactly as long as the world takes; the screen closes itself once
      // the world is ready.
      if (BrandIntro.ready(BrandIntro.MODE_LOOP)) {
         long now = Util.getNanos();   // ns clock, sampled once per frame: ms steps judder at high refresh rates
         if (this.lg$introStart == 0L) {
            this.lg$introStart = now;
         }
         int w = Minecraft.getInstance().getWindow().getGuiScaledWidth();
         int h = Minecraft.getInstance().getWindow().getGuiScaledHeight();
         g.fill(0, 0, w, h, 0xFF000000);
         BrandIntro.draw(g, (float) ((now - this.lg$introStart) / 1.0E9), BrandIntro.MODE_LOOP, 1.0F);
         this.lg$drew = true;   // keeps the vanilla progress bar cancelled
         ci.cancel();
      }
   }

   /** The status line: on a join, grey with the drop above it (vanilla's own y, so the chunk grid's layout holds). */
   @Redirect(method = "extractRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;centeredText(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"))
   private void lg$text(GuiGraphicsExtractor g, Font font, Component text, int x, int y, int color) {
      if (!lg$joining()) {
         g.centeredText(font, text, x, y, color);
         return;
      }
      g.centeredText(font, text, x, y, LoadingCard.TEXT_ARGB);
      if (LiquidLoader.usable()) {
         LiquidLoader.draw(g, this, x, y - LiquidLoader.RISE, -1.0F);
         this.lg$drew = true;
      }
   }

   /** The vanilla 200×2 bar: replaced by the drop. */
   @Inject(method = "drawProgressBar", at = @At("HEAD"), cancellable = true)
   private void lg$noVanillaBar(GuiGraphicsExtractor g, int x, int y, int w, int h, float progress, CallbackInfo ci) {
      if (this.lg$drew) {
         ci.cancel();
      }
   }
}
