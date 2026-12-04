package dev.s1mp1e.glass.render;

import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.nio.FloatBuffer;

/**
 * Draws one liquid-glass quad. This is LiquidGlass26's GlassRectRenderState
 * translated to MC 1.17.1's OpenGL 3.2 <b>core</b> profile, and it keeps that
 * class's contracts exactly:
 *
 * <ul>
 *   <li>the quad is expanded by {@code pad} GUI px on every side so the shader
 *       can draw its drop shadow OUTSIDE the shape, while the UVs stay
 *       normalised to the INNER rect (extending past 0..1 over the padding) so
 *       the shader's fwidth px reconstruction is unchanged;</li>
 *   <li>the vertex colour carries the four knobs —
 *       <b>R</b> = corner-radius scale, <b>G</b> = 1-lift (neutral brighten),
 *       <b>B</b> = element opacity, <b>A</b> = frost / neighbour-mask /
 *       enabled-dim depending on the program.</li>
 * </ul>
 *
 * <p>Core profile forbids the fixed-function immediate mode this class used on
 * the 1.8.9-1.16.5 line (glBegin/glColor/glTexCoord/glVertex/glEnd, GL_QUADS,
 * glPushAttrib). The geometry now streams through our own VAO + VBO and is
 * drawn with {@code glDrawArrays(GL_TRIANGLES, ...)} — a quad is two triangles
 * (6 verts) so a whole group still batches into one draw call. All pipeline
 * state (blend/depth/cull/texture) goes through {@link RenderSystem}; the
 * vertex/UV/pad math and the four-knob colour contract are byte-for-byte the
 * same as the immediate-mode path.
 */
public final class GlassRenderer {

    private GlassRenderer() {}

    /** Default frost for panels (26.2's 0x80 alpha knob). */
    public static final float FROST_PANEL = 0.5f;
    /** No frost — pure sharp refraction, used by the hotbar selector. */
    public static final float FROST_NONE  = 1.0f;

    /** 26.2's shadow padding for panels / capsules. */
    public static final float PAD_PANEL = 12f;
    public static final float PAD_PILL  = 18f;

    /**
     * Core draw. {@code kind} selects the program
     * ({@link GlassProgram#GLASS}/{@link GlassProgram#LINE}/{@link GlassProgram#BTN}).
     */
    public static void draw(int kind, float x0, float y0, float x1, float y1,
                            float pad, float r, float g, float b, float a) {
        if (!beginBatch(kind)) return;
        batchQuad(x0, y0, x1, y1, pad, r, g, b, a);
        endBatch();
    }

    // ---- batching (core profile: VAO + VBO + glDrawArrays) ----------------
    //
    // The immediate-mode line did its own glPushAttrib/glBegin/glEnd per quad;
    // core profile makes every one of those an INVALID_OPERATION. Instead each
    // quad appends 6 interleaved vertices (two triangles) to a client-side
    // FloatBuffer, and endBatch uploads the whole group to a VBO and issues a
    // single glDrawArrays. The inventory lattice (up to 46 slots) is therefore
    // one buffer upload + one draw call, not 46 attribute-stack pushes.
    //
    // Vertex layout (matches GlassProgram's glBindAttribLocation + glass.vsh):
    //   loc 0 Position vec2  @ 0    loc 1 UV0 vec2 @ 8    loc 2 Color vec4 @ 16
    //   8 floats = 32 bytes, tightly packed. Colour is 4 FLOATS (not normalized
    //   bytes) so the knobs survive at full float precision as glColor4f gave.
    //
    // A VAO MUST be bound for glDrawArrays in core profile, so we own one; the
    // VBO + attrib pointers are (re)bound while it is bound in endBatch.

    private static final int FLOATS_PER_VERT = 8;
    private static final int STRIDE_BYTES    = FLOATS_PER_VERT * 4; // 32
    private static final int VERTS_PER_QUAD  = 6;                   // 2 triangles

    /** Lazily-created GL objects (0 until first bound; created once, reused). */
    private static int vao = 0, vbo = 0;
    /** MC's VAO/VBO bindings, saved and restored around our draw so its own
     *  GUI rendering in the same frame is not left pointing at VAO 0. */
    private static int prevVao = 0, prevVbo = 0;

