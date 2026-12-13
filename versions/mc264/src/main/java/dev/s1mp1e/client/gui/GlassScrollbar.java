package dev.s1mp1e.client.gui;

import com.seagull.liquidglass.client.animation.Ios;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Shared VERTICAL liquid-glass scrollbar — the config screen's {@code SliderWidget} look and feel stood on its
 * side, so every vanilla container scrollbar (creative item grid, stonecutter / loom recipe lists, villager
 * trades, …) reads like the S1mp1e menu instead of a flat sprite.
 *
 * <p>One instance lives per screen ({@code @Unique} field on that screen's glass mixin); the screen sets the
 * vanilla thumb-track geometry every frame with {@link #geometry} and the logical scroll position with
 * {@link #setTarget}, then calls {@link #draw}. Mouse handling is optional: {@link #press}/{@link #drag}/
 * {@link #release} give the config-slider grab-at-offset drag with a rubber-band past the ends and a held glass
 * lens; screens that don't wire input still get the silky wheel glide because {@link #draw} eases {@code pos}
 * toward {@code target}.
 *
 * <p><b>No copy-paste.</b> The motion and paint are the exact primitives the config {@code SliderWidget} uses:
 * <ul>
 *   <li>the non-drag glide is {@link GlassWidgets#approach} on the same exponential time constant as
 *       {@code S1mp1eConfigScreen.easeScroll} (τ = 90&nbsp;ms) — the menu-page feel the user asked for;</li>
 *   <li>the thumb is {@link GlassWidgets#knobLens}: a white capsule that morphs into a refracting glass lens when
 *       held ({@link Motion#MORPH_IN_S}/{@link Motion#MORPH_OUT_S}), stretching with drag speed
 *       ({@link Motion#stretchTarget}/{@link Motion#lensShape}) — here rotated to the vertical axis;</li>
 *   <li>dragging is 1:1 and sub-pixel with the same UIScrollView rubber-band ({@link Motion#rubberBand}).</li>
 * </ul>
 * Everything is float / sub-pixel so the glide is smooth, and it never samples itself (the lens refracts the
 * pre-GUI backdrop, exactly like the config slider).
 */
public final class GlassScrollbar {

    /** Groove half-width (px). The thumb capsule is a little wider than this. */
    private static final float TRACK_HALF_W = 1.5f;

    // ---- geometry (vanilla thumb-track coordinates), set every frame by the screen ----
    private float cx;         // track centre x
    private float trackTop;   // y where the thumb TOP sits at ratio 0
    private float travel;     // px the thumb TOP can move (trackHeight - thumbLen)
    private float thumbLen;   // thumb length along the track

    // ---- motion: the same primitives SliderWidget uses ----
    private final Motion.Clock clock = new Motion.Clock();
    private final Motion.Spring lift    = new Motion.Spring(Ios.LENS_LIFT, 0F);   // 0 = white pill, 1 = glass lens
    private final Motion.Spring stretch = new Motion.Spring(Ios.Flex.SMALL.tracking, 1f);
    private final float[] lens = new float[3];

    private float pos = Float.NaN;   // eased drawn ratio 0..1 (thumb-top)
    private float target;            // logical ratio 0..1 (vanilla scroll position)
    private boolean dragging, lifted;
    private float dragRaw;           // raw pointer ratio while dragging (unclamped -> rubber-banded when drawn)
    private double grabDY;           // pointer y minus thumb-top at press (grab offset, no jump on the thumb)
    private long pressNano, holdUntilNano;
    private float lastThumbPx = Float.NaN, speed;

    /** Vanilla thumb-track geometry for this frame. {@code trackHeight} is the full groove the thumb travels in. */
    public void geometry(float cx, float trackTop, float trackHeight, float thumbLen) {
        geometryTravel(cx, trackTop, trackHeight - thumbLen, thumbLen);
    }

    /** As {@link #geometry} but with the thumb-top travel distance given directly (some vanilla scrollbars use a
     *  travel that isn't exactly {@code trackHeight - thumbLen}). */
    public void geometryTravel(float cx, float trackTop, float travelPx, float thumbLen) {
        this.cx = cx;
        this.trackTop = trackTop;
        this.thumbLen = thumbLen;
        this.travel = Math.max(1f, travelPx);
    }

    /**
     * The single entry point every screen's glass mixin calls from its scroller-sprite redirect: set the geometry,
     * fold the vanilla drag flag into press/drag/release (so a drag shows the 1:1 held lens and a release settles),
     * point the thumb at the logical scroll ratio and paint. This is the shared vertical glass scrollbar — one
     * behaviour for the creative grid, the stonecutter / loom recipe lists and the villager trades.
     */
    public static void run(GlassScrollbar bar, GuiGraphicsExtractor g, float cx, float trackTop, float travelPx,
                           float thumbLen, float ratio, boolean active, boolean dragging, double mouseY, float alpha) {
        bar.geometryTravel(cx, trackTop, travelPx, thumbLen);
        if (dragging && !bar.dragging) bar.press(mouseY);
        if (dragging) bar.drag(mouseY);
        else if (bar.dragging) bar.release();
        bar.setTarget(ratio);
        bar.draw(g, active, alpha);
    }

    /** Logical scroll position 0..1 (0 = top). The drawn thumb eases toward this when not dragging. */
    public void setTarget(float t01) {
        this.target = Motion.clamp01(t01);
        if (Float.isNaN(pos)) pos = this.target;
    }

    public boolean dragging() { return dragging; }

    /**
     * Finish any glide immediately: snap the drawn position onto the logical target. Called from a screen's
     * {@code mouseClicked} when the content is mid-glide, so the frame the click acts on shows the target row (the row
     * vanilla will hit-test) — "snap to the target row, then let vanilla handle the click". Never acts on a different
     * item than the one drawn under the cursor once snapped.
     */
    public void snapToTarget() { pos = target; }

    /** True when the eased drawn position has not yet reached the logical target within {@code epsRatio}. */
    public boolean glidingBeyond(float epsRatio) {
        return !Float.isNaN(pos) && Math.abs(pos - target) > epsRatio;
    }

    /**
     * The eased drawn scroll ratio 0..1 this frame (thumb-top position). A screen reads this AFTER {@link #run} to
     * slide its list content by the SAME eased value the thumb uses, so the content and the glass thumb move as one.
     * While the thumb is dragged this is the rubber-banded 1:1 pointer position, so the content follows the drag.
     */
    public float pos() { return Float.isNaN(pos) ? target : Motion.clamp01(pos); }

    private float thumbTopFor(float r01) { return trackTop + r01 * travel; }

    public void draw(GuiGraphicsExtractor g, boolean active, float alpha) {
        float dt = clock.tick();
        long now = net.minecraft.util.Util.getNanos();

        // ---- where the thumb sits ----
        if (dragging) {
            float clamped = Motion.clamp01(dragRaw);
            float overPx = (dragRaw - clamped) * travel;
            pos = clamped + Math.signum(overPx) * Motion.rubberBand(Math.abs(overPx), thumbLen) / travel;   // 1:1 + rubber
        } else {
            if (Float.isNaN(pos)) pos = target;
            pos = GlassWidgets.approach(pos, target, dt * 1000f, Ios.decelerationTau(Ios.DECELERATION_FAST) * 1000f);   // iOS scroll deceleration (fast)
            if (Math.abs(target - pos) < 0.0006f) pos = target;
        }
        float cy = thumbTopFor(pos) + thumbLen / 2f;

        // ---- lens: morph (held) + speed stretch (vertical axis) ----
        if (!dragging && lifted && now >= holdUntilNano) {
            lifted = false;
            lift.ios(Ios.LENS_UNLIFT).retarget(0f);
        }
        lift.update(dt);
        lift.settle(0.002f);
        float L = Motion.clamp01(lift.x);
        if (!Float.isNaN(lastThumbPx) && dt > 0f) {
            float inst = Math.abs(cy - lastThumbPx) / dt;
            speed += (inst - speed) * Motion.ema(dt, Motion.SPEED_TAU_S);
        }
        lastThumbPx = cy;
        stretch.retarget(Motion.stretchTarget(speed, thumbLen)).update(dt);
        Motion.lensShape(stretch.x, lens);   // [wideFactor, tallFactor, corner] for a HORIZONTAL slider

        // ---- paint ----
        int a = Math.round(alpha * 255f);
        float grooveA = active ? 0.30f : 0.16f;
        float gtop = trackTop, gbot = trackTop + travel + thumbLen;   // full groove length
        GlassWidgets.fillRound(g, cx - TRACK_HALF_W, gtop, cx + TRACK_HALF_W, gbot,
                ((int) (a * grooveA) << 24) | 0xFFFFFF, TRACK_HALF_W);

        // vertical knob: reuse the config slider's knobLens with a degenerate (skipped) horizontal band, and the
        // stretch axes swapped (width uses the ÷λ factor, height the ×λ factor) so a fast vertical drag makes the
        // lens taller and narrower — the mirror of the horizontal slider.
        float hw = Math.max(2.5f, thumbLen * 0.40f);
        float hh = thumbLen / 2f;
        // the iOS control lens (GlassWidgets.iosLens), stretched as before
        GlassWidgets.iosLens(g, cx, cy, hw * (1f + (lens[1] - 1f) * L), hh * (1f + (lens[0] - 1f) * L), L, alpha * (active ? 1f : 0.7f));
    }

    // ---- input (optional; screens that skip these still get the wheel glide) ----

    /**
     * Press at pointer y. The thumb recenters on the pointer — the same grab vanilla's scrollbars use — so the glass
     * thumb tracks vanilla's own (clamped) scroll value exactly during the drag and there is no jump on release.
     */
    public void press(double mouseY) {
        dragging = true;
        lifted = true;
        pressNano = net.minecraft.util.Util.getNanos();
        lift.ios(Ios.LENS_LIFT).retarget(1f);
        grabDY = thumbLen / 2f;
        dragRaw = (float) ((mouseY - grabDY - trackTop) / travel);
    }

    /** Drag to pointer y; returns the CLAMPED logical ratio 0..1 for the screen to apply to its scroll field. */
    public float drag(double mouseY) {
        dragRaw = (float) ((mouseY - grabDY - trackTop) / travel);
        return Motion.clamp01(dragRaw);
    }

    public void release() {
        if (!dragging) return;
        dragging = false;
        long now = net.minecraft.util.Util.getNanos();
        // a quick tap leaves the lens up briefly (like the slider), otherwise it collapses right away
        holdUntilNano = now + Ios.LENS_HANG_NS;   // iOS lensHangTime: the lens stays up 0.22 s after the touch ends
    }
}
