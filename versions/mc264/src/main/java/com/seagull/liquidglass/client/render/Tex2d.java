package com.seagull.liquidglass.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;

/**
 * 26.4 has no {@code DynamicTexture}: an image is uploaded as {@link TextureResources} and registered under an id with an
 * {@link ExternalTextureProvider} (which never closes it). This keeps 26.3's uses short: register (the image is closed
 * once it is on the GPU; a texture we registered under the same id before is closed), update in place, release.
 */
public final class Tex2d {
    private Tex2d() {
    }

    private static final Map<Identifier, TextureResources> OWNED = new HashMap<>();

    public static GpuSampler sampler(boolean linear) {
        return linear ? RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR) : RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST);
    }

    /** Upload an RGBA image without registering it (closes the image). */
    public static TextureResources upload(Supplier<String> label, NativeImage image, boolean linear) {
        return upload(label, image, sampler(linear));
    }

    public static TextureResources upload(Supplier<String> label, NativeImage image, GpuSampler sampler) {
        try {
            return TextureResources.from2dImage(label, image, sampler);
        } finally {
            image.close();
        }
    }

    /** Upload {@code image} and register it as {@code id} (closes the image). {@code linear}: bilinear, clamped. */
    public static TextureResources register(Identifier id, Supplier<String> label, NativeImage image, boolean linear) {
        return register(id, label, image, sampler(linear));
    }

    /** Same, with a sampler of the caller's (e.g. repeat + linear for textures whose UVs tile). */
    public static TextureResources register(Identifier id, Supplier<String> label, NativeImage image, GpuSampler sampler) {
        TextureResources res = upload(label, image, sampler);
        Minecraft.getInstance().getTextureManager().registerProvider(id, new ExternalTextureProvider(res));
        TextureResources old;
        synchronized (OWNED) {
            old = OWNED.put(id, res);
        }
        if (old != null && old != res) old.close();
        return res;
    }

    /** Write a same-sized image into a texture made here (closes the image). */
    public static void update(TextureResources res, NativeImage image) {
        try {
            image.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), res.texture());
        } finally {
            image.close();
        }
    }

    /** Unregister {@code id} and close the texture registered under it here. */
    public static void release(Identifier id) {
        Minecraft.getInstance().getTextureManager().release(id);
        TextureResources old;
        synchronized (OWNED) {
            old = OWNED.remove(id);
        }
        if (old != null) old.close();
    }
}
