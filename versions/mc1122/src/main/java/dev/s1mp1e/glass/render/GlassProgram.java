package dev.s1mp1e.glass.render;

import net.minecraft.client.Minecraft;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLContext;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;

/**
 * Compiles and owns the three glass programs, mirroring LiquidGlass26's
 * GlassPipeline: {@code glass} (backdrop-sampling refraction), {@code line}
 * (slot-separator lattice) and {@code btn} (translucent capsule, no sampler).
 * Each is validated independently so a failure in one only disables that
 * surface — every draw site checks its own {@code *Usable()} gate and falls
 * back to vanilla.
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
    /** iOS-26 scroll-edge: progressive backdrop blur + dark fade, ramped by vLocal.y. */
    public static final int EDGE  = 5;
    /** Refracting LENS (glass_lens.fsh): glass + full-capsule corner, for the switch knob / slider thumb. */
    public static final int LENS  = 6;
    /** CAPSULE glass (glass_capsule.fsh): glass.fsh with CORNER_FRAC 1.0 so a rect rounds to TRUE
     *  semicircle ends — the boss-bar concentric capsule (G3). The normal GLASS program caps the
     *  corner at a quarter of the short side, which cannot make a real capsule end. */
    public static final int CAPSULE = 7;

    /** Liquid-glass RING (glass_ring.fsh): the glass material on an annulus - the attack-cooldown track. */
    public static final int RING  = 8;
    /** Flat anti-aliased round-capped ARC (ring_arc.fsh, no backdrop) - the attack-cooldown progress. */
    public static final int ARC   = 9;
    /** The loading screens' liquid drop (liquid.fsh, no backdrop): two discs joined by a smooth-min neck - LiquidLoader. */
    public static final int LIQUID = 10;
    /** Glass minimap (minimap.fsh, samples the map texture, not the backdrop): the map, player-marker glass, heading
     *  beam and dots - dev.s1mp1e.client.minimap (ported from mc189o, where it is the same kind). */
    public static final int MINIMAP = 11;

    private static final int COUNT = 12;
    private static final String[] FSH_NAME = { "glass", "glass_line", "glass_btn", "menu_blur", "round", "edge", "glass_lens", "glass_capsule", "glass_ring", "ring_arc", "liquid", "minimap" };

    private static final int[] program   = new int[COUNT];
    private static final int[] uSampler0 = new int[COUNT];
    private static final int[] uScreen   = new int[COUNT];
    private static final int[] uModulate = new int[COUNT];
    private static final int[] uRadius   = new int[COUNT];
    private static final int[] uDim      = new int[COUNT];
    private static final int[] uEdgeMode = new int[COUNT];
    private static final int[] uCorner   = new int[COUNT];
    private static final int[] uShadow   = new int[COUNT];
    private static final int[] uLiquid   = new int[COUNT];
    private static final int[] uArcP     = new int[COUNT];
    private static final int[] uArcT     = new int[COUNT];
    private static final int[] uArcS     = new int[COUNT];
    private static final int[] uArcR     = new int[COUNT];
    private static final int[] uArcG     = new int[COUNT];
    private static final int[] uMapSize  = new int[COUNT];

    /** Drop-shadow multiplier for the GLASS program (1 = normal, 0 = suppressed).
     *  Persistent: applied on every GLASS bind; the hotbar drops it to 0 while a
     *  screen darkens the background, then restores it, so no other surface is
     *  affected. */
    private static float shadowScale = 1f;

    /** 0 = untried, 1 = ready, -1 = failed (never retry) */
    private static int state = 0;

    private GlassProgram() {}

    public static boolean usable()     { return state == 1 && program[GLASS] != 0; }
    public static boolean ringUsable() { return state == 1 && program[RING] != 0; }
    public static boolean arcUsable()  { return state == 1 && program[ARC]  != 0; }
    public static boolean lineUsable() { return state == 1 && program[LINE]  != 0; }
    public static boolean btnUsable()  { return state == 1 && program[BTN]   != 0; }
    public static boolean blurUsable() { return state == 1 && program[BLUR]  != 0; }
    public static boolean roundUsable(){ return state == 1 && program[ROUND] != 0; }
    public static boolean edgeUsable() { return state == 1 && program[EDGE]  != 0; }
    public static boolean lensUsable() { return state == 1 && program[LENS]  != 0; }
    public static boolean capsuleUsable() { return state == 1 && program[CAPSULE] != 0; }
    public static boolean liquidUsable() { return state == 1 && program[LIQUID] != 0; }
    public static boolean minimapUsable() { return state == 1 && program[MINIMAP] != 0; }

    /** Build all three once. Returns false if this GPU can't run the glass path. */
    public static boolean ensureReady() {
        if (state != 0) return state == 1;
        try {
            if (!GLContext.getCapabilities().OpenGL20) {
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
                + " lens="   + (program[LENS]  != 0)
                + " capsule="+ (program[CAPSULE] != 0) + ")");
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
            GL20.glLinkProgram(p);
            GL20.glDeleteShader(fs);
            if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                System.out.println("[S1mp1e] " + fshName + " link failed: "
                    + GL20.glGetProgramInfoLog(p, 4096));
                return 0;
            }
            uSampler0[kind] = GL20.glGetUniformLocation(p, "Sampler0");
            uScreen[kind]   = GL20.glGetUniformLocation(p, "ScreenSize");
            uModulate[kind] = GL20.glGetUniformLocation(p, "ColorModulator");
            uRadius[kind]   = GL20.glGetUniformLocation(p, "Radius");
            uDim[kind]      = GL20.glGetUniformLocation(p, "Dim");
            uEdgeMode[kind] = GL20.glGetUniformLocation(p, "EdgeMode");
            uCorner[kind]   = GL20.glGetUniformLocation(p, "Corner");
            uShadow[kind]   = GL20.glGetUniformLocation(p, "ShadowScale");
            uLiquid[kind]   = GL20.glGetUniformLocation(p, "Liquid");
            uArcP[kind]      = GL20.glGetUniformLocation(p, "ArcProgress");
            uArcT[kind]      = GL20.glGetUniformLocation(p, "ArcThick");
            uArcS[kind]      = GL20.glGetUniformLocation(p, "ArcShape");
            uArcR[kind]      = GL20.glGetUniformLocation(p, "ArcRatio");
            uArcG[kind]      = GL20.glGetUniformLocation(p, "ArcGap");
            uMapSize[kind]   = GL20.glGetUniformLocation(p, "MapSize");
            return p;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] " + fshName + " unavailable: " + t);
            return 0;
        }
    }

    /** Bind one program and set its frame-constant uniforms. */
    public static void bind(int kind) {
        Minecraft mc = Minecraft.getMinecraft();
        GL20.glUseProgram(program[kind]);
        if (uSampler0[kind] >= 0) GL20.glUniform1i(uSampler0[kind], 0);
        if (uScreen[kind]   >= 0) GL20.glUniform2f(uScreen[kind], mc.displayWidth, mc.displayHeight);
        if (uModulate[kind] >= 0) GL20.glUniform4f(uModulate[kind], 1f, 1f, 1f, 1f);
        // GLASS drop-shadow multiplier — persistent, set every bind so a value the
        // hotbar leaves at 0 can never leak into the panel or inventory glass.
        if ((kind == GLASS || kind == RING) && uShadow[kind] >= 0) GL20.glUniform1f(uShadow[kind], shadowScale);
        // CAPSULE shares glass.fsh's ShadowScale uniform (it is a copy of glass.fsh).
        if (kind == CAPSULE && uShadow[CAPSULE] >= 0) GL20.glUniform1f(uShadow[CAPSULE], shadowScale);
    }

    public static void unbind() { GL20.glUseProgram(0); }

    /** True when this program samples the captured backdrop. */
    public static boolean needsBackdrop(int kind) { return kind == RING || kind == GLASS || kind == EDGE || kind == LENS || kind == CAPSULE; }

    /** Blur-specific uniforms; call right after {@link #bind}. Opaque full-screen backdrop. */
    public static void setBlur(float radiusPx, float dim) {
        if (uRadius[BLUR]   >= 0) GL20.glUniform1f(uRadius[BLUR], radiusPx);
        if (uDim[BLUR]      >= 0) GL20.glUniform1f(uDim[BLUR],    dim);
        if (uEdgeMode[BLUR] >= 0) GL20.glUniform1f(uEdgeMode[BLUR], 0f);
    }

    /** Scroll-edge blur: progressive blur + dim that ramps by vLocal.y, blended over content. */
    public static void setEdgeBlur(float radiusPx, float dim) {
        if (uRadius[BLUR]   >= 0) GL20.glUniform1f(uRadius[BLUR], radiusPx);
        if (uDim[BLUR]      >= 0) GL20.glUniform1f(uDim[BLUR],    dim);
        if (uEdgeMode[BLUR] >= 0) GL20.glUniform1f(uEdgeMode[BLUR], 1f);
    }

    /** Corner scale (0..1 of the half-size) for the ROUND program; call right after {@link #bind}. */
    public static void setCorner(float corner) {
        if (uCorner[ROUND] >= 0) GL20.glUniform1f(uCorner[ROUND], corner);
    }

    /** LIQUID uniforms, in half-quad units: disc B's centre offset ({@code bx}, {@code by}; disc A is mirrored), the
     *  disc radius and the smooth-min neck width; call right after {@link #bind}(LIQUID). */
    public static void setLiquid(float bx, float by, float radius, float neck) {
        if (uLiquid[LIQUID] >= 0) GL20.glUniform4f(uLiquid[LIQUID], bx, by, radius, neck);
    }

    /** Scroll-edge uniforms (max blur radius px + max dim) for the dedicated EDGE program
     *  (edge.fsh); call right after {@link #bind}. */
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

    /** Map texture side in texels for the MINIMAP program (GLSL 120 has no textureSize); call right after {@link #bind}. */
    public static void setMapSize(float texels) {
        if (uMapSize[MINIMAP] >= 0) GL20.glUniform1f(uMapSize[MINIMAP], texels);
    }

    /** GLASS drop-shadow multiplier. Persists until changed; the hotbar sets 0
     *  while a screen is open and restores 1 immediately after its own draws. */
    public static void setShadowScale(float s) { shadowScale = s; }

    // ---- helpers ----------------------------------------------------------

    private static int compile(int type, String src, String label) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            System.out.println("[S1mp1e] " + label + " compile failed: "
                + GL20.glGetShaderInfoLog(id, 4096));
            GL20.glDeleteShader(id);
            return 0;
        }
        return id;
    }

    private static String read(String domain, String path) throws Exception {
        InputStream in = Minecraft.getMinecraft().getResourceManager()
            .getResource(new ResourceLocation(domain, path)).getInputStream();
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
