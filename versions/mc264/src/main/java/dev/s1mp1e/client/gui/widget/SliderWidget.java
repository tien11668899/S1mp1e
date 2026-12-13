package dev.s1mp1e.client.gui.widget;

import com.seagull.liquidglass.client.animation.Ios;
import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.gui.Motion;
import dev.s1mp1e.client.gui.ios.IosSpec;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import com.mojang.blaze3d.platform.InputConstants;

/**
 * Glass slider for INT / DOUBLE settings: drag the track, OR click the value to TYPE it in.
 *
 * <p>Built from UISlider's own values, read frame by frame in the user's iOS on 2026-11-28 ({@link IosSpec}, SLIDER_*):
 * <ul>
 *   <li>The track runs half a knob past the thumb's travel at both ends (the knob sits flush with them at 0 and max);
 *       the fill reaches the thumb's centre, shrinking to nothing over the first 6 pt and reaching the track's end over
 *       the last 6 pt.</li>
 *   <li>Held, the knob becomes a 57.33 x 37 pt glass lens on the lift spring kicked with 18 / s (it balloons a little
 *       and settles); let go, it returns on the 0.70 / 0.485 spring after iOS's lens hang time.</li>
 *   <li>While dragging the thumb rides the pointer 1:1 and sub-pixel, keeping the offset it was grabbed at; the value
 *       snaps (INT) independently of where the thumb is drawn.</li>
 *   <li>Past either end the thumb rubber-bands (UIScrollView's curve, 15 pt) and the track goes with it: it lengthens by
 *       0.643 x the overshoot with its far end staying with the thumb, and thins (6 - 0.456 x the lengthening, corner
 *       h / 2). Let go, everything returns on the thumb's 0.5 s spring.</li>
 *   <li>The lens stretches along x with the thumb's change of speed (signed) through a soft 0.2 / 0.5 spring.</li>
 * </ul>
 * Type-in keeps the value's colour and place; only a caret appears after it. The value comes from a {@link Model}: an
 * INT / DOUBLE {@link Setting} of the S1mp1e config, or any other range (the Sodium settings' integer options, shown
 * with their own formatter).
 */
public final class SliderWidget extends Widget {

    /** The range, the value and how it is shown. */
    public interface Model {
        double min();
        double max();
        /** Whole numbers only (type-in takes no '.'). */
        boolean integer();
        double get();
        /** Sets the value (clamped / snapped by the model). */
        void set(double v);
        /** The value as shown at the right of the track. */
        String format(double v);
        /** The value as typed in (raw number). */
        String raw(double v);
        /** A drag ended or a typed value was entered: persist / apply. */
        void commit();
    }

    /** An INT / DOUBLE setting of the S1mp1e config. */
    private static Model settingModel(final Setting s) {
        return new Model() {
            @Override public double min() { return s.min; }
            @Override public double max() { return s.max; }
            @Override public boolean integer() { return s.type == Setting.Type.INT; }
            @Override public double get() { return s.type == Setting.Type.INT ? s.intValue : s.doubleValue; }
            @Override public void set(double v) { if (s.type == Setting.Type.INT) s.setInt((int) Math.round(v)); else s.setDouble(v); }
            @Override public String format(double v) {
                if (s.type == Setting.Type.INT) return String.valueOf((int) Math.round(v));
                if (v == Math.floor(v)) return String.valueOf((int) v);
                return String.format(java.util.Locale.ROOT, "%.2f", v);   // '.' matches parse + charTyped
            }
            @Override public String raw(double v) { return format(v); }
            @Override public void commit() { S1mp1eConfig.save(); }
        };
    }

