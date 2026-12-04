package dev.s1mp1e.o.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.render.Window;
import net.minecraft.client.render.platform.GlStateManager;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Map;

/**
 * Apple-style text for the S1mp1e GUI. Renders the SAME {@code PingFangTC-Semibold.otf}
 * the launcher ships, so the mod and the launcher share one typeface (full CJK). Each
 * glyph is rasterised once (Graphics2D, grayscale AA) at the current GUI scale into its
 * own GL texture and cached; strings are drawn as tinted textured quads.
 *
 * <p>If the OTF can't be loaded (missing / bad JRE), every method transparently falls
 * back to Minecraft's bitmap {@code TextRenderer}, so the GUI is never left textless.
 *
 * <p><b>Size tiers.</b> A run drawn magnified — a name tag up close, HUD text at a Scale above 1 — would stretch that
 * GUI-scale raster several times and look soft. So {@link #run} measures, from the current matrices and viewport, how
 * many window pixels one GUI px covers where the run starts, and when that is more than the raster has texels it draws
 * the run from glyphs rasterised again at GUI scale × 2, × 4 or × 8 (the smallest tier at least the draw scale, the
 * texel density capped at {@link #MAX_DENSITY} so one glyph stays a small texture), like 26.3's name-tag font tiers.
 * Layout never changes: advances always come from the base glyphs.
 *
 * <p>All calls happen on the render thread inside {@code drawScreen}. GL discipline
 * mirrors the rest of {@link GlassWidgets}: front-facing quads (the GUI pass culls
 * back faces), blend left enabled on exit, and {@link GlassWidgets#resetColorCache()}
 * after the tint so later glass/text draws aren't multiplied by a stale colour.
 */
public final class GlassFont {

    private static final float GUI_H = 9.0f;   // logical text size in GUI px (~matches MC's 9)
    private static final int   PAD   = 2;      // physical-px slack around each rasterised glyph

    private static Font base, fallback;
    private static boolean triedLoad, ok;

    private static int scale = 0;
    private static Font derived, derivedFb;
    private static FontMetrics fm, fmFb;
    private static int ascentP, lineP;
    /** 參考字墨跡的垂直中心（相對基線，物理像素；負值＝基線上方）。 */
    private static float inkCenterP = -4.0f;
    /** 墨跡中心要落在字格頂往下幾 GUI px（MC 呼叫端以「中心 − 4」放字，所以是 4）。 */
    private static final float INK_CENTER_GUI = 4.0f;
    /** Base glyphs by character, in blocks of 256 (no boxing on the per-character lookups). Because this TextRenderer is
     *  installed globally, a CJK-heavy server keeps adding glyphs: the atlas cap ({@link #MAX_PAGES}) bounds the memory
     *  and drops everything at once (see the atlas note below), never a glyph of the string being drawn. */
    private static Glyph[][] cache = new Glyph[256][];
    /** AA + fractional-metrics context, used to size each glyph to its real ink bounds. */
    private static final FontRenderContext FRC = new FontRenderContext(null, true, true);

    /** Size tiers for magnified runs, as multiples of the GUI scale. */
    private static final int[] TIERS = { 2, 4, 8 };
    /** Most texels per GUI px a tier may use: a glyph is then rasterised at 9 × 18 = 162 px (a CJK one ≈ 170 × 170). */
    private static final int MAX_DENSITY = 18;
    /** Texels per GUI px of each tier at the current GUI scale (set in {@link #rebuild}). */
    private static final int[] tierDensity = new int[TIERS.length];
    private static final Font[] tierFont = new Font[TIERS.length], tierFontFb = new Font[TIERS.length];
    /** Tier glyphs by (tier << 16 | char); bounded by the atlas cap like {@link #cache}. */
    private static final Map<Integer, Glyph> tierCache = new java.util.HashMap<Integer, Glyph>(128);
    private static final FloatBuffer MODELVIEW = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer PROJECTION = BufferUtils.createFloatBuffer(16);
    private static final IntBuffer VIEWPORT = BufferUtils.createIntBuffer(16);
    private static final float[] WIN = new float[2];

