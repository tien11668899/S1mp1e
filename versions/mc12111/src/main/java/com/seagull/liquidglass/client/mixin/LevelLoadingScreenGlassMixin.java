package com.seagull.liquidglass.client.mixin;

import dev.s1mp1e.client.gui.BrandIntro;
import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.progress.ChunkLoadStatusView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * World-loading screen (the one seen on every world load). On every world load the S1mp1e brand loop plays on pure
 * black in its place ("S1mp1e" melts into the mark and back, for as long as the world takes) — grid, text and bar
 * skipped. Without the brand loop (its pipeline unavailable), a join gets the {@link LoadingCard} look: pure black, the
 * {@link LiquidLoader} drop above vanilla's "loading terrain" line (height/2 − 50, or 27 px above the chunk grid in
 * singleplayer) and the line in the quiet grey; the drop replaces vanilla's 200×2 progress bar.
 *
 * <p>Vanilla 1.21.9+ (javap): {@code renderBackground} switches on the {@link LevelLoadingScreen.Reason} (OTHER =
 * panorama + blur + menu background; NETHER_PORTAL / END_PORTAL = the portal art of a dimension change). Only OTHER, the
 * join, gets the black and the drop; a portal trip keeps vanilla's background, text and bar. {@code render} keeps the
 * progress narration going, then draws the chunk grid ({@code renderChunks}), the text and the bar. The brand-loop hook
 * sits at the {@code statusView()} call, after vanilla's narration, so the narrator keeps announcing the progress (26.x
 * renders through {@code extractRenderState}, outside the narration, and cancels at HEAD).
 */
@Mixin(LevelLoadingScreen.class)
public abstract class LevelLoadingScreenGlassMixin {
   @Shadow private LevelLoadingScreen.Reason reason;
   @Unique private boolean lg$loop;   // the brand loop plays this frame
   @Unique private boolean lg$drop;   // the drop replaced the bar this frame
   @Unique private long lg$introStart;

   @Unique
   private boolean lg$joining() {
      return this.reason == LevelLoadingScreen.Reason.OTHER;
   }

   @Inject(method = "renderBackground", at = @At("HEAD"), cancellable = true)
   private void lg$black(GuiGraphics g, int mouseX, int mouseY, float delta, CallbackInfo ci) {
      if (!lg$joining()) {
         return;
      }
      Screen self = (Screen) (Object) this;
      LoadingCard.black(g, self.width, self.height);
      ci.cancel();
   }

   @Inject(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/multiplayer/LevelLoadTracker;statusView()Lnet/minecraft/server/level/progress/ChunkLoadStatusView;"))
   private void lg$brandLoop(GuiGraphics g, int mouseX, int mouseY, float delta, CallbackInfo ci) {
      this.lg$loop = false;
      this.lg$drop = false;
      if (BrandIntro.ready(BrandIntro.MODE_LOOP)) {
         long now = Util.getNanos();   // ns clock, sampled once per frame: ms steps judder at high refresh rates
         if (this.lg$introStart == 0L) {
            this.lg$introStart = now;
         }
         int w = Minecraft.getInstance().getWindow().getGuiScaledWidth();
         int h = Minecraft.getInstance().getWindow().getGuiScaledHeight();
         g.fill(0, 0, w, h, 0xFF000000);
         BrandIntro.draw(g, (float) ((now - this.lg$introStart) / 1.0E9), BrandIntro.MODE_LOOP, 1.0F);
         this.lg$loop = true;
      }
   }

   /** The chunk grid: hidden behind the brand loop. */
   @Redirect(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screens/LevelLoadingScreen;renderChunks(Lnet/minecraft/client/gui/GuiGraphics;IIIILnet/minecraft/server/level/progress/ChunkLoadStatusView;)V"))
   private void lg$grid(GuiGraphics g, int x, int y, int size, int spacing, ChunkLoadStatusView view) {
      if (!this.lg$loop) LevelLoadingScreen.renderChunks(g, x, y, size, spacing, view);
   }

   /** The status line: hidden behind the brand loop; on a join, grey with the drop above it (vanilla's own y). */
   @Redirect(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphics;drawCenteredString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"))
   private void lg$text(GuiGraphics g, Font font, Component text, int x, int y, int color) {
      if (this.lg$loop) {
         return;
      }
      if (!lg$joining()) {
         g.drawCenteredString(font, text, x, y, color);
         return;
      }
      g.drawCenteredString(font, text, x, y, LoadingCard.TEXT_ARGB);
      if (LiquidLoader.usable()) {
         LiquidLoader.draw(g, this, x, y - LiquidLoader.RISE, -1.0F);
         this.lg$drop = true;
      }
   }

   /** The vanilla 200×2 bar: replaced by the drop (or hidden behind the brand loop). */
   @Inject(method = "drawProgressBar", at = @At("HEAD"), cancellable = true)
   private void lg$noVanillaBar(GuiGraphics g, int x, int y, int w, int h, float progress, CallbackInfo ci) {
      if (this.lg$loop || this.lg$drop) {
         ci.cancel();
      }
   }
}
