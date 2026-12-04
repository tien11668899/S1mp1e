package com.seagull.liquidglass.client.mixin;

import dev.s1mp1e.client.gui.BrandIntro;
import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.progress.StoringChunkProgressListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Singleplayer world-loading screen. When the brand loop is available it plays here, on pure black, for as long as the
 * world takes ("S1mp1e" melts into the mark and back) — grid and text skipped. Without it (its pipeline unavailable),
 * the screen gets the {@link LoadingCard} look: pure black, the {@link LiquidLoader} drop above the percentage line and
 * the line in the quiet grey, the chunk grid kept under it.
 *
 * <p>Vanilla 1.21.8 (javap): {@code LevelLoadingScreen} does not override {@code renderBackground} (Screen's panorama /
 * blur / menu background), so this mixin adds the override and paints black there; {@code render} keeps the progress
 * narration going, then draws the coloured chunk grid centred on screen ({@code renderChunks(g, listener, cx, cy, 2,
 * 0)}) and the percentage text above it. The brand-loop hook sits right before {@code renderChunks}, after vanilla's
 * narration, so the narrator keeps announcing the progress. (1.21.9+ / 26.x: {@code LevelLoadTracker} /
 * {@code ChunkLoadStatusView} and a progress bar.)
 */
@Mixin(LevelLoadingScreen.class)
public abstract class LevelLoadingScreenGlassMixin extends Screen {
   @Unique private boolean lg$loop;   // the brand loop plays this frame
   @Unique private long lg$introStart;

   protected LevelLoadingScreenGlassMixin(Component title) {
      super(title);
   }

   @Override
   public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {
      LoadingCard.black(g, this.width, this.height);
   }

   @Inject(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screens/LevelLoadingScreen;renderChunks(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/server/level/progress/StoringChunkProgressListener;IIII)V"))
   private void lg$brandLoop(GuiGraphics g, int mouseX, int mouseY, float delta, CallbackInfo ci) {
      this.lg$loop = false;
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
         target = "Lnet/minecraft/client/gui/screens/LevelLoadingScreen;renderChunks(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/server/level/progress/StoringChunkProgressListener;IIII)V"))
   private void lg$grid(GuiGraphics g, StoringChunkProgressListener listener, int x, int y, int size, int spacing) {
      if (!this.lg$loop) LevelLoadingScreen.renderChunks(g, listener, x, y, size, spacing);
   }

   /** The percentage line: hidden behind the brand loop, otherwise grey with the drop above it (vanilla's own y). */
   @Redirect(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphics;drawCenteredString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"))
   private void lg$text(GuiGraphics g, Font font, Component text, int x, int y, int color) {
      if (this.lg$loop) {
         return;
      }
      g.drawCenteredString(font, text, x, y, LoadingCard.TEXT_ARGB);
      LiquidLoader.draw(g, this, x, y - LiquidLoader.RISE, -1.0F);
   }
}
