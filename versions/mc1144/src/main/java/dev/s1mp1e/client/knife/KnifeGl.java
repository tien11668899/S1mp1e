package dev.s1mp1e.client.knife;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.system.MemoryUtil;

import java.nio.IntBuffer;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * The fixed-function draw of the CPU-skinned viewmodel on 1.13.2 / 1.14.4, which have no MatrixStack or
 * VertexConsumer: the first-person hand pass is GL matrices and immediate draws. Each posed mesh is drawn straight
 * from its staging buffer ({@link KnifeRig.Attached#stage}, 36-byte vertices: position 3f at 0, uv 2f at 16, normal
 * 3 bytes at 32) as client-side vertex / texcoord / normal arrays with {@code glDrawElements} over the mesh's own
 * triangle indices — no per-corner copy at all. The GL modelview stays the hand pass's (view bob + sway), so the mesh
 * arrives in hand space; the lightmap is the constant unit-1 coordinate the pass already set, the light the item
 * lighting it already enabled — the same shading vanilla gives a held item.
 *
 * <p>State: {@link #begin} pushes the enable / current / colour-buffer / depth / polygon / lighting / texture
 * attribute groups and the client vertex-array state, then sets an opaque cutout draw (alpha test > 0.1, no blend,
 * depth test LEQUAL with writes, back-face culling — clockwise front faces for a mirrored, left-handed viewmodel —
 * normalize, smooth shading, colour white). Everything is raw GL, so {@link #end}'s pops put GL back exactly where
 * GlStateManager's caches think it is; the program, the array / element buffer bindings and the active texture unit
 * are queried and restored by hand.
 */
final class KnifeGl {

    private KnifeGl() {}

    private static final int STRIDE = KnifeRig.Attached.STRIDE;
    private static final int ATTRIBS = GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_COLOR_BUFFER_BIT
            | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_POLYGON_BIT | GL11.GL_LIGHTING_BIT | GL11.GL_TEXTURE_BIT;

    private static int depth;
    private static int prevProgram, prevArray, prevElement, prevActive;

    /** Index arrays as direct buffers, per (identity of the) int[]: a mesh's own indices, or CsArm's one-side list. */
    private static final Map<int[], IntBuffer> INDICES = new WeakHashMap<>();

    static IntBuffer indices(int[] idx) {
        IntBuffer b = INDICES.get(idx);
        if (b == null) {
            b = BufferUtils.createIntBuffer(Math.max(1, idx.length));
            b.put(idx).flip();
            INDICES.put(idx, b);
        }
        return b;
    }

    /** Saves the state and sets up the opaque draw. Pair with {@link #end} in a finally. */
    static void begin(boolean mirrored) {
        if (depth++ > 0) { GL11.glFrontFace(mirrored ? GL11.GL_CW : GL11.GL_CCW); return; }
        prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        prevArray = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        prevElement = GL11.glGetInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL11.glPushAttrib(ATTRIBS);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        if (prevProgram != 0) GL20.glUseProgram(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glDepthMask(true);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glCullFace(GL11.GL_BACK);
        GL11.glFrontFace(mirrored ? GL11.GL_CW : GL11.GL_CCW);
        GL11.glEnable(GL11.GL_NORMALIZE);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        for (int u = 3; u >= 1; u--) {                  // the lightmap (unit 1) must come from its constant coordinate
            GL13.glClientActiveTexture(GL13.GL_TEXTURE0 + u);
            GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        }
        GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
        GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
        GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        GL11.glEnableClientState(GL11.GL_NORMAL_ARRAY);
    }

    static void end() {
        if (--depth > 0) return;
        GL11.glPopClientAttrib();
        GL11.glPopAttrib();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevArray);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, prevElement);
        GL13.glActiveTexture(prevActive);
        if (prevProgram != 0) GL20.glUseProgram(prevProgram);
    }

    /** Points the client arrays at a posed mesh's staging buffer. */
    static void arrays(KnifeRig.Attached a) {
        long s = a.stage;
        GL11.glVertexPointer(3, GL11.GL_FLOAT, STRIDE, s);
        GL11.glTexCoordPointer(2, GL11.GL_FLOAT, STRIDE, s + 16);
        GL11.glNormalPointer(GL11.GL_BYTE, STRIDE, s + 32);
    }

    /** Triangles {@code idx[start .. start + count)} with texture {@code glTex} (call {@link #arrays} first). */
    static void triangles(IntBuffer idx, int start, int count, int glTex) {
        int n = count - count % 3;
        if (n <= 0 || glTex == 0) return;
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, glTex);
        GL11.glDrawElements(GL11.GL_TRIANGLES, n, GL11.GL_UNSIGNED_INT, MemoryUtil.memAddress(idx) + 4L * start);
    }

    /** Blending on (straight alpha) for a translucent layer, or back off. Inside begin / end only. */
    static void translucent(boolean on) {
        if (on) {
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        } else {
            GL11.glDisable(GL11.GL_BLEND);
        }
    }
}
