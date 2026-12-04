package dev.s1mp1e.client.minimap;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.Charset;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;

/**
 * The minimap's own GL (GL 2.1 compatibility profile, GLSL 120): its program, the ring texture and the quad stream.
 * Self-contained like {@code glass.render.MotionBlur}, so the shared {@code GlassProgram} is left alone.
 *
 * <ul>
 *   <li><b>Program.</b> {@code glass.vsh} + {@code minimap.fsh} (the mc189o GLSL 120 shader), compiled once from the
 *       classpath. Uniforms: {@code Sampler0} = unit 0, {@code ColorModulator} = white, {@code MapSize} = the texture
 *       side (GLSL 120 has no {@code textureSize}).</li>
 *   <li><b>Texture.</b> A raw GL RGBA8 texture, LINEAR without mipmaps (the shader snaps toward texel centres itself),
 *       REPEAT (the ring wrap). The CPU copy is an {@code int[]} of ARGB, uploaded by sub-rectangle as BGRA /
 *       {@code UNSIGNED_INT_8_8_8_8_REV} through one small direct buffer.</li>
 *   <li><b>Draws.</b> {@link #begin} / {@link #quads} / {@link #end}: one program bind and one immediate-mode
 *       {@code GL_QUADS} block for all the minimap layers of a frame, in layer order.</li>
 * </ul>
 *
 * <p>GL state is put back exactly, the way MotionBlur does it: enables, blend, depth and the current colour through
 * {@code glPushAttrib} / {@code glPopAttrib}; the program, the unit-0 texture binding, the active unit, the unpack
 * buffer and the pixel-unpack parameters by query and raw restore. Nothing goes through GlStateManager / RenderSystem
 * inside, so their caches still match GL afterwards. Render thread only.
 */
final class MinimapGl {
    private MinimapGl() {}

    /** 0 = not built yet, 1 = ready, -1 = failed (never retried). */
    private static int state;
    private static int program, uSampler = -1, uModulate = -1, uMapSize = -1;