    // knob 37 x 24 pt, track 6 pt, at IosSpec.U GUI px per pt
    private static final float THUMB_HW = IosSpec.px(IosSpec.SLIDER_KNOB_W) / 2f, THUMB_HH = IosSpec.px(IosSpec.SLIDER_KNOB_H) / 2f;
    private static final float TRACK_H = IosSpec.px(IosSpec.SLIDER_TRACK_H);
    private static final float LENS_KW = IosSpec.SLIDER_LENS_W / IosSpec.SLIDER_KNOB_W, LENS_KH = IosSpec.SLIDER_LENS_H / IosSpec.SLIDER_KNOB_H;
    private static final float VEL_SLOW_TAU = IosSpec.SLIDER_JELLY_TAU;
    private final Model m;
    private float reserved = -1f;   // the widest value text (measured once)
    private boolean dragging, editing;
    private float dragT;          // raw pointer ratio while dragging (unclamped; rubber-banded when drawn)
    private double grabDX;        // pointer x minus thumb centre at press
    private boolean rebase;       // next frame: glide from the old drawn spot to the new base (track click)
    private boolean released;     // next frame: glide onto the committed value with the settle spring
    private boolean committedThisPress;   // the screen's click-off commit ran for the press being dispatched
    private float hangIn = -1f;   // motion-time countdown of iOS's lens hang after the touch ends (-1 = none)
    private boolean lifted;
    private final Motion.Clock clock = new Motion.Clock();
    private final Motion.Spring lift = new Motion.Spring(Ios.LENS_LIFT, 0F);   // 0 = white pill, 1 = glass lens
    private final Motion.Spring glide = new Motion.Spring(Ios.QUICK, 0F);      // drawn ratio minus base, decays to 0
    private final Motion.Spring jelly = new Motion.Spring(IosSpec.SLIDER_JELLY, 0F);
    private long pressNs;         // when the knob was pressed (its lens stays up at least SWITCH_MIN_LIFT)
    private float lastBase = Float.NaN, drawnT = Float.NaN, lastThumbPx = Float.NaN, velSlow;
    private String buffer = "";
    private long editStart;

    public SliderWidget(Setting s) { this(settingModel(s)); }

    public SliderWidget(Model m) { this.m = m; }

    private String valueStr() { return m.format(m.get()); }
    private String shownStr() { return editing ? buffer : valueStr(); }
    private float normalised() {
        double lo = m.min(), hi = m.max();
        return hi <= lo ? 0f : Motion.clamp01((float) ((m.get() - lo) / (hi - lo)));
    }
    /** Widest value this slider can show (sampled across the range), so the track end doesn't move while the value
     *  changes under a drag. */
    private float reservedW() {
        if (reserved >= 0f) return reserved;
        float w = 0f;
        double lo = m.min(), hi = m.max();
        for (int i = 0; i <= 24; i++) {
            double v = lo + (hi - lo) * i / 24.0;
            if (m.integer()) v = Math.round(v);
            w = Math.max(w, GlassWidgets.strW(m.format(v)));
        }
        if (!m.integer()) w = Math.max(w, GlassWidgets.strW(String.format(java.util.Locale.ROOT, "%.2f", hi)));
        return reserved = w;
    }
    /** Track ends. The right end reserves the widest value plus a gap and never depends on what is being typed, so the
     *  track (and a press mapped onto it) is the same in and out of type-in. */
    private float trackX0() { return x0; }
    /** How far the track's ends stand from rest this frame (GUI px): pulled past an end they move, and the items at
     *  them with them — UISlider's minimum / maximum value images follow its ends exactly (iOS lab rL9). The row's label
     *  is this slider's minimum-end item ({@link #minEndShift}); its value text the maximum end's. */
    private float minShift, maxShift;
    public float minEndShift() { return minShift; }
    /** DevShot: the knob's centre x at rest, and the far end's shift now. */
    public float knobXForTest() { return c0() + cw() * normalised(); }
    public float maxEndShiftForTest() { return maxShift; }
    private float trackX1() { return Math.max(x0 + 4f * THUMB_HW, x1 - reservedW() - 20f); }   // room for the lens pulled past the end
    /** The thumb centre's travel: half a knob inside each track end. */
    private float c0() { return trackX0() + THUMB_HW; }
    private float cw() { return Math.max(1f, trackX1() - THUMB_HW - c0()); }

