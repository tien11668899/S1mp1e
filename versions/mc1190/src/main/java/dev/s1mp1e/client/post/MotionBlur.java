package dev.s1mp1e.client.post;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.s1mp1e.client.module.MotionBlurModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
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
 * <p>1.19.2 port of the 26.3 class (core profile, raw GL): the two pipelines become standalone programs built like
 * {@code ScreenDissolve} / {@code IntroPipeline} — the shared {@code glass.vsh}, fed one full-screen quad in clip space
 * with identity matrices, plus {@code motion_blur.fsh} / {@code motion_blur_out.fsh}, all read off the classpath. The
 * history is a GL30 {@code RGBA16F} texture on its own framebuffer ({@code RGBA8} if the driver cannot render to it).
 * Every GL state the passes touch is read first and put back afterwards: the draw and read framebuffers, the viewport,
 * the program, the VAO, the active texture unit and unit 0's texture, blend (switch, factors, equation), depth test
 * and mask, cull and scissor. The ones GlStateManager caches go through RenderSystem / GlStateManager, so its caches
 * keep matching GL and vanilla and the liquid glass carry on as if nothing ran.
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
    private static final IntBuffer VIEWPORT = BufferUtils.createIntBuffer(16);
    private static final FloatBuffer CLEAR = BufferUtils.createFloatBuffer(4);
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

    /** Free the history (module turned off, or a failure). The programs and the quad stay. */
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
        if (fb == null || fb.fbo <= 0 || fb.textureWidth <= 0 || fb.textureHeight <= 0) return;
        if (!ensureReady()) throw new IllegalStateException("motion blur programs did not build");
        int width = fb.textureWidth, height = fb.textureHeight;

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

        // ---- save every GL state the passes touch ----
        int prevDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int prevRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        VIEWPORT.clear();
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, VIEWPORT);
        int vx = VIEWPORT.get(0), vy = VIEWPORT.get(1), vw = VIEWPORT.get(2), vh = VIEWPORT.get(3);
        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        RenderSystem.activeTexture(GL13.GL_TEXTURE0);
        int prevTex0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        int srcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB), dstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int srcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA), dstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        int eqRgb = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB), eqAlpha = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA);
        boolean addEquation = eqRgb == GL14.GL_FUNC_ADD && eqAlpha == GL14.GL_FUNC_ADD;
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        try {
            ensureHistory(width, height);
            float w = fresh || MotionBlurModule.strength() <= 0.0F ? 0.0F : (float) Math.pow(MotionBlurModule.strength(), Math.max(dt, 1.0E-4F) * 60.0F);

            RenderSystem.disableDepthTest();
            RenderSystem.depthMask(false);
            RenderSystem.disableCull();
            if (scissor) GlStateManager._disableScissorTest();
            if (!addEquation) GL14.glBlendEquation(GL14.GL_FUNC_ADD);
            RenderSystem.viewport(0, 0, width, height);
            GL30.glBindVertexArray(vao);

            // pass 1: the world frame onto the history with alpha 1 - w
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, historyFbo);
            if (fresh) {
                // a new float texture can hold NaNs, and blending keeps them (NaN · 0): start from black. glClearBuffer
                // leaves vanilla's clear colour alone.
                CLEAR.clear();
                CLEAR.put(0.0F).put(0.0F).put(0.0F).put(0.0F).flip();
                GL30.glClearBufferfv(GL11.GL_COLOR, 0, CLEAR);
                fresh = false;
            }
            RenderSystem.enableBlend();
            RenderSystem.blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
            RenderSystem.bindTexture(fb.getColorAttachment());
            GL20.glUseProgram(accum);
            GL20.glUniform4f(uBlend, w, 0.0F, 0.0F, 0.0F);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 6);

            // pass 2: the history back over the world frame, no blending, alpha 1
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, fb.fbo);
            RenderSystem.disableBlend();
            RenderSystem.bindTexture(history);
            GL20.glUseProgram(resolve);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 6);
        } finally {
            // ---- put everything back as it was ----
            GL20.glUseProgram(prevProgram);
            GL30.glBindVertexArray(prevVao);
            GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDraw);
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevRead);
            RenderSystem.viewport(vx, vy, vw, vh);
            RenderSystem.bindTexture(prevTex0);   // unit 0 is still the active unit here
            RenderSystem.activeTexture(prevActive);
            if (blend) RenderSystem.enableBlend(); else RenderSystem.disableBlend();
            RenderSystem.blendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            if (!addEquation) GL20.glBlendEquationSeparate(eqRgb, eqAlpha);
            if (depth) RenderSystem.enableDepthTest(); else RenderSystem.disableDepthTest();
            RenderSystem.depthMask(depthMask);
            if (cull) RenderSystem.enableCull(); else RenderSystem.disableCull();
            if (scissor) GlStateManager._enableScissorTest();
        }
    }

    /** (Re)allocate the history for a {@code w}×{@code h} main framebuffer. Unit 0 is active; the caller restores it. */
    private static void ensureHistory(int w, int h) {
        if (history != 0 && hw == w && hh == h) return;
        closeHistory();
        history = TextureUtil.generateTextureId();
        RenderSystem.bindTexture(history);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GlStateManager._texImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA16F, w, h, 0, GL11.GL_RGBA, GL11.GL_FLOAT,
                (IntBuffer) null);
        historyFbo = GL30.glGenFramebuffers();
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, historyFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, history, 0);
        if (GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
            // no float render target: an 8-bit history (a faint trail can stick at very high frame rates)
            GlStateManager._texImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE,
                    (IntBuffer) null);
            if (GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("motion blur history framebuffer incomplete");
            }
            System.out.println("[S1mp1e] motion blur: no RGBA16F render target, using RGBA8");
        }
        hw = w;
        hh = h;
        fresh = true;
    }

    private static void closeHistory() {
        if (historyFbo != 0) GL30.glDeleteFramebuffers(historyFbo);
        if (history != 0) TextureUtil.releaseTextureId(history);   // also clears GlStateManager's binding cache
        historyFbo = 0;
        history = 0;
        hw = 0;
        hh = 0;
    }

    // ---- programs + the full-screen quad (built once, like ScreenDissolve / IntroPipeline) ----

    private static boolean ensureReady() {
        if (state != 0) return state == 1;
        state = -1;
        if (!GL.getCapabilities().OpenGL30) return false;
        int vs = compile(GL20.GL_VERTEX_SHADER, "glass.vsh");
        if (vs == 0) return false;
        accum = link(vs, "motion_blur.fsh");
        resolve = link(vs, "motion_blur_out.fsh");
        GL20.glDeleteShader(vs);
        if (accum == 0 || resolve == 0) return false;
        uBlend = GL20.glGetUniformLocation(accum, "Blend");

        // one full-screen quad in clip space, two triangles of (Position.xy, UV0.xy); UV0 is y-up like the framebuffers.
        // Color (location 2) stays a disabled array: neither fragment shader reads vColor.
        int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int prevVbo = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        vao = GL30.glGenVertexArrays();
        vbo = GL15.glGenBuffers();
        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        FloatBuffer quad = BufferUtils.createFloatBuffer(24);
        quad.put(new float[] {
                -1.0F, -1.0F, 0.0F, 0.0F,
                 1.0F, -1.0F, 1.0F, 0.0F,
                 1.0F,  1.0F, 1.0F, 1.0F,
                -1.0F, -1.0F, 0.0F, 0.0F,
                 1.0F,  1.0F, 1.0F, 1.0F,
                -1.0F,  1.0F, 0.0F, 1.0F }).flip();
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, quad, GL15.GL_STATIC_DRAW);
        GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, 16, 0L);   // Position
        GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, 16, 8L);   // UV0
        GL20.glEnableVertexAttribArray(0);
        GL20.glEnableVertexAttribArray(1);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevVbo);
        GL30.glBindVertexArray(prevVao);
        state = 1;
        System.out.println("[S1mp1e] motion blur programs ready");
        return true;
    }

    private static int link(int vs, String fsh) {
        int fs = compile(GL20.GL_FRAGMENT_SHADER, fsh);
        if (fs == 0) return 0;
        int p = GL20.glCreateProgram();
        GL20.glAttachShader(p, vs);
        GL20.glAttachShader(p, fs);
        // the 0/1/2 attribute binding GlassProgram gives the shared glass.vsh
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
        // constant uniforms, set once: identity matrices (the quad is already in clip space), Sampler0 on unit 0
        IDENTITY.clear();
        IDENTITY.put(new float[] { 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1 }).flip();
        int prev = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        GL20.glUseProgram(p);
        int proj = GL20.glGetUniformLocation(p, "ProjMat");
        int modelView = GL20.glGetUniformLocation(p, "ModelViewMat");
        int sampler = GL20.glGetUniformLocation(p, "Sampler0");
        if (proj >= 0) GL20.glUniformMatrix4fv(proj, false, IDENTITY);
        if (modelView >= 0) GL20.glUniformMatrix4fv(modelView, false, IDENTITY);
        if (sampler >= 0) GL20.glUniform1i(sampler, 0);
        GL20.glUseProgram(prev);
        return p;
    }

    private static int compile(int type, String file) {
        String src = read(file);
        if (src == null) {
            System.out.println("[S1mp1e] " + file + " missing");
            return 0;
        }
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            System.out.println("[S1mp1e] " + file + " compile failed: " + GL20.glGetShaderInfoLog(id));
            GL20.glDeleteShader(id);
            return 0;
        }
        return id;
    }

    private static String read(String file) {
        try (InputStream in = MotionBlur.class.getResourceAsStream("/assets/s1mp1e/shaders/" + file)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }
}
