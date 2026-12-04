package dev.s1mp1e.glass.mixin;

import net.minecraft.class_4277;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The CS2 knife's skin compositors read the composited picture straight into a NativeImage's pixel memory
 * ({@code glReadPixels}) and upload decoded inputs from it. 26.x has {@code NativeImage.getPointer()}; 1.13.2's
 * NativeImage is the unmapped {@code net.minecraft.class_4277} (legacy yarn 1.13.2+build.604; NativeImageBackedTexture
 * takes one) and keeps the address in its one private long field, {@code field_20991} (javap).
 */
@Mixin(class_4277.class)
public interface NativeImageAccessor {
    @Accessor("field_20991") long s1mp1e$pointer();
}
