package dev.s1mp1e.client.post;

import dev.s1mp1e.client.module.MotionBlurModule;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.entity.Entity;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

/**
 * {@link MotionBlurModule}'s two full-screen passes, run from {@code CameraHooks.motionBlur()} between the world and
 * the GUI:
 * <ol>
 *   <li>the world frame is drawn onto an RGBA16F history with alpha {@code 1 - w}, blended (SRC_ALPHA,
 *       ONE_MINUS_SRC_ALPHA), so history = (1 - w) · current + w · history ({@code motion_blur.fsh});</li>
 *   <li>the history is copied back over the world frame, without blending ({@code motion_blur_out.fsh}).</li>
 * </ol>
 * The float history keeps the blend's long tail from sticking at 8-bit steps when {@code w} is close to 1 (high frame
 * rates). {@code w = strength^(dt · 60)}, and 0 (take the frame as it is) after (re)allocation, a resize, a world change
 * or a camera jump of more than 8 blocks, so a teleport or a respawn never smears. No CPU readback.
 *
 * <p>1.8.9 port (OpenGL 2.1, GLSL 120): our own two programs share {@code motion_blur.vsh}, which draws one triangle
 * given in clip space, so no matrix is read or changed. The history is a texture on a framebuffer made through
 * {@link OpenGlHelper}'s framebuffer functions (GL30, ARB or EXT, whichever vanilla picked): RGBA16F when GL30 or
 * ARB_texture_float is there and the framebuffer accepts it, else RGBA8. The world frame is the main framebuffer's
 * colour texture when that framebuffer is bound; when it is not (e.g. OptiFine's Fast Render, or framebuffers off in
 * the options, both of which draw straight to the window), the bound framebuffer is first copied into a texture the size of the viewport. Every GL state the
 * passes touch is put back exactly as it was: the framebuffer bindings, the program, the active texture unit and unit 0's
 * 2D binding by hand, and the enables (alpha test, blend, depth, cull, scissor, stencil, logic op), blend function and
 * equation, colour mask, clear colour, depth mask and viewport through glPushAttrib / glPopAttrib, so GlStateManager's
 * cache stays true. Matrices, lighting and fog are never touched: the programs ignore them.
 */
public final class MotionBlur {
    private MotionBlur() {
    }

    private static final double JUMP_SQ = 8.0D * 8.0D;
    private static final IntBuffer VIEWPORT = BufferUtils.createIntBuffer(16);

    private static boolean failed;
    private static int accum, resolve;
    private static int uAccumSampler, uAccumBlend, uResolveSampler;
    private static int history, historyFbo;
    private static int hw, hh;
    /** The copy of the bound framebuffer, only when the main framebuffer is not the one bound. */
    private static int frame;
    private static int fw, fh;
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

    /** Free the history and the frame copy (module turned off, or a failure). The two programs stay. */
    public static void release() {
        closeHistory();
        if (frame != 0) GlStateManager.deleteTexture(frame);
        frame = 0;
        fw = 0;
        fh = 0;
        lastNanos = 0L;
        lastWorld = null;
        fresh = true;
    }

