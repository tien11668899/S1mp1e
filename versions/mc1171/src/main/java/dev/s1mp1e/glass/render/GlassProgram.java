package dev.s1mp1e.glass.render;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.FloatBuffer;
import java.nio.charset.Charset;

/**
 * Compiles and owns the four glass programs, mirroring LiquidGlass26's
 * GlassPipeline: {@code glass} (backdrop-sampling refraction), {@code line}
 * (slot-separator lattice), {@code btn} (translucent capsule, no sampler) and
 * {@code menu_blur} (full-screen gaussian backdrop). Each is validated
 * independently so a failure in one only disables that surface — every draw
 * site checks its own {@code *Usable()} gate and falls back to vanilla.
 *
 * <p>Core-profile port (MC 1.17.1, GL 3.2 forward-compatible): the programs own
 * their own GL state, exactly as the 1.8.9–1.16.5 line does. The fixed-function
 * built-ins are gone, so the shared {@code glass.vsh} reads {@code Position/UV0/
 * Color} attributes (bound to locations 0/1/2 before link) and transforms with
 * explicit {@code ProjMat}/{@code ModelViewMat} uniforms instead of
 * {@code gl_ModelViewProjectionMatrix}. Those two matrices are sourced from
 * {@link RenderSystem} at {@link #bind} time and streamed column-major into the
 * uniforms. The VAO/VBO geometry is owned by {@link GlassRenderer}, not here.
 */
public final class GlassProgram {

    /** Program kinds, in the same order 26.2 builds them. */
    public static final int GLASS = 0;
    public static final int LINE  = 1;
    public static final int BTN   = 2;
    /** Full-screen gaussian for the menu backdrop. */
    public static final int BLUR  = 3;
    /** Solid coloured rounded rect (AA SDF, no backdrop) — the config-GUI fill primitive. */
    public static final int ROUND = 4;
    /** iOS-26 scroll-edge: progressive backdrop blur + dark fade, ramped by UV0.y. */
    public static final int EDGE  = 5;
    /** Refracting LENS (glass_lens.fsh): glass + full-capsule corner, for the switch knob / slider thumb. */
    public static final int LENS  = 6;

    /** Liquid-glass RING (glass_ring.fsh): the glass material on an annulus - the attack-cooldown track. */
    public static final int RING  = 7;
    /** Flat anti-aliased round-capped ARC (ring_arc.fsh, no backdrop) - the attack-cooldown progress. */
    public static final int ARC   = 8;
    /** The loading screens' liquid drop (liquid.fsh, no backdrop): two discs joined by a smooth-min neck - LiquidLoader. */
    public static final int LIQUID = 9;
    /** Glass minimap (minimap.fsh): the map texture, player-marker glass, heading beam and dots - dev.s1mp1e.client.minimap. */
    public static final int MINIMAP = 10;

    private static final int COUNT = 11;
    private static final String[] FSH_NAME = { "glass", "glass_line", "glass_btn", "menu_blur", "round", "edge", "glass_lens", "glass_ring", "ring_arc", "liquid", "minimap" };

    private static final int[] program    = new int[COUNT];
    private static final int[] uProj       = new int[COUNT];
    private static final int[] uModelView  = new int[COUNT];
    private static final int[] uSampler0   = new int[COUNT];
    private static final int[] uScreen     = new int[COUNT];
    private static final int[] uModulate   = new int[COUNT];
    private static final int[] uRadius     = new int[COUNT];
    private static final int[] uDim        = new int[COUNT];
    private static final int[] uCorner     = new int[COUNT];
    private static final int[] uShadow     = new int[COUNT];
    private static final int[] uArcP     = new int[COUNT];
    private static final int[] uArcT     = new int[COUNT];
    private static final int[] uArcS     = new int[COUNT];
    private static final int[] uArcR     = new int[COUNT];
    private static final int[] uArcG     = new int[COUNT];
    private static final int[] uLiquid   = new int[COUNT];

