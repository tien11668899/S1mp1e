package dev.s1mp1e.glass.render;

import com.mojang.blaze3d.platform.FramebufferInfo;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.s1mp1e.client.module.MotionBlurModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLCapabilities;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;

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
 * <p>1.16.5 port of the 26.x class (GL 2.1 compatibility profile). The history is a raw GL texture with its own
 * framebuffer object: RGBA16F when GL 3.0 or ARB_texture_float is present and the FBO accepts it, else RGBA8. The two
 * GLSL 120 programs are compiled here from the classpath, the way {@code IntroPipeline} builds its own (the shared
 * {@link GlassProgram} is left alone), and each pass is one immediate-mode quad given in clip space
 * ({@code motion_blur.vsh}), so no fixed-function matrix is touched. Every GL state the passes change is put back
 * exactly: enables (depth / alpha / cull / scissor / stencil / logic op), blend, depth mask, colour mask, clear colour
 * and viewport through {@code glPushAttrib} / {@code glPopAttrib}; the program, the unit-0 texture binding, the active
 * unit and the framebuffer by query and raw restore. GlStateManager's caches therefore still match GL when vanilla
 * carries on with the GUI.
 */
public final class MotionBlur {
    private MotionBlur() {
    }

    private static final double JUMP_SQ = 8.0D * 8.0D;
    /** {@code GL_FRAMEBUFFER_BINDING}: the same enum for GL 3.0, ARB and EXT framebuffer objects. */
    private static final int GL_FRAMEBUFFER_BINDING = 0x8CA6;
    /** {@code GL_RGBA16F} (GL 3.0) == {@code GL_RGBA16F_ARB} (ARB_texture_float). */
    private static final int GL_RGBA16F = 0x881A;

    private static boolean failed;
    /** 0 = not built yet, 1 = ready, -1 = failed. */
    private static int programState;
    private static int accum, resolve;
    private static int uAccumSampler = -1, uAccumSize = -1, uAccumBlend = -1, uResolveSampler = -1, uResolveSize = -1;
    private static int history, historyFbo, hw, hh;
    private static boolean historyHalf;
    private static boolean fresh = true;
    private static long lastNanos;
    private static Object lastWorld;
    private static double lastX, lastY, lastZ;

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

    /** Free the history (module turned off, or a failure). The programs stay. */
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

    /** True when the history is a float texture (RGBA16F), false for the RGBA8 fallback or before the first frame. */
    public static boolean halfFloat() {
        return history != 0 && historyHalf;
    }