    /** True when the program is (or could now be) built. */
    static boolean ready() {
        if (state != 0) return state == 1;
        state = -1;
        try {
            if (!GL.getCapabilities().OpenGL20) {
                System.out.println("[S1mp1e] minimap: no GL 2.0");
                return false;
            }
            int vs = compile(GL20.GL_VERTEX_SHADER, "glass.vsh");
            if (vs == 0) return false;
            int fs = compile(GL20.GL_FRAGMENT_SHADER, "minimap.fsh");
            if (fs == 0) {
                GL20.glDeleteShader(vs);
                return false;
            }
            int p = GL20.glCreateProgram();
            GL20.glAttachShader(p, vs);
            GL20.glAttachShader(p, fs);
            GL20.glLinkProgram(p);
            GL20.glDeleteShader(vs);
            GL20.glDeleteShader(fs);
            if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                System.out.println("[S1mp1e] minimap.fsh link failed: " + GL20.glGetProgramInfoLog(p));
                GL20.glDeleteProgram(p);
                return false;
            }
            program = p;
            uSampler = GL20.glGetUniformLocation(p, "Sampler0");
            uModulate = GL20.glGetUniformLocation(p, "ColorModulator");
            uMapSize = GL20.glGetUniformLocation(p, "MapSize");
            state = 1;
            System.out.println("[S1mp1e] minimap program ready");
            return true;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] minimap shaders unavailable: " + t);
            return false;
        }
    }

    // ------------------------------------------------------------------------------------------------ texture

    private static final IntBuffer UPLOAD = BufferUtils.createIntBuffer(16 * 16);
    private static boolean uploading;
    private static int savedActive, savedTex0, savedRowLength, savedSkipRows, savedSkipPixels, savedAlignment, savedPbo;

    /** Bind {@code id} on unit 0 with tightly packed unpacking, remembering what it replaces ({@link #restoreTexture}). */
    private static void bindTexture(int id) {
        savedActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        savedTex0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        savedRowLength = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH);
        savedSkipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS);
        savedSkipPixels = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS);
        savedAlignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
        // a bound unpack buffer would turn the client-memory uploads below into buffer offsets
        savedPbo = GL.getCapabilities().OpenGL21 ? GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) : 0;
        if (savedPbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
    }

    private static void restoreTexture() {
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, savedRowLength);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, savedSkipRows);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, savedSkipPixels);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, savedAlignment);
        if (savedPbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, savedPbo);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, savedTex0);
        GL13.glActiveTexture(savedActive);
    }

    /** A new n x n map texture, every texel "unknown" (alpha 0). Throws when GL refuses; nothing is left bound. */
    static int createTexture(int n) {
        int id = GL11.glGenTextures();
        boolean ok = false;
        bindTexture(id);
        try {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, n, n, 0, GL12.GL_BGRA,
                    GL12.GL_UNSIGNED_INT_8_8_8_8_REV, (ByteBuffer) null);
            // a null upload leaves the contents undefined: clear in 16-row bands
            IntBuffer zeros = BufferUtils.createIntBuffer(n * 16);
            for (int y = 0; y < n; y += 16) {
                GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, y, n, 16, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, zeros);
            }
            ok = true;
        } finally {
            restoreTexture();
            if (!ok) GL11.glDeleteTextures(id);
        }
        return id;
    }

    static void deleteTexture(int id) {
        if (id != 0) GL11.glDeleteTextures(id);
    }

    /**
     * Upload the texel rectangle (tx, tz, w, h), w * h &lt;= 256, of the n x n CPU copy into texture {@code id}. The
     * texture stays bound across the uploads of one data pass; {@link #endUploads} puts the old binding back.
     */
    static void upload(int id, int[] pixels, int n, int tx, int tz, int w, int h) {
        if (!uploading) {
            bindTexture(id);
            uploading = true;
        }
        UPLOAD.clear();
        for (int z = 0; z < h; z++) UPLOAD.put(pixels, (tz + z) * n + tx, w);
        UPLOAD.flip();
        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, tx, tz, w, h, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, UPLOAD);
    }

    /** End of a data pass: restore what the first {@link #upload} replaced (nothing when there was no upload). */
    static void endUploads() {
        if (!uploading) return;
        uploading = false;
        restoreTexture();
    }

    // ------------------------------------------------------------------------------------------------ draws

    private static boolean drawing;
    private static int drawProgram, drawActive, drawTex0;

    /**
     * Save the GL state, bind the program and the map texture and open one {@code GL_QUADS} block. Every call that
     * returns true must be paired with {@link #end} (in a finally).
     */
    static boolean begin(int texId, int texSize) {
        if (drawing || texId == 0 || !ready()) return false;
        drawProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        drawActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        drawTex0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_CURRENT_BIT);
        drawing = true;
        GL11.glEnable(GL11.GL_BLEND);
        GL14.glBlendEquation(GL14.GL_FUNC_ADD);
        GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
        GL11.glDisable(GL11.GL_ALPHA_TEST);   // the anti-aliased edges are below vanilla's 0.1 cut-off
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glDisable(GL11.GL_CULL_FACE);    // rotated beam quads keep their winding, but never depend on it
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
        GL20.glUseProgram(program);
        if (uSampler >= 0) GL20.glUniform1i(uSampler, 0);
        if (uModulate >= 0) GL20.glUniform4f(uModulate, 1f, 1f, 1f, 1f);
        if (uMapSize >= 0) GL20.glUniform1f(uMapSize, texSize);   // uniforms before glBegin: illegal inside a primitive
        GL11.glBegin(GL11.GL_QUADS);
        return true;
    }

    /** Stream one vertex list (4 vertices per quad) into the open block. */
    static void quads(MinimapQuads q) {
        if (!drawing) return;
        float[] xyuv = q.xyuv;
        int[] colour = q.colour;
        for (int i = 0, end = q.vertices & ~3; i < end; i++) {
            int o = i * 4, c = colour[i];
            GL11.glColor4f(((c >> 16) & 255) / 255f, ((c >> 8) & 255) / 255f, (c & 255) / 255f, ((c >>> 24) & 255) / 255f);
            GL11.glTexCoord2f(xyuv[o + 2], xyuv[o + 3]);
            GL11.glVertex2f(xyuv[o], xyuv[o + 1]);
        }
    }

    /** Close the block and put every state {@link #begin} touched back. */
    static void end() {
        if (!drawing) return;
        drawing = false;
        GL11.glEnd();
        GL20.glUseProgram(drawProgram);
        GL11.glPopAttrib();
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, drawTex0);
        GL13.glActiveTexture(drawActive);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static int compile(int type, String name) {
        String src;
        try {
            src = read("shaders/" + name);
        } catch (Throwable t) {
            System.out.println("[S1mp1e] " + name + " unreadable: " + t);
            return 0;
        }
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            System.out.println("[S1mp1e] " + name + " compile failed: " + GL20.glGetShaderInfoLog(id));
            GL20.glDeleteShader(id);
            return 0;
        }
        return id;
    }

    private static String read(String path) throws Exception {
        InputStream in = MinimapGl.class.getResourceAsStream("/assets/s1mp1e/" + path);
        if (in == null) throw new java.io.FileNotFoundException("/assets/s1mp1e/" + path);
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(in, Charset.forName("UTF-8")));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } finally {
            in.close();
        }
    }
}
