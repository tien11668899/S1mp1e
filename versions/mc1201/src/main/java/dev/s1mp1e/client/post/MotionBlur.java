package dev.s1mp1e.client.post;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.s1mp1e.client.module.MotionBlurModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;

/**
 * {@link MotionBlurModule}'s two full-screen passes, run by {@code MotionBlurMixin} between the world and the GUI:
 * <ol>
 *   <li>the world frame is drawn onto an RGBA16F history with alpha {@code 1 - w}, blended (SRC_ALPHA,
 *       ONE_MINUS_SRC_ALPHA), so history = (1 - w) · current + w · history ({@code motion_blur.fsh});</li>
 *   <li>the history is copied back over the world frame, without blending ({@code motion_blur_out.fsh}).</li>
 * </ol>
 * The float history keeps the blend's long tail from sticking at 8-bit steps when {@code w} is close to 1 (high frame
 * rates). {@code w = strength^(dt · 60)}, and 0 (take the frame as it is) after (re)allocation, a resize, a world change
 * or a camera jump of more than 8 blocks, so a teleport or a respawn never smears. No CPU readback.
 *
 * <p>1.20.1 port of the 26.3 class (core profile, raw GL). The two pipelines are standalone programs built like
 * {@code ScreenDissolve} / {@code IntroPipeline}: S1mp1e's shared {@code glass.vsh} (identity matrices, one full-screen
 * triangle in clip space held in our own VAO) with {@code motion_blur.fsh} / {@code motion_blur_out.fsh}, all read off
 * the classpath. The history is a GL30 {@code RGBA16F} texture on its own framebuffer ({@code RGBA8} if the driver
 * cannot render to it). Every GL state the passes touch is read first and set back to exactly that value afterwards,
 * in raw GL like it was changed, so GlStateManager's caches still match GL: the draw and read framebuffers, the
 * viewport, the program, the VAO, the active texture unit and unit 0's texture, blend (switch, factors, equations),
 * depth test and mask, cull, scissor and the colour mask.
 */
public final class MotionBlur {
    private MotionBlur() {
    }

    private static final double JUMP_SQ = 8.0D * 8.0D;

    private static boolean failed;
    /** 0 = untried, 1 = ready, -1 = failed (never retried). */
    private static int state;
    private static int accum, resolve;
    private static int uBlend = -1;
    private static int vao, vbo;
    private static int history, historyFbo;
    private static int hw, hh;
    private static boolean fresh = true;
    private static long lastNanos;
    private static Object lastWorld;
    private static double lastX, lastY, lastZ;

    private static final int[] VIEWPORT = new int[4];
    private static final ByteBuffer COLOR_MASK = BufferUtils.createByteBuffer(16);
    private static final float[] CLEAR = new float[4];
    private static final FloatBuffer IDENTITY = BufferUtils.createFloatBuffer(16);

    /** Blend this frame's world into the history and back. Render thread, between the world and the GUI. */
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

