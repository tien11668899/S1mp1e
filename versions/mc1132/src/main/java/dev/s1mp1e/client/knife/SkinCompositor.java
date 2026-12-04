package dev.s1mp1e.client.knife;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.class_4277;   // 1.13.2 legacy yarn's NativeImage
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs CS2's own weapon-finish compositing on the GPU: the decompiled {@code csgo_customweapon} fragment variant
 * for the paint's static combo (shipped in the user-built knife pack, never in this jar) is drawn over the knife's
 * UV space with the knife's composite inputs, the paint's pattern and the resolved constants, into an sRGB target —
 * exactly what CS2 generates into the weapon's colour texture. Raw GL on the render thread with the touched state
 * saved and restored, so GlStateManager's own state caches stay valid.
 *
 * <p>1.13.2-1.16.5 run a compatibility-profile context, so on top of what the core-profile ports save this pass also
 * switches off (and restores) the fixed-function alpha test and logic op, which still apply to a shader's output, and
 * gives its own vertex array object an all-zero generic attribute 0 array — some compatibility drivers draw nothing
 * when no array is enabled, even for a gl_VertexID-only vertex shader. The CS2 shaders are GLSL 330: without
 * OpenGL 3.3 the composite fails (the knife keeps its vanilla look).
 */
final class SkinCompositor {

    private SkinCompositor() {}

    private static final String VS = String.join("\n",
            "#version 330",
            "uniform vec4 s1_px0, s1_px1, s1_wx0, s1_wx1, s1_gx0, s1_gx1;",
            "out vec4 _5448;",   // uv.xy + pattern uv.zw   (names match the decompiled fragment inputs)
            "out vec4 _5838;",   // wear uv.xy + grunge uv.zw
            "void main() {",
            "  vec2 uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);",
            "  gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);",
            "  _5448 = vec4(uv, dot(uv, s1_px0.xy) + s1_px0.w, dot(uv, s1_px1.xy) + s1_px1.w);",
            "  _5838 = vec4(dot(uv, s1_wx0.xy) + s1_wx0.w, dot(uv, s1_wx1.xy) + s1_wx1.w,",
            "               dot(uv, s1_gx0.xy) + s1_gx0.w, dot(uv, s1_gx1.xy) + s1_gx1.w);",
            "}");

    /** GL_UNPACK_ROW_LENGTH (0x0CF2): LWJGL 3.1.6 (1.13.2) has it in GL11, 3.2 in GL12 — spelled out for both. */
    private static final int GL_UNPACK_ROW_LENGTH = 0x0CF2;

    /** combo id -> linked program */
    private static final Map<Integer, Integer> PROGRAMS = new HashMap<>();
    /** combo id -> member name -> GLSL type of the 'cb' struct */
    private static final Map<Integer, Map<String, String>> MEMBERS = new HashMap<>();

    /** The composite shaders are GLSL 330 and the pass uses FBOs, VAOs and sampler objects. */
    static void requireGl33() {
        if (!GL.getCapabilities().OpenGL33) throw new IllegalStateException("CS2 skin compositing needs OpenGL 3.3");
    }

    /** sampler names whose source texture is sRGB-encoded (shader declares sRGB read) */
    private static boolean srgb(String sampler, int paintStyle) {
        switch (sampler) {
            case "g_tAmbientOcclusion": case "g_tColor": case "g_tGrunge": case "g_tOverlay":
            case "g_tCaseHardeningColorRamp": case "g_tPatinaAgeColorRamp":
                return true;
            case "g_tPattern":
                return paintStyle == 6 || paintStyle == 7 || paintStyle == 8;   // colour art, not a weight mask
            default:
                return false;
        }
    }