    private static void run() {
        MinecraftClient mc = MinecraftClient.getInstance();
        Framebuffer fb = mc.getFramebuffer();
        if (fb == null || fb.fbo <= 0 || fb.textureWidth <= 0 || fb.textureHeight <= 0) return;
        if (!ensurePrograms()) throw new IllegalStateException("motion blur shaders did not build");
        int w = fb.textureWidth, h = fb.textureHeight;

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

        // what glPopAttrib does not cover is queried here and put back by hand in the finally
        int prevFbo = GL11.glGetInteger(GL_FRAMEBUFFER_BINDING);
        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int prevTex0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT
                | GL11.GL_VIEWPORT_BIT);
        try {
            ensureHistory(w, h);   // the first frame and every resize (re)allocate it, which sets fresh
            float wgt = fresh || MotionBlurModule.strength() <= 0.0F ? 0.0F : (float) Math.pow(MotionBlurModule.strength(), Math.max(dt, 1.0E-4F) * 60.0F);

            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_ALPHA_TEST);   // pass 1 writes alpha 1 - w, often below vanilla's 0.1 cut-off
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL11.GL_STENCIL_TEST);
            GL11.glDisable(GL11.GL_COLOR_LOGIC_OP);
            GL11.glDepthMask(false);
            GL11.glColorMask(true, true, true, true);
            GL11.glViewport(0, 0, w, h);

            // pass 1: the world frame onto the history
            GlStateManager.bindFramebuffer(FramebufferInfo.FRAME_BUFFER, historyFbo);
            if (fresh) {
                // a new float texture can hold NaNs, and blending keeps them (NaN · 0): start from black
                GL11.glClearColor(0.0F, 0.0F, 0.0F, 0.0F);
                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
                fresh = false;
            }
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendEquation(GL14.GL_FUNC_ADD);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, fb.getColorAttachment());
            GL20.glUseProgram(accum);
            GL20.glUniform1i(uAccumSampler, 0);
            GL20.glUniform2f(uAccumSize, w, h);
            GL20.glUniform1f(uAccumBlend, wgt);
            quad();

            // pass 2: the history back onto the main target
            GlStateManager.bindFramebuffer(FramebufferInfo.FRAME_BUFFER, fb.fbo);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, history);
            GL20.glUseProgram(resolve);
            GL20.glUniform1i(uResolveSampler, 0);
            GL20.glUniform2f(uResolveSize, w, h);
            quad();
        } finally {
            GL20.glUseProgram(prevProgram);
            GlStateManager.bindFramebuffer(FramebufferInfo.FRAME_BUFFER, prevFbo);
            GL11.glPopAttrib();
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex0);
            GL13.glActiveTexture(prevActive);
        }
    }

    /** One full-screen quad in clip space ({@code motion_blur.vsh} passes it straight through). */
    private static void quad() {
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2f(-1.0F, -1.0F);
        GL11.glVertex2f(1.0F, -1.0F);
        GL11.glVertex2f(1.0F, 1.0F);
        GL11.glVertex2f(-1.0F, 1.0F);
        GL11.glEnd();
    }

    private static void ensureHistory(int w, int h) {
        if (history != 0 && hw == w && hh == h) return;
        closeHistory();
        GLCapabilities caps = GL.getCapabilities();
        boolean floatOk = caps.OpenGL30 || caps.GL_ARB_texture_float;
        // no float render target: an 8-bit history (a faint trail can stick at very high frame rates)
        if (!(floatOk && makeHistory(w, h, true)) && !makeHistory(w, h, false)) {
            throw new IllegalStateException("motion blur history framebuffer incomplete");
        }
        hw = w;
        hh = h;
        fresh = true;
    }

    /** A history texture of the window's size plus its FBO; false (nothing left allocated) if the FBO is incomplete. */
    private static boolean makeHistory(int w, int h, boolean half) {
        history = GL11.glGenTextures();
        historyHalf = half;
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, history);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, half ? GL_RGBA16F : GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA,
                half ? GL11.GL_FLOAT : GL11.GL_UNSIGNED_BYTE, (java.nio.ByteBuffer) null);
        historyFbo = GlStateManager.genFramebuffers();
        GlStateManager.bindFramebuffer(FramebufferInfo.FRAME_BUFFER, historyFbo);
        GlStateManager.framebufferTexture2D(FramebufferInfo.FRAME_BUFFER, FramebufferInfo.COLOR_ATTACHMENT,
                GL11.GL_TEXTURE_2D, history, 0);
        if (GlStateManager.checkFramebufferStatus(FramebufferInfo.FRAME_BUFFER) == FramebufferInfo.FRAME_BUFFER_COMPLETE) {
            return true;
        }
        closeHistory();
        return false;
    }

    private static void closeHistory() {
        if (historyFbo > 0) GlStateManager.deleteFramebuffers(historyFbo);
        if (history > 0) GL11.glDeleteTextures(history);
        historyFbo = 0;
        history = 0;
        hw = 0;
        hh = 0;
    }

    // ---- programs (mirrors IntroPipeline / GlassProgram) ---------------------------------------------------------

    private static boolean ensurePrograms() {
        if (programState != 0) return programState == 1;
        programState = -1;
        if (!GL.getCapabilities().OpenGL20) return false;
        int vs = compile(GL20.GL_VERTEX_SHADER, "motion_blur.vsh");
        if (vs == 0) return false;
        accum = link(vs, "motion_blur.fsh");
        resolve = link(vs, "motion_blur_out.fsh");
        GL20.glDeleteShader(vs);
        if (accum == 0 || resolve == 0) return false;
        uAccumSampler = GL20.glGetUniformLocation(accum, "Sampler0");
        uAccumSize = GL20.glGetUniformLocation(accum, "ScreenSize");
        uAccumBlend = GL20.glGetUniformLocation(accum, "Blend");
        uResolveSampler = GL20.glGetUniformLocation(resolve, "Sampler0");
        uResolveSize = GL20.glGetUniformLocation(resolve, "ScreenSize");
        programState = 1;
        return true;
    }

    private static int link(int vs, String fsh) {
        int fs = compile(GL20.GL_FRAGMENT_SHADER, fsh);
        if (fs == 0) return 0;
        int p = GL20.glCreateProgram();
        GL20.glAttachShader(p, vs);
        GL20.glAttachShader(p, fs);
        GL20.glLinkProgram(p);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            System.out.println("[S1mp1e] " + fsh + " link failed: " + GL20.glGetProgramInfoLog(p));
            GL20.glDeleteProgram(p);
            return 0;
        }
        return p;
    }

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
        InputStream in = MotionBlur.class.getResourceAsStream("/assets/s1mp1e/" + path);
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
