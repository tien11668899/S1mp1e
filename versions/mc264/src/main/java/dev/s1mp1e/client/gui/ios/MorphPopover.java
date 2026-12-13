package dev.s1mp1e.client.gui.ios;

import com.seagull.liquidglass.client.animation.Ios;
import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.MorphGlass;
import com.seagull.liquidglass.client.render.TooltipLayer;
import dev.s1mp1e.client.gui.GlassWidgets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;

/**
 * A glass panel that grows out of a control with iOS 26's button -> menu morph, measured live in iOS 26.6.2 (the
 * home-screen Edit menu, frame by frame; numbers in {@link IosSpec}): the trigger's box shrinks to a dot that ends inside
 * the panel while the panel grows out of a 14 pt disc at the trigger's centre, both drawn as ONE piece of glass merged
 * where they meet ({@link MorphGlass}). Every value is a closed-form spring response from the state at the start, so an
 * interrupted open / close turns around from where it is. Port of the launcher's MainWindow.MorphAt, in GUI pixels.
 *
 * <p>Used by the pull-down menus and the colour well's picker. Each frame: {@link #begin} (advances, submits the glass,
 * opens the content stratum), then optionally {@link #beginContent} .. {@link #endContent} for content in the panel's own
 * coordinates (pinned to its near edge, scaled with it, clipped to it), then {@link #end}. Render thread only.
 */
public final class MorphPopover {

    /** Dev only (DevShot pulldown): slows the morph down so a frame-by-frame capture can follow it. */
    public static float devTimeScale = 1f;

    /**
     * How much glass the trigger itself has: 0 for a plain text control (the glass grows in with the morph), 1 for a glass
     * capsule (the launcher's glass_trigger): the morph starts and ends AS the capsule's glass, so a close lands on the
     * capsule with nothing missing in between.
     */
    public float triggerGlass = 0f;

    /** One frame of the morph: p = main progress; the panel shape S (scale), H (unscaled height), Cx / Cy (centre),
     *  R (unscaled corner before the h / 2 cap); the trigger shape Bw (unscaled width; its height is the trigger's),
     *  Bs (scale), Bx / By (centre); G = merge radius. GUI pixels. */
    private static final class St {
        float p, s, h, cx, cy, r, bw, bs, bx, by, g;
    }

    private float tcx, tcy, tw, th;
    /** Where the trigger is this frame (x0, y0, x1, y1), if it can move or change size while the morph runs. */
    private java.util.function.Supplier<float[]> follow;
    private final float left, top, w, hPanel, radius;
    private final boolean flipUp;
    private St cur, from = new St();
    private boolean opening = true, settledOpen, done;
    private long t0;
    // this frame's panel box
    private float ax0, ay0, aw, ah;
    /** The open menu's flex this frame (PullDownMenu: a held press stretches the list view toward the pointer and drags
     *  it along): scale x, y about the panel's centre, and its drift (GUI px). */
    private float fsx = 1f, fsy = 1f, fdx, fdy;

    /** @param tx0 trigger box (GUI px); {@code w} x {@code h} the open panel; the panel stays on the {@code screenW} x {@code screenH} screen. */
    public MorphPopover(float tx0, float ty0, float tx1, float ty1, float w, float h, float radius, float screenW, float screenH) {
        this.tcx = (tx0 + tx1) / 2f; this.tcy = (ty0 + ty1) / 2f;
        this.tw = Math.max(1f, tx1 - tx0); this.th = Math.max(1f, ty1 - ty0);
        this.w = w; this.hPanel = h; this.radius = radius;
        // place: the near edge 2.33 pt outside the trigger's (the side the trigger is on), 15 pt below it
        boolean rightSide = tcx > screenW / 2f;
        float l = rightSide ? tx1 + px(IosSpec.MENU_EDGE_OUT) - w : tx0 - px(IosSpec.MENU_EDGE_OUT);
        this.left = snap(Math.max(px(8f), Math.min(screenW - px(8f) - w, l)));
        float t = ty1 + px(IosSpec.MENU_GAP);
        this.flipUp = t + h > screenH - px(8f) && ty0 - px(IosSpec.MENU_GAP) - h > px(8f);
        this.top = snap(flipUp ? ty0 - px(IosSpec.MENU_GAP) - h : Math.min(t, Math.max(px(8f), screenH - px(8f) - h)));
        cur = closedState();
        start(true);
    }