    private static void run() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || !OpenGlHelper.framebufferSupported) return;   // no framebuffer objects: nothing to blend into
        ContextCapabilities caps = GLContext.getCapabilities();
        if (!caps.OpenGL20) throw new IllegalStateException("no OpenGL 2.0");

        long now = System.nanoTime();
        float dt = lastNanos == 0L ? 0.0F : Math.min(0.25F, (now - lastNanos) / 1.0E9F);
        lastNanos = now;
        Object world = mc.theWorld;
        if (world != lastWorld) {
            lastWorld = world;
            fresh = true;
        }
        Entity cam = mc.getRenderViewEntity();
        if (cam != null) {
            double dx = cam.posX - lastX, dy = cam.posY - lastY, dz = cam.posZ - lastZ;
            if (dx * dx + dy * dy + dz * dz > JUMP_SQ) fresh = true;
            lastX = cam.posX;
            lastY = cam.posY;
            lastZ = cam.posZ;
        }

        // GL30 / ARB framebuffers (what OpenGlHelper picks first) have separate read and draw bindings; EXT has one
        boolean splitRw = caps.OpenGL30 || caps.GL_ARB_framebuffer_object;
        int prevDraw = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
        int prevRead = splitRw ? GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING) : prevDraw;
        VIEWPORT.clear();
        GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT);
        int vx = VIEWPORT.get(0), vy = VIEWPORT.get(1);
        Framebuffer main = mc.getFramebuffer();
        boolean direct = main != null && OpenGlHelper.isFramebufferEnabled() && main.framebufferObject > 0
                && main.framebufferTexture > 0 && prevDraw == main.framebufferObject;
        int w = direct ? main.framebufferTextureWidth : VIEWPORT.get(2), h = direct ? main.framebufferTextureHeight : VIEWPORT.get(3);
        if (w <= 0 || h <= 0) return;

        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevUnit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_VIEWPORT_BIT);
        try {
            if (accum == 0) build();
            // before any rebind: the copy reads the bound framebuffer
            int src = direct ? main.framebufferTexture : copyFrame(vx, vy, w, h);
            ensureHistory(w, h);
            float wgt = fresh || MotionBlurModule.strength() <= 0.0F ? 0.0F : (float) Math.pow(MotionBlurModule.strength(), Math.max(dt, 1.0E-4F) * 60.0F);

            GL11.glDisable(GL11.GL_ALPHA_TEST);   // pass 1 writes alpha 1 - w, which the alpha test would drop
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL11.GL_STENCIL_TEST);
            GL11.glDisable(GL11.GL_COLOR_LOGIC_OP);
            GL11.glDepthMask(false);
            GL11.glColorMask(true, true, true, true);

            // pass 1: history = (1 - w) · frame + w · history
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, historyFbo);
            GL11.glViewport(0, 0, w, h);
            if (fresh) {
                // a new float texture can hold NaNs, and blending keeps them (NaN · 0): start from black
                GL11.glClearColor(0.0F, 0.0F, 0.0F, 0.0F);
                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
                fresh = false;
            }
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendEquation(GL14.GL_FUNC_ADD);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL20.glUseProgram(accum);
            GL20.glUniform1i(uAccumSampler, 0);
            GL20.glUniform1f(uAccumBlend, wgt);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, src);
            triangle();

            // pass 2: the history back over the frame, no blending
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, prevDraw);
            GL11.glViewport(direct ? 0 : vx, direct ? 0 : vy, w, h);
            GL11.glDisable(GL11.GL_BLEND);
            GL20.glUseProgram(resolve);
            GL20.glUniform1i(uResolveSampler, 0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, history);
            triangle();
        } finally {
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, prevDraw);
            if (prevRead != prevDraw) OpenGlHelper.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevRead);
            GL11.glPopAttrib();   // after the rebind: the colour group holds the bound framebuffer's draw buffer
            GL20.glUseProgram(prevProgram);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
            GL13.glActiveTexture(prevUnit);
        }
    }

    /** One triangle over the whole viewport, in clip space (motion_blur.vsh). */
    private static void triangle() {
        GL11.glBegin(GL11.GL_TRIANGLES);
        GL11.glVertex2f(-1.0F, -1.0F);
        GL11.glVertex2f(3.0F, -1.0F);
        GL11.glVertex2f(-1.0F, 3.0F);
        GL11.glEnd();
    }

    /** Copy the bound read framebuffer's {@code w × h} at {@code x, y} into the frame texture (bound on unit 0). */
    private static int copyFrame(int x, int y, int w, int h) {
        if (frame == 0 || fw != w || fh != h) {
            if (frame != 0) GlStateManager.deleteTexture(frame);
            frame = texture(GL11.GL_RGB8, w, h);   // RGB: any bound framebuffer has it, and only .rgb is read
            fw = w;
            fh = h;
        } else {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, frame);
        }
        GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, x, y, w, h);
        return frame;
    }

    private static void ensureHistory(int w, int h) {
        if (history != 0 && hw == w && hh == h) return;
        closeHistory();
        ContextCapabilities caps = GLContext.getCapabilities();
        historyFbo = OpenGlHelper.glGenFramebuffers();
        boolean half = false;
        if (caps.OpenGL30 || caps.GL_ARB_texture_float) {
            history = texture(GL30.GL_RGBA16F, w, h);
            half = attach();
            if (!half) {
                GlStateManager.deleteTexture(history);
                history = 0;
            }
        }
        if (history == 0) {
            // no float render target: an 8-bit history (a faint trail can stick at very high frame rates)
            history = texture(GL11.GL_RGBA8, w, h);
            if (!attach()) throw new IllegalStateException("history framebuffer incomplete");
        }
        hw = w;
        hh = h;
        fresh = true;
        System.out.println("[S1mp1e] motion blur history " + w + "x" + h + (half ? " RGBA16F" : " RGBA8"));
    }

    /** Attach the history to its framebuffer (left bound; run() puts the old binding back). */
    private static boolean attach() {
        OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, historyFbo);
        OpenGlHelper.glFramebufferTexture2D(OpenGlHelper.GL_FRAMEBUFFER, OpenGlHelper.GL_COLOR_ATTACHMENT0,
                GL11.GL_TEXTURE_2D, history, 0);
        return OpenGlHelper.glCheckFramebufferStatus(OpenGlHelper.GL_FRAMEBUFFER) == OpenGlHelper.GL_FRAMEBUFFER_COMPLETE;
    }

    private static void closeHistory() {
        if (historyFbo > 0) OpenGlHelper.glDeleteFramebuffers(historyFbo);
        if (history != 0) GlStateManager.deleteTexture(history);
        historyFbo = 0;
        history = 0;
        hw = 0;
        hh = 0;
    }

    /** A {@code w × h} texture of {@code internalFormat}, nearest, clamped, contents undefined; left bound on unit 0. */
    private static int texture(int internalFormat, int w, int h) {
        int t = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, t);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internalFormat, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE,
                (ByteBuffer) null);
        return t;
    }

    /** Both programs, once: {@code motion_blur.vsh} with each fragment shader. Throws if either fails. */
    private static void build() {
        int vs = compile(GL20.GL_VERTEX_SHADER, "motion_blur.vsh");
        int a = 0, r = 0;
        try {
            a = link(vs, "motion_blur.fsh");
            r = link(vs, "motion_blur_out.fsh");
        } catch (RuntimeException e) {
            if (a != 0) GL20.glDeleteProgram(a);
            throw e;
        } finally {
            GL20.glDeleteShader(vs);
        }
        uAccumSampler = GL20.glGetUniformLocation(a, "InSampler");
        uAccumBlend = GL20.glGetUniformLocation(a, "Blend");
        uResolveSampler = GL20.glGetUniformLocation(r, "InSampler");
        accum = a;
        resolve = r;
    }

    private static int link(int vs, String fsh) {
        int fs = compile(GL20.GL_FRAGMENT_SHADER, fsh);
        int p = GL20.glCreateProgram();
        GL20.glAttachShader(p, vs);
        GL20.glAttachShader(p, fs);
        GL20.glLinkProgram(p);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(p, 4096);
            GL20.glDeleteProgram(p);
            throw new IllegalStateException(fsh + " did not link: " + log);
        }
        return p;
    }

    private static int compile(int type, String name) {
        String src = readShader(name);
        if (src == null) throw new IllegalStateException(name + " not found");
        int s = GL20.glCreateShader(type);
        GL20.glShaderSource(s, src);
        GL20.glCompileShader(s);
        if (GL20.glGetShaderi(s, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(s, 4096);
            GL20.glDeleteShader(s);
            throw new IllegalStateException(name + " did not compile: " + log);
        }
        return s;
    }

    private static String readShader(String name) {
        try (InputStream in = MotionBlur.class.getResourceAsStream("/assets/s1mp1e/shaders/" + name)) {
            if (in == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }
}
