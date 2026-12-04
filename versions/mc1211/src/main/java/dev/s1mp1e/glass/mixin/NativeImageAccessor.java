package dev.s1mp1e.glass.mixin;

import net.minecraft.client.texture.NativeImage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The address of a {@link NativeImage}'s pixel memory (26.3 has a public {@code getPointer()}): the CS2 knife's skin
 * compositors read the composite back straight into an image and upload decoded inputs from one.
 */
@Mixin(NativeImage.class)
public interface NativeImageAccessor {
    @Accessor("pointer")
    long s1mp1e$pointer();
}