    /** The nearest physical pixel, so settled text and edges land on the pixel grid (no resampling blur). */
    static float snap(float v) {
        float gs = Math.max(1, Minecraft.getInstance().getWindow().getGuiScale());
        return Math.round(v * gs) / gs;
    }

    // ---- states ----

    private float dotX() {
        return clamp(tcx + IosSpec.MENU_DOT_RIGHT * tw, left + px(12f), left + w - px(12f));
    }

    /** Closed: the panel a 14 pt disc at the trigger's centre (hidden inside it), the trigger itself. */
    private St closedState() {
        St s = new St();
        s.p = 0f; s.s = px(IosSpec.MENU_DISC) / Math.max(1f, w); s.h = w; s.cx = tcx; s.cy = tcy; s.r = w / 2f;
        s.bw = tw; s.bs = 1f; s.bx = tcx; s.by = tcy; s.g = 0f;
        return s;
    }

    /** Open: the panel at its place and corner, the trigger a 0.25 dot inside it. */
    private St openState() {
        St s = new St();
        s.p = 1f; s.s = 1f; s.h = hPanel; s.cx = left + w / 2f; s.cy = top + hPanel / 2f; s.r = radius;
        s.bw = th; s.bs = IosSpec.MENU_DOT_SCALE; s.bx = dotX();
        s.by = flipUp ? top + hPanel - px(IosSpec.MENU_DOT_INSIDE) : top + px(IosSpec.MENU_DOT_INSIDE); s.g = 0f;
        return s;
    }

    private void start(boolean open) {
        from = copy(cur);
        if (!open && settledOpen) {   // a close from the settled panel picks the dot up on its near edge
            from.bx = dotX();
            from.by = flipUp ? top + hPanel - px(IosSpec.MENU_DOT_PICKUP) : top + px(IosSpec.MENU_DOT_PICKUP);
        }
        settledOpen = false;
        opening = open;
        t0 = net.minecraft.util.Util.getNanos();
    }

    private static St copy(St a) {
        St s = new St();
        s.p = a.p; s.s = a.s; s.h = a.h; s.cx = a.cx; s.cy = a.cy; s.r = a.r; s.bw = a.bw; s.bs = a.bs; s.bx = a.bx; s.by = a.by; s.g = a.g;
        return s;
    }

    private static float lerp(float a, float b, float k) { return a + (b - a) * k; }
    private static float clamp(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }
    private static float step(Ios.Spec spec, float t) { return Ios.step(spec, t); }

    /** Every value t s into the running open / close (MainWindow.MorphAt). */
    private St at(float t) {
        St f = from, to = opening ? openState() : closedState(), m = new St();
        if (opening) {
            float k = step(IosSpec.MENU_OPEN, t), kh = step(IosSpec.MENU_OPEN, t - IosSpec.MENU_BOUNDS_LAG);
            m.p = lerp(f.p, 1f, k);
            m.s = lerp(f.s, 1f, k);
            m.h = lerp(f.h, to.h, kh);
            m.cx = lerp(f.cx, to.cx, k);
            m.cy = lerp(f.cy, to.cy, step(IosSpec.MENU_OPEN_Y, t));
            float r0 = f.p < 0.01f ? IosSpec.MENU_OPEN_CORNER_START * w : f.r;
            m.r = lerp(r0, to.r, step(IosSpec.MENU_OPEN_CORNER, t - IosSpec.MENU_OPEN_CORNER_DELAY));
            m.bw = lerp(f.bw, to.bw, step(IosSpec.MENU_OPEN_TRIGGER_W, t - IosSpec.MENU_OPEN_TRIGGER_W_DELAY));
            m.bs = lerp(f.bs, to.bs, kh);
            m.bx = lerp(f.bx, to.bx, step(IosSpec.MENU_OPEN_TRIGGER_X, t - IosSpec.MENU_OPEN_TRIGGER_X_DELAY));
            m.by = lerp(f.by, to.by, k);
        } else {
            float k = step(IosSpec.MENU_CLOSE, t), kh = step(IosSpec.MENU_CLOSE, t - IosSpec.MENU_BOUNDS_LAG);
            m.p = lerp(f.p, 0f, k);
            m.s = lerp(f.s, to.s, k);
            m.h = lerp(f.h, to.h, kh);
            m.cx = lerp(f.cx, to.cx, k);
            m.cy = lerp(f.cy, to.cy, step(IosSpec.MENU_CLOSE_Y, t - IosSpec.MENU_CLOSE_Y_DELAY));
            m.r = lerp(f.r, to.r, k);
            m.bw = lerp(f.bw, to.bw, kh);
            m.bs = lerp(f.bs, 1f, k);
            m.bx = lerp(f.bx, to.bx, step(IosSpec.MENU_CLOSE_TRIGGER_X, t - IosSpec.MENU_CLOSE_TRIGGER_X_DELAY));
            m.by = lerp(f.by, to.by, step(IosSpec.MENU_CLOSE_TRIGGER_Y, t - IosSpec.MENU_CLOSE_TRIGGER_Y_DELAY));
        }
        // merge radius: rises to 20 pt as the shapes start to move, held, then a critically damped fall
        float hold = opening ? IosSpec.MENU_SMOOTH_HOLD_OPEN : IosSpec.MENU_SMOOTH_HOLD_CLOSE;
        float smooth = px(IosSpec.MENU_SMOOTH);
        float rise = f.g + (smooth - f.g) * step(IosSpec.MENU_SMOOTH_RISE, Math.min(t, hold) - IosSpec.MENU_SMOOTH_RISE_DELAY);
        m.g = t < hold ? rise : rise * (1f - step(IosSpec.MENU_SMOOTH_FALL, t - hold));
        return m;
    }

