package dev.s1mp1e.client.knife;

import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;

/**
 * A knife-pack texture (pack colour maps, composited knife / glove skins), sampled bilinear and repeating: CS2 UVs tile,
 * and vanilla's nearest filter shimmers on 2K textures. 1.20.1 stand-in for 26.3's DynamicTexture with a LINEAR / REPEAT
 * sampler: the entity render layers call {@code setFilter(false, false)} on every draw, so this texture keeps LINEAR
 * (the wrap is REPEAT from the upload).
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
