package dev.s1mp1e.glass.compat.essential.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Room for PingFang's descenders in Essential 1.5's text: the stray marks above some Essential strings.
 *
 * <p>Elementa 787 extracts vanilla-font text as a "special": each string claims a box of its advance width by the
 * 9-unit vanilla line (+1 when it has a shadow, which S1mp1e turns off). The boxes are packed edge to edge into one
 * scratch texture, every string is drawn into it with no scissor, and each box is blitted back to the screen. Vanilla's
 * bitmap glyphs never leave that box. PingFang's descenders (g, y, p, the comma) reach about 1.1 units below it, and a
 * string's last glyph can end up to 0.6 units past its advance. That ink was cut off its own string ("ago" lost the
 * bottom of its g) and landed in whichever box was packed next to it, as short bars and dots above other strings
 * ("Create new world", "42 minutes ago").
 *
 * <p>Two more units on the right and at the bottom keep every glyph inside its own box. The box's top-left corner is
 * where the text is drawn, so only those two edges move; nothing ever drew above the box. Layout measures text itself,
 * so it does not change.
 */
@Pseudo
@Mixin(targets = "gg.essential.elementa.VanillaFontRenderer", remap = false)   // extract: Elementa 774+ (Essential 1.5)
public abstract class EssTextBoundsMixin {
   @Unique private static final String SPECIAL =
         "Lgg/essential/elementa/renderer/ElementaExtractor;special(IIIILgg/essential/elementa/renderer/SpecialRenderer$Factory;Ljava/lang/Object;)V";

   @ModifyArg(method = "extract", at = @At(value = "INVOKE", target = SPECIAL), index = 2)
   private int lg$roomRight(int right, @Local(argsOnly = true) float scale) {
      return right + lg$room(scale);
   }

   @ModifyArg(method = "extract", at = @At(value = "INVOKE", target = SPECIAL), index = 3)
   private int lg$roomBelow(int bottom, @Local(argsOnly = true) float scale) {
      return bottom + lg$room(scale);
   }

   /** Two font units in the extractor's pixels (the box is {@code (width, 9) * scale}). */
   @Unique
   private static int lg$room(float scale) {
      return (int) Math.ceil(2.0F * scale);
   }
}