    private boolean finished(St m, float t) {
        if (t < 0.3f) return false;
        if (opening) {
            St to = openState();
            return Math.abs(m.p - 1f) < 0.003f && Math.abs(m.s - 1f) < 0.003f && Math.abs(m.h - to.h) < 0.25f
                    && Math.abs(m.cy - to.cy) < 0.2f && Math.abs(Math.min(m.r, m.h / 2f) - Math.min(to.r, to.h / 2f)) < 0.25f
                    && m.g < 0.25f && Math.abs(m.bw - to.bw) < 0.25f;
        }
        return Math.abs(m.p) < 0.003f && Math.abs(m.bs - 1f) < 0.003f && Math.abs(m.bw - tw) < 0.25f
                && Math.abs(m.bx - tcx) < 0.2f && Math.abs(m.by - tcy) < 0.2f && m.g < 0.25f;
    }

    // ---- public ----

    /** True until a close has finished. */
    public boolean visible() { return !done; }
    public boolean closing() { return !opening; }
    public boolean settled() { return settledOpen; }
    public boolean isFlipped() { return flipUp; }
    /** The open panel's box. */
    public float left() { return left; }
    public float top() { return top; }
    public float width() { return w; }
    public float height() { return hPanel; }
    /** This frame's main progress, clamped to 0..1 (content fades with it). */
    public float progress() { return clamp(cur.p, 0f, 1f); }
    /** This frame's trigger shape centre and how much of the trigger's width it still has (for the trigger's label). */
    public float triggerX() { return cur.bx; }
    public float triggerY() { return cur.by; }
    public float triggerScale() { return Math.max(0.05f, Math.min(1f, cur.bw * cur.bs / tw)); }
    /** This frame's trigger shape size (GUI px): width Bw x Bs, height the trigger's x Bs. */
    public float triggerW() { return cur.bw * cur.bs; }
    public float triggerH() { return th * cur.bs; }

    /** Start closing (from wherever the morph is). */
    public void close() {
        if (done || !opening) return;
        start(false);
    }

    private long updatedNs;

    /**
     * Advance to this frame (once per frame: a second call within 2 ms keeps the same state). A screen that hides the
     * trigger while the morph shows it calls this BEFORE drawing its widgets, so the frame a close finishes on draws the
     * trigger itself — not one frame with neither.
     */
    public void update() {
        if (done) return;
        long now = net.minecraft.util.Util.getNanos();
        if (now - updatedNs < 2_000_000L) return;
        updatedNs = now;
        if (follow != null) retarget(follow.get());
        float t = (now - t0) / 1.0e9f * devTimeScale;
        cur = at(t);
        if (finished(cur, t)) {
            if (opening) {
                cur = openState();
                settledOpen = true;
            } else {
                done = true;
            }
        }
    }

    /**
     * Follow the trigger: read its box every frame, so the morph goes with it — a pick that changed what it shows
     * resized it, and UIKit's dismissal ends in the button as it is now (its new title already in it), not in the box
     * it had when the menu opened. The open panel keeps its place.
     */
    public void follow(java.util.function.Supplier<float[]> box) {
        this.follow = box;
    }

