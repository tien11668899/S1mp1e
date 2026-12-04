package dev.s1mp1e.glass.render;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.s1mp1e.client.module.MotionBlurModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.texture.GlTexture;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;

/**
 * {@link MotionBlurModule}'s two full-screen passes, run by {@code MotionBlurMixin} between the world and the HUD:
 * <ol>
 *   <li>the world frame is drawn onto an RGBA16F history with alpha {@code 1 - w}, blended (SRC_ALPHA,
 *       ONE_MINUS_SRC_ALPHA), so history = (1 - w) · current + w · history ({@code motion_blur.fsh});</li>
 *   <li>the history is copied back over the world frame, without blending ({@code motion_blur_out.fsh}).</li>
 * </ol>
 * The float history keeps the blend's long tail from sticking at 8-bit steps when {@code w} is close to 1 (high frame
 * rates). {@code w = strength^(dt · 60)}, and 0 (take the frame as it is) after (re)allocation, a resize, a world change
 * or a camera jump of more than 8 blocks, so a teleport or a respawn never smears. No CPU readback.
 *
 * <p>1.21.5 port of the 26.3 class. 1.21.5's {@code GpuDevice} has no float texture format, so like the rest of the glass
 * this draws raw GL 3.2 core ({@link GlCompat}): two programs built from the shared {@code glass.vsh} (identity matrices,
 * so the quad is given in clip space and UV0 is the framebuffer UV) and our fragment shaders, read off the classpath; the
 * history is our own texture + framebuffer object, GL30 {@code GL_RGBA16F} ({@code GL_RGBA8} if this GPU cannot render
 * to it); the main target is the GL backend's framebuffer of the main colour + depth ({@link GlCompat#mainFbo()}).
 * Every GL state the passes touch is read first and put back exactly as it was, with plain GL calls: the draw and read
 * framebuffers (vanilla's passes leave 0 bound), viewport, program, vertex array, active texture unit and unit 0's
 * binding, blend and its function, depth test and mask, cull, scissor, and the clear colour (fresh history only). The
 * {@code GlStateManager} caches and the command encoder's current pipeline / program are never touched, and the real
 * state they mirror ends where it began, so vanilla's next pass (which skips state it believes is set) and the glass
 * draw the rest of the frame unaffected.
 */
public final class MotionBlur {
    private MotionBlur() {
    }

    private static final double JUMP_SQ = 8.0D * 8.0D;
    /** glass.vsh's vertex: Position.xy, UV0.xy, Color.rgba (the colour is unused here). */
    private static final int FLOATS_PER_VERT = 8;
    private static final int STRIDE_BYTES = FLOATS_PER_VERT * 4;

    private static boolean failed;
    private static int accum, resolve;   // programs: glass.vsh + motion_blur.fsh / motion_blur_out.fsh
    private static int uBlend = -1;
    private static int vao, vbo;         // one full-screen quad, uploaded once
    private static int history, historyFbo;
    private static int hw, hh;
    private static boolean fresh = true;
    private static long lastNanos;
    private static Object lastWorld;
    private static double lastX, lastY, lastZ;

    private static final IntBuffer VIEWPORT = BufferUtils.createIntBuffer(16);
    private static final FloatBuffer CLEAR = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer MAT16 = BufferUtils.createFloatBuffer(16);

    /** Blend this frame's world into the history and back. Render thread, between the world and the HUD. */
    public static void apply() {
        if (failed) return;
        try {
            run();
        } catch (Throwable t) {
            failed = true;   // once per session: the module stays on but draws nothing
            release();
            System.out.println("[S1mp1e] motion blur unavailable: " + t);
        }
    }

    /** Free the history (module turned off, or a failure). The programs and the quad stay. */
    public static void release() {
        if (!RenderSystem.isOnRenderThread()) {
            MinecraftClient.getInstance().execute(MotionBlur::release);
            return;
        }
        closeHistory();
        lastNanos = 0L;
        lastWorld = null;
        fresh = true;
    }