    /** Free the history (module turned off, or a failure). The programs and the triangle stay. */
    public static void release() {
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall(MotionBlur::release);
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
        if (fb == null || fb.fbo <= 0 || mc.gameRenderer == null) return;
        int w = fb.textureWidth, h = fb.textureHeight;
        if (w <= 0 || h <= 0) return;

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

        // ---- save every state the passes touch ----
        int drawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int readFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, VIEWPORT);
        int vx = VIEWPORT[0], vy = VIEWPORT[1], vw = VIEWPORT[2], vh = VIEWPORT[3];
        int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int vertexArray = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int texture0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        int srcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB), dstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int srcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA), dstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        int eqRgb = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB), eqAlpha = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA);
        boolean depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, COLOR_MASK);
        boolean mr = COLOR_MASK.get(0) != 0, mg = COLOR_MASK.get(1) != 0, mb = COLOR_MASK.get(2) != 0,
                ma = COLOR_MASK.get(3) != 0;
        try {
            if (!ensureProgram()) {
                failed = true;
                return;
            }
            if (history == 0 || hw != w || hh != h) allocate(w, h);
            float weight = fresh || MotionBlurModule.strength() <= 0.0F ? 0.0F : (float) Math.pow(MotionBlurModule.strength(), Math.max(dt, 1.0E-4F) * 60.0F);

            GL30.glBindVertexArray(vao);
            if (depthTest) GL11.glDisable(GL11.GL_DEPTH_TEST);
            if (depthMask) GL11.glDepthMask(false);
            if (cull) GL11.glDisable(GL11.GL_CULL_FACE);
            if (scissor) GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glColorMask(true, true, true, true);
            GL11.glViewport(0, 0, w, h);

            // pass 1: (1 - w) · this frame + w · history -> history
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, historyFbo);
            if (fresh) {
                // a new float texture can hold NaNs, and blending keeps them (NaN · 0): start from black
                GL30.glClearBufferfv(GL11.GL_COLOR, 0, CLEAR);
                fresh = false;
            }
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendEquation(GL14.GL_FUNC_ADD);
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL20.glUseProgram(accum);
            GL20.glUniform1f(uBlend, weight);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, fb.getColorAttachment());
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

            // pass 2: the history back over the world frame, no blending
            GL11.glDisable(GL11.GL_BLEND);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fb.fbo);
            GL20.glUseProgram(resolve);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, history);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        } finally {
            // ---- put every state back exactly as it was ----
            GL11.glColorMask(mr, mg, mb, ma);
            if (scissor) GL11.glEnable(GL11.GL_SCISSOR_TEST);
            if (cull) GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glDepthMask(depthMask);
            if (depthTest) GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL20.glBlendEquationSeparate(eqRgb, eqAlpha);
            GL14.glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            if (blend) GL11.glEnable(GL11.GL_BLEND); else GL11.glDisable(GL11.GL_BLEND);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture0);
            GL13.glActiveTexture(activeTexture);
            GL20.glUseProgram(program);
            GL30.glBindVertexArray(vertexArray);
            GL11.glViewport(vx, vy, vw, vh);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
        }
    }

    /** History texture + framebuffer of the window's size; RGBA16F, or RGBA8 where float targets do not work. */
    private static void allocate(int w, int h) {
        closeHistory();
        history = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, history);   // unit 0: run() puts the old binding back
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        historyFbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, historyFbo);   // run() puts the old bindings back
        String format = "RGBA16F";
        if (!attach(GL30.GL_RGBA16F, GL11.GL_FLOAT, w, h)) {
            // no float render target: an 8-bit history (a faint trail can stick at very high frame rates)
            format = "RGBA8";
            if (!attach(GL11.GL_RGBA8, GL11.GL_UNSIGNED_BYTE, w, h)) {
                closeHistory();
                throw new IllegalStateException("history framebuffer incomplete");
            }
        }
        hw = w;
        hh = h;
        fresh = true;
        System.out.println("[S1mp1e] motion blur history " + format + " " + w + "x" + h);
    }

    private static boolean attach(int internalFormat, int type, int w, int h) {
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internalFormat, w, h, 0, GL11.GL_RGBA, type, (ByteBuffer) null);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, history, 0);
        return GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE;
    }

    private static void closeHistory() {
        if (historyFbo != 0) GL30.glDeleteFramebuffers(historyFbo);
        if (history != 0) GL11.glDeleteTextures(history);
        historyFbo = 0;
        history = 0;
        hw = 0;
        hh = 0;
    }

    // ---- programs + the full-screen triangle (once) -------------------------------------------------------------

    /** Build both programs and the triangle; called inside run()'s save / restore. False when this GPU cannot. */
    private static boolean ensureProgram() {
        if (state != 0) return state == 1;
        state = -1;
        int vs = compile(GL20.GL_VERTEX_SHADER, read("shaders/glass.vsh"), "glass.vsh");
        if (vs == 0) return false;
        accum = link(vs, "motion_blur");
        resolve = accum == 0 ? 0 : link(vs, "motion_blur_out");
        GL20.glDeleteShader(vs);
        if (accum == 0 || resolve == 0) return false;
        uBlend = GL20.glGetUniformLocation(accum, "Blend");

        // One triangle over the whole viewport, in clip space (glass.vsh with identity matrices): pos.xy, uv.xy, rgba.
        vao = GL30.glGenVertexArrays();
        vbo = GL15.glGenBuffers();
        int arrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        GL30.glBindVertexArray(vao);   // run() puts the old VAO back
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, new float[] {
                -1.0F, -1.0F, 0.0F, 0.0F, 1.0F, 1.0F, 1.0F, 1.0F,
                 3.0F, -1.0F, 2.0F, 0.0F, 1.0F, 1.0F, 1.0F, 1.0F,
                -1.0F,  3.0F, 0.0F, 2.0F, 1.0F, 1.0F, 1.0F, 1.0F }, GL15.GL_STATIC_DRAW);
        GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, 32, 0L);    // Position
        GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, 32, 8L);    // UV0
        GL20.glVertexAttribPointer(2, 4, GL11.GL_FLOAT, false, 32, 16L);   // Color
        GL20.glEnableVertexAttribArray(0);
        GL20.glEnableVertexAttribArray(1);
        GL20.glEnableVertexAttribArray(2);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, arrayBuffer);
        state = 1;
        System.out.println("[S1mp1e] motion blur programs ready");
        return true;
    }

    private static int link(int vs, String fsh) {
        int fs = compile(GL20.GL_FRAGMENT_SHADER, read("shaders/" + fsh + ".fsh"), fsh + ".fsh");
        if (fs == 0) return 0;
        int p = GL20.glCreateProgram();
        GL20.glAttachShader(p, vs);
        GL20.glAttachShader(p, fs);
        GL20.glBindAttribLocation(p, 0, "Position");
        GL20.glBindAttribLocation(p, 1, "UV0");
        GL20.glBindAttribLocation(p, 2, "Color");
        GL20.glLinkProgram(p);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            System.out.println("[S1mp1e] " + fsh + " link failed: " + GL20.glGetProgramInfoLog(p));
            GL20.glDeleteProgram(p);
            return 0;
        }
        // uniforms that never change live in the program: identity matrices, the sampler on unit 0
        GL20.glUseProgram(p);   // run() puts the old program back
        IDENTITY.clear();
        IDENTITY.put(new float[] { 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1 }).flip();
        int proj = GL20.glGetUniformLocation(p, "ProjMat");
        if (proj >= 0) GL20.glUniformMatrix4fv(proj, false, IDENTITY);
        int modelView = GL20.glGetUniformLocation(p, "ModelViewMat");
        if (modelView >= 0) GL20.glUniformMatrix4fv(modelView, false, IDENTITY);
        int sampler = GL20.glGetUniformLocation(p, "Sampler0");
        if (sampler >= 0) GL20.glUniform1i(sampler, 0);
        return p;
    }

    private static int compile(int type, String src, String label) {
        if (src == null) {
            System.out.println("[S1mp1e] " + label + " missing");
            return 0;
        }
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            System.out.println("[S1mp1e] " + label + " compile failed: " + GL20.glGetShaderInfoLog(id));
            GL20.glDeleteShader(id);
            return 0;
        }
        return id;
    }

    private static String read(String path) {
        try (InputStream in = MotionBlur.class.getResourceAsStream("/assets/s1mp1e/" + path)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }
}
