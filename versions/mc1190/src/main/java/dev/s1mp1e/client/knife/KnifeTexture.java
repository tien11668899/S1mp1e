package dev.s1mp1e.client.knife;

import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;

/**
 * A knife-pack or composited skin texture, sampled bilinear and wrapping (CS2 UVs tile, and the vanilla nearest filter
 * shimmers on 2K textures) — 26.x gives these textures a LINEAR / REPEAT sampler. 1.19.2: the image is uploaded by
 * {@link NativeImageBackedTexture} (a fresh GL texture wraps REPEAT; the upload never clamps it), and since every entity
 * render layer resets the filter to NEAREST before it draws ({@code RenderPhase.Texture(id, blur = false, ...)}), the
 * filter is pinned to LINEAR here, no mipmaps.
 */
final class KnifeTexture extends NativeImageBackedTexture {
    KnifeTexture(NativeImage image) {
        super(image);
    }

    @Override
    public void setFilter(boolean bilinear, boolean mipmap) {
        super.setFilter(true, false);
    }
}
