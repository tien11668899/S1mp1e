package dev.s1mp1e.glass.mixin;

import net.minecraft.client.font.GlyphAtlasTexture;
import net.minecraft.client.texture.AbstractTexture;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Starts every glyph atlas transparent. The faint box around big Latin glyphs ("O" on a name tag up close) came from
 * here: vanilla allocates a {@link GlyphAtlasTexture} without clearing it and only ever writes the glyph rectangles, so
 * the 1-texel spacing between glyphs (its {@code Slot} packer) keeps whatever the memory held — after the start-up font
 * reloads that is often an earlier atlas's glyph ink. Vanilla samples its atlases NEAREST and never reads the spacing,
 * but S1mp1e samples them LINEAR ({@link FontSmoothMixin}, {@link FontSmoothFilterMixin}), so a glyph drawn larger than
 * its raster blends the texel just outside its rectangle into its edge and those leftovers show as lines along every
 * side of the glyph quad.
 *
 * <p>1.19.2 (javap, yarn 1.19.2+build.28): the constructor {@code (Identifier, boolean hasColor)} allocates the 256×256
 * texture with {@code TextureUtil.prepareImage(hasColor ? RGBA : RED, getGlId(), 256, 256)} (a null-data
 * glTexImage2D, which leaves it bound), and glyphs go up through {@code NativeImage.upload(level, x, y, ...)} while the
 * atlas is bound. So right after construction a calloc'd (zero-filled) NativeImage of the matching format (RGBA, or
 * LUMINANCE = GL_RED) goes up the same way at 0,0, with {@code clamp = true}: vanilla's upload then also sets the wrap
 * to CLAMP_TO_EDGE, which no later glyph upload resets (it only writes the wrap when clamping), so a LINEAR tap past the
 * atlas border reads its own edge instead of the opposite side (the 26.x FontTextureSmoothMixin's clamp). The filter it
 * sets is LINEAR, as S1mp1e samples every glyph atlas anyway.
 */
@Mixin(GlyphAtlasTexture.class)
public abstract class FontTextureFixMixin {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void s1mp1e$clearAtlas(Identifier id, boolean hasColor, CallbackInfo ci) {
        NativeImage blank = null;
        try {
            ((AbstractTexture) (Object) this).bindTexture();   // already bound by prepareImage; deferred off-thread
            blank = new NativeImage(hasColor ? NativeImage.Format.RGBA : NativeImage.Format.LUMINANCE,
                    256, 256, true);   // useStb = calloc: all zero
            // level 0 at 0,0, the whole image; blur (LINEAR), clamp (CLAMP_TO_EDGE), no mipmap; closed by the upload
            blank.upload(0, 0, 0, 0, 0, 256, 256, true, true, false, true);
            blank = null;
        } catch (Throwable t) {
            if (blank != null) blank.close();
            System.out.println("[S1mp1e] font atlas clear failed: " + t);
        }
    }
}
