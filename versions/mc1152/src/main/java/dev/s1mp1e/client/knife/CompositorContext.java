package dev.s1mp1e.client.knife;

import java.util.concurrent.Callable;

/**
 * Where the skin compositors' raw OpenGL runs. 26.x also renders through Vulkan, where it has to make a hidden SDL window
 * with its own OpenGL context first; 1.13.2-1.16.5 are OpenGL only, so the compositors always run on the game's own
 * context (render thread), as 26.x does on its OpenGL backend. They save and restore every GL state they touch.
 */
public final class CompositorContext {
    private CompositorContext() {}

    static <T> T call(Callable<T> job) throws Exception {
        return job.call();
    }
}