    /** Growable client-side staging; grown on demand, uploaded each endBatch. */
    private static FloatBuffer cpu =
            BufferUtils.createFloatBuffer(64 * VERTS_PER_QUAD * FLOATS_PER_VERT);
    private static int vertCount = 0;

    private static int  batchKind = -1;
    private static boolean batchTex;

    /**
     * 1.21.2+ batches every GUI draw until {@code DrawContext.draw()}; 1.21.1 flushed each fill and blit as it came
     * (outside a {@code draw(Runnable)}), which every caller here relies on. So whatever was queued before an
     * immediate-GL quad is flushed first and lands under it, in painter's order. The GUI's DrawContext writes to the
     * client's entity consumers, so flushing those is its {@code draw()}.
     */
    private static void flushGui() {
        net.minecraft.client.MinecraftClient.getInstance().getBufferBuilders().getEntityVertexConsumers().draw();
    }

    /** Begin a group of quads sharing one program. False -> nothing to draw. */
    public static boolean beginBatch(int kind) {
        if (!GlassProgram.ensureReady()) return false;
        if (kind == GlassProgram.GLASS && !GlassProgram.usable())    return false;
        if (kind == GlassProgram.LINE  && !GlassProgram.lineUsable()) return false;
        if (kind == GlassProgram.BTN   && !GlassProgram.btnUsable())  return false;
        if (kind == GlassProgram.ROUND && !GlassProgram.roundUsable()) return false;
        if (kind == GlassProgram.EDGE  && !GlassProgram.edgeUsable()) return false;
        if (kind == GlassProgram.LENS  && !GlassProgram.lensUsable()) return false;
        if (kind == GlassProgram.RING  && !GlassProgram.ringUsable()) return false;
        if (kind == GlassProgram.ARC   && !GlassProgram.arcUsable())  return false;
        if (kind == GlassProgram.LIQUID && !GlassProgram.liquidUsable()) return false;
        batchTex = GlassProgram.needsBackdrop(kind);
        if (batchTex && !SceneCapture.hasBackdrop()) return false;

        flushGui();
        batchKind = kind;
        dev.s1mp1e.glass.render.GlCompat.enableBlend();
        dev.s1mp1e.glass.render.GlCompat.blendFuncSeparate(770, 771, 1, 0); // SRC_ALPHA, ONE_MINUS_SRC_ALPHA, 1, 0
        dev.s1mp1e.glass.render.GlCompat.disableCull();                      // triangles: never cull on winding
        dev.s1mp1e.glass.render.GlCompat.depthMask(false);
        if (batchTex) {
            // Bind our SceneCapture backdrop to unit 0 so the shader's Sampler0
            // (uniform = 0, set in GlassProgram.bind) reads it. Select GL_TEXTURE0
            // THROUGH RenderSystem (not raw GL13.glActiveTexture) so its active-unit
            // cache stays in sync — otherwise the next item model's lightmap bind
            // (unit 2) lands on the wrong unit and the item samples a black lightmap.
            dev.s1mp1e.glass.render.GlCompat.activeTexture(GL13.GL_TEXTURE0);
            dev.s1mp1e.glass.render.GlCompat.bindTexture(SceneCapture.texture());
        }
        GlassProgram.bind(kind); // sets ProjMat/ModelViewMat/Sampler0/ScreenSize/ColorModulator

        if (vao == 0) {
            vao = GL30.glGenVertexArrays();
            vbo = GL15.glGenBuffers();
        }
        cpu.clear();
        vertCount = 0;
        return true;
    }