    @Override public void draw(GuiGraphicsExtractor g, int mouseX, int mouseY, float pt, float alpha) {
        float dt = clock.tick();
        long now = net.minecraft.util.Util.getNanos();
        int a = Math.round(alpha * 255f);
        float c0 = c0(), cw = cw(), c1 = c0 + cw;
        float cy = (y0 + y1) / 2f;

        // ---- where the thumb sits ----
        float base;
        if (dragging) {
            float clamped = Motion.clamp01(dragT);
            float overPx = (dragT - clamped) * cw;
            base = clamped + Math.signum(overPx) * Motion.rubberBand(Math.abs(overPx), IosSpec.px(IosSpec.SLIDER_RUBBER)) / cw;
        } else {
            base = normalised();
        }
        if (!Float.isNaN(lastBase) && (!dragging || rebase) && base != lastBase) {
            if (released) glide.ios(Ios.DEFAULT);                                  // let go
            else if (rebase || (glide.x == 0f && glide.v == 0f)) glide.ios(Ios.QUICK);   // track click / typed value / reset
            glide.x += lastBase - base;          // keep the drawn thumb where it was, then glide to the new base
            glide.retarget(0f);
            if (released) glide.settleMonotonic();   // e.g. let go mid track-click glide: no overshoot past the notch
            else glide.capOvershoot();
        }
        released = false;
        rebase = false;
        lastBase = base;
        glide.update(dt);
        glide.settle(0.0002f);
        float t = base + glide.x;
        drawnT = t;
        float fx = c0 + cw * t;

        // ---- lens: lift, and the stretch from the change of speed ----
        if (!dragging && lifted && hangIn >= 0f && (hangIn -= dt) <= 0f) {
            hangIn = -1f;
            lifted = false;
            lift.ios(IosSpec.SWITCH_UNLIFT).retarget(0f);
        }
        lift.update(dt);
        lift.settle(0.002f);
        if (!Float.isNaN(lastThumbPx) && dt > 0f) {
            float v = (t - lastThumbPx) * cw / dt / IosSpec.U;                   // pt / s, signed (a layout move is no speed)
            velSlow += (v - velSlow) * (1f - (float) Math.exp(-dt / VEL_SLOW_TAU));
            jelly.retarget(IosSpec.SLIDER_JELLY_GAIN * (v - velSlow));
        }
        lastThumbPx = t;
        jelly.update(dt);
        jelly.settle(0.0002f);

        // ---- the track, stretched and thinned past an end ----
        float over = (t - Motion.clamp01(t)) * cw, ao = Math.abs(over);
        float stretchPx = IosSpec.SLIDER_STRETCH * ao, nearPx = IosSpec.SLIDER_NEAR_END * ao;
        float tX0 = trackX0(), tX1 = trackX1();
        if (over > 0f) { tX0 += nearPx; tX1 += nearPx + stretchPx; }
        else if (over < 0f) { tX0 -= nearPx + stretchPx; tX1 -= nearPx; }
        minShift = tX0 - trackX0();
        maxShift = tX1 - trackX1();
        float th = Math.max(TRACK_H * 0.4f, TRACK_H - IosSpec.SLIDER_THIN * stretchPx);
        float ty0 = cy - th / 2f, ty1 = cy + th / 2f;
        GlassWidgets.fillRound(g, tX0, ty0, tX1, ty1, ((int) (a * 0.10f) << 24) | 0xFFFFFF, th / 2f);
        // the fill: to the thumb centre, tapered into both ends
        float taper = IosSpec.px(IosSpec.SLIDER_FILL_TAPER);
        float fillEnd;
        if (fx <= c0) fillEnd = tX0;
        else if (fx >= c1) fillEnd = tX1;
        else {
            fillEnd = tX0 + (fx - tX0) * Motion.clamp01((fx - c0) / taper);
            fillEnd += (tX1 - fillEnd) * Motion.clamp01(1f - (c1 - fx) / taper);
        }
        float fw = fillEnd - tX0;
        if (fw > 0.25f) GlassWidgets.fillRound(g, tX0, ty0, fillEnd, ty1, (a << 24) | 0x0091FF, Math.min(th, fw) / 2f);

        // ---- knob -> lens (its size follows the lift through the overshoot) ----
        float p = Math.max(-0.2f, lift.x);
        float s = Math.max(-0.3f, Math.min(0.3f, jelly.x)), sx = 1f + s;
        float bw = THUMB_HW * (1f + (LENS_KW - 1f) * p);
        float hw = bw * sx, hh = THUMB_HH * (1f + (LENS_KH - 1f) * p) / sx;
        float lx = fx - IosSpec.SLIDER_JELLY_SHIFT * 2f * bw * s;   // the trailing side stretches
        // the iOS slider lens: it refracts the track and fill drawn above (GlassWidgets.sliderLens)
        GlassWidgets.sliderLens(g, lx, cy, hw, hh, Math.max(0f, p), alpha);

        // ---- the value: same colour and place while typing, a caret after it ----
        String v = shownStr();
        float vx = x1 - GlassWidgets.strW(v) + maxShift, fh = GlassWidgets.fontH();   // with the track's far end
        GlassFont.draw(g, v, vx, cy - fh / 2f, 0xC7C7CC, alpha, false);
        if (editing) {
            float ef = Motion.clamp01((now - editStart) / 1.0e6f / 150f);
            float pulse = com.seagull.liquidglass.client.animation.Ios.caretAlpha((now - editStart) / 1.0e9f);
            int cA = Math.round(a * pulse * ef);
            float cx = x1 + maxShift + 1f;
            GlassWidgets.fill(g, cx, cy - fh / 2f, cx + 1f, cy + fh / 2f, (cA << 24) | 0x0091FF);
        }
    }

    /** Pointer x → raw ratio (honouring the grab offset), and commit the clamped value. */
    private void apply(double mx) {
        dragT = (float) ((mx - grabDX - c0()) / cw());
        m.set(m.min() + Motion.clamp01(dragT) * (m.max() - m.min()));
    }

