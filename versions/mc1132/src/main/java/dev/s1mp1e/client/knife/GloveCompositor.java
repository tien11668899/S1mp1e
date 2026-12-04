package dev.s1mp1e.client.knife;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.class_4277;   // 1.13.2 legacy yarn's NativeImage
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Glove skins: CS2's {@code csgo_customglove} compositor (decompiled to GLSL by the user's own pack build) run on
 * the GPU, once per hand, in UV space. Fully data-driven by the skin entry: the pack supplies the vertex+fragment
 * pair, every uniform already resolved (GL name, type, value), the samplers (file, sRGB, wrap, filter) and the
 * per-hand overrides — nothing CS2-specific is hard-coded here. Same GL hygiene as {@link SkinCompositor} (including
 * its compatibility-profile extras: alpha test / logic op off, an enabled attribute 0 array, OpenGL 3.3 required).
 */
final class GloveCompositor {

    private GloveCompositor() {}

    private static final Map<String, Integer> PROGRAMS = new HashMap<>();

    /**
     * Render thread only. Composites every hand of the entry (inputs uploaded once) and returns hand -> colour
     * texture (RGBA, sRGB-encoded when the entry says so). {@code pre}: inputs already decoded off-thread, by file.
     */
    static Map<String, class_4277> compositeAll(Path root, JsonObject entry, float wear,
                                                 Map<String, SkinCompositor.Decoded> pre) throws Exception {
        SkinCompositor.requireGl33();
        int prog = program(root, entry.get("vert").getAsString(), entry.get("frag").getAsString());
        int size = Math.min(2048, entry.has("size") ? entry.get("size").getAsInt() : 2048);
        boolean srgbOut = !entry.has("output_srgb") || entry.get("output_srgb").getAsBoolean();

        SkinCompositor.GlState saved = SkinCompositor.GlState.capture();
        int fbo = 0, target = 0, vao = 0, vbo = 0;
        Map<String, Integer> textures = new LinkedHashMap<>();
        Map<String, class_4277> result = new LinkedHashMap<>();
        try {
            for (Map.Entry<String, JsonElement> s : entry.getAsJsonObject("samplers").entrySet()) {
                JsonObject d = s.getValue().getAsJsonObject();
                String file = d.get("file").getAsString();
                boolean srgb = d.has("srgb") && d.get("srgb").getAsBoolean();
                SkinCompositor.Decoded dec = pre != null ? pre.get(file) : null;
                int tex = dec != null ? SkinCompositor.upload(dec, srgb) : SkinCompositor.upload(root.resolve(file), srgb);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                String w = d.has("wrap") ? d.get("wrap").getAsString() : "repeat";
                int wrap = wrap(w);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, wrap);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, wrap);
                boolean nearest = d.has("filter") && "nearest".equals(d.get("filter").getAsString());
                int minF = nearest ? GL11.GL_NEAREST : GL11.GL_LINEAR;
                if (!nearest && !"clamp".equals(w)) {          // tiling layers are sampled with a LOD bias
                    GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
                    minF = GL11.GL_LINEAR_MIPMAP_LINEAR;
                }
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, minF);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, nearest ? GL11.GL_NEAREST : GL11.GL_LINEAR);
                textures.put(s.getKey(), tex);
            }

            target = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, target);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, srgbOut ? GL21.GL_SRGB8_ALPHA8 : GL11.GL_RGBA8, size, size, 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            fbo = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, target, 0);
            if (GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("glove FBO incomplete");
            }
            GL20.glDrawBuffers(GL30.GL_COLOR_ATTACHMENT0);
            GL11.glViewport(0, 0, size, size);
            SkinCompositor.GlState.plainOverwrite();
            vao = GL30.glGenVertexArrays();
            GL30.glBindVertexArray(vao);
            vbo = SkinCompositor.attribute0();
            GL20.glUseProgram(prog);

            for (Map.Entry<String, JsonElement> he : entry.getAsJsonObject("hands").entrySet()) {
                JsonObject h = he.getValue().getAsJsonObject();
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
                if (srgbOut) GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB); else GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
                setAll(prog, entry.getAsJsonObject("uniforms"));
                if (h.has("uniforms")) setAll(prog, h.getAsJsonObject("uniforms"));
                if (entry.has("wear_uniform") && !entry.get("wear_uniform").isJsonNull()) {
                    int loc = GL20.glGetUniformLocation(prog, entry.get("wear_uniform").getAsString());
                    // g_fWearProgress = wear ^ wear_exponent (per skin)
                    float exp = entry.has("wear_exponent") ? entry.get("wear_exponent").getAsFloat() : 1f;
                    if (loc >= 0) GL20.glUniform1f(loc, (float) Math.pow(Math.max(0f, wear), exp));
                }
                int off = GL20.glGetUniformLocation(prog, "s1_uvOffset");
                if (off >= 0) {
                    JsonArray o = h.has("uvOffset") ? h.getAsJsonArray("uvOffset") : null;
                    GL20.glUniform2f(off, o != null ? o.get(0).getAsFloat() : 0f, o != null ? o.get(1).getAsFloat() : 0f);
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
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

                GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
                class_4277 out = KnifeMc.newImage(size, size);
                result.put(he.getKey(), out);
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
                GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
                GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
                GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
                GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fbo);
                GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
                GL11.nglReadPixels(0, 0, size, size, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, KnifeMc.pointer(out));
            }
            return result;
        } catch (Throwable t) {
            for (class_4277 im : result.values()) im.close();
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

    private static void setAll(int prog, JsonObject uniforms) {
        if (uniforms == null) return;
        for (Map.Entry<String, JsonElement> e : uniforms.entrySet()) {
            int loc = GL20.glGetUniformLocation(prog, e.getKey());
            if (loc < 0) continue;
            JsonObject d = e.getValue().getAsJsonObject();
            String type = d.has("type") ? d.get("type").getAsString() : "vec4";
            JsonArray a = d.getAsJsonArray("value");
            float[] v = new float[4];
            for (int i = 0; i < 4 && i < a.size(); i++) v[i] = a.get(i).getAsFloat();
            switch (type) {
                case "int": case "uint": case "bool": GL20.glUniform1i(loc, Math.round(v[0])); break;
                case "float": GL20.glUniform1f(loc, v[0]); break;
                case "vec2": GL20.glUniform2f(loc, v[0], v[1]); break;
                case "vec3": GL20.glUniform3f(loc, v[0], v[1], v[2]); break;
                default: GL20.glUniform4f(loc, v[0], v[1], v[2], v[3]); break;
            }
        }
    }

    private static int wrap(String w) {
        switch (w) {
            case "clamp": return GL12.GL_CLAMP_TO_EDGE;
            case "mirror": return GL14.GL_MIRRORED_REPEAT;
            default: return GL11.GL_REPEAT;
        }
    }

    private static int program(Path root, String vert, String frag) throws Exception {
        String key = vert + "|" + frag;
        Integer p = PROGRAMS.get(key);
        if (p != null) return p;
        int vs = SkinCompositor.compile(GL20.GL_VERTEX_SHADER, KnifePack.read(root.resolve(vert)));
        int fs = SkinCompositor.compile(GL20.GL_FRAGMENT_SHADER, KnifePack.read(root.resolve(frag)));
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vs);
        GL20.glAttachShader(prog, fs);
        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == 0) {
            String log = GL20.glGetProgramInfoLog(prog);
            GL20.glDeleteProgram(prog);
            throw new IllegalStateException("glove program " + key + " link: " + log);
        }
        PROGRAMS.put(key, prog);
        return prog;
    }
}
