package dev.s1mp1e.o.glass.render;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.platform.GlStateManager;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

/**
 * Owns the backdrop texture the glass shader samples.
 *
 * <p>LiquidGlass26 grabs at {@code GuiRenderer.render()} HEAD — the moment the
 * world is drawn but no GUI is — because sampling a backdrop that already
 * contains our own glass produces self-ghosting. The 1.8.9 equivalent is the
 * same instant: {@link net.minecraftforge.client.event.RenderGameOverlayEvent}
 * Pre(ALL) for the HUD, and just before a screen's background for GUIs.
 *
 * <p>The copy uses {@code glCopyTexSubImage2D} from whatever framebuffer is
 * bound, which works with and without MC's FBO path.
 *
 * <h3>Why de-duplication is by FRAME, not by wall clock</h3>
 * This used to collapse grabs with a 3 ms {@code System.nanoTime()} guard, to
 * stop the inventory doing three full-screen copies per frame. That guard was
 * the container flicker: the call sites do not all want the SAME picture.
 * <ul>
 *   <li>the HUD grabs at Pre(ALL) — world only,</li>
 *   <li>the container grabs at BackgroundDrawn — world + the 0xC0 dim + the HUD,</li>
 *   <li>the tooltip grabs last — the complete GUI.</li>
 * </ul>
 * With a shared time guard, whichever site happened to be more than 3 ms after
 * the previous one won the copy — and that depended on {@code nanoTime} jitter,
 * not on render logic. A fast HUD pass meant the container's grab was skipped
 * and the panel refracted the BRIGHT undimmed world; a slow one (GC, a chunk
 * rebuild, an extra HUD module) let it through and the panel refracted the
 * ~75 % darker dimmed image. Alternating between those two backdrops from frame
 * to frame is exactly the flicker.
 *
 * <p>2026-10-04：容器不再在暗色遮罩之後重拍，改用 HUD 在 Pre(ALL) 拍的那張只有世界的背景（和 26.2 一樣，面板
 * 裡是明亮的霧化世界；暗色遮罩只在面板外）。順序是固定的（overlay 一定先於畫面），所以不會回到上面那種閃爍；
 * 見 {@code GlassContainerHandler.onBackgroundDrawn}。
 *
 * <p>So: sites that merely need <em>a</em> backdrop call {@link #grabOnce()} and
 * share one copy per frame; sites that need <em>their own</em> point in the draw
 * order call {@link #forceGrab()}. Correctness costs up to three copies in a
 * frame with a tooltip open, which is what the old guard was trying to avoid —
 * but a stale backdrop is a visible bug and a copy is not.
 */
public final class SceneCapture {

    private static int texture = 0;
    private static int texW = 0, texH = 0;

    /** Bumped once per rendered frame by {@link #newFrame()}. */
    private static long frameId = 0L;
    /** The frame in which the texture was last filled; -1 = never. */
    private static long lastGrabFrame = -1L;

    private SceneCapture() {}

    public static int texture() { return texture; }

    /**
     * True when the backdrop holds something captured in the CURRENT frame.
     *
     * <p>This used to be {@code texture != 0}, which is permanently true after
     * the first capture — so every "is the backdrop fresh?" guard built on it
     * was dead code and glass could sample a frame-old picture.
     */
    public static boolean hasBackdrop() {
        return texture != 0 && lastGrabFrame == frameId;
    }

    /**
     * Open a new frame. Called once, as early in the overlay pass as we can get
     * (Pre(ALL) at HIGHEST priority), before any grab in that frame.
     */
    public static void newFrame() {
        frameId++;
        // this frame copies what the last one drew (see note)
        int[] t = prev;
        prev = cur;
        cur = t;
        prevN = curN;
        prevOverflow = curOverflow;
        curN = 0;
        curOverflow = false;
    }

