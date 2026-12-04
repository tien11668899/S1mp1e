package dev.s1mp1e.glass.mixin;

import net.minecraft.client.texture.NativeImage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The CS2 knife's skin compositors read the composited picture straight into a {@link NativeImage}'s pixel memory
 * ({@code glReadPixels}) and upload decoded inputs from it. 26.x has {@code NativeImage.getPointer()}; 1.15.2 keeps the
 * address in the private {@code pointer} field (javap, yarn 1.15.2+build.17: {@code private long pointer}).
 */
@Mixin(NativeImage.class)
public interface NativeImageAccessor {
    @Accessor("pointer") long s1mp1e$pointer();
}