    /** One quad inside an open batch. Same knob contract as {@link #draw}. */
    public static void batchQuad(float x0, float y0, float x1, float y1,
                                 float pad, float r, float g, float b, float a) {
        if (batchKind < 0) return;
        float w = Math.max(x1 - x0, 1f);
        float h = Math.max(y1 - y0, 1f);
        float u0 = -pad / w, u1 = 1f + pad / w;
        float v0 = -pad / h, v1 = 1f + pad / h;
        float qx0 = x0 - pad, qy0 = y0 - pad, qx1 = x1 + pad, qy1 = y1 + pad;

        // Old GL_QUADS corners, same pos/UV as the immediate-mode path:
        //   A = (qx0,qy0, u0,v0) top-left    B = (qx0,qy1, u0,v1) bottom-left
        //   C = (qx1,qy1, u1,v1) bottom-right D = (qx1,qy0, u1,v0) top-right
        // Quad A-B-C-D -> triangles (A,B,C) + (A,C,D): same winding, same
        // coverage, and because both triangles keep each corner's exact UV the
        // interpolated vLocal (and thus the fwidth px, the SDF, the refraction)
        // is pixel-identical to GL_QUADS.
        vert(qx0, qy0, u0, v0, r, g, b, a); // A
        vert(qx0, qy1, u0, v1, r, g, b, a); // B
        vert(qx1, qy1, u1, v1, r, g, b, a); // C
        vert(qx0, qy0, u0, v0, r, g, b, a); // A
        vert(qx1, qy1, u1, v1, r, g, b, a); // C
        vert(qx1, qy0, u1, v0, r, g, b, a); // D
    }

    /** Append one interleaved vertex (8 floats: pos.xy, uv.xy, rgba). */
    private static void vert(float x, float y, float u, float v,
                             float r, float g, float b, float a) {
        ensure(FLOATS_PER_VERT);
        cpu.put(x).put(y).put(u).put(v).put(r).put(g).put(b).put(a);
        vertCount++;
    }

    /** Grow the staging buffer (doubling) so at least {@code extra} floats fit. */
    private static void ensure(int extra) {
        if (cpu.remaining() >= extra) return;
        int need = cpu.position() + extra;
        int cap  = cpu.capacity();
        while (cap < need) cap <<= 1;
        FloatBuffer bigger = BufferUtils.createFloatBuffer(cap);
        cpu.flip();
        bigger.put(cpu);
        cpu = bigger;
    }