    /**
     * Capture only if nothing has captured yet this frame. In game with no screen open (the HUD grab at Pre(ALL), every
     * frame) this copies only what the glass reads: see {@link #note}.
     */
    public static void grabOnce() {
        if (lastGrabFrame == frameId) return;
        Minecraft mc = Minecraft.getInstance();
        // a screen opened, closed or switched since the last frame: last frame's rectangles describe another picture
        boolean screenChanged = mc.screen != lastScreen;
        lastScreen = mc.screen;
        // Held over: in game, with the last copy under MIN_REFRESH_NS old and nothing new to cover, this frame's glass
        // reads the backdrop the last copy left (a frame or two old at 2000+ FPS, on a 240 Hz screen that shows one in
        // every eight or so). The boxes of that copy stay the coverage reference, so a panel that appears or moves out of
        // them still forces a fresh full copy on the next frame.
        if (MIN_REFRESH_NS > 0 && mc.screen == null && !screenChanged && !fullNext && texture != 0 && texW == mc.width
                && texH == mc.height && lastRefreshNs != 0L && System.nanoTime() - lastRefreshNs < MIN_REFRESH_NS) {
            lastGrabFrame = frameId;
            partialFrame = lastRefreshPartial ? frameId : -1L;
            if (STATS) stat(9);
            return;
        }
        if (PARTIAL && partialOk(mc) && !screenChanged && !fullNext && prevN > 0 && !prevOverflow
                && texture != 0 && texW == mc.width && texH == mc.height && partialGrab(mc.width, mc.height)) {
            if (STATS) stat(0);
            return;
        }
        if (STATS) stat(!PARTIAL ? 1 : !partialOk(mc) ? 2 : screenChanged ? 3 : fullNext ? 4 : prevN == 0 ? 5 : prevOverflow ? 6
                : (texture == 0 || texW != mc.width || texH != mc.height) ? 7 : 8);
        forceGrab();
    }

    // ---- S1MP1E_GLASS_COPYSTATS=1: why frames copy the whole picture (logged every 2 s) ----
    private static final boolean STATS = "1".equals(System.getenv("S1MP1E_GLASS_COPYSTATS"));
    private static final String[] WHY = { "partial", "off", "screen", "screen changed", "coverage miss", "no rects",
            "overflow", "texture size", "boxes > 70 %", "held over" };
    /**
     * The shortest time between two backdrop copies in game: 1 ms by default, so only frame rates above 1000 FPS hold a
     * copy over (the glass then shows a picture at most 1 ms old). Measured 2026-11-07 at 4K, PvP map, drawing straight
     * into the window: 2343 -> 2756 FPS (+18 %), about two frames in three held over. S1MP1E_GLASS_MINREFRESH_US
     * overrides it (0 = copy every frame).
     */
    private static final long MIN_REFRESH_NS = parseUs(System.getenv("S1MP1E_GLASS_MINREFRESH_US"), 1000L) * 1000L;
    private static long lastRefreshNs;
    private static boolean lastRefreshPartial;

    private static long parseUs(String s, long dflt) {
        try { return s == null ? dflt : Math.max(0L, Long.parseLong(s.trim())); } catch (NumberFormatException e) { return dflt; }
    }
    private static final int[] whyCount = new int[WHY.length];
    private static long statNs;

    private static void stat(int why) {
        whyCount[why]++;
        long now = System.nanoTime();
        if (now - statNs < 2_000_000_000L) return;
        statNs = now;
        StringBuilder b = new StringBuilder("[S1mp1e] backdrop copies:");
        for (int i = 0; i < WHY.length; i++) if (whyCount[i] > 0) b.append(' ').append(WHY[i]).append('=').append(whyCount[i]);
        long area = 0L;
        for (int i = 0; i < boxN; i++) area += (long) (boxes[i * 4 + 2] - boxes[i * 4]) * (boxes[i * 4 + 3] - boxes[i * 4 + 1]);
        int fbo = org.lwjgl.opengl.GL11.glGetInteger(0x8CA6), rfbo = org.lwjgl.opengl.GL11.glGetInteger(0x8CAA);
        b.append(" | boxes ").append(boxN).append(" area ").append(area).append(" px prev rects ").append(prevN)
                .append(" draw fbo ").append(fbo).append(" read fbo ").append(rfbo)
                .append(" direct ").append(dev.s1mp1e.o.client.perf.DirectRender.isActive());
        System.out.println(b);
        java.util.Arrays.fill(whyCount, 0);
    }

    /** The screen seen by the last {@link #grabOnce}. */
    private static Object lastScreen;

