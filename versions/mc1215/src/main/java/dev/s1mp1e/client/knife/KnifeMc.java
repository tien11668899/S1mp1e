package dev.s1mp1e.client.knife;

import dev.s1mp1e.glass.mixin.NativeImageAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.util.SkinTextures;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.Identifier;

import java.nio.file.Path;

/**
 * The few Minecraft calls of the CS2 knife that differ between the Yarn versions — this is 1.21.5's. Everything else
 * in this package (and {@code KnifeInventoryScreen}) is the same source on every Yarn version from 1.21.2 to 1.21.5;
 * a port to another Yarn version starts by rewriting only this class.
 */
public final class KnifeMc {
    private KnifeMc() {}

    public static Identifier id(String namespace, String path) {
        return Identifier.of(namespace, path);
    }

    public static Path gameDir() {
        return MinecraftClient.getInstance().runDirectory.toPath();
    }

    /** Registers {@code image} (the texture owns it from now on) as a bilinear, repeating texture. Render thread. */
    public static void registerTexture(Identifier id, String label, NativeImage image) {
        MinecraftClient.getInstance().getTextureManager().registerTexture(id, new SmoothTexture(label, image));
    }

    public static void releaseTexture(Identifier id) {
        MinecraftClient.getInstance().getTextureManager().destroyTexture(id);
    }

    /** The image's native pixel memory (for raw GL reads and uploads). */
    public static long pointer(NativeImage image) {
        return ((NativeImageAccessor) (Object) image).s1mp1e$pointer();
    }

    public static int selectedSlot(PlayerEntity player) {
        return player.getInventory().getSelectedSlot();
    }

    public static Identifier skinTexture(AbstractClientPlayerEntity player) {
        return player.getSkinTextures().texture();
    }

    public static boolean slimSkin(AbstractClientPlayerEntity player) {
        return player.getSkinTextures().model() == SkinTextures.Model.SLIM;
    }

    /**
     * CS2 textures want a bilinear filter (their UVs tile — GL's default REPEAT wrap — and nearest shimmers on 2K
     * textures). The entity render layers ask every texture for nearest on each draw ({@code setFilter(false, false)}),
     * so the filter is pinned here instead of set once (26.x gives these textures their own sampler).
     */
    static final class SmoothTexture extends NativeImageBackedTexture {
        SmoothTexture(String label, NativeImage image) {
            super(() -> "s1mp1e:" + label, image);
        }

        @Override
        public void setFilter(boolean bilinear, boolean mipmap) {
            super.setFilter(true, false);
        }
    }
}