    private void retarget(float[] b) {
        if (b == null || b.length < 4) return;
        tcx = (b[0] + b[2]) / 2f;
        tcy = (b[1] + b[3]) / 2f;
        tw = Math.max(1f, b[2] - b[0]);
        th = Math.max(1f, b[3] - b[1]);
    }

    /** The menu's flex for this frame (see the fields); identity = 1, 1, 0, 0. */
    public void setFlex(float sx, float sy, float dx, float dy) {
        fsx = sx;
        fsy = sy;
        fdx = dx;
        fdy = dy;
    }

    private boolean flexed() {
        return Math.abs(fsx - 1f) > 1e-4f || Math.abs(fsy - 1f) > 1e-4f || Math.abs(fdx) > 0.01f || Math.abs(fdy) > 0.01f;
    }

    /** Advance one frame and submit the glass. False once a close has finished (nothing to draw, skip {@link #end}). */
    public boolean begin(GuiGraphicsExtractor g) {
        update();
        if (done) return false;
        St m = cur;
        float W = Math.max(1f, w);
        // the panel shape: W x h at scale s, corner min(h / 2, W / 2, R) x s
        aw = Math.max(0.5f, W * m.s); ah = Math.max(0.5f, m.h * m.s);
        float ar = Math.max(0f, Math.min(Math.min(m.h, W) / 2f, m.r)) * m.s;
        ax0 = m.cx - aw / 2f; ay0 = m.cy - ah / 2f;
        if (flexed()) {   // the held press's stretch and drift (the whole panel, as UIKit transforms the list view)
            float fcx = m.cx + fdx, fcy = m.cy + fdy;
            aw *= fsx;
            ah *= fsy;
            ar *= Math.min(fsx, fsy);
            ax0 = fcx - aw / 2f;
            ay0 = fcy - ah / 2f;
        }
        // the trigger shape: Bw x trigger height at scale Bs, a capsule
        float bw = Math.max(0.5f, m.bw * m.bs), bh = Math.max(0.5f, th * m.bs);
        float bx0 = m.bx - bw / 2f, by0 = m.by - bh / 2f;
        float p = clamp(m.p, 0f, 1f);

        boolean morphGlass = GlassPipeline.ensureReady() && GlassPipeline.usable() && !MorphGlass.failed();
        if (morphGlass) {
            MorphGlass.Frame f = new MorphGlass.Frame();
            f.ax0 = ax0; f.ay0 = ay0; f.ax1 = ax0 + aw; f.ay1 = ay0 + ah; f.ar = ar;
            f.bx0 = bx0; f.by0 = by0; f.bx1 = bx0 + bw; f.by1 = by0 + bh; f.br = Math.min(bw, bh) / 2f;
            f.merge = m.g;
            f.p = m.p;
            f.triggerGlass = triggerGlass;
            f.pxPerPt = IosSpec.U;
            MorphGlass.submit(g, f);
        }
        // the content: its own promoted stratum, on the glass
        TooltipLayer.begin(g);
        if (!morphGlass && p > 0.01f) GlassWidgets.panel(g, ax0, ay0, ax0 + aw, ay0 + ah, p, ar, 0.16f);
        return true;
    }

    /** Closes the content stratum opened by {@link #begin}. */
    public void end(GuiGraphicsExtractor g) {
        TooltipLayer.end(g);
    }

    /** Content in the panel's own coordinates (0..width, 0..height): pinned to its near edge, scaled with it, clipped to its
     *  current box; on the pixel grid once settled. False when the panel has no area yet (skip {@link #endContent}). */
    public boolean beginContent(GuiGraphicsExtractor g) {
        int x0 = (int) Math.floor(ax0), y0 = (int) Math.floor(ay0), x1 = (int) Math.ceil(ax0 + aw), y1 = (int) Math.ceil(ay0 + ah);
        if (x1 <= x0 || y1 <= y0) return false;
        GlassWidgets.enableScissor(g, x0, y0, x1, y1);
        g.pose().pushMatrix();
        boolean flex = flexed();
        float ox = ax0, oy = flipUp ? ay0 + ah - hPanel * cur.s * fsy : ay0;
        if (settledOpen && !flex) { ox = left; oy = top; }
        g.pose().translate(ox, oy);
        g.pose().scale(cur.s * fsx, cur.s * fsy);
        return true;
    }

    public void endContent(GuiGraphicsExtractor g) {
        g.pose().popMatrix();
        GlassWidgets.disableScissor(g);
    }
}