    /**
     * Where the partial copy is safe: in game, and in the container screens (inventory, chests, creative, ...), whose
     * glass all goes through GlassRenderer and so reports what it reads. Other screens (menus, chat, the config, books)
     * read the backdrop in their own ways (full-screen blur, edge fades) and keep the full copy.
     */
    private static boolean partialOk(Minecraft mc) {
        return mc.screen == null || mc.screen instanceof net.minecraft.client.gui.screen.inventory.menu.InventoryMenuScreen;
    }

    // ---- partial copy --------------------------------------------------------------------------------------------
    //
    // The HUD grab used to copy the whole frame every frame (at 4K, 33 MB through the GPU per frame), for glass that
    // covers a few hundred pixels at the screen's edges. 26.x already copies only what the glass reads; this is the
    // 1.8.9 version. The HUD is drawn immediately, after the grab, so the rectangles are not known when copying: every
    // backdrop-sampling quad reports its window rectangle ({@link #note}, from GlassRenderer), and the next frame copies
    // those of this frame, widened by the glass's sampling reach plus some slack. A quad that reads outside this frame's
    // copied boxes (a panel that just appeared, a jump in position) makes the next frame copy everything again, so a
    // stale backdrop lasts one frame at most, and only where something new appeared. Container screens (inventory,
    // chests, creative) copy partially too (2026-11-07: the full 4K copy cost 95 us a frame there); other screens
    // (menus, chat, the config, books) and the frame a screen opens, closes or switches copy the whole frame.
    // S1MP1E_GLASS_FULLCOPY=1 (or -Ds1mp1e.glass.fullCopy=true) turns it off;
    // S1MP1E_GLASS_COPYDEBUG=1 fills the backdrop with magenta before each partial copy, so any glass pixel reading
    // outside the copied boxes shows magenta in a screenshot.

    private static final boolean PARTIAL = !"1".equals(System.getenv("S1MP1E_GLASS_FULLCOPY"))
            && !Boolean.getBoolean("s1mp1e.glass.fullCopy");
    private static final boolean COPY_DEBUG = "1".equals(System.getenv("S1MP1E_GLASS_COPYDEBUG"));
    /**
     * How far the glass samples beyond its quad, as a share of the frame height: glass.fsh / glass_lens / glass_ring
     * offset by at most OFFSET_SCALE 0.08 × the Snell edge factor 0.98 × dispersion 1.105 = 0.0866 of the height (x is
     * scaled by H/W in UV, so the same in pixels), plus the 3×3 frost kernel (4 px) and linear filtering.
     */
    private static final float REACH = 0.0870f;
    private static final int REACH_PX = 6;
    /** Extra width copied beyond the reach, so a quad that moves a little between frames is still covered. */
    private static final int SLACK_PX = 24;
    private static final int MAX_RECTS = 64, MAX_BOXES = 12;
    private static final FloatBuffer MV = BufferUtils.createFloatBuffer(16), PR = BufferUtils.createFloatBuffer(16);
    /** This frame's and the last frame's reported rectangles: x0, y0, x1, y1 in window pixels, GL rows (bottom up). */
    private static int[] cur = new int[MAX_RECTS * 4], prev = new int[MAX_RECTS * 4];
    private static int curN, prevN;
    private static boolean curOverflow, prevOverflow;
    /** The boxes this frame's partial copy covered (only meaningful while {@link #partialFrame} is this frame). */
    private static final int[] boxes = new int[MAX_BOXES * 4];
    private static int boxN;
    private static long partialFrame = -1L;
    /** Copy everything next time: the texture is new, or a quad read outside what was copied. */
    private static boolean fullNext = true;
    private static ByteBuffer magenta;

    /** The GL matrices read for the batch being drawn ({@link #noteMatrices}); false outside such a batch. */
    private static boolean matrices;

    /**
     * Read the GL matrices for the backdrop-sampling batch about to open. Called by GlassRenderer BEFORE glBegin:
     * {@code glGet*} is illegal inside a primitive, and the quads of one batch share these matrices.
     */
    public static void noteMatrices() {
        matrices = false;
        if (!PARTIAL || !partialOk(Minecraft.getInstance())) return;   // other screens copy the whole frame
        MV.clear();
        PR.clear();
        GlStateManager.getFloat(GL11.GL_MODELVIEW_MATRIX, MV);
        GlStateManager.getFloat(GL11.GL_PROJECTION_MATRIX, PR);
        matrices = true;
    }

