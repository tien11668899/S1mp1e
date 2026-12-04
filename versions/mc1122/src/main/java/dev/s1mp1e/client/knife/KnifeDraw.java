package dev.s1mp1e.client.knife;

import net.minecraft.client.renderer.GlStateManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Fixed-function draw of a skinned CS2 mesh (1.12.2 port of mc189o's {@code KnifeDraw}). The mesh has already been
 * skinned into render (eye) space by {@link KnifeRig.Attached#pose(KnifeRig, Mat4, Mat3)} — with the final pose +
 * normal matrices folded in — so each vertex is a plain copy into a client array and drawn under an identity
 * modelview, through the same lightmapped, standard-item-lighting GL state vanilla set up for the held item
 * ({@code ItemRenderer.renderItemInFirstPerson}: {@code rotateArroundXAndY} lighting, {@code setLightmap},
 * {@code enableRescaleNormal}). One draw call per material part. No VBOs (1.12.2's held item is itself
 * fixed-function, so the context is a compatibility one). LWJGL 2 forms of the array calls.
 */
final class KnifeDraw {

    private KnifeDraw() {}

    // per-mesh static geometry buffers (UVs and the triangle index list never change), keyed by mesh identity
    private static final Map<KMesh, FloatBuffer> UV = new IdentityHashMap<KMesh, FloatBuffer>();
    private static final Map<KMesh, IntBuffer> IDX = new IdentityHashMap<KMesh, IntBuffer>();
    // reused per-frame scratch for the skinned positions / normals (grown as needed)
    private static FloatBuffer pos, nrm;

    private static FloatBuffer floats(int n) {
        return ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    private static FloatBuffer uv(KMesh m) {
        FloatBuffer b = UV.get(m);
        if (b == null) { b = floats(m.uv.length); b.put(m.uv).flip(); UV.put(m, b); }
        return b;
    }

    private static IntBuffer idx(KMesh m) {
        IntBuffer b = IDX.get(m);
        if (b == null) {
            b = ByteBuffer.allocateDirect(m.index.length * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
            b.put(m.index).flip();
            IDX.put(m, b);
        }
        return b;
    }

    /** Material part -> GL texture id (0 = skip). */
    interface PartTex { int tex(int part); }

    /**
     * Draw mesh {@code a} (already posed into eye space) with {@code partTex} giving the GL texture id for each
     * material part (0 = skip). {@code light} is unused here (the lightmap is already bound on unit 1).
     */
    static void drawPosed(KnifeRig.Attached a, PartTex partTex, int light) {
        draw(a, partTex, null);
    }

    /**
     * Like {@link #drawPosed} but only the triangles skinned to one body side ({@code 'R'}/{@code 'L'}) — the CS
     * arms mesh carries both arms, and the boxing draws one arm per fist (the left mirrors the right), like vanilla's
     * single first-person arm.
     */
    static void drawPosedSide(KnifeRig.Attached a, PartTex partTex, int light, char side) {
        draw(a, partTex, sideIndex(a.mesh, side));
    }

    private static void draw(KnifeRig.Attached a, PartTex partTex, IntBuffer[] sidePart) {
        KMesh m = a.mesh;
        int vc = m.vertexCount;
        if (pos == null || pos.capacity() < vc * 3) { pos = floats(vc * 3); nrm = floats(vc * 3); }
        pos.clear(); pos.put(a.outPos, 0, vc * 3).flip();
        nrm.clear(); nrm.put(a.outNrm, 0, vc * 3).flip();
        FloatBuffer uvb = uv(m);
        IntBuffer idxb = sidePart == null ? idx(m) : null;

        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int prevArray = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        int prevElem = GL11.glGetInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);

        // Raw GL only inside the attribute push/pop (cull / alpha test / texture enable, alpha func, current colour),
        // so GlStateManager's caches never see a change: what glPopAttrib restores is exactly what they hold
        // (GlassWidgets.edgeFade / MenuBackdrop discipline).
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_CURRENT_BIT);
        GlStateManager.pushMatrix();
        GL11.glLoadIdentity();                                   // vertices are already in eye space
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);               // client arrays, not a VBO
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0);
        GL11.glDisable(GL11.GL_CULL_FACE);                      // the FOV scale / mirror flips winding; draw both sides
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
        GL11.glColor4f(1f, 1f, 1f, 1f);

        GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        GL11.glEnableClientState(GL11.GL_NORMAL_ARRAY);
        GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        GL11.glVertexPointer(3, 0, pos);
        GL11.glNormalPointer(0, nrm);
        GL11.glTexCoordPointer(2, 0, uvb);

        try {
            for (int p = 0; p < m.partStart.length; p++) {
                int tex = partTex.tex(p);
                if (tex <= 0) continue;
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                if (sidePart == null) {
                    idxb.position(m.partStart[p]);
                    idxb.limit(m.partStart[p] + m.partCount[p]);
                    GL11.glDrawElements(GL11.GL_TRIANGLES, idxb);
                    idxb.clear();
                } else {
                    IntBuffer sb = sidePart[p];
                    if (sb != null) { sb.position(0); sb.limit(sb.capacity()); GL11.glDrawElements(GL11.GL_TRIANGLES, sb); }
                }
            }
        } finally {
            if (idxb != null) idxb.clear();
            GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
            GL11.glDisableClientState(GL11.GL_NORMAL_ARRAY);
            GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            GlStateManager.popMatrix();
            GL11.glPopAttrib();

            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevArray);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, prevElem);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
        }
    }

    // ---- per-side triangle filtering (cached per mesh+side) ---------------------------------------------
    private static final Map<KMesh, Map<Character, IntBuffer[]>> SIDE = new IdentityHashMap<KMesh, Map<Character, IntBuffer[]>>();

    /** Per-part direct index buffers holding only triangles skinned to {@code side}. */
    private static IntBuffer[] sideIndex(KMesh m, char side) {
        Map<Character, IntBuffer[]> byChar = SIDE.get(m);
        if (byChar == null) { byChar = new HashMap<Character, IntBuffer[]>(); SIDE.put(m, byChar); }
        IntBuffer[] got = byChar.get(side);
        if (got != null) return got;
        IntBuffer[] out = new IntBuffer[m.partStart.length];
        for (int p = 0; p < m.partStart.length; p++) {
            int s = m.partStart[p], c = m.partCount[p];
            java.util.ArrayList<Integer> keep = new java.util.ArrayList<Integer>();
            for (int i = s; i + 2 < s + c; i += 3) {
                // a triangle belongs to a side if its dominant vertex is skinned there
                if (vertexSide(m, m.index[i]) == side) { keep.add(m.index[i]); keep.add(m.index[i + 1]); keep.add(m.index[i + 2]); }
            }
            if (keep.isEmpty()) { out[p] = null; continue; }
            IntBuffer b = ByteBuffer.allocateDirect(keep.size() * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
            for (int v : keep) b.put(v);
            b.flip();
            out[p] = b;
        }
        byChar.put(side, out);
        return out;
    }

    private static final int TEXTURE_SRGB_DECODE_EXT = 0x8A48, SKIP_DECODE_EXT = 0x8A4A;

    /**
     * Tell the GPU not to sRGB-decode the currently-bound texture on sample. The skin/glove composites are
     * SRGB8_ALPHA8 (so the compositor's linear output is sRGB-encoded on store, matching CS2's own textures), but
     * 1.12.2's fixed-function pipeline multiplies lighting in gamma space and samples item textures raw — a second
     * decode here would darken bright finishes (fade, tiger tooth). Needs GL_EXT_texture_sRGB_decode; a no-op without
     * it (the INVALID_ENUM is cleared), which just leaves the pre-fix look.
     */
    static void skipSrgbDecode() {
        try {
            GL11.glGetError();
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, TEXTURE_SRGB_DECODE_EXT, SKIP_DECODE_EXT);
            GL11.glGetError();
        } catch (Throwable ignored) {}
    }

    /** The body side of a vertex = the side token (_R / _L) in its highest-weight joint's bone name, or 0. */
    private static char vertexSide(KMesh m, int v) {
        float best = -1f; int bj = -1;
        for (int c = 0; c < 4; c++) {
            float w = m.weight[v * 4 + c];
            if (w > best) { best = w; bj = m.joint[v * 4 + c]; }
        }
        if (bj < 0) return 0;
        String bone = m.nodeName[m.jointNode[bj]];
        if (bone.contains("_R")) return 'R';
        if (bone.contains("_L")) return 'L';
        return 0;
    }
}
