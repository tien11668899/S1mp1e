package com.seagull.liquidglass.client.render;

import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;

/**
 * 26.3's {@code RenderPassDescriptor.builder(label).withColorAttachment(…)…build()} on 26.4: the attachments are listed
 * the same way, and {@link #build()} makes the layout from their formats ({@link Rp#layout}) and the 26.4 descriptor
 * (an attachment with a clear value is cleared, one without keeps its contents; every attachment is stored).
 */
public final class PassDesc {
    private final Supplier<String> label;
    private final List<GpuTextureView> colors = new ArrayList<>();
    private final List<Optional<Vector4fc>> clears = new ArrayList<>();
    private @Nullable GpuTextureView depth;
    private OptionalDouble clearDepth = OptionalDouble.empty();
    private RenderPass.@Nullable RenderArea area;

    private PassDesc(Supplier<String> label) {
        this.label = label;
    }

    public static PassDesc builder(Supplier<String> label) {
        return new PassDesc(label);
    }

    public PassDesc withColorAttachment(GpuTextureView view) {
        return withColorAttachment(view, Optional.empty());
    }

    public PassDesc withColorAttachment(GpuTextureView view, Optional<Vector4fc> clear) {
        colors.add(view);
        clears.add(clear);
        return this;
    }

    public PassDesc withDepthAttachment(GpuTextureView view) {
        return withDepthAttachment(view, OptionalDouble.empty());
    }

    public PassDesc withDepthAttachment(GpuTextureView view, OptionalDouble clear) {
        depth = view;
        clearDepth = clear;
        return this;
    }

    public PassDesc withRenderArea(RenderPass.RenderArea renderArea) {
        area = renderArea;
        return this;
    }

    /** The colour views in order (for code that checks formats). */
    public List<GpuTextureView> colors() {
        return colors;
    }

    public @Nullable GpuTextureView depth() {
        return depth;
    }

    public RenderPassLayout layout() {
        return Rp.layout(colors, depth);
    }

    public RenderPassDescriptor build() {
        RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(label, layout());
        for (int i = 0; i < colors.size(); i++) {
            Optional<Vector4fc> c = clears.get(i);
            b.withAttachment(new RenderPassDescriptor.Attachment(colors.get(i), c.isEmpty(), true,
                    c.map(v -> new RenderPassDescriptor.Attachment.ClearValue(v, 0.0F, (byte) 0)).orElse(null)));
        }
        if (depth != null) {
            b.withAttachment(new RenderPassDescriptor.Attachment(depth, clearDepth.isEmpty(), true,
                    clearDepth.isPresent() ? new RenderPassDescriptor.Attachment.ClearValue(new Vector4f(), (float) clearDepth.getAsDouble(), (byte) 0) : null));
        }
        return area == null ? b.build() : b.build(area);
    }
}
