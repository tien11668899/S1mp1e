package dev.s1mp1e.glass.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.GpuTexture;
import java.util.function.Supplier;
import net.minecraft.client.font.GlyphAtlasTexture;
import net.minecraft.client.font.TextRenderLayerSet;
import net.minecraft.client.texture.AbstractTexture;
import net.minecraft.client.texture.NativeImage;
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
 * into its edge and those leftovers show as lines along every side of the glyph quad. 1.21.5 (javap): the constructor
 * {@code (Supplier, TextRenderLayerSet, boolean hasColor)} creates the 256×256 {@code glTexture} with
 * {@code GpuDevice.createTexture(label, hasColor ? RGBA8 : RED8, 256, 256, 1)} (no data), and glyphs are uploaded with
 * {@code CommandEncoder.writeToTexture(texture, NativeImage, 0, x, y, w, h, 0, 0)} (LUMINANCE for TTF glyphs); a
 * zero-filled image of the same format and size goes up through the same encoder once, right after construction. The
 * atlas is also clamped instead of repeated (GpuTexture's default address mode), as 26.x clamps its font sampler: under
 * LINEAR a glyph on the atlas's top or left border would otherwise blend in the texels of the opposite border.
 */
@Mixin(GlyphAtlasTexture.class)
public abstract class FontTextureFixMixin extends AbstractTexture {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void s1mp1e$clearAtlas(Supplier<String> label, TextRenderLayerSet layers, boolean colored, CallbackInfo ci) {
        GpuTexture tex = this.glTexture;
        if (tex == null) return;
        tex.setAddressMode(AddressMode.CLAMP_TO_EDGE);   // applied by GlTexture.checkDirty when a pass binds it
        try (NativeImage blank = new NativeImage(colored ? NativeImage.Format.RGBA : NativeImage.Format.LUMINANCE,
                tex.getWidth(0), tex.getHeight(0), true)) {   // calloc'd: zero-filled
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(tex, blank);
        } catch (Throwable t) {
            System.out.println("[S1mp1e] font atlas clear failed: " + t);
        }
    }
}
