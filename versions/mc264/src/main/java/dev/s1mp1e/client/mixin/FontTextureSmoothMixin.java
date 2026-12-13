package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.systems.SamplerCache;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import net.minecraft.client.gui.font.FontTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Companion to {@link FontSmoothMixin} for WORLD-SPACE text (name tags, signs, text displays).
 *
 * <p>GUI/HUD text picks its sampler per glyph in {@code GlyphRenderState.textureSetup()} (handled by
 * {@link FontSmoothMixin}), but world text samples the atlas's own {@code FontTexture.sampler}, which the
 * constructor creates with {@code SamplerCache.getRepeat(FilterMode.NEAREST)}. mc1211 smoothed both paths
 * through {@code setFilter}; this restores parity with LINEAR, and clamps the edges instead of repeating them:
 * with a linear filter, a glyph on the atlas border would otherwise blend in texels from the opposite side.
 *
 * <p>Scope: {@code FontTexture} is only ever a font glyph atlas, so no other texture is affected. Verified with
 * javap -c against the 26.2 and 26.3 client jars: the single constructor
 * {@code (Supplier, GlyphRenderTypes, boolean)} calls {@code SamplerCache.getRepeat(FilterMode)} exactly once
 * (offset 73, after the {@code AbstractTexture} super call), its result stored into {@code sampler}. The atlas
 * itself starts transparent ({@link FontTextureFixMixin}), so the filter never picks up leftovers.
 */
@Mixin(FontTexture.class)
public class FontTextureSmoothMixin {

    @Redirect(
            method = "<init>",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/SamplerCache;getRepeat(Lcom/mojang/renderpearl/api/textures/FilterMode;)Lcom/mojang/renderpearl/api/textures/GpuSampler;"))
    private GpuSampler s1mp1e$linearWorldText(SamplerCache cache, FilterMode filter) {
        return cache.getClampToEdge(FilterMode.LINEAR);
    }
}