    /** Drop-shadow multiplier for the GLASS program (1 = normal, 0 = suppressed).
     *  Persistent: applied on every GLASS bind; the hotbar drops it to 0 while a
     *  screen darkens the background, then restores it, so no other surface is
     *  affected. */
    private static float shadowScale = 1f;

    /** Reused 16-float scratch for streaming a {@link Matrix4f} into a mat4 uniform. */
    private static final FloatBuffer MAT16 = BufferUtils.createFloatBuffer(16);

    /** 0 = untried, 1 = ready, -1 = failed (never retry) */
    private static int state = 0;

    private GlassProgram() {}

    public static boolean usable()     { return state == 1 && program[GLASS] != 0; }
    public static boolean ringUsable() { return state == 1 && program[RING] != 0; }
    public static boolean arcUsable()  { return state == 1 && program[ARC]  != 0; }
    public static boolean liquidUsable()  { return state == 1 && program[LIQUID]  != 0; }
    public static boolean minimapUsable() { return state == 1 && program[MINIMAP] != 0; }
    public static boolean lineUsable() { return state == 1 && program[LINE]  != 0; }
    public static boolean btnUsable()  { return state == 1 && program[BTN]   != 0; }
    public static boolean blurUsable() { return state == 1 && program[BLUR]  != 0; }
    public static boolean roundUsable(){ return state == 1 && program[ROUND] != 0; }
    public static boolean edgeUsable() { return state == 1 && program[EDGE]  != 0; }
    public static boolean lensUsable() { return state == 1 && program[LENS]  != 0; }

