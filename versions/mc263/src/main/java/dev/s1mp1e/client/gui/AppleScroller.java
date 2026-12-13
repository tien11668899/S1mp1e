package dev.s1mp1e.client.gui;

import java.util.Map;
import java.util.WeakHashMap;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.util.Util;

/**
 * iOS 26's scroll indicator ({@code _UIScrollViewScrollIndicator}, read rK1 / rLt1 and the launcher's): a 3 pt capsule
 * (radius 1.5) 3 pt in from the trailing edge, white at 50 % in dark appearance, no track and no widening. It shows at
 * once while the content moves (and briefly when a page first appears, like {@code flashScrollIndicators}), stays 0.7 s
 * after the last movement and fades out over 0.5 s. Sizes in pt through {@code IosSpec.U} (9/14 GUI px per pt).
 *
 * <p>The caller passes the knob position from its own scroll maths, so dragging stays exactly 1:1 with where the knob is
 * drawn; only the painting changes. State is per owner (the scroll area / page object) and dies with it.
 */
public final class AppleScroller {

    private AppleScroller() {}

    /** Knob width (3 pt) — iOS does not widen it under a pointer; HOVER_W stays for the hit strip. */
    public static final float IDLE_W = 3.0F * dev.s1mp1e.client.gui.ios.IosSpec.U, HOVER_W = 5.0F;
    /** Knob distance from the strip's right edge (3 pt), and the hit strip's air. */
    public static final float EDGE = 3.0F * dev.s1mp1e.client.gui.ios.IosSpec.U, TRACK_PAD = 1.0F;
    /** Shortest knob (36 pt). */
    public static final float MIN_LEN = 36.0F * dev.s1mp1e.client.gui.ios.IosSpec.U;
    /** Track ends pulled in past the glass panels' corner radius (hotbar radius 6.3) so the scroller never
     *  runs into a rounded corner (user, 2026-10-05). */
    public static final float END_INSET = 8.0F;
    /** Shown after the last movement, then the linear fade-out; it appears at once. */
    private static final float LINGER_S = 0.7F, FADE_OUT_S = 0.5F;
    /** Not drawn for this long = the page was away; flash the scroller again when it comes back. */
    private static final long AWAY_NS = 500_000_000L;

    private static final class State {
        double lastAmount = Double.NaN;
        long lastActive, lastFrame;
        float vis, expand;
    }

    private static final Map<Object, State> STATES = new WeakHashMap<Object, State>();

    /**
     * Draw one overlay scroller.
     *
     * @param owner     identity of the scrolling thing (state key)
     * @param right     the strip's right edge
     * @param top       the strip's top
     * @param bottom    the strip's bottom
     * @param knobTop   knob top from the caller's scroll maths
     * @param knobLen   knob length from the caller's scroll maths
     * @param amount    current scroll position (any change shows the scroller)
     * @param hover     pointer on the strip
     * @param drag      knob being dragged
     * @param alpha     screen / panel fade multiplier
     */
    public static void draw(GuiGraphicsExtractor g, Object owner, float right, float top, float bottom,
                            float knobTop, float knobLen, double amount, boolean hover, boolean drag, float alpha) {
        if (owner == null || bottom - top < 4.0F) return;
        long now = Util.getNanos();
        State s = STATES.get(owner);
        if (s == null) {
            s = new State();
            STATES.put(owner, s);
        }
        if (s.lastFrame == 0L || now - s.lastFrame > AWAY_NS) {
            s.lastActive = now;      // page (re)appeared: flash
            s.lastFrame = now;
        }
        float dt = Math.min(0.1F, (now - s.lastFrame) / 1.0e9F);
        s.lastFrame = now;
        if (!Double.isNaN(s.lastAmount) && Math.abs(amount - s.lastAmount) > 0.01) s.lastActive = now;
        s.lastAmount = amount;
        if (hover || drag) s.lastActive = now;

        boolean up = (now - s.lastActive) / 1.0e9F < LINGER_S;
        s.vis = up ? 1.0F : Math.max(0.0F, s.vis - dt / FADE_OUT_S);

        float v = s.vis * clamp01(alpha);
        if (v <= 0.004F) return;

        float w = IDLE_W;
        float kx1 = right - EDGE, kx0 = kx1 - w;
        // Shorten the strip at both ends (clear of the glass corners) and map the caller's knob onto it proportionally.
        float inset = Math.min(END_INSET, (bottom - top) * 0.15F);
        float sTop = top + inset, sBot = bottom - inset, full = bottom - top, part = sBot - sTop;
        float len = Math.max(MIN_LEN, Math.min(knobLen * part / full, part));
        float travel = full - knobLen, ratio = travel > 0.0F ? clamp01((knobTop - top) / travel) : 0.0F;
        float ky0 = sTop + ratio * (part - len), ky1 = ky0 + len;

        // the knob: white at 50 % (dark appearance), a capsule
        GlassWidgets.fillRound(g, kx0, ky0, kx1, ky1, byteA(0.5F * v) | 0xFFFFFF, w / 2.0F);
    }

    /** Whether the pointer is close enough to the strip to count as hovering it (a little wider than the knob). */
    public static boolean near(double mx, double my, float right, float top, float bottom) {
        return mx >= right - HOVER_W - EDGE - TRACK_PAD - 3.0F && mx <= right + 1.0F && my >= top && my < bottom;
    }

    private static int byteA(float a) {
        return Math.round(clamp01(a) * 255.0F) << 24;
    }

    private static float clamp01(float v) {
        return v < 0.0F ? 0.0F : (v > 1.0F ? 1.0F : v);
    }

    private static float smooth(float t) {
        t = clamp01(t);
        return t * t * (3.0F - 2.0F * t);
    }
}
