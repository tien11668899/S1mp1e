package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.util.function.Supplier;
import net.minecraft.client.gui.font.FontTexture;
import net.minecraft.client.gui.font.GlyphRenderTypes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Starts every glyph atlas transparent. The faint box around big Latin glyphs ("O" on a name tag up close) came from
 * here: vanilla allocates a {@code FontTexture} without clearing it and only ever writes the glyph rectangles, so the
 * 1-texel spacing between glyphs ({@code FontTexture.SPACING}) keeps whatever the memory held — after the start-up font
 * reloads that is often an earlier atlas's glyph ink. Vanilla samples its atlases NEAREST and never reads the spacing,
 * but S1mp1e samples the TTF atlases LINEAR ({@link FontSmoothMixin}, {@link FontTextureSmoothMixin}), so a glyph drawn
 * larger than its raster blends the texel just outside its rectangle into its edge and those leftovers show as lines
 * along every side of the glyph quad. 26.3 (javap): the constructor creates the 256×256 texture (R8 for TTF glyphs,
 * RGBA8 for colour glyphs, usage COPY_DST | COPY_SRC | TEXTURE_BINDING, so it cannot be cleared as a render target) and
 * glyphs are uploaded with {@code writeToTexture(texture, NativeImage, 0, 0, x, y)}; a zero-filled image of the same
 * format goes up the same way once, right after construction.
 */
@Mixin(FontTexture.class)
public abstract class FontTextureFixMixin {
    // 26.4: FontTexture is no AbstractTexture any more; it keeps its atlas as TextureResources
    @org.spongepowered.asm.mixin.Shadow @org.spongepowered.asm.mixin.Final private net.minecraft.client.renderer.texture.TextureResources texture;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void s1mp1e$clearAtlas(net.minecraft.client.renderer.texture.TextureManager textureManager, net.minecraft.resources.Identifier textureId,
                                   GlyphRenderTypes renderTypes, boolean colored, CallbackInfo ci) {
        GpuTexture tex = this.texture == null ? null : this.texture.texture();
        if (tex == null) return;
        try (NativeImage blank = new NativeImage(colored ? NativeImage.Format.RGBA : NativeImage.Format.LUMINANCE,
                tex.getWidth(0), tex.getHeight(0), true)) {
            blank.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), tex);
        } catch (Throwable t) {
            System.out.println("[S1mp1e] font atlas clear failed: " + t);
        }
    }
}
