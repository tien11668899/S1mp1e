package dev.s1mp1e.client.knife;

import dev.s1mp1e.glass.mixin.NativeImageAccessor;
import net.minecraft.client.texture.NativeImage;

import java.util.concurrent.Callable;

/**
 * Where the skin compositors' raw OpenGL runs. 26.3 also runs on Vulkan, where it makes a hidden OpenGL window for this;
 * 1.21.1 is always OpenGL, so the composite runs on the game's own context, on the render thread, with the touched
 * state saved and restored by the compositors themselves.
 */
public final class CompositorContext {
    private CompositorContext() {}

    static <T> T call(Callable<T> job) throws Exception {
        return job.call();
    }

    /** The native address of a {@link NativeImage}'s pixels (26.3's {@code getPointer()}; Yarn keeps it private). */
    static long pointer(NativeImage img) {
        return ((NativeImageAccessor) (Object) img).s1mp1e$pointer();
    }
}