    private static void run() {
        MinecraftClient mc = MinecraftClient.getInstance();
        Framebuffer fb = mc.getFramebuffer();
        if (fb == null || fb.textureWidth <= 0 || fb.textureHeight <= 0 || !(fb.getColorAttachment() instanceof GlTexture)) return;
        int w = fb.textureWidth, h = fb.textureHeight;
        int mainColor = ((GlTexture) fb.getColorAttachment()).getGlId();
        // before the state is read: this frame's world passes already made it, so this is a cache lookup
        int mainFbo = GlCompat.mainFbo();
        if (mainColor <= 0 || mainFbo <= 0) return;

        // every GL state the passes touch, put back in the finally below
        int prevDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int prevRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        VIEWPORT.clear();
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, VIEWPORT);
        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int prevUnit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        int srcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB), dstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int srcA = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA), dstA = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        try {
            if (accum == 0) build();
            ensureHistory(w, h);

            long now = System.nanoTime();
            float dt = lastNanos == 0L ? 0.0F : Math.min(0.25F, (now - lastNanos) / 1.0E9F);
            lastNanos = now;
            Object world = mc.world;
            if (world != lastWorld) {
                lastWorld = world;
                fresh = true;
            }
            Vec3d cam = mc.gameRenderer.getCamera().getPos();
            double dx = cam.x - lastX, dy = cam.y - lastY, dz = cam.z - lastZ;
            if (dx * dx + dy * dy + dz * dz > JUMP_SQ) fresh = true;
            lastX = cam.x;
            lastY = cam.y;
            lastZ = cam.z;
            float weight = fresh || MotionBlurModule.strength() <= 0.0F ? 0.0F : (float) Math.pow(MotionBlurModule.strength(), Math.max(dt, 1.0E-4F) * 60.0F);

            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glViewport(0, 0, w, h);
            GL30.glBindVertexArray(vao);

            // pass 1: this frame onto the history, alpha 1 - w
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, historyFbo);
            if (fresh) {
                // a new float texture can hold NaNs, and blending keeps them (NaN · 0): start from black
                CLEAR.clear();
                GL11.glGetFloatv(GL11.GL_COLOR_CLEAR_VALUE, CLEAR);
                GL11.glClearColor(0.0F, 0.0F, 0.0F, 0.0F);
                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
                GL11.glClearColor(CLEAR.get(0), CLEAR.get(1), CLEAR.get(2), CLEAR.get(3));
                fresh = false;
            }
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, mainColor);
            GL20.glUseProgram(accum);
            GL20.glUniform1f(uBlend, weight);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 6);

            // pass 2: the history back over the world frame, no blending
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, history);
            GL20.glUseProgram(resolve);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 6);
        } finally {
            GL20.glUseProgram(prevProgram);
            GL30.glBindVertexArray(prevVao);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);   // unit 0 is still the active one
            GL13.glActiveTexture(prevUnit);
            cap(GL11.GL_BLEND, blend);
            GL14.glBlendFuncSeparate(srcRgb, dstRgb, srcA, dstA);
            cap(GL11.GL_DEPTH_TEST, depth);
            GL11.glDepthMask(depthMask);
            cap(GL11.GL_CULL_FACE, cull);
            cap(GL11.GL_SCISSOR_TEST, scissor);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevRead);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDraw);
            GL11.glViewport(VIEWPORT.get(0), VIEWPORT.get(1), VIEWPORT.get(2), VIEWPORT.get(3));
        }
    }

    private static void cap(int cap, boolean on) {
        if (on) GL11.glEnable(cap);
        else GL11.glDisable(cap);
    }

    /** (Re)allocate the history at the main target's size. The caller has saved the texture and framebuffer state. */
    private static void ensureHistory(int w, int h) {
        if (history != 0 && hw == w && hh == h) return;
        closeHistory();
        history = GL11.glGenTextures();
        historyFbo = GL30.glGenFramebuffers();
        int unpack = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        if (unpack != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);   // a null upload must not read a buffer
        try {
            if (!allocate(w, h, GL30.GL_RGBA16F, GL11.GL_FLOAT)) {
                // no float render target: an 8-bit history (a faint trail can stick at very high frame rates)
                if (!allocate(w, h, GL11.GL_RGBA8, GL11.GL_UNSIGNED_BYTE)) {
                    throw new IllegalStateException("history framebuffer incomplete");
                }
            }
        } finally {
            if (unpack != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpack);
        }
        hw = w;
        hh = h;
        fresh = true;
    }

    /** Gives the history storage of {@code internalFormat}; true when it is then a complete colour attachment. */
    private static boolean allocate(int w, int h, int internalFormat, int type) {
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, history);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internalFormat, w, h, 0, GL11.GL_RGBA, type, (java.nio.ByteBuffer) null);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, historyFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, history, 0);
        return GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE;
    }

    /** Nothing of ours is bound here: every pass puts the previous bindings back before it returns. */
    private static void closeHistory() {
        if (historyFbo != 0) GL30.glDeleteFramebuffers(historyFbo);
        if (history != 0) GL11.glDeleteTextures(history);
        historyFbo = 0;
        history = 0;
        hw = 0;
        hh = 0;
    }

    /** The two programs and the quad, once. The caller has saved the program and vertex array bindings. */
    private static void build() {
        int vs = compile(GL20.GL_VERTEX_SHADER, read("glass.vsh"), "glass.vsh");
        try {
            accum = link(vs, "motion_blur");
            resolve = link(vs, "motion_blur_out");
        } finally {
            GL20.glDeleteShader(vs);
        }
        uBlend = GL20.glGetUniformLocation(accum, "Blend");

        // the whole clip space; UV0 = framebuffer UV (both y-up, no flip)
        FloatBuffer q = BufferUtils.createFloatBuffer(6 * FLOATS_PER_VERT);
        vert(q, -1.0F, -1.0F, 0.0F, 0.0F);
        vert(q, 1.0F, -1.0F, 1.0F, 0.0F);
        vert(q, 1.0F, 1.0F, 1.0F, 1.0F);
        vert(q, -1.0F, -1.0F, 0.0F, 0.0F);
        vert(q, 1.0F, 1.0F, 1.0F, 1.0F);
        vert(q, -1.0F, 1.0F, 0.0F, 1.0F);
        q.flip();
        int prevVbo = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        vao = GL30.glGenVertexArrays();
        vbo = GL15.glGenBuffers();
        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, q, GL15.GL_STATIC_DRAW);
        GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, STRIDE_BYTES, 0L);    // Position
        GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, STRIDE_BYTES, 8L);    // UV0
        GL20.glVertexAttribPointer(2, 4, GL11.GL_FLOAT, false, STRIDE_BYTES, 16L);   // Color
        GL20.glEnableVertexAttribArray(0);
        GL20.glEnableVertexAttribArray(1);
        GL20.glEnableVertexAttribArray(2);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevVbo);
    }

    private static void vert(FloatBuffer q, float x, float y, float u, float v) {
        q.put(x).put(y).put(u).put(v).put(1.0F).put(1.0F).put(1.0F).put(1.0F);
    }

    private static int link(int vs, String fsh) {
        int fs = compile(GL20.GL_FRAGMENT_SHADER, read(fsh + ".fsh"), fsh + ".fsh");
        int p = GL20.glCreateProgram();
        GL20.glAttachShader(p, vs);
        GL20.glAttachShader(p, fs);
        GL20.glBindAttribLocation(p, 0, "Position");
        GL20.glBindAttribLocation(p, 1, "UV0");
        GL20.glBindAttribLocation(p, 2, "Color");
        GL20.glLinkProgram(p);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(p);
            GL20.glDeleteProgram(p);
            throw new IllegalStateException(fsh + " link failed: " + log);
        }
        // constant uniforms, set once: identity matrices (the quad is already in clip space), Sampler0 on unit 0
        GL20.glUseProgram(p);
        MAT16.clear();
        new Matrix4f().get(MAT16);
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(p, "ProjMat"), false, MAT16);
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(p, "ModelViewMat"), false, MAT16);
        GL20.glUniform1i(GL20.glGetUniformLocation(p, "Sampler0"), 0);
        return p;
    }

    private static int compile(int type, String src, String label) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(id);
            GL20.glDeleteShader(id);
            throw new IllegalStateException(label + " compile failed: " + log);
        }
        return id;
    }

    /** Straight off the classpath, like the other glass programs. */
    private static String read(String name) {
        String path = "/assets/s1mp1e/shaders/" + name;
        try (InputStream in = MotionBlur.class.getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
