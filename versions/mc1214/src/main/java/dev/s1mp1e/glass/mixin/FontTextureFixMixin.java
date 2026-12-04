package dev.s1mp1e.glass.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.font.GlyphAtlasTexture;
import net.minecraft.client.font.TextRenderLayerSet;
import net.minecraft.client.texture.AbstractTexture;
import net.minecraft.client.texture.NativeImage;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Starts every glyph atlas transparent. The faint box around big Latin glyphs ("O" on a name tag up close) came from
 * here: vanilla allocates a {@link GlyphAtlasTexture} without clearing it and only ever writes the glyph rectangles, so
 * the 1-texel spacing between glyphs keeps whatever the memory held — after the start-up font reloads that is often an
 * earlier atlas's glyph ink. Vanilla samples its atlases NEAREST and never reads the spacing, but S1mp1e samples them
 * LINEAR ({@link FontSmoothMixin}), so a glyph drawn larger than its raster blends the texel just outside its rectangle
 * into its edge and those leftovers show as lines along every side of the glyph quad. 1.21.2-1.21.4 (javap): the
 * constructor {@code (TextRenderLayerSet, boolean hasColor)} allocates the 256×256 texture with
 * {@code TextureUtil.prepareImage(hasColor ? RGBA : RED, getGlId(), 256, 256)} (no data), and {@code bake} uploads each
 * glyph with the atlas bound ({@code bindTexture(); glyph.upload(x, y)} → {@code NativeImage.upload}, LUMINANCE for TTF
 * glyphs); a zero-filled image of the same format goes up the same way once, right after construction. The atlas is also
 * clamped instead of repeated (the wrap vanilla leaves at GL's default), as 26.x clamps its font sampler: under LINEAR a
 * glyph on the atlas's top or left border would otherwise blend in the texels of the opposite border.
 */
@Mixin(GlyphAtlasTexture.class)
public abstract class FontTextureFixMixin extends AbstractTexture {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void s1mp1e$clearAtlas(TextRenderLayerSet layers, boolean colored, CallbackInfo ci) {
        // calloc'd (zeroed) image, 256 = the size prepareImage allocated
        NativeImage blank = new NativeImage(colored ? NativeImage.Format.RGBA : NativeImage.Format.LUMINANCE, 256, 256, true);
        try {
            this.bindTexture();
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            blank.upload(0, 0, 0, true);   // closes the image once uploaded
        } catch (Throwable t) {
            blank.close();
            System.out.println("[S1mp1e] font atlas clear failed: " + t);
        }
    }
}
