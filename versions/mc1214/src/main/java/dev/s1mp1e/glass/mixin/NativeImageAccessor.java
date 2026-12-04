package dev.s1mp1e.glass.mixin;

import net.minecraft.client.texture.NativeImage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * A {@link NativeImage}'s native pixel memory, for the CS2 knife's skin compositors (they read the composite straight
 * into an image and upload decoded PNGs from it). Yarn names the field {@code pointer} from 1.20.1 to 1.21.5; only
 * 1.21.5 also has a public getter.
 */
@Mixin(NativeImage.class)
public interface NativeImageAccessor {
    @Accessor("pointer") long s1mp1e$pointer();
}