    /** One rasterised glyph. tex = the atlas page holding it (0 = no ink); u0..v1 = its texels there; w/h = raster size
     *  (physical px); ix/iy = ink bounds relative to the pen origin/baseline (physical px, iy negative = above
     *  baseline); advGui = pen advance; dens = texels per GUI px of its raster (the GUI scale, or a tier's density). */
    private static final class Glyph { int tex, w, h, ix, iy; float advGui, dens, u0, v0, u1, v1; }

    // ---- glyph atlas (2026-11-07 FPS work) -----------------------------------------------------------------------
    //
    // Every glyph used to be its own texture, so a string cost a texture bind and a glBegin/glEnd per character (about
    // 150 characters on the HUD every frame). The rasters now live in shared 1024 x 1024 pages, packed on shelves with a
    // 2-texel transparent gap; a run binds its page once and draws all its quads in one primitive. Sampling is the same:
    // a glyph's quad maps onto exactly its own texels, and the gap reads as the transparent black that GL_CLAMP gave at
    // a lone texture's edge. Pages are never freed one glyph at a time: past MAX_PAGES everything is dropped at the
    // start of the next draw or measure (a CJK-heavy server), and rasterised again on demand.
    private static final int PAGE = 1024, GAP = 2, MAX_PAGES = 16;
    private static final java.util.ArrayList<Integer> pages = new java.util.ArrayList<Integer>();
    private static int pageTex, shelfX, shelfY, shelfH;
    private static boolean resetPending;
    private static ByteBuffer zeroPage;
    /** The current run's glyphs (render thread only). */
    private static Glyph[] runGlyphs = new Glyph[64];

    private GlassFont() {}

    private static Minecraft mc() { return Minecraft.getInstance(); }

