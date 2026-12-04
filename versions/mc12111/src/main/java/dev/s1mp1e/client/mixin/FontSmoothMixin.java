package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.textures.FilterMode;
import net.minecraft.client.gui.font.glyphs.BakedSheetGlyph;
import net.minecraft.client.gui.render.state.GlyphRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Anti-aliases the TTF font in GUI/HUD text (1.21.11 port of the 26.2 FontSmoothMixin).
 *
 * <p>1.21.11 brought 26.x's sampler objects: a glyph atlas no longer carries its own filter, and GUI text is drawn
 * through {@link GlyphRenderState#textureSetup()}, which hard-codes
 * {@code RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)} for every glyph. Our PingFang glyphs are
 * baked by FreeType at {@code size x oversample} and shown at ~9px, so NEAREST throws away FreeType's grayscale
 * anti-aliasing (the jagged edges); 1.21.6-1.21.10 smoothed GUI text through the atlas texture's own LINEAR filter
 * ({@code FontTextureSmoothMixin}), which no longer reaches this path.
 *
 * <p>Fix: swap that argument to {@link FilterMode#LINEAR}, but ONLY when the glyph comes from a font glyph atlas
 * ({@code FontTexture}). Every glyph stitched into a FontTexture is a {@code BakedSheetGlyph$GlyphInstance} or
 * {@code BakedSheetGlyph$EffectInstance} (both package-private nested records of {@link BakedSheetGlyph};
 * {@code BakedSheetGlyph} is only ever constructed in {@code FontTexture.add}). Other text renderables (atlas sprites,
 * player heads) are other classes and keep NEAREST, as does every non-text texture.
 *
 * <p>Verified against the 1.21.11 client jar with javap -c: GlyphRenderState.textureSetup()
 * Lnet/minecraft/client/gui/render/TextureSetup; contains {@code getstatic FilterMode.NEAREST} and
 * {@code invokevirtual SamplerCache.getClampToEdge:(Lcom/mojang/blaze3d/textures/FilterMode;)Lcom/mojang/blaze3d/textures/GpuSampler;}
 * exactly once; both nested records carry {@code NestHost: BakedSheetGlyph} (javap -v).
 */
@Mixin(GlyphRenderState.class)
public class FontSmoothMixin {

    // Tiny identity cache (no anonymous/inner classes inside the mixin). Render thread only.
    private static Class<?> s1mp1e$yes0, s1mp1e$yes1, s1mp1e$no0, s1mp1e$no1;

    /** True if the TextRenderable is a nest member of BakedSheetGlyph, i.e. a font-atlas glyph. */
    private static boolean s1mp1e$isFontAtlasGlyph(Class<?> c) {
        if (c == s1mp1e$yes0 || c == s1mp1e$yes1) return true;
        if (c == s1mp1e$no0 || c == s1mp1e$no1) return false;
        // Class literals are remapped with the jar, names in strings are not: at run time 1.21.11 uses intermediary
        // names, so compare classes (NestHost, and the InnerClasses entry the 1.21.11 records also carry), never names.
        boolean yes = c.getNestHost() == BakedSheetGlyph.class || c.getEnclosingClass() == BakedSheetGlyph.class;
        if (yes) { s1mp1e$yes1 = s1mp1e$yes0; s1mp1e$yes0 = c; }
        else     { s1mp1e$no1 = s1mp1e$no0;   s1mp1e$no0 = c; }
        return yes;
    }

    @ModifyArg(
            method = "textureSetup()Lnet/minecraft/client/gui/render/TextureSetup;",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/SamplerCache;getClampToEdge(Lcom/mojang/blaze3d/textures/FilterMode;)Lcom/mojang/blaze3d/textures/GpuSampler;"),
            index = 0)
    private FilterMode s1mp1e$linearFontAtlas(FilterMode filter) {
        Object renderable = ((GlyphRenderState) (Object) this).renderable();
        if (renderable != null && s1mp1e$isFontAtlasGlyph(renderable.getClass())) {
            return FilterMode.LINEAR;   // LINEAR for font glyph atlases -> smooth AA instead of jaggies
        }
        return filter;
    }
}