    /**
     * A backdrop-sampling quad of the current batch, in GUI units: (gx0, gy0)-(gx1, gy1), sampling up to
     * {@code extraGuiPx} beyond its own reach (an edge band's blur radius). Pure arithmetic on the matrices read by
     * {@link #noteMatrices}, so GlassRenderer may call it between glBegin and glEnd.
     */
    public static void note(float gx0, float gy0, float gx1, float gy1, float extraGuiPx) {
        if (!matrices) return;
        Minecraft mc = Minecraft.getInstance();
        int w = mc.width, h = mc.height;
        if (w <= 0 || h <= 0) return;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            float x = (i & 1) == 0 ? gx0 : gx1, y = (i & 2) == 0 ? gy0 : gy1;
            float ex = MV.get(0) * x + MV.get(4) * y + MV.get(12);
            float ey = MV.get(1) * x + MV.get(5) * y + MV.get(13);
            float ez = MV.get(2) * x + MV.get(6) * y + MV.get(14);
            float ew = MV.get(3) * x + MV.get(7) * y + MV.get(15);
            float cx = PR.get(0) * ex + PR.get(4) * ey + PR.get(8) * ez + PR.get(12) * ew;
            float cy = PR.get(1) * ex + PR.get(5) * ey + PR.get(9) * ez + PR.get(13) * ew;
            float cw = PR.get(3) * ex + PR.get(7) * ey + PR.get(11) * ez + PR.get(15) * ew;
            if (cw <= 1.0e-6f) {   // not an ortho GUI quad: nothing sensible to bound, copy everything next frame
                curOverflow = true;
                return;
            }
            float wx = (cx / cw * 0.5f + 0.5f) * w, wy = (cy / cw * 0.5f + 0.5f) * h;
            minX = Math.min(minX, wx); maxX = Math.max(maxX, wx);
            minY = Math.min(minY, wy); maxY = Math.max(maxY, wy);
        }
        float scale = (maxX - minX) / Math.max(gx1 - gx0, 1.0e-3f);   // window px per GUI px
        int reach = (int) Math.ceil(REACH * h) + REACH_PX + (int) Math.ceil(Math.max(0f, extraGuiPx) * scale);
        int x0 = (int) Math.floor(minX) - reach, y0 = (int) Math.floor(minY) - reach;
        int x1 = (int) Math.ceil(maxX) + reach, y1 = (int) Math.ceil(maxY) + reach;
        // read this frame outside what was copied: copy everything next frame
        if (partialFrame == frameId && !covered(Math.max(0, x0), Math.max(0, y0), Math.min(w, x1), Math.min(h, y1))) {
            fullNext = true;
        }
        if (curN >= MAX_RECTS) {
            curOverflow = true;
            return;
        }
        int o = curN * 4;
        cur[o] = Math.max(0, x0 - SLACK_PX);
        cur[o + 1] = Math.max(0, y0 - SLACK_PX);
        cur[o + 2] = Math.min(w, x1 + SLACK_PX);
        cur[o + 3] = Math.min(h, y1 + SLACK_PX);
        if (cur[o + 2] > cur[o] && cur[o + 3] > cur[o + 1]) curN++;
    }

    private static boolean covered(int x0, int y0, int x1, int y1) {
        if (x1 <= x0 || y1 <= y0) return true;
        for (int i = 0; i < boxN; i++) {
            int o = i * 4;
            if (x0 >= boxes[o] && y0 >= boxes[o + 1] && x1 <= boxes[o + 2] && y1 <= boxes[o + 3]) return true;
        }
        return false;
    }

    /**
     * Copy last frame's rectangles, merged into a few boxes. False (nothing copied) when they would cover most of the
     * frame anyway: the caller then copies the whole frame.
     */
    private static boolean partialGrab(int w, int h) {
        boxN = 0;
        for (int i = 0; i < prevN; i++) {
            int o = i * 4;
            addBox(prev[o], prev[o + 1], prev[o + 2], prev[o + 3]);
        }
        long area = 0L;
        for (int i = 0; i < boxN; i++) {
            int o = i * 4;
            area += (long) (boxes[o + 2] - boxes[o]) * (boxes[o + 3] - boxes[o + 1]);
        }
        if (boxN == 0 || area > (long) w * h * 7 / 10) return false;

        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        if (COPY_DEBUG) {
            if (magenta == null || magenta.capacity() < w * h * 3) {
                magenta = BufferUtils.createByteBuffer(w * h * 3);
                for (int i = 0; i < w * h; i++) magenta.put((byte) 255).put((byte) 0).put((byte) 255);
            }
            magenta.clear();
            GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, w, h, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, magenta);
        }
        for (int i = 0; i < boxN; i++) {
            int o = i * 4;
            GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, boxes[o], boxes[o + 1], boxes[o], boxes[o + 1],
                    boxes[o + 2] - boxes[o], boxes[o + 3] - boxes[o + 1]);
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
        lastGrabFrame = frameId;
        partialFrame = frameId;
        lastRefreshNs = System.nanoTime();
        lastRefreshPartial = true;
        return true;
    }

    /** Add a box, merging it with every box it overlaps (repeatedly, so the boxes stay disjoint). */
    private static void addBox(int x0, int y0, int x1, int y1) {
        boolean merged = true;
        while (merged) {
            merged = false;
            for (int i = 0; i < boxN; i++) {
                int o = i * 4;
                if (x0 <= boxes[o + 2] && x1 >= boxes[o] && y0 <= boxes[o + 3] && y1 >= boxes[o + 1]) {
                    x0 = Math.min(x0, boxes[o]); y0 = Math.min(y0, boxes[o + 1]);
                    x1 = Math.max(x1, boxes[o + 2]); y1 = Math.max(y1, boxes[o + 3]);
                    // drop box i (move the last one into its place) and look again with the grown box
                    int last = (boxN - 1) * 4;
                    boxes[o] = boxes[last]; boxes[o + 1] = boxes[last + 1];
                    boxes[o + 2] = boxes[last + 2]; boxes[o + 3] = boxes[last + 3];
                    boxN--;
                    merged = true;
                    break;
                }
            }
        }
        if (boxN < MAX_BOXES) {
            int o = boxN * 4;
            boxes[o] = x0; boxes[o + 1] = y0; boxes[o + 2] = x1; boxes[o + 3] = y1;
            boxN++;
        } else {
            // too many separate boxes: grow the last one to hold this too (still correct, just copies more)
            int o = (boxN - 1) * 4;
            boxes[o] = Math.min(boxes[o], x0); boxes[o + 1] = Math.min(boxes[o + 1], y0);
            boxes[o + 2] = Math.max(boxes[o + 2], x1); boxes[o + 3] = Math.max(boxes[o + 3], y1);
        }
    }

    /**
     * Capture unconditionally — for a call site whose position in the draw order
     * IS the point (the container wants the dimmed frame, the tooltip wants the
     * finished GUI).
     */
    public static void forceGrab() {
        Minecraft mc = Minecraft.getInstance();
        int w = mc.width, h = mc.height;
        if (w <= 0 || h <= 0) return;

        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);

        if (texture == 0 || texW != w || texH != h) {
            if (texture != 0) GlStateManager.deleteTextures(texture);
            texture = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            // CLAMP_TO_EDGE: refraction near the frame border must not wrap, and
            // GL_CLAMP with LINEAR would bleed the border colour into the edge.
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGB, w, h, 0,
                              GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, (java.nio.ByteBuffer) null);
            texW = w; texH = h;
        } else {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        }

        GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, w, h);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
        lastGrabFrame = frameId;
        partialFrame = -1L;   // everything is fresh: no coverage to check this frame
        lastRefreshNs = System.nanoTime();
        lastRefreshPartial = false;
        fullNext = false;
    }

    /**
     * Back-compat alias for the old call shape. Prefer {@link #grabOnce()} or
     * {@link #forceGrab()} so the intent is explicit at the call site.
     */
    public static void grab() {
        grabOnce();
    }
}