    private static void load() {
        if (triedLoad) return;
        triedLoad = true;
        InputStream in = null;
        try {
            in = GlassFont.class.getResourceAsStream("/assets/s1mp1e/fonts/PingFangTC-Semibold.otf");
            if (in == null) { ok = false; return; }
            base = Font.createFont(Font.TRUETYPE_FONT, in);
            fallback = new Font("SansSerif", Font.PLAIN, 12);   // covers symbols PingFang lacks
            ok = true;
        } catch (Throwable t) {
            ok = false;
            System.out.println("[S1mp1e] PingFang load failed, using MC font: " + t);
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    /** The GUI scale of the last {@link #ready} call and what it was computed from (a Window per character was
     *  measurable on the HUD: width() calls this for every glyph). */
    private static int lastW = -1, lastH = -1, lastGui = -1, lastSf = 1;
    private static boolean lastUnicode;

    /** @return true if the OTF path is usable; also (re)builds the derived font on a scale change. */
    private static boolean ready() {
        load();
        if (!ok) return false;
        Minecraft mc = mc();
        boolean uni = mc.isUnicode();
        int sf;
        if (mc.width == lastW && mc.height == lastH && mc.options.guiScale == lastGui && uni == lastUnicode) {
            sf = lastSf;
        } else {
            sf = Math.max(1, new Window(mc).getScale());
            lastW = mc.width; lastH = mc.height; lastGui = mc.options.guiScale; lastUnicode = uni; lastSf = sf;
        }
        if (sf != scale || derived == null) rebuild(sf);
        if (resetPending) clearAtlas();
        return true;
    }

    /** Drop every page and glyph (a scale change, or the atlas cap reached); glyphs are rasterised again on demand. */
    private static void clearAtlas() {
        // GlStateManager.deleteTextures (not raw GL11.glDeleteTextures) so the cached
        // texture binding is cleared alongside the GL delete.
        for (int i = 0; i < pages.size(); i++) {
            try { GlStateManager.deleteTextures(pages.get(i)); } catch (Throwable ignored) {}
        }
        pages.clear();
        pageTex = 0;
        cache = new Glyph[256][];
        tierCache.clear();
        resetPending = false;
    }

    private static void rebuild(int sf) {
        clearAtlas();
        for (int i = 0; i < TIERS.length; i++) {
            tierDensity[i] = Math.min(MAX_DENSITY, sf * TIERS[i]);
            tierFont[i] = null;     // derived on first use
            tierFontFb[i] = null;
        }
        scale = sf;
        float pts = GUI_H * sf;
        derived   = base.deriveFont(pts);
        derivedFb = fallback.deriveFont(pts);
        fm   = metrics(derived);
        fmFb = metrics(derivedFb);
        ascentP = fm.getAscent();
        lineP   = fm.getAscent() + fm.getDescent();
        // 垂直置中：PingFang 的 ascent 比 MC 的 8px 字格大，舊的「基線 = 字頂 + ascent」會讓字掉低 2~3 GUI px
        // （中文最明顯，使用者回報「字偏下」）。改量參考字的實際墨跡中心（中文「中」與拉丁「H」取平均，
        // 相對基線、物理像素、負值＝在基線上方），run() 讓這個中心落在 y + INK_CENTER_GUI。
        Rectangle zh = derived.createGlyphVector(FRC, "中").getPixelBounds(FRC, 0f, 0f);
        Rectangle la = derived.createGlyphVector(FRC, "H").getPixelBounds(FRC, 0f, 0f);
        float cZh = zh.height > 0 ? zh.y + zh.height / 2f : la.y + la.height / 2f;
        float cLa = la.y + la.height / 2f;
        inkCenterP = (cZh + cLa) / 2f;
    }

    private static FontMetrics metrics(Font f) {
        BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = probe.createGraphics();
        g.setFont(f);
        FontMetrics m = g.getFontMetrics();
        g.dispose();
        return m;
    }

    private static Glyph glyph(char c) {
        Glyph[] block = cache[c >>> 8];
        Glyph gl = block == null ? null : block[c & 255];
        if (gl != null) return gl;

        boolean useBase = derived.canDisplay(c);
        Font f = useBase ? derived : derivedFb;
        FontMetrics gfm = useBase ? fm : fmFb;
        int adv = Math.max(1, gfm.charWidth(c));

        gl = raster(c, f);
        gl.advGui = adv / (float) scale;
        gl.dens = scale;
        if (block == null) cache[c >>> 8] = block = new Glyph[256];
        block[c & 255] = gl;
        return gl;
    }

    /** {@code c} rasterised for size tier {@code t}; its advance is the base glyph's, so layout is unchanged. */
    private static Glyph tierGlyph(char c, int t) {
        Integer key = Integer.valueOf((t << 16) | c);
        Glyph gl = tierCache.get(key);
        if (gl != null) return gl;
        Glyph baseGlyph = glyph(c);
        if (tierFont[t] == null) {
            tierFont[t] = base.deriveFont(GUI_H * tierDensity[t]);
            tierFontFb[t] = fallback.deriveFont(GUI_H * tierDensity[t]);
        }
        gl = raster(c, derived.canDisplay(c) ? tierFont[t] : tierFontFb[t]);
        gl.advGui = baseGlyph.advGui;
        gl.dens = tierDensity[t];
        tierCache.put(key, gl);
        return gl;
    }

    /**
     * The size tier for a run that starts at GUI-space (x, y) under the current modelview, projection and viewport:
     * the window pixels one GUI px covers there, against the base raster's texels per GUI px (the GUI scale). -1 when
     * the base raster is enough (GUI text, minified or barely magnified text, a point behind the eye).
     */
    private static int tierFor(float x, float y) {
        try {
            MODELVIEW.clear();
            PROJECTION.clear();
            VIEWPORT.clear();
            GlStateManager.getFloat(GL11.GL_MODELVIEW_MATRIX, MODELVIEW);
            GlStateManager.getFloat(GL11.GL_PROJECTION_MATRIX, PROJECTION);
            GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT);
            if (!project(x, y)) return -1;
            float x0 = WIN[0], y0 = WIN[1];
            if (!project(x + 1f, y)) return -1;
            double along = Math.hypot(WIN[0] - x0, WIN[1] - y0);
            if (!project(x, y + 1f)) return -1;
            double down = Math.hypot(WIN[0] - x0, WIN[1] - y0);
            double px = Math.max(along, down);   // window px per GUI px = texels per GUI px the run needs
            if (!(px > scale * 1.05D)) return -1;
            int pick = -1;
            for (int i = 0; i < TIERS.length; i++) {
                if (tierDensity[i] <= scale) continue;   // the cap leaves no gain at this GUI scale
                pick = i;
                if (tierDensity[i] >= px) break;         // the smallest tier at least the draw scale
            }
            return pick;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Window coordinates of GUI-space (x, y, 0) into {@link #WIN}; false behind the eye. Matrices are column-major. */
    private static boolean project(float x, float y) {
        FloatBuffer m = MODELVIEW, p = PROJECTION;
        float ex = m.get(0) * x + m.get(4) * y + m.get(12);
        float ey = m.get(1) * x + m.get(5) * y + m.get(13);
        float ez = m.get(2) * x + m.get(6) * y + m.get(14);
        float ew = m.get(3) * x + m.get(7) * y + m.get(15);
        float cx = p.get(0) * ex + p.get(4) * ey + p.get(8) * ez + p.get(12) * ew;
        float cy = p.get(1) * ex + p.get(5) * ey + p.get(9) * ez + p.get(13) * ew;
        float cw = p.get(3) * ex + p.get(7) * ey + p.get(11) * ez + p.get(15) * ew;
        if (cw <= 1.0E-6F) return false;
        WIN[0] = (cx / cw * 0.5F + 0.5F) * VIEWPORT.get(2);
        WIN[1] = (cy / cw * 0.5F + 0.5F) * VIEWPORT.get(3);
        return true;
    }

    /** {@code c} in {@code f}, rasterised into its own texture sized to its real ink box plus {@link #PAD}. */
    private static Glyph raster(char c, Font f) {
        // Size the glyph texture to its ACTUAL rendered ink box (not the font's generic
        // ascent/descent), so descenders/tall glyphs are never clipped.
        Rectangle ink = f.createGlyphVector(FRC, String.valueOf(c)).getPixelBounds(FRC, 0f, 0f);
        Glyph gl = new Glyph();
        if (ink.width <= 0 || ink.height <= 0) return gl;   // blank glyph (space etc.) — advance only
        int w = ink.width + PAD * 2;
        int h = ink.height + PAD * 2;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setFont(f);
        g.setColor(Color.WHITE);
        // Place the ink so its top-left (ink.x, ink.y) lands at (PAD, PAD): baseline row = PAD - ink.y.
        g.drawString(String.valueOf(c), PAD - ink.x, PAD - ink.y);
        g.dispose();

        upload(gl, img, w, h);
        gl.w = w; gl.h = h; gl.ix = ink.x; gl.iy = ink.y;
        return gl;
    }

    /** Put a rasterised glyph on the current atlas shelf (a new shelf or page when it does not fit). */
    private static void upload(Glyph gl, BufferedImage img, int w, int h) {
        if (w + 2 * GAP > PAGE || h + 2 * GAP > PAGE) return;   // bigger than a page: never at our sizes (<= ~200 px)
        if (pageTex == 0 || shelfX + w + GAP > PAGE) {           // the next shelf down
            shelfX = GAP;
            shelfY += shelfH;
            shelfH = 0;
        }
        if (pageTex == 0 || shelfY + h + GAP > PAGE) newPage();
        int[] px = img.getRGB(0, 0, w, h, null, 0, w);
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
        for (int i = 0; i < px.length; i++) {
            int a = (px[i] >>> 24) & 0xFF;   // white glyph on transparent → alpha carries coverage
            buf.put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).put((byte) a);
        }
        buf.flip();
        // Force a real bind. GL hands out a deleted texture's id again; if that texture was deleted behind
        // GlStateManager's back while bound, its cache still says this id is bound, a plain bindTexture(tex) is a
        // no-op, and the upload lands in whatever texture is really bound: the glyph stays empty and draws as a
        // white box (seen on name tags and the FPS pill's "1% low").
        GlStateManager.bindTexture(0);
        GlStateManager.bindTexture(pageTex);
        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, shelfX, shelfY, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        gl.tex = pageTex;
        gl.u0 = shelfX / (float) PAGE;
        gl.v0 = shelfY / (float) PAGE;
        gl.u1 = (shelfX + w) / (float) PAGE;
        gl.v1 = (shelfY + h) / (float) PAGE;
        shelfX += w + GAP;
        shelfH = Math.max(shelfH, h + GAP);
    }

    /** A fresh, fully transparent page (the gaps between glyphs must read as transparent black, like GL_CLAMP's border). */
    private static void newPage() {
        if (pages.size() >= MAX_PAGES) resetPending = true;     // dropped at the next ready(), never in the middle of a string
        int tex = GL11.glGenTextures();
        GlStateManager.bindTexture(0);
        GlStateManager.bindTexture(tex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        if (zeroPage == null) zeroPage = BufferUtils.createByteBuffer(PAGE * PAGE * 4);   // direct buffers start zeroed
        zeroPage.clear();
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, PAGE, PAGE, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, zeroPage);
        pages.add(tex);
        pageTex = tex;
        shelfX = GAP;
        shelfY = GAP;
        shelfH = 0;
    }

    // ---- public API, all in GUI px (top-left origin, matching MC's label convention) ----

    /**
     * HUD 模組的框高是 {@link #height()}＋上下邊距、字畫在框頂邊距處：要讓墨跡中心落在框正中，
     * y 要再往下加這個量（{@code height()/2 − 4}）。一般元件（按鈕/pill，以「中心 − 4」放字）不用加。
     */
    public static float boxCenterShift() {
        return height() / 2f - INK_CENTER_GUI;
    }

    public static float height() {
        if (!ready()) return mc().textRenderer.fontHeight;
        return lineP / (float) scale;
    }

    public static float width(String s) {
        if (s == null || s.length() == 0) return 0f;
        if (!ready()) return mc().textRenderer.getWidth(s);
        float w = 0f;
        for (int i = 0; i < s.length(); i++) w += glyph(s.charAt(i)).advGui;
        return w;
    }

    /** Advance width of a single character in GUI px (0 if the OTF isn't ready). */
    public static float charWidth(char c) {
        if (!ready()) return 0f;
        return glyph(c).advGui;
    }

    /** True when the PingFang path is live (used by the global TextRenderer replacement). */
    public static boolean available() { return ready(); }

    /** Draw with a packed ARGB colour, treating alpha 0 as opaque (matches TextRenderer,
     *  so the HUD modules' colour settings can be handed over unchanged). */
    public static void drawARGB(String s, float x, float y, int argb, boolean shadow) {
        int aa = (argb >>> 24) & 0xFF;
        draw(s, x, y, argb & 0xFFFFFF, aa == 0 ? 1f : aa / 255f, shadow);
    }

    public static void draw(String s, float x, float y, int rgb, float alpha, boolean shadow) {
        // No drop shadow under any text, anywhere (user request — the global no-text-shadow
        // rule). Every S1mp1e and HUD text path funnels through here, so forcing the flag
        // off in one place removes every shadow the Java paths could draw. The vanilla
        // bitmap-font fallback below then never takes its shadow branch either, and genuine
        // vanilla TextRenderer instances are covered by the TextRenderer.drawLayer splice.
        shadow = false;
        if (s == null || s.length() == 0) return;
        int a = Math.round(alpha * 255f);
        if (a < 4) return;
        if (!ready()) {
            int argb = (Math.min(255, a) << 24) | (rgb & 0xFFFFFF);
            if (shadow) mc().textRenderer.drawWithShadow(s, x, y, argb);
            else mc().textRenderer.draw(s, Math.round(x), Math.round(y), argb, false);
            GlassWidgets.resetColorCache();
            return;
        }
        if (shadow) run(s, x + 0.6f, y + 0.6f, 0x000000, alpha * 0.55f);
        run(s, x, y, rgb, alpha);
    }

    private static void run(String s, float x, float y, int rgb, float alpha) {
        float r = ((rgb >> 16) & 255) / 255f, g = ((rgb >> 8) & 255) / 255f, b = (rgb & 255) / 255f;
        float a = alpha < 0f ? 0f : (alpha > 1f ? 1f : alpha);
        float sc = (float) scale;
        // 共用基線：y 是字格頂（MC 慣例，呼叫端用「中心 − 4」放字），讓參考字的墨跡中心落在 y + 4 ＝ 視覺置中
        float baseY = y + INK_CENTER_GUI - inkCenterP / sc;

        GlStateManager.enableTexture();
        GlStateManager.enableBlend();
        GlStateManager.blendFuncSeparate(770, 771, 1, 0);
        GlStateManager.disableAlphaTest();
        GlStateManager.color4f(r, g, b, a);

        int tier = tierFor(x, y);   // -1: the GUI-scale raster; else a sharper one for a magnified run
        // every glyph first (rasterising and uploading new ones: texture uploads are illegal inside glBegin/glEnd)
        int n = s.length();
        if (runGlyphs.length < n) runGlyphs = new Glyph[Math.max(n, runGlyphs.length * 2)];
        for (int i = 0; i < n; i++) runGlyphs[i] = tier < 0 ? glyph(s.charAt(i)) : tierGlyph(s.charAt(i), tier);
        // then one bind and one primitive per atlas page (normally one for the whole string)
        int bound = 0;
        float penX = x;
        for (int i = 0; i < n; i++) {
            Glyph gl = runGlyphs[i];
            if (gl.tex != 0) {
                if (gl.tex != bound) {
                    if (bound != 0) GL11.glEnd();
                    GlStateManager.bindTexture(0);   // a real bind (see upload): GL's binding may differ from the cache
                    GlStateManager.bindTexture(gl.tex);
                    GL11.glBegin(GL11.GL_QUADS);
                    bound = gl.tex;
                }
                // place the ink box by its real bounds relative to the pen/baseline, in its own raster's texels
                float d = gl.dens;
                float qx0 = penX + (gl.ix - PAD) / d, qy0 = baseY + (gl.iy - PAD) / d;
                float qx1 = qx0 + gl.w / d, qy1 = qy0 + gl.h / d;
                // front-facing (TL→BL→BR→TR) so the GUI's back-face cull keeps it
                GL11.glTexCoord2f(gl.u0, gl.v0); GL11.glVertex2f(qx0, qy0);
                GL11.glTexCoord2f(gl.u0, gl.v1); GL11.glVertex2f(qx0, qy1);
                GL11.glTexCoord2f(gl.u1, gl.v1); GL11.glVertex2f(qx1, qy1);
                GL11.glTexCoord2f(gl.u1, gl.v0); GL11.glVertex2f(qx1, qy0);
            }
            penX += gl.advGui;
        }
        if (bound != 0) GL11.glEnd();

        GlStateManager.enableAlphaTest();
        GlassWidgets.resetColorCache();
    }
}
