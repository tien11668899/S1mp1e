package dev.s1mp1e.client.real;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 26.4: a render pass names its attachments' formats in its {@link RenderPassLayout}, and vanilla draws the world with fixed
 * global layouts (RenderPassLayouts.COLOR_DEPTH = RGBA8 + D32 …). Real swaps the main target for its HDR scene
 * (RG11B10F / RGBA16F), so those passes would fail RenderPearl's format check. Here a pass whose attachments do not match its
 * layout gets the same layout (same subpasses, same colour / depth / input roles) with the attachments' real formats; every
 * pipeline vanilla binds is compiled for {@code renderPass.activeSubpass()}, so it follows the formats by itself. Inert while
 * formats match (every pass outside Real's frames). Render thread only.
 */
public final class LayoutAdapt {
    private LayoutAdapt() {}

    /** Original layout → its copies by attachment formats. */
    private static final Map<RenderPassLayout, Map<List<GpuFormat>, RenderPassLayout>> COPIES = new IdentityHashMap<>();

    /** FrontendCommandEncoder.createRenderPass HEAD: the descriptor with a layout matching its attachments. */
    public static RenderPassDescriptor adapt(RenderPassDescriptor d) {
        RenderPassLayout layout = d.layout();
        List<GpuFormat> declared = layout.attachmentFormats();
        List<RenderPassDescriptor.Attachment> atts = d.attachments();
        if (atts.size() != declared.size()) return d;   // vanilla's own error message says it better
        List<GpuFormat> actual = null;
        for (int i = 0; i < atts.size(); i++) {
            GpuFormat f = atts.get(i).textureView().texture().getFormat();
            if (f != declared.get(i)) {
                if (actual == null) actual = new ArrayList<>(declared);
                // only a colour for a colour, a depth for a depth: anything else stays an error
                if (f.hasColorAspect() != declared.get(i).hasColorAspect() || f.hasDepthAspect() != declared.get(i).hasDepthAspect()) return d;
                actual.set(i, f);
            }
        }
        if (actual == null) return d;
        RenderPassLayout copy = copy(layout, actual);
        return new RenderPassDescriptor(d.label(), copy, atts, d.renderArea());
    }

    /** {@code layout} with these attachment formats (cached, so pipelines compiled for it are reused). */
    public static RenderPassLayout copy(RenderPassLayout layout, List<GpuFormat> formats) {
        Map<List<GpuFormat>, RenderPassLayout> byFormats = COPIES.computeIfAbsent(layout, k -> new java.util.HashMap<>());
        RenderPassLayout done = byFormats.get(formats);
        if (done != null) return done;
        RenderPassLayout.Builder b = RenderPassLayout.builder(layout.name() + " (" + shortName(formats) + ")");
        List<RenderPassLayout.Builder.Attachment> at = new ArrayList<>();
        for (GpuFormat f : formats) at.add(b.withAttachment(f));
        for (RenderPassLayout.Subpass sp : layout.subpasses()) {
            RenderPassLayout.Builder.Subpass s = b.withSubpass(sp.name());
            for (int i = 0; i < sp.inputAttachments().size(); i++) {
                int a = sp.inputAttachments().getByte(i);
                s.withInputAttachment(a < 0 ? null : at.get(a));
            }
            for (int i = 0; i < sp.colorAttachments().size(); i++) {
                int a = sp.colorAttachments().getByte(i);
                s.withColorAttachment(a < 0 ? null : at.get(a));
            }
            if (sp.depthStencilAttachment() >= 0) s.withDepthAttachment(at.get(sp.depthStencilAttachment()));
        }
        RenderPassLayout copy = b.build();
        byFormats.put(List.copyOf(formats), copy);
        return copy;
    }

    /** True when one of the subpass's colour attachments is an HDR (floating point) format: Real's scene. */
    public static boolean hdr(RenderPassLayout.Subpass sp) {
        List<GpuFormat> formats = sp.renderPassLayout().attachmentFormats();
        for (int i = 0; i < sp.colorAttachments().size(); i++) {
            int a = sp.colorAttachments().getByte(i);
            if (a >= 0) {
                GpuFormat f = formats.get(a);
                if (f == GpuFormat.RG11B10_FLOAT || f == GpuFormat.RGBA16_FLOAT) return true;
            }
        }
        return false;
    }

    /** True when the subpass draws into the R11G11B10 scene (the SCENE_R11 dither). */
    public static boolean r11(RenderPassLayout.Subpass sp) {
        List<GpuFormat> formats = sp.renderPassLayout().attachmentFormats();
        for (int i = 0; i < sp.colorAttachments().size(); i++) {
            int a = sp.colorAttachments().getByte(i);
            if (a >= 0 && formats.get(a) == GpuFormat.RG11B10_FLOAT) return true;
        }
        return false;
    }

    private static String shortName(List<GpuFormat> formats) {
        StringBuilder s = new StringBuilder();
        for (GpuFormat f : formats) {
            if (s.length() > 0) s.append('+');
            s.append(f.name());
        }
        return s.toString();
    }
}
