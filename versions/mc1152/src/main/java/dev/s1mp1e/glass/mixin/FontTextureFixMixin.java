package dev.s1mp1e.glass.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.font.GlyphAtlasTexture;
import net.minecraft.client.font.GlyphRenderer;
import net.minecraft.client.font.RenderableGlyph;
import net.minecraft.client.texture.AbstractTexture;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.util.Identifier;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Starts every glyph atlas transparent. The faint box around big Latin glyphs ("O" on a name tag up close) came from
 * here: vanilla allocates a {@link GlyphAtlasTexture} without clearing it and only ever writes the glyph rectangles,
 * so the 1-texel spacing between glyphs ({@code Slot.findSlotFor} splits at {@code x + width + 1} /
 * {@code y + height + 1}) keeps whatever the memory held. Vanilla samples its atlases NEAREST and never reads the
 * spacing, but S1mp1e samples the TTF atlases LINEAR ({@link FontSmoothMixin}), so a glyph drawn larger than its
 * raster blends the texel just outside its rectangle into its edge and those leftovers show as lines along every side
 * of the glyph quad. 1.15.2 (javap): the constructor allocates the 256×256 texture with
 * {@code TextureUtil.prepareImage(RGBA | INTENSITY, glId, 256, 256)} (a {@code glTexImage2D} with no data), and glyphs go
 * up through {@code RenderableGlyph.upload(x, y)} → {@code NativeImage.upload} with the atlas bound
 * ({@code getGlyphRenderer} binds it first). A zero-filled image of the matching format (RGBA for colour glyphs,
 * LUMINANCE for TTF glyphs) goes up the same way once, right after construction, on the render thread the constructor
 * already asserts.
 *
 * <p>Also, like 26.x's {@code FontTextureSmoothMixin}, the atlas is clamped instead of repeated, so a glyph on the
 * atlas border never blends in texels from the opposite side. Every {@code NativeImage.upload} resets the bound
 * texture's wrap to GL_REPEAT ({@code setTextureClamp(false)}), so the clamp is put back right after each glyph upload.
 */
@Mixin(GlyphAtlasTexture.class)
public abstract class FontTextureFixMixin extends AbstractTexture {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void s1mp1e$clearAtlas(Identifier id, boolean hasColor, CallbackInfo ci) {
        try (NativeImage blank = new NativeImage(hasColor ? NativeImage.Format.RGBA : NativeImage.Format.LUMINANCE,
                256, 256, true)) {
            this.bindTexture();
            blank.upload(0, 0, 0, false);
        } catch (Throwable t) {
            System.out.println("[S1mp1e] font atlas clear failed: " + t);
        }
    }

    @Inject(method = "getGlyphRenderer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/font/RenderableGlyph;upload(II)V", shift = At.Shift.AFTER))
    private void s1mp1e$clampAtlas(RenderableGlyph glyph, CallbackInfoReturnable<GlyphRenderer> cir) {
        if (!RenderSystem.isOnRenderThreadOrInit()) return;   // the upload (and its bind) were queued for later
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
    }
}
