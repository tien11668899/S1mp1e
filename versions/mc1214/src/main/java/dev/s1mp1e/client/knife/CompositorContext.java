package dev.s1mp1e.client.knife;

import java.util.concurrent.Callable;

/**
 * Where the skin compositors' raw OpenGL runs. 26.x needs a hidden OpenGL context of its own on its Vulkan backend;
 * the Yarn versions render through OpenGL only, so the composite runs in the game's own context (render thread), with
 * every state it touches saved and restored by the compositors ({@link SkinCompositor.GlState}).
 */
final class CompositorContext {
    private CompositorContext() {}

    static <T> T call(Callable<T> job) throws Exception {
        return job.call();
    }
}