    /**
     * Composite one knife skin. Render thread only.
     *
     * @param entry   skins/&lt;knife&gt;/&lt;paint&gt;.json
     * @param style   the paint's F_PAINT_STYLE
     * @param wear    float wear 0..1
     * @param size    output edge (px)
     */
    static class_4277 composite(Path skinsRoot, JsonObject entry, int style, float wear, int size,
                                 Map<String, Decoded> pre) throws Exception {
        requireGl33();
        int combo = entry.get("combo").getAsInt();
        int prog = program(skinsRoot, combo);
        Map<String, String> members = MEMBERS.get(combo);

        GlState saved = GlState.capture();
        int fbo = 0, target = 0, vao = 0, vbo = 0;
        Map<String, Integer> textures = new HashMap<>();
        class_4277 out = null;
        try {
            // inputs
            JsonObject samplers = entry.getAsJsonObject("samplers");
            JsonArray addr = entry.getAsJsonArray("addr");
            for (Map.Entry<String, JsonElement> s : samplers.entrySet()) {
                String file = s.getValue().getAsString();
                Decoded d = pre != null ? pre.get(file) : null;
                int tex = d != null ? upload(d, srgb(s.getKey(), style)) : upload(skinsRoot.resolve(file), srgb(s.getKey(), style));
                if ("g_tPattern".equals(s.getKey())) {
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, wrap(addr.get(0).getAsInt()));
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, wrap(addr.get(1).getAsInt()));
                }
                textures.put(s.getKey(), tex);
            }
            // target (sRGB so the linear shader output is encoded like CS2's colour texture)
            target = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, target);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL21.GL_SRGB8_ALPHA8, size, size, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            fbo = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, target, 0);
            if (GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("skin FBO incomplete");
            }
            GL20.glDrawBuffers(GL30.GL_COLOR_ATTACHMENT0);

            // fixed-function state for a plain overwrite
            GL11.glViewport(0, 0, size, size);
            GlState.plainOverwrite();
            GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB);

            GL20.glUseProgram(prog);
            JsonObject u = entry.getAsJsonObject("uniforms");
            setVs(prog, "s1_px0", u, "g_vPatternTexCoordXform0");
            setVs(prog, "s1_px1", u, "g_vPatternTexCoordXform1");
            setVs(prog, "s1_wx0", u, "g_vWearTexCoordXform0");
            setVs(prog, "s1_wx1", u, "g_vWearTexCoordXform1");
            setVs(prog, "s1_gx0", u, "g_vGrungeTexCoordXform0");
            setVs(prog, "s1_gx1", u, "g_vGrungeTexCoordXform1");
            for (Map.Entry<String, String> m : members.entrySet()) {
                String name = m.getKey();
                float[] v = vec(u, name);
                if ("g_flWearAmount".equals(name)) v = new float[] { wear, wear, wear, wear };
                int loc = GL20.glGetUniformLocation(prog, "cb." + name);
                if (loc < 0) continue;
                switch (m.getValue()) {
                    case "int": case "uint": case "bool": GL20.glUniform1i(loc, Math.round(v[0])); break;
                    case "float": GL20.glUniform1f(loc, v[0]); break;
                    case "vec2": GL20.glUniform2f(loc, v[0], v[1]); break;
                    case "vec3": GL20.glUniform3f(loc, v[0], v[1], v[2]); break;
                    default: GL20.glUniform4f(loc, v[0], v[1], v[2], v[3]); break;
                }
            }
            int unit = 0;
            for (Map.Entry<String, Integer> t : textures.entrySet()) {
                int loc = GL20.glGetUniformLocation(prog, t.getKey());
                if (loc < 0) continue;
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, t.getValue());
                GL33.glBindSampler(unit, 0);
                GL20.glUniform1i(loc, unit);
                unit++;
            }
            vao = GL30.glGenVertexArrays();
            GL30.glBindVertexArray(vao);
            vbo = attribute0();
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

            GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);   // read the stored sRGB bytes as-is
            out = KnifeMc.newImage(size, size);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);   // vanilla can leave this non-zero -> sheared rows
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fbo);
            GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
            GL11.nglReadPixels(0, 0, size, size, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, KnifeMc.pointer(out));
            return out;
        } catch (Throwable t) {
            if (out != null) out.close();
            throw t;
        } finally {
            if (vao != 0) GL30.glDeleteVertexArrays(vao);
            if (vbo != 0) GL15.glDeleteBuffers(vbo);
            if (fbo != 0) GL30.glDeleteFramebuffers(fbo);
            if (target != 0) GL11.glDeleteTextures(target);
            for (int t : textures.values()) GL11.glDeleteTextures(t);
            saved.restore();
        }
    }

    /**
     * Inside the pass's own (bound) vertex array object: a generic attribute 0 array of three (0, 0, 0, 1) vertices,
     * so a compatibility-profile driver has an enabled array to draw from. (0, 0, 0, 1) is also what a shader reads
     * from a disabled attribute, so the picture is the same. Leaves GL_ARRAY_BUFFER bound to the new buffer (the
     * caller's GlState puts the binding back). Returns the buffer to delete.
     */
    static int attribute0() {
        int vbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, new float[] { 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f }, GL15.GL_STATIC_DRAW);
        GL20.glVertexAttribPointer(0, 4, GL11.GL_FLOAT, false, 0, 0L);
        GL20.glEnableVertexAttribArray(0);
        return vbo;
    }

    private static void setVs(int prog, String uniform, JsonObject u, String key) {
        float[] v = vec(u, key);
        int loc = GL20.glGetUniformLocation(prog, uniform);
        if (loc >= 0) GL20.glUniform4f(loc, v[0], v[1], v[2], v[3]);
    }

    private static float[] vec(JsonObject u, String key) {
        float[] v = new float[4];
        JsonArray a = u.has(key) ? u.getAsJsonArray(key) : null;
        if (a != null) for (int i = 0; i < 4 && i < a.size(); i++) v[i] = a.get(i).getAsFloat();
        return v;
    }

    private static int wrap(int sourceAddressMode) {
        switch (sourceAddressMode) {
            case 1: return GL14.GL_MIRRORED_REPEAT;
            case 2: return GL12.GL_CLAMP_TO_EDGE;
            default: return GL11.GL_REPEAT;
        }
    }

    // ---- inputs -------------------------------------------------------------------------------------------

    /**
     * A composite input decoded from disk on ANY thread (PNG decode is the slow part of a composite — seconds for
     * a glove's 2048² inputs), so the render thread only does the GL upload. Owns native memory: close it.
     */
    static final class Decoded implements AutoCloseable {
        final int kind;        // 0 RGBA8 image, 1 R8, 2 RGB32F
        final int w, h;
        class_4277 img;
        ByteBuffer buf;

        private Decoded(int kind, int w, int h) { this.kind = kind; this.w = w; this.h = h; }

        @Override public void close() {
            if (img != null) { img.close(); img = null; }
            if (buf != null) { MemoryUtil.memFree(buf); buf = null; }
        }
    }

    static Decoded decode(Path file) throws Exception {
        String n = file.toString();
        if (n.endsWith(".f32z")) {                      // int32 w, int32 h, zlib(byte-shuffled float32 RGB): lossless
            ByteBuffer raw = ByteBuffer.wrap(Files.readAllBytes(file)).order(ByteOrder.LITTLE_ENDIAN);
            int w = raw.getInt(), h = raw.getInt();
            int floats = w * h * 3, bytes = floats * 4;
            byte[] sh = new byte[bytes];
            java.util.zip.Inflater inf = new java.util.zip.Inflater();
            try {
                // Java 8: no Inflater.setInput(ByteBuffer) — hand it the bytes after the 8-byte header
                inf.setInput(raw.array(), raw.arrayOffset() + raw.position(), raw.remaining());
                int got = 0;
                while (got < bytes && !inf.finished()) {
                    int k = inf.inflate(sh, got, bytes - got);
                    if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                    got += k;
                }
            } finally {
                inf.end();
            }
            Decoded d = new Decoded(2, w, h);
            d.buf = MemoryUtil.memAlloc(bytes);
            for (int i = 0; i < floats; i++) {          // un-shuffle: byte b of float i sits at b * floats + i
                d.buf.put(i * 4, sh[i]);
                d.buf.put(i * 4 + 1, sh[floats + i]);
                d.buf.put(i * 4 + 2, sh[2 * floats + i]);
                d.buf.put(i * 4 + 3, sh[3 * floats + i]);
            }
            d.buf.order(ByteOrder.LITTLE_ENDIAN);
            return d;
        }
        if (n.endsWith(".r8") || n.endsWith(".f32")) {
            ByteBuffer raw = ByteBuffer.wrap(Files.readAllBytes(file)).order(ByteOrder.LITTLE_ENDIAN);
            int w = raw.getInt(), h = raw.getInt();
            Decoded d = new Decoded(n.endsWith(".r8") ? 1 : 2, w, h);
            d.buf = MemoryUtil.memAlloc(raw.remaining());
            d.buf.put(raw).flip();
            return d;
        }
        try (InputStream in = Files.newInputStream(file)) {
            class_4277 img = KnifeMc.readImage(in);
            Decoded d = new Decoded(0, img.method_19458(), img.method_19478());
            d.img = img;
            return d;
        }
    }

    static int upload(Path file, boolean srgb) throws Exception {
        try (Decoded d = decode(file)) {
            return upload(d, srgb);
        }
    }

    /** Render thread. Does not close {@code d}. */
    static int upload(Decoded d, boolean srgb) {
        int tex = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        GL11.glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        if (d.kind == 1) {
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_R8, d.w, d.h, 0, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, d.buf);
        } else if (d.kind == 2) {
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGB32F, d.w, d.h, 0, GL11.GL_RGB, GL11.GL_FLOAT, d.buf.asFloatBuffer());
        } else {
            GL11.nglTexImage2D(GL11.GL_TEXTURE_2D, 0, srgb ? GL21.GL_SRGB8_ALPHA8 : GL11.GL_RGBA8,
                    d.w, d.h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, KnifeMc.pointer(d.img));
        }
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
        return tex;
    }

    // ---- program ------------------------------------------------------------------------------------------

    private static final Pattern STRUCT = Pattern.compile("struct _\\d+\\s*\\{(.*?)\\};", Pattern.DOTALL);
    private static final Pattern MEMBER = Pattern.compile("^\\s*(vec[234]|float|int|uint|bool|ivec[234])\\s+(\\w+);", Pattern.MULTILINE);

    private static int program(Path skinsRoot, int combo) throws Exception {
        Integer p = PROGRAMS.get(combo);
        if (p != null) return p;
        String fs = KnifePack.read(skinsRoot.resolve("shaders").resolve("combo" + combo + ".glsl"));
        Map<String, String> members = new HashMap<>();
        Matcher sm = STRUCT.matcher(fs);
        if (sm.find()) {
            Matcher mm = MEMBER.matcher(sm.group(1));
            while (mm.find()) members.put(mm.group(2), mm.group(1));
        }
        int vs = compile(GL20.GL_VERTEX_SHADER, VS);
        int ps = compile(GL20.GL_FRAGMENT_SHADER, fs);
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vs);
        GL20.glAttachShader(prog, ps);
        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(ps);
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == 0) {
            String log = GL20.glGetProgramInfoLog(prog);
            GL20.glDeleteProgram(prog);
            throw new IllegalStateException("skin program combo" + combo + " link: " + log);
        }
        PROGRAMS.put(combo, prog);
        MEMBERS.put(combo, members);
        return prog;
    }

    static int compile(int type, String src) {
        int s = GL20.glCreateShader(type);
        GL20.glShaderSource(s, src);
        GL20.glCompileShader(s);
        if (GL20.glGetShaderi(s, GL20.GL_COMPILE_STATUS) == 0) {
            String log = GL20.glGetShaderInfoLog(s);
            GL20.glDeleteShader(s);
            throw new IllegalStateException("skin shader compile: " + log);
        }
        return s;
    }

    // ---- GL state snapshot --------------------------------------------------------------------------------

    /** Everything the composite pass touches, captured from the live context and put back verbatim. */
    static final class GlState {
        static final int UNITS = 16;
        int program, drawFbo, readFbo, vao, arrayBuffer, activeTex, packAlign, unpackAlign, unpackRow, unpackSkipRows, unpackSkipPx;
        int packRow, packSkipRows, packSkipPx, packPbo, unpackPbo;
        int readBuffer;
        final int[] viewport = new int[4];
        final int[] tex2d = new int[UNITS], samplers = new int[UNITS];
        boolean blend, depth, cull, scissor, stencil, srgbFb, alphaTest, logicOp;
        final boolean[] colorMask = new boolean[4];

        static GlState capture() {
            GlState s = new GlState();
            s.program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            s.drawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            s.readFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            s.vao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            s.arrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
            s.activeTex = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            s.packAlign = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
            s.unpackAlign = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
            s.unpackRow = GL11.glGetInteger(GL_UNPACK_ROW_LENGTH);
            s.unpackSkipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS);
            s.unpackSkipPx = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS);
            s.packRow = GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH);
            s.packSkipRows = GL11.glGetInteger(GL11.GL_PACK_SKIP_ROWS);
            s.packSkipPx = GL11.glGetInteger(GL11.GL_PACK_SKIP_PIXELS);
            s.packPbo = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
            s.unpackPbo = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
            s.readBuffer = GL11.glGetInteger(GL11.GL_READ_BUFFER);
            try (MemoryStack st = MemoryStack.stackPush()) {
                IntBuffer vp = st.mallocInt(4);
                GL11.glGetIntegerv(GL11.GL_VIEWPORT, vp);
                vp.get(s.viewport);
                ByteBuffer cm = st.malloc(4);
                GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, cm);
                for (int i = 0; i < 4; i++) s.colorMask[i] = cm.get(i) != 0;
            }
            for (int i = 0; i < UNITS; i++) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
                s.tex2d[i] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
                s.samplers[i] = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);
            }
            GL13.glActiveTexture(s.activeTex);
            s.blend = GL11.glIsEnabled(GL11.GL_BLEND);
            s.depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
            s.cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
            s.scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
            s.stencil = GL11.glIsEnabled(GL11.GL_STENCIL_TEST);
            s.srgbFb = GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB);
            s.alphaTest = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
            s.logicOp = GL11.glIsEnabled(GL11.GL_COLOR_LOGIC_OP);
            return s;
        }

        /** No blend / depth / cull / scissor / stencil / alpha test / logic op, all channels written. */
        static void plainOverwrite() {
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL11.GL_STENCIL_TEST);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_COLOR_LOGIC_OP);
            GL11.glColorMask(true, true, true, true);
        }

        void restore() {
            GL20.glUseProgram(program);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
            GL30.glBindVertexArray(vao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, arrayBuffer);
            for (int i = 0; i < UNITS; i++) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex2d[i]);
                GL33.glBindSampler(i, samplers[i]);
            }
            GL13.glActiveTexture(activeTex);
            GL11.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, packAlign);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, unpackAlign);
            GL11.glPixelStorei(GL_UNPACK_ROW_LENGTH, unpackRow);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, unpackSkipRows);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, unpackSkipPx);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, packRow);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, packSkipRows);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, packSkipPx);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, packPbo);
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpackPbo);
            set(GL11.GL_BLEND, blend);
            set(GL11.GL_DEPTH_TEST, depth);
            set(GL11.GL_CULL_FACE, cull);
            set(GL11.GL_SCISSOR_TEST, scissor);
            set(GL11.GL_STENCIL_TEST, stencil);
            set(GL30.GL_FRAMEBUFFER_SRGB, srgbFb);
            set(GL11.GL_ALPHA_TEST, alphaTest);
            set(GL11.GL_COLOR_LOGIC_OP, logicOp);
            GL11.glColorMask(colorMask[0], colorMask[1], colorMask[2], colorMask[3]);
            if (readFbo != 0 || readBuffer != 0) {
                try { GL11.glReadBuffer(readBuffer); } catch (Throwable ignored) {}
            }
        }

        private static void set(int cap, boolean on) {
            if (on) GL11.glEnable(cap); else GL11.glDisable(cap);
        }
    }
}
