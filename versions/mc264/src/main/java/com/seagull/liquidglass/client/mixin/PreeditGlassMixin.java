package com.seagull.liquidglass.client.mixin;

import net.minecraft.client.gui.GuiPipeline;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.seagull.liquidglass.client.render.GlassSurface;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.IMEPreeditOverlay;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * The IME composition box (the text being typed with Zhuyin / Cangjie before it is committed) was a white box with a
 * bright green rim and black text, next to the glass chat bar. It becomes a glass plate with the same dark scrim as the
 * command suggestions, with white text and caret; the underline on the block being converted stays. Position, size and
 * the candidate-window anchor ({@code setTextInputArea}) are vanilla's.
 */
@Mixin(IMEPreeditOverlay.class)
public abstract class PreeditGlassMixin {

   /** The composition text: white, for the dark glass. */
   @ModifyArg(method = "<init>", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/network/chat/MutableComponent;withColor(I)Lnet/minecraft/network/chat/MutableComponent;"))
   private int lg$whiteText(int color) {
      return 0xFFFFFFFF;
   }

   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blitSprite(Lnet/minecraft/client/gui/GuiPipeline;Lnet/minecraft/resources/Identifier;IIII)V"))
   private void lg$glassBox(GuiGraphicsExtractor g, GuiPipeline pipeline, Identifier sprite, int x, int y, int w, int h,
                            Operation<Void> original) {
      int x1 = x + w, y1 = y + h;
      GlassSurface.plateOrPaint(g, x, y, x1, y1, 0xFF, 0xE0101014);
      GlassSurface.scrim(g, x, y, x1, y1, Math.min(w, h) / 2.0F * 0.5F * 0.24F, 0x78000000);
   }

   @ModifyArg(method = "extractRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;text(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIIZ)V"),
         index = 4)
   private int lg$textColor(int color) {
      return 0xFFFFFFFF;
   }

   @ModifyArg(method = "extractRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/components/TextCursorUtils;extractInsertCursor(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIII)V"),
         index = 3)
   private int lg$caretColor(int color) {
      return 0xFFFFFFFF;
   }
}
