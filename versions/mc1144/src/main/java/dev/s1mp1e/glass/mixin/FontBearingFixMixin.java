package dev.s1mp1e.glass.mixin;

import net.minecraft.client.font.TrueTypeFont;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Fixes TTF glyphs (our PingFang) being drawn to the right of their place by their own left side bearing: the reason
 * the full-width "（" (U+FF08) showed as a blank gap ("疾跑（切換）" read "疾跑　切換）"), port of the 1.18.2 / 1.19.2 fix.
 *
 * <p>1.14.4 (javap): {@code TrueTypeFont.getGlyph(char)} builds {@code TtfGlyph(font, x0, x1, y0, y1, advance * scale,
 * lsb * scale, index)}, and the glyph puts its bitmap at {@code (lsb * scale + x0 + shiftX) / oversample} from the pen.
 * But {@code x0}, the left edge of {@code stbtt_GetGlyphBitmapBoxSubpixel}'s box, is already
 * {@code floor(xMin * scale + shiftX)}, and a TrueType glyph's {@code xMin} is its left side bearing, so the bearing
 * (and the X shift) is counted twice. A full-width opening bracket sits at the right of its em box, so it landed inside
 * the next character. The bearing argument (index 6 of the synthetic constructor) becomes {@code -shiftX}, so the
 * bitmap lands at {@code x0 / oversample}: its box's left edge, which carries the bearing and the shift once. Advances
 * are unchanged, so text widths and layout stay the same.
 */
@Mixin(TrueTypeFont.class)
public abstract class FontBearingFixMixin {
    @Shadow @Final private float shiftX;

    @ModifyArg(method = "getGlyph(C)Lnet/minecraft/client/font/TrueTypeFont$TtfGlyph;",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/font/TrueTypeFont$TtfGlyph;<init>(Lnet/minecraft/client/font/TrueTypeFont;IIIIFFILnet/minecraft/client/font/TrueTypeFont$1;)V"),
            index = 6)
    private float s1mp1e$bearingFromBitmapBox(float leftSideBearing) {
        return -this.shiftX;
    }
}