    /** Build all four once. Returns false if this GPU can't run the glass path. */
    public static boolean ensureReady() {
        if (state != 0) return state == 1;
        try {
            if (!GL.getCapabilities().OpenGL20) {
                System.out.println("[S1mp1e] no GL2.0, glass disabled");
                state = -1;
                return false;
            }
            String vsrc = read("s1mp1e", "shaders/glass.vsh");
            int vs = compile(GL20.GL_VERTEX_SHADER, vsrc, "glass.vsh");
            if (vs == 0) { state = -1; return false; }

            for (int kind = 0; kind < COUNT; kind++) {
                program[kind] = link(vs, FSH_NAME[kind], kind);
            }
            GL20.glDeleteShader(vs);

            if (program[GLASS] == 0) { state = -1; return false; }
            state = 1;
            System.out.println("[S1mp1e] glass programs ready"
                + " (glass=" + (program[GLASS] != 0)
                + " line="   + (program[LINE]  != 0)
                + " btn="    + (program[BTN]   != 0)
                + " blur="   + (program[BLUR]  != 0)
                + " round="  + (program[ROUND] != 0)
                + " edge="   + (program[EDGE]  != 0)
                + " lens="   + (program[LENS]  != 0) + ")");
            return true;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] glass shaders unavailable: " + t);
            state = -1;
            return false;
        }
    }

    private static int link(int vs, String fshName, int kind) {
        try {
            int fs = compile(GL20.GL_FRAGMENT_SHADER,
                             read("s1mp1e", "shaders/" + fshName + ".fsh"), fshName);
            if (fs == 0) return 0;
            int p = GL20.glCreateProgram();
            GL20.glAttachShader(p, vs);
            GL20.glAttachShader(p, fs);
            // Core profile: attribute locations are fixed from Java (no layout(location=)
            // in GLSL 150). All four programs share glass.vsh, so the same 0/1/2 binding
            // applies to every one, and one VAO's attribute layout serves them all.
            GL20.glBindAttribLocation(p, 0, "Position");
            GL20.glBindAttribLocation(p, 1, "UV0");
            GL20.glBindAttribLocation(p, 2, "Color");
            GL20.glLinkProgram(p);
            GL20.glDeleteShader(fs);
            if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                System.out.println("[S1mp1e] " + fshName + " link failed: "
                    + GL20.glGetProgramInfoLog(p));
                return 0;
            }
            uProj[kind]      = GL20.glGetUniformLocation(p, "ProjMat");
            uModelView[kind] = GL20.glGetUniformLocation(p, "ModelViewMat");
            uSampler0[kind]  = GL20.glGetUniformLocation(p, "Sampler0");
            uScreen[kind]    = GL20.glGetUniformLocation(p, "ScreenSize");
            uModulate[kind]  = GL20.glGetUniformLocation(p, "ColorModulator");
            uRadius[kind]    = GL20.glGetUniformLocation(p, "Radius");
            uDim[kind]       = GL20.glGetUniformLocation(p, "Dim");
            uCorner[kind]    = GL20.glGetUniformLocation(p, "Corner");
            uShadow[kind]    = GL20.glGetUniformLocation(p, "ShadowScale");
            uArcP[kind]      = GL20.glGetUniformLocation(p, "ArcProgress");
            uArcT[kind]      = GL20.glGetUniformLocation(p, "ArcThick");
            uArcS[kind]      = GL20.glGetUniformLocation(p, "ArcShape");
            uArcR[kind]      = GL20.glGetUniformLocation(p, "ArcRatio");
            uArcG[kind]      = GL20.glGetUniformLocation(p, "ArcGap");
            uLiquid[kind]    = GL20.glGetUniformLocation(p, "Liquid");
            return p;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] " + fshName + " unavailable: " + t);
            return 0;
        }
    }

    /** Bind one program and set its frame-constant uniforms. */
    public static void bind(int kind) {
        MinecraftClient mc = MinecraftClient.getInstance();
        // No readback of GL_CURRENT_PROGRAM: glGet* flushes the pipeline and stalls the CPU on the
        // GPU (once per batch = several per GUI frame). We do not need MC's previous program — MC's
        // GUI/HUD draws each call RenderSystem.setShader(...) (-> GlProgramManager.useProgram) before
        // drawing, so it re-establishes its own program regardless of what we leave bound; unbind()
        // therefore just returns to program 0 (see unbind()). This whole layer already bypasses any
        // program cache with raw glUseProgram, so a bare glUseProgram(0) stays consistent.
        GL20.glUseProgram(program[kind]);
        // Core-profile matrices replace the old gl_ModelViewProjectionMatrix. Read at
        // bind time so any GUI model-view push already applied by a mixin (e.g. the
        // hotbar's 1.15x scale) is captured; all quads in one batch share these.
        setMat(uProj[kind],      RenderSystem.getProjectionMatrix());
        setMat(uModelView[kind], RenderSystem.getModelViewStack().peek().getModel());   // 1.17.1: MatrixStack.Entry has getModel(), not getPositionMatrix()
        if (uSampler0[kind] >= 0) GL20.glUniform1i(uSampler0[kind], 0);
        if (uScreen[kind]   >= 0) GL20.glUniform2f(uScreen[kind], mc.getWindow().getFramebufferWidth(), mc.getWindow().getFramebufferHeight());
        if (uModulate[kind] >= 0) GL20.glUniform4f(uModulate[kind], 1f, 1f, 1f, 1f);
        // GLASS drop-shadow multiplier — persistent, set every bind so a value the
        // hotbar leaves at 0 can never leak into the panel or inventory glass.
        if ((kind == GLASS || kind == RING) && uShadow[kind] >= 0) GL20.glUniform1f(uShadow[kind], shadowScale);
    }

    /** Return to program 0. MC re-binds its own shader (RenderSystem.setShader) before its next
     *  draw, so 0 is a safe idle state and needs no GL_CURRENT_PROGRAM readback to restore. */
    public static void unbind() { GL20.glUseProgram(0); }

    /** True when this program samples the captured backdrop. */
    public static boolean needsBackdrop(int kind) { return kind == RING || kind == GLASS || kind == EDGE || kind == LENS; }

    /** Blur-specific uniforms; call right after {@link #bind}. */
    public static void setBlur(float radiusPx, float dim) {
        if (uRadius[BLUR] >= 0) GL20.glUniform1f(uRadius[BLUR], radiusPx);
        if (uDim[BLUR]    >= 0) GL20.glUniform1f(uDim[BLUR],    dim);
    }

    /** Corner scale (0..1 of the half-size) for the ROUND program; call right after {@link #bind}. */
    public static void setCorner(float corner) {
        if (uCorner[ROUND] >= 0) GL20.glUniform1f(uCorner[ROUND], corner);
    }

    /** Scroll-edge uniforms (max blur radius px + max dim) for the EDGE program;
     *  call right after {@link #bind}. */
    public static void setEdge(float radiusPx, float dim) {
        if (uRadius[EDGE] >= 0) GL20.glUniform1f(uRadius[EDGE], radiusPx);
        if (uDim[EDGE]    >= 0) GL20.glUniform1f(uDim[EDGE],    dim);
    }

    /** ARC uniforms: progress 0..1 (12 o'clock clockwise) and stroke width / outer radius; call right after
     *  {@link #bind}(ARC). */
    public static void setArc(float progress, float thickFrac, int shape, float ratio) {
        setArc(progress, thickFrac, shape, ratio, 0f);
    }

    public static void setArc(float progress, float thickFrac, int shape, float ratio, float gap) {
        if (uArcP[ARC] >= 0) GL20.glUniform1f(uArcP[ARC], progress);
        if (uArcT[ARC] >= 0) GL20.glUniform1f(uArcT[ARC], thickFrac);
        if (uArcS[ARC] >= 0) GL20.glUniform1f(uArcS[ARC], shape);
        if (uArcR[ARC] >= 0) GL20.glUniform1f(uArcR[ARC], ratio);
        if (uArcG[ARC] >= 0) GL20.glUniform1f(uArcG[ARC], gap);
    }

    /** LIQUID uniforms, in half-quad units: disc B's centre offset ({@code bx}, {@code by}; disc A is mirrored), the
     *  disc radius and the smooth-min neck width; call right after {@link #bind}(LIQUID). */
    public static void setLiquid(float bx, float by, float radius, float neck) {
        if (uLiquid[LIQUID] >= 0) GL20.glUniform4f(uLiquid[LIQUID], bx, by, radius, neck);
    }

    /** GLASS drop-shadow multiplier. Persists until changed; the hotbar sets 0
     *  while a screen is open and restores 1 immediately after its own draws. */
    public static void setShadowScale(float s) { shadowScale = s; }

    // ---- helpers ----------------------------------------------------------

    /** Stream a {@link Matrix4f} column-major into the shared scratch and upload as a mat4. */
    private static void setMat(int loc, Matrix4f m) {
        if (loc < 0) return;
        MAT16.clear();
        m.writeColumnMajor(MAT16);   // GL wants column-major; verified name for yarn 1.17.1+build.65
        MAT16.rewind();
        GL20.glUniformMatrix4fv(loc, false, MAT16);   // transpose = false (column-major)
    }

    private static int compile(int type, String src, String label) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            System.out.println("[S1mp1e] " + label + " compile failed: "
                + GL20.glGetShaderInfoLog(id));
            GL20.glDeleteShader(id);
            return 0;
        }
        return id;
    }

    private static String read(String domain, String path) throws Exception {
        // Read shaders straight off the CLASSPATH rather than the resource manager:
        // version-agnostic (the RM's getResource()/getInputStream() signatures churned
        // 1.18->1.19 to Optional<Resource>/open()), and works before the mod's assets
        // are registered as a resource pack.
        InputStream in = GlassProgram.class.getResourceAsStream("/assets/" + domain + "/" + path);
        if (in == null) throw new java.io.FileNotFoundException("/assets/" + domain + "/" + path);
        try {
            BufferedReader r = new BufferedReader(
                new InputStreamReader(in, Charset.forName("UTF-8")));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } finally {
            in.close();
        }
    }
}
