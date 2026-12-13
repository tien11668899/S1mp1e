package com.seagull.liquidglass.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;

/**
 * 26.4 render passes for our own drawing. A pass now has a {@link RenderPassLayout} (its attachments' formats) and a
 * pipeline is compiled for one subpass of a layout. So we keep pipeline <i>definitions</i> and fetch the compiled one
 * when it is bound, for the subpass the pass is in: the current pipeline cache keys it by (pipeline, subpass) and closes
 * it on a resource reload, which is then simply compiled again (no stale handle can ever be bound — the 12-09 crash).
 * Layouts are made from the formats of the views a pass draws into, once per format set.
 */
public final class Rp {
    private Rp() {
    }

    private static final Map<List<GpuFormat>, RenderPassLayout> LAYOUTS = new HashMap<>();

    /** The single-subpass layout for these attachment formats (colours first, a depth format last if any). */
    public static RenderPassLayout layout(GpuFormat first, GpuFormat... more) {
        List<GpuFormat> key = new ArrayList<>(1 + more.length);
        key.add(first);
        key.addAll(List.of(more));
        synchronized (LAYOUTS) {
            return LAYOUTS.computeIfAbsent(key, k -> RenderPassLayout.simple("s1mp1e " + k, first, more));
        }
    }

    /** The layout of a pass drawing into {@code color} (and {@code depth} when it is not null). */
    public static RenderPassLayout layout(GpuTextureView color, @Nullable GpuTextureView depth) {
        GpuFormat c = color.texture().getFormat();
        return depth == null ? layout(c) : layout(c, depth.texture().getFormat());
    }

    /** The layout of a pass drawing into these colour views (in order) and {@code depth} when it is not null. */
    public static RenderPassLayout layout(List<GpuTextureView> colors, @Nullable GpuTextureView depth) {
        if (colors.isEmpty()) {
            if (depth == null) throw new IllegalArgumentException("a render pass needs an attachment");
            return layout(depth.texture().getFormat());   // depth only (shadow maps)
        }
        GpuFormat[] more = new GpuFormat[colors.size() - 1 + (depth == null ? 0 : 1)];
        for (int i = 1; i < colors.size(); i++) more[i - 1] = colors.get(i).texture().getFormat();
        if (depth != null) more[more.length - 1] = depth.texture().getFormat();
        return layout(colors.getFirst().texture().getFormat(), more);
    }

    /** A pass over one colour view. */
    public static RenderPass pass(CommandEncoder enc, Supplier<String> label, GpuTextureView color, Optional<Vector4fc> clear) {
        return enc.createRenderPass(label, layout(color, null), color, clear);
    }

    /** A pass over one colour view and a depth view. */
    public static RenderPass pass(CommandEncoder enc, Supplier<String> label, GpuTextureView color, Optional<Vector4fc> clear,
                                  @Nullable GpuTextureView depth, OptionalDouble clearDepth) {
        if (depth == null) return pass(enc, label, color, clear);
        return enc.createRenderPass(label, layout(color, depth), color, clear, depth, clearDepth);
    }

    /**
     * A pass over several colour views (each loaded unless it has a clear colour) and an optional depth view: the 26.3
     * {@code RenderPassDescriptor} attachments, in the 26.4 form.
     */
    public static RenderPass pass(CommandEncoder enc, Supplier<String> label, List<GpuTextureView> colors, List<Optional<Vector4fc>> clears,
                                  @Nullable GpuTextureView depth, OptionalDouble clearDepth) {
        RenderPassLayout layout = layout(colors, depth);
        RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(label, layout);
        for (int i = 0; i < colors.size(); i++) {
            Optional<Vector4fc> c = i < clears.size() ? clears.get(i) : Optional.empty();
            b.withAttachment(new RenderPassDescriptor.Attachment(colors.get(i), c.isEmpty(), true,
                    c.map(v -> new RenderPassDescriptor.Attachment.ClearValue(v, 0.0F, (byte) 0)).orElse(null)));
        }
        if (depth != null) {
            b.withAttachment(new RenderPassDescriptor.Attachment(depth, clearDepth.isEmpty(), true,
                    clearDepth.isPresent() ? new RenderPassDescriptor.Attachment.ClearValue(new Vector4f(), (float) clearDepth.getAsDouble(), (byte) 0) : null));
        }
        return enc.createRenderPass(b.build());
    }

    /** A 26.4 descriptor's colour attachments (it lists all attachments in one list, in layout order). */
    public static List<RenderPassDescriptor.Attachment> colorAttachments(RenderPassDescriptor d) {
        List<RenderPassDescriptor.Attachment> out = new ArrayList<>();
        for (RenderPassDescriptor.Attachment a : d.attachments()) {
            if (a != null && a.textureView().texture().getFormat().hasColorAspect()) out.add(a);
        }
        return out;
    }

    /** A 26.4 descriptor's depth (or depth-stencil) attachment, or null. */
    public static RenderPassDescriptor.@Nullable Attachment depthAttachment(RenderPassDescriptor d) {
        for (RenderPassDescriptor.Attachment a : d.attachments()) {
            if (a != null && a.textureView().texture().getFormat().hasDepthAspect()) return a;
        }
        return null;
    }

    /** Bind a pipeline definition, compiled for the subpass this pass is in. */
    public static void bind(RenderPass pass, RenderPipeline pipeline) {
        pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()));
    }

    /** The pipeline compiled for a layout's first subpass, or null when it does not compile (e.g. to test it early). */
    public static @Nullable CompiledRenderPipeline compiled(RenderPipeline pipeline, RenderPassLayout layout) {
        CompiledRenderPipeline c = RenderSystem.getCompiledPipelineNullable(pipeline, layout.subpass(0));
        return c == null || c.isClosed() ? null : c;
    }
}
