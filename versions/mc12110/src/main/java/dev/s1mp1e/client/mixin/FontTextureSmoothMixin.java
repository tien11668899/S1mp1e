package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.gui.font.FontTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Companion to {@link FontSmoothMixin} for WORLD-SPACE text (name tags, signs, text displays).
 *
 * <p>GUI/HUD text picks its sampler per glyph in {@code GlyphRenderState.textureSetup()} (handled by
 * {@link FontSmoothMixin}), but world text samples the atlas's own {@code FontTexture.sampler}, which the
 * constructor creates with {@code SamplerCache.getRepeat(FilterMode.NEAREST)}. mc1211 smoothed both paths
 * through {@code setFilter}; this restores parity by switching that one argument to LINEAR.
 *
 * <p>Scope: {@code FontTexture} is only ever a font glyph atlas, so no other texture is affected. Verified with
 * javap -c against the 26.2 client jar: the single constructor
 * {@code (Supplier, GlyphRenderTypes, boolean)} calls {@code SamplerCache.getRepeat(FilterMode)} exactly once
 * (offset 73, after the {@code AbstractTexture} super call), its result stored into {@code sampler}.
 */
// 1.21.6-1.21.8: a glyph atlas keeps its filter on the GpuTexture (set once in this constructor) and every text draw,
// GUI or world, samples it as set; this one LINEAR therefore smooths both (26.x: FontSmoothMixin + this, on sampler objects).
@Mixin(FontTexture.class)
public class FontTextureSmoothMixin {

    @ModifyArg(
            method = "<init>",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/textures/GpuTexture;setTextureFilter(Lcom/mojang/blaze3d/textures/FilterMode;Z)V"),
            index = 0)
    private FilterMode s1mp1e$linearWorldText(FilterMode filter) {
        return FilterMode.LINEAR;
    }

    // As 26.x's clamped sampler: with a linear filter, a glyph on the atlas border would otherwise blend in texels from
    // the opposite side. The texture starts REPEAT (GpuTexture's default; the constructor never sets an address mode).
    @Inject(method = "<init>", at = @At("RETURN"))
    private void s1mp1e$clampAtlas(CallbackInfo ci) {
        GpuTexture tex = ((FontTexture) (Object) this).getTexture();
        if (tex != null) tex.setAddressMode(AddressMode.CLAMP_TO_EDGE);
    }
}
