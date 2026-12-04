package dev.s1mp1e.glass.mixin;

import net.minecraft.class_4132;
import net.minecraft.class_4135;
import net.minecraft.class_4136;
import net.minecraft.class_4277;
import net.minecraft.client.texture.AbstractTexture;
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
 * here: vanilla allocates a glyph atlas ({@code class_4132}, GlyphAtlasTexture) without clearing it and only ever
 * writes the glyph rectangles, so the 1-texel spacing between glyphs (the slot packer splits at {@code x + width + 1} /
 * {@code y + height + 1}) keeps whatever the memory held. Vanilla samples its atlases NEAREST and never reads the
 * spacing, but S1mp1e samples the TTF atlases LINEAR ({@link GlyphAtlasSmoothMixin}), so a glyph drawn larger than its
 * raster blends the texel just outside its rectangle into its edge and those leftovers show as lines along every side
 * of the glyph quad. 1.13.2 (javap, legacy yarn): the constructor allocates the 256×256 texture with
 * {@code TextureUtil.method_19531(RGBA | INTENSITY, glId, 256, 256)} (a {@code glTexImage2D} with no data), and glyphs
 * go up through {@code class_4135.method_18473(x, y)} (RenderableGlyph.upload) → NativeImage ({@code class_4277})
 * upload with the atlas bound ({@code method_18470}, getGlyphRenderer, binds it first). A zero-filled image of the
 * matching format (RGBA for colour glyphs, LUMINANCE for TTF glyphs) goes up the same way once, right after
 * construction (1.13.2 uploads at once, on the render thread).
 *
 * <p>Also, like 26.x's {@code FontTextureSmoothMixin}, the atlas is clamped instead of repeated, so a glyph on the
 * atlas border never blends in texels from the opposite side. Every NativeImage upload resets the bound texture's wrap
 * to GL_REPEAT ({@code method_19480(false)}, setTextureClamp), so the clamp is put back right after each glyph upload.
 */
@Mixin(class_4132.class)
public abstract class FontTextureFixMixin extends AbstractTexture {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void s1mp1e$clearAtlas(Identifier id, boolean hasColor, CallbackInfo ci) {
        try (class_4277 blank = new class_4277(hasColor ? class_4277.class_4278.RGBA : class_4277.class_4278.LUMINANCE,
                256, 256, true)) {
            this.method_19530();                    // bindTexture
            blank.method_19466(0, 0, 0, false);     // upload(level 0, x 0, y 0, no mipmap)
        } catch (Throwable t) {
            System.out.println("[S1mp1e] font atlas clear failed: " + t);
        }
    }

    @Inject(method = "method_18470", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/class_4135;method_18473(II)V", shift = At.Shift.AFTER))
    private void s1mp1e$clampAtlas(class_4135 glyph, CallbackInfoReturnable<class_4136> cir) {
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
    }
}
