package com.seagull.liquidglass.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.GlassSurface;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.debug.DebugGroupContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * F3 on glass. 26.3 put a grey 0x90505050 box behind every single text line, and this mixin grouped consecutive lines
 * onto one glass card each. 26.4 already draws one box per debug group ({@link DebugGroupContents#extract}: a darker
 * title strip, then the body box), so each group becomes one card: a refracting plate with a grey scrim for readability,
 * from the title strip's top to the body's bottom. The group's 1-pixel accent line at the screen edge stays vanilla's.
 */
@Mixin(DebugGroupContents.class)
public abstract class DebugOverlayGlassMixin {

   /** The title strip (the first fill): part of the card the body fill draws. */
   @WrapOperation(method = "extract", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;fill(IIIII)V", ordinal = 0))
   private void lg$titleStrip(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int argb, Operation<Void> original) {
      if (!(GlassPipeline.ensureReady() && GlassPipeline.usable())) original.call(g, x0, y0, x1, y1, argb);
   }

   /** The body box (the second fill) → the group's glass card, title strip included ({@code top} is the group's top). */
   @WrapOperation(method = "extract", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;fill(IIIII)V", ordinal = 1))
   private void lg$card(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int argb, Operation<Void> original,
                        @Local(argsOnly = true, ordinal = 0) int top) {
      if (!(GlassPipeline.ensureReady() && GlassPipeline.usable())) {
         original.call(g, x0, y0, x1, y1, argb);
         return;
      }
      int cy0 = Math.min(y0, top - 1);
      if (GlassSurface.plate(g, x0, cy0, x1, y1)) {
         GlassSurface.scrim(g, x0, cy0, x1, y1, Math.min(x1 - x0, y1 - cy0) / 2.0F * 0.5F * 0.24F, 0x60000000);
      } else {
         original.call(g, x0, y0, x1, y1, argb);
      }
   }
}