    /** Close the group: upload once, one draw call, restore MC's GL state. */
    public static void endBatch() {
        if (batchKind < 0) return;
        if (vertCount > 0) {
            cpu.flip();
            // Save MC's current bindings so we can restore them (NOT bind 0):
            // MC keeps its own VAO bound across the GUI pass and would otherwise
            // hit "Array object is not active" on every draw after ours.
            prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            prevVbo = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
            GL30.glBindVertexArray(vao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            // Orphan + upload exactly the used floats (buffer's data store is
            // reallocated each frame -> no CPU/GPU sync stall on the stream).
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, cpu, GL15.GL_DYNAMIC_DRAW);
            GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, STRIDE_BYTES, 0L);   // Position
            GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, STRIDE_BYTES, 8L);   // UV0
            GL20.glVertexAttribPointer(2, 4, GL11.GL_FLOAT, false, STRIDE_BYTES, 16L);  // Color
            GL20.glEnableVertexAttribArray(0);
            GL20.glEnableVertexAttribArray(1);
            GL20.glEnableVertexAttribArray(2);
            int prevFbo = GlCompat.bindMainTarget();   // 1.21.5: vanilla passes leave framebuffer 0 bound
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, vertCount);
            GlCompat.restoreTarget(prevFbo);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevVbo);
            GL30.glBindVertexArray(prevVao);
        }
        GlassProgram.unbind();
        batchKind = -1;
        // Put back the state MC's GUI pipeline expects, via RenderSystem only
        // (no glPushAttrib/color4f/enableTexture/enableAlphaTest — none exist in
        // core; the shaders handle their own discard, and MC re-establishes its
        // own program + sampler on its next draw).
        dev.s1mp1e.glass.render.GlCompat.enableCull();
        dev.s1mp1e.glass.render.GlCompat.depthMask(true);
        if (batchTex) {
            // Resync unit 0 THROUGH RenderSystem (not raw GL13) so its active-unit AND
            // texture caches match real GL — else items drawn after us sample our backdrop
            // (invisible) or bind their lightmap to the wrong unit (black). bind 0 defeats
            // the no-op-when-cache-equal short circuit.
            dev.s1mp1e.glass.render.GlCompat.activeTexture(GL13.GL_TEXTURE0);
            dev.s1mp1e.glass.render.GlCompat.bindTexture(0);
        }
        // Leave RenderSystem's shader colour at WHITE so the first vanilla draw after our
        // glass (the leftmost hotbar item, the held-item-name text) is not tinted black by
        // a stale ColorModulator. Cache-defeat: a bare white set no-ops when the cache
        // already reads white while real GL is not, so force the write with a 0 set first.
        RenderSystem.setShaderColor(0f, 0f, 0f, 0f);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        batchTex = false;
    }

    /**
     * Quads given vertex by vertex through {@code kind}'s program with {@code textureId} on unit 0 (Sampler0) instead of
     * the scene backdrop — the glass minimap ({@code dev.s1mp1e.client.minimap}). {@code xyuv} holds 4 floats per vertex
     * (GUI x, y, u, v) and {@code argb} one packed colour per vertex, 4 vertices per quad in A-B-C-D order. Every
     * position goes through {@code m} on the CPU (the caller's DrawContext matrix, which the RenderSystem model-view
     * this program reads does not carry), so the quads follow the same translate/scale as the text drawn over them.
     */
    public static void texturedQuads(int kind, int textureId, float[] xyuv, int[] argb, int vertices, org.joml.Matrix4f m) {
        if (vertices < 4 || !GlassProgram.ensureReady()) return;
        if (kind == GlassProgram.MINIMAP && !GlassProgram.minimapUsable()) return;
        flushGui();
        batchKind = kind;
        batchTex = true;   // endBatch resyncs unit 0 through RenderSystem
        dev.s1mp1e.glass.render.GlCompat.enableBlend();
        dev.s1mp1e.glass.render.GlCompat.blendFuncSeparate(770, 771, 1, 0);   // same as beginBatch
        dev.s1mp1e.glass.render.GlCompat.disableCull();
        dev.s1mp1e.glass.render.GlCompat.depthMask(false);
        dev.s1mp1e.glass.render.GlCompat.activeTexture(GL13.GL_TEXTURE0);
        dev.s1mp1e.glass.render.GlCompat.bindTexture(textureId);
        GlassProgram.bind(kind);
        if (vao == 0) {
            vao = GL30.glGenVertexArrays();
            vbo = GL15.glGenBuffers();
        }
        cpu.clear();
        vertCount = 0;
        for (int q = 0; q + 3 < vertices; q += 4) {
            texVert(xyuv, argb, q, m);       // A
            texVert(xyuv, argb, q + 1, m);   // B
            texVert(xyuv, argb, q + 2, m);   // C
            texVert(xyuv, argb, q, m);       // A
            texVert(xyuv, argb, q + 2, m);   // C
            texVert(xyuv, argb, q + 3, m);   // D
        }
        endBatch();
    }

    private static void texVert(float[] xyuv, int[] argb, int i, org.joml.Matrix4f m) {
        int o = i * 4;
        float x = xyuv[o], y = xyuv[o + 1];
        float sx = m.m00() * x + m.m10() * y + m.m30();
        float sy = m.m01() * x + m.m11() * y + m.m31();
        int c = argb[i];
        vert(sx, sy, xyuv[o + 2], xyuv[o + 3],
             ((c >> 16) & 255) / 255f, ((c >> 8) & 255) / 255f, (c & 255) / 255f, ((c >>> 24) & 255) / 255f);
    }

    // ---- convenience wrappers matching 26.2's call sites -------------------

    /** Refractive glass: corner scale, neutral lift, opacity, frost. */
    public static void glass(float x0, float y0, float x1, float y1,
                             float pad, float corner, float lift,
                             float opacity, float frost) {
        draw(GlassProgram.GLASS, x0, y0, x1, y1, pad, corner, 1f - lift, opacity, frost);
    }

    /** Frosted container panel — 26.2 uses pad 12 and corner ~0.19 (0x31/255). */
    public static void panel(float x0, float y0, float x1, float y1, float opacity) {
        glass(x0, y0, x1, y1, PAD_PANEL, 0.19f, 0f, opacity, FROST_PANEL);
    }

    /** {@link #panel} with an explicit shader corner (body radius = min-side · 0.25 · corner). */
    public static void panel(float x0, float y0, float x1, float y1, float opacity, float corner) {
        glass(x0, y0, x1, y1, PAD_PANEL, corner, 0f, opacity, FROST_PANEL);
    }

    /**
     * One slot-separator cell. {@code mask} is the 4-bit neighbour mask
     * (1=E 2=W 4=S 8=N) the lattice shader reads from vertex alpha.
     */
    public static void latticeCell(float x0, float y0, float x1, float y1,
                                   int mask, float opacity) {
        draw(GlassProgram.LINE, x0, y0, x1, y1, 0f,
             1f, 1f, opacity, (mask * 17) / 255f);
    }

    /** Translucent capsule button: corner 1 = full capsule. */
    public static void button(float x0, float y0, float x1, float y1,
                              float corner, float lift, float opacity, boolean enabled) {
        draw(GlassProgram.BTN, x0, y0, x1, y1, 10f,
             corner, 1f - lift, opacity, enabled ? 1f : 0.4f);
    }

    /** Refracting LENS (switch knob / slider thumb): full-capsule corner, samples the backdrop.
     *  {@code corner} 0..1 of the half-size (1 = capsule), {@code frost} 1 = sharp, &lt;1 = softened. */
    public static void lens(float x0, float y0, float x1, float y1,
                            float corner, float lift, float opacity, float frost) {
        draw(GlassProgram.LENS, x0, y0, x1, y1, 10f, corner, 1f - lift, opacity, frost);
    }

    /**
     * Solid/translucent COLOURED rounded rect with true AA SDF corners (no backdrop,
     * never flickers). {@code radiusPx} is the corner radius in GUI px (clamped to the
     * half-size); {@code argb} is the packed fill colour.
     */
    /**
     * Liquid-glass RING (glass_ring.fsh): the same glass material on an annulus of outer radius {@code outerR} and band
     * width {@code thickness} (screen px), centred on ({@code cx},{@code cy}). Frost 0.5 like the panels, no lift.
     */
    public static void ring(float cx, float cy, float outerR, float thickness, float opacity) {
        ring(cx, cy, outerR, thickness, opacity, 0);
    }

    /** {@code shape}: 0 circle, 1 rounded square, 2 plus wrapping the crosshair (rides on the green knob). */
    public static void ring(float cx, float cy, float outerR, float thickness, float opacity, int shape) {
        ring(cx, cy, outerR, thickness, opacity, shape, 0.45f);
    }

    /** {@code ratio} = the plus arm's half-width / reach (shape 2); quantised to 16 steps on the green knob. */
    public static void ring(float cx, float cy, float outerR, float thickness, float opacity, int shape, float ratio) {
        ring(cx, cy, outerR, thickness, opacity, shape, ratio, 0f);
    }

    /** {@code gap} = the plus's central-hole half-size / reach; >0 wraps a separated crosshair arm by arm. */
    private static int gapCode(float gap) { return Math.max(0, Math.min(14, Math.round(gap / 0.92f * 14f))); }

    public static void ring(float cx, float cy, float outerR, float thickness, float opacity, int shape, float ratio, float gap) {
        if (outerR <= 0f || opacity <= 0f) return;
        float t = Math.max(0.02f, Math.min(1f, thickness / outerR));
        int rc = Math.max(0, Math.min(15, Math.round((ratio - 0.08f) / 0.84f * 15f)));
        float g = shape == 2 ? (gapCode(gap) * 16 + rc) / 255f : (shape == 1 ? 245 / 255f : 1f);   // glass_ring: 255 circle, 245 square, plus = gap*16+ratio
        draw(GlassProgram.RING, cx - outerR, cy - outerR, cx + outerR, cy + outerR, 10f, t, g, opacity, FROST_PANEL);
    }

    /**
     * Flat anti-aliased ARC with round caps (ring_arc.fsh): from 12 o'clock clockwise over {@code progress} (0..1) of a
     * circle of outer radius {@code outerR}, stroke {@code thickness} px, colour {@code argb}.
     */
    public static void arc(float cx, float cy, float outerR, float thickness, float progress, int argb) {
        arc(cx, cy, outerR, thickness, progress, argb, 0);
    }

    /** As {@link #arc(float, float, float, float, float, int)} on {@code shape} (see {@link #ring}). */
    public static void arc(float cx, float cy, float outerR, float thickness, float progress, int argb, int shape) {
        arc(cx, cy, outerR, thickness, progress, argb, shape, 0.45f);
    }

    public static void arc(float cx, float cy, float outerR, float thickness, float progress, int argb, int shape,
                           float ratio) {
        arc(cx, cy, outerR, thickness, progress, argb, shape, ratio, 0f);
    }

    public static void arc(float cx, float cy, float outerR, float thickness, float progress, int argb, int shape,
                           float ratio, float gap) {
        if (outerR <= 0f || progress == 0f || (argb >>> 24) == 0) return;   // progress < 0 = counter-clockwise
        if (!beginBatch(GlassProgram.ARC)) return;
        GlassProgram.setArc(progress, Math.max(0.02f, Math.min(1f, thickness / outerR)), shape, ratio, gap);
        float a = ((argb >>> 24) & 255) / 255f, r = ((argb >> 16) & 255) / 255f,
              g = ((argb >> 8) & 255) / 255f, b = (argb & 255) / 255f;
        batchQuad(cx - outerR, cy - outerR, cx + outerR, cy + outerR, 1f, r, g, b, a);
        endBatch();
    }

    /**
     * The loading screens' liquid drop (liquid.fsh): two discs of radius {@code r} at ({@code cx} ± {@code bx},
     * {@code cy} ± {@code by}) joined by a smooth-min neck of width {@code neck}, all in GUI px, filled flat with
     * {@code argb} and SDF anti-aliased, no backdrop. Drawn on a square of half-size {@code half} around the centre, which
     * must hold the whole drop ({@code |b| + r + neck / 4}).
     */
    public static void liquid(float cx, float cy, float half, float bx, float by, float r, float neck, int argb) {
        if (half <= 0f || !beginBatch(GlassProgram.LIQUID)) return;
        GlassProgram.setLiquid(bx / half, by / half, r / half, neck / half);
        float a = ((argb >>> 24) & 255) / 255f, rr = ((argb >> 16) & 255) / 255f,
              g = ((argb >> 8) & 255) / 255f, b = (argb & 255) / 255f;
        batchQuad(cx - half, cy - half, cx + half, cy + half, 0f, rr, g, b, a);
        endBatch();
    }

    public static void roundRect(float x0, float y0, float x1, float y1, float radiusPx, int argb) {
        if (!beginBatch(GlassProgram.ROUND)) return;
        float half = Math.min(x1 - x0, y1 - y0) / 2f;
        float corner = half <= 0f ? 0f : Math.min(1f, radiusPx / half);
        GlassProgram.setCorner(corner);
        float a = ((argb >>> 24) & 255) / 255f, r = ((argb >> 16) & 255) / 255f,
              g = ((argb >> 8) & 255) / 255f, b = (argb & 255) / 255f;
        batchQuad(x0, y0, x1, y1, 1f, r, g, b, a);   // pad=1 -> 1px AA margin for the SDF
        endBatch();
    }

    /**
     * One iOS-26 scroll-edge band: samples the captured composite and ramps a
     * gaussian blur + dark fade strongest at the OUTER edge, feathering to sharp
     * inside. {@code (x0,y0)-(x1,y1)} is the band rect in GUI px; when
     * {@code outerIsTop} the band's top row (y0) is the outer/frame edge (v=0),
     * otherwise the bottom row (y1) is. {@code alpha} is the whole-band opacity
     * (open fade × scroll amount), carried in vertex BLUE per the knob contract.
     */
    public static void edgeBand(float x0, float y0, float x1, float y1,
                                boolean outerIsTop, float radiusPx, float dim, float alpha) {
        if (!beginBatch(GlassProgram.EDGE)) return;
        GlassProgram.setEdge(radiusPx, dim);
        float vTop = outerIsTop ? 0f : 1f;
        float vBot = outerIsTop ? 1f : 0f;
        // edge.fsh reads only vColor.b (opacity) and vLocal (= UV0); u is unused,
        // v carries the 0(outer)->1(inner) ramp. Cull is off, so winding is free.
        vertEdge(x0, y0, 0f, vTop, alpha);
        vertEdge(x0, y1, 0f, vBot, alpha);
        vertEdge(x1, y1, 1f, vBot, alpha);
        vertEdge(x0, y0, 0f, vTop, alpha);
        vertEdge(x1, y1, 1f, vBot, alpha);
        vertEdge(x1, y0, 1f, vTop, alpha);
        endBatch();
    }

    private static void vertEdge(float x, float y, float u, float v, float opacity) {
        vert(x, y, u, v, 1f, 1f, opacity, 1f);
    }
}
