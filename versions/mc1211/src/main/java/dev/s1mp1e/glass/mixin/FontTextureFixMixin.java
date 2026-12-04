package dev.s1mp1e.glass.mixin;

import net.minecraft.client.font.GlyphAtlasTexture;
import net.minecraft.client.font.TextRenderLayerSet;
import net.minecraft.client.texture.AbstractTexture;
import net.minecraft.client.texture.NativeImage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Starts every glyph atlas transparent (1.21.1 twin of 26.3's FontTextureFixMixin; 26.x's {@code FontTexture} is Yarn's
 * {@link GlyphAtlasTexture}). The faint box around big Latin glyphs ("O" on a name tag up close) came from here: vanilla
 * allocates each atlas without clearing it and only ever writes the glyph rectangles, so the 1-texel spacing between
 * glyphs keeps whatever the memory held, often an earlier atlas's glyph ink. Vanilla samples its atlases NEAREST and
 * never reads the spacing, but S1mp1e samples them LINEAR ({@link FontSmoothMixin}), so a glyph drawn larger than its
 * raster blends the texel just outside its rectangle into its edge and those leftovers show as lines along every side
 * of the glyph quad. 1.21.1 (javap): the constructor {@code (TextRenderLayerSet, boolean hasColor)} allocates the
 * 256×256 texture with {@code TextureUtil.prepareImage(hasColor ? RGBA : RED, getGlId(), 256, 256)} (no data, texture
 * left bound), and a TTF glyph goes up as a {@code NativeImage(LUMINANCE, w, h, false)} through
 * {@code upload(0, x, y, 0, 0, w, h, false, true)} with the atlas bound; a calloc'd (zero-filled) image of the atlas's
 * format and size goes up the same way once, at 0,0, right after construction.
 */
@Mixin(GlyphAtlasTexture.class)
public abstract class FontTextureFixMixin extends AbstractTexture {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void s1mp1e$clearAtlas(TextRenderLayerSet textRenderLayers, boolean hasColor, CallbackInfo ci) {
        int size = 256;   // what the constructor allocates (javap: sipush 256 for the root slot and prepareImage)
        try {
            NativeImage blank = new NativeImage(hasColor ? NativeImage.Format.RGBA : NativeImage.Format.LUMINANCE,
                    size, size, true);   // true = calloc: all zero
            this.bindTexture();
            blank.upload(0, 0, 0, 0, 0, size, size, false, true);   // as a glyph upload; closes the image
        } catch (Throwable t) {
            System.out.println("[S1mp1e] font atlas clear failed: " + t);
        }
    }
}
