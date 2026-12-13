package com.seagull.liquidglass.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.gui.GuiPipeline;

/**
 * 26.4: GUI render states name a {@link GuiPipeline}, not a {@link RenderPipeline}. One GuiPipeline per pipeline, made
 * once (its sort key is fixed when it is made, and GuiRenderer batches by it); GuiRenderer compiles the pipeline for its
 * own pass layout ({@code RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass())}).
 */
public final class GuiPipes {
    private GuiPipes() {
    }

    private static final Map<RenderPipeline, GuiPipeline> CACHE = new IdentityHashMap<>();

    public static GuiPipeline of(RenderPipeline pipeline) {
        synchronized (CACHE) {
            return CACHE.computeIfAbsent(pipeline, p -> GuiPipeline.of(() -> p));
        }
    }
}