    private void commit() {
        try {
            String b = buffer.trim();
            if (!b.isEmpty() && !b.equals("-") && !b.equals(".")) {
                double val = Double.parseDouble(b);
                m.set(Math.max(m.min(), Math.min(m.max(), val)));
                m.commit();
            }
        } catch (NumberFormatException ignored) { /* keep old value */ }
        editing = false;
    }

    @Override public boolean mouseClickedPrecise(double mx, double my, int btn) {
        if (btn != 0) return false;
        if (my >= y0 && my < y1) {
            float c0 = c0(), cw = cw(), tx0 = trackX0(), tx1 = trackX1();
            float t = Float.isNaN(drawnT) ? normalised() : drawnT;
            double fx = c0 + cw * t;
            // while typing, the value can grow left over the track end: pressing your own digits is a value press
            float valueX0 = editing ? Math.min(tx1 + 2f, x1 - GlassWidgets.strW(buffer) - 4f) : tx1 + 2f;
            boolean inValue = mx >= valueX0 && mx <= x1 + 3f;
            boolean onThumb = Math.abs(mx - fx) <= THUMB_HW + IosSpec.px(10f) && !(editing && inValue);
            boolean onValue = inValue && !onThumb;
            boolean onTrack = mx >= tx0 - 4 && mx <= tx1 + 6;
            if (!onThumb && !onValue && !onTrack) return false;
            // A press that finishes type-in only finishes it, whether the commit runs here or ran in the screen's
            // click-off pass just before (that pass tests the widget bounds, narrower than the slop accepted here).
            if (committedThisPress) { committedThisPress = false; return true; }
            if (editing) {
                if (!onValue) commit();                      // on the value while typing: keep the buffer
                return true;
            }
            if (onValue) {                                   // click the value -> type it in
                editing = true; buffer = m.raw(m.get()); editStart = net.minecraft.util.Util.getNanos(); return true;
            }
            if (onThumb) {                                   // on the thumb: keep the grab offset, no jump
                // Measure the grab from the clamped position; any leftover rubber-band overshoot keeps easing out
                // on the glide spring while dragging (no inward jump on the first frame, no dead zone).
                float c = Motion.clamp01(t);
                grabDX = mx - (c0 + cw * c);
                glide.ios(Ios.QUICK);
                glide.x = t - c;
                glide.v = 0f;
                glide.retarget(0f);
                lastBase = c;
            } else {                                         // bare track: nothing (UISlider takes a press on its knob only, rL5)
                return true;
            }
            dragging = true;
            lifted = true;
            hangIn = -1f;
            pressNs = net.minecraft.util.Util.getNanos();
            lift.ios(Ios.LENS_LIFT).retarget(1f);           // finger down: the knob becomes the lens at once
            lift.v = Math.max(lift.v, IosSpec.SWITCH_LIFT_KICK);
            apply(mx);
            return true;
        }
        return false;
    }
    @Override public void mouseDraggedPrecise(double mx, double my, int btn) { if (dragging) apply(mx); }
    @Override public void clickDispatched() { committedThisPress = false; }
    @Override public void mouseReleased() {
        if (!dragging) return;
        dragging = false;
        released = true;
        // the lens drops 36 ms after the release (rL5), not sooner than 0.18 s after the press
        float held = (net.minecraft.util.Util.getNanos() - pressNs) / 1.0e9f;
        hangIn = Math.max(IosSpec.SLIDER_UNLIFT_DELAY, IosSpec.SWITCH_MIN_LIFT - held);
        m.commit();
    }

    @Override public boolean editing() { return editing; }
    @Override public void loseFocus() {
        if (editing) { commit(); committedThisPress = true; }
    }

    @Override public boolean keyPressed(int keyCode) {
        if (!editing) return false;
        if (keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER) { commit(); return true; }
        if (keyCode == InputConstants.KEY_ESCAPE) { editing = false; return true; }
        if (keyCode == InputConstants.KEY_BACKSPACE) { if (!buffer.isEmpty()) buffer = buffer.substring(0, buffer.length() - 1); return true; }
        return false;   // let other keys (e.g. the menu-close bind) pass through to the screen
    }
    @Override public boolean charTyped(char c) {
        if (!editing) return false;
        if ((c >= '0' && c <= '9') || (c == '.' && !m.integer()) || (c == '-' && buffer.isEmpty())) {
            if (buffer.length() < 8) buffer += c;
        }
        return true;
    }

    @Override public boolean captures() { return dragging; }
}
