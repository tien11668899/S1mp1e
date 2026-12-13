package dev.s1mp1e.client.gui.widget;

import com.seagull.liquidglass.client.animation.Ios;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.gui.Motion;
import dev.s1mp1e.client.gui.ios.IosSpec;
import dev.s1mp1e.client.hud.HudGlass;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * The iOS 26 switch, built from UISwitch's own animation values read frame by frame in the user's iOS on 2026-11-28
 * ({@link IosSpec}, SWITCH_*):
 * <ul>
 *   <li>Finger down: the white knob turns into the clear glass lens (37 x 24 -> 58 x 38.33) on the lift spring
 *       kicked with 18 / s, so it balloons to about 60.6 x 40.1 and settles; the white fades as 1 - lift.</li>
 *   <li>Finger up: the value flips and the knob travels on a critically damped 0.3 s spring; the track colour follows
 *       on its own, slower spring (0.68 s to on, 0.4 s to off). The lens returns to the knob on the 0.70 / 0.485
 *       spring at the finger up, but no sooner than 0.18 s after it went down.</li>
 *   <li>Drag: the knob follows the pointer 1:1 as the lens, past an end on UIScrollView's rubber band (12 pt); the
 *       track colour turns once the pointer is 4.5 pt past the far end (not at the middle) on its springs (iOS labs rL9,
 *       rN3; the well is a gradient strip slid on them); any release flips the value, wherever the pointer is (rN4).</li>
 *   <li>The lens stretches along x with the knob's signed speed through a soft 0.2 / 0.5 spring (a few per cent).</li>
 * </ul>
 * The tap / drag decision is made in pointer pixels ({@link #DRAG_SLOP_PX}), never as a fraction of the tiny throw, so a
 * pixel of hand drift during a click still flips the switch.
 */
public final class ToggleWidget extends Widget {
    public interface BoolBind { boolean get(); void set(boolean v); }
    // dark-mode colours read 2026-11-15 from UISwitchModernVisualElement: track off (0.922, 0.922, 0.961) at 0.298, on (0.188, 0.82, 0.345)
    private static final int OFF_TRACK = 0xEBEBF5, ON_TRACK = 0x30D158;
    private static final float OFF_ALPHA = 0.298f;
    private static final float DRAG_SLOP_PX  = 4f;  // pointer travel before a press counts as a drag
    private static final float CANCEL_SLOP_PX = 4f; // release this far outside the switch cancels a tap
    private static final float VEL_MAX = 8f;        // release speed cap, in throws per second
    private final BoolBind bind;
    private final Motion.Spring travel;             // knob: 0 = off .. 1 = on
    private final Motion.Spring well;               // track colour: 0 = off .. 1 = on
    private final Motion.Spring lift = new Motion.Spring(Ios.LENS_LIFT, 0F);       // 0 = white knob .. 1 = glass lens
    private final Motion.Spring jelly = new Motion.Spring(IosSpec.SLIDER_JELLY, 0F);  // lens x-stretch - 1
    private float velSlow;        // the knob's speed low-passed (the lens follows the speed's change: every UIKit lens, rL5)
    private final Motion.Clock clock = new Motion.Clock();
    private float pressAge, unliftIn = -1f;     // motion time since the press; countdown to the unlift (-1 = none)
    private boolean dragging, dragged;
    private double grabDX;                          // pointer x minus the knob centre it is anchored to
    private double pressMx, lastMx, lastMy, maxDragPx;
    private float pressPos;                         // knob position when the press started
    private float lastDragPos, dragVel;             // dragVel in throws per second
    private long lastDragNano;
    private float lastKnobPx = Float.NaN;

    public ToggleWidget(BoolBind bind) {
        this.bind = bind;
        float v = bind.get() ? 1f : 0f;
        this.travel = new Motion.Spring(Ios.SWITCH_TRAVEL, v);
        this.well = new Motion.Spring(IosSpec.SWITCH_WELL_ON, v);
    }
    public static ToggleWidget forSetting(final Setting s) { return new ToggleWidget(new BoolBind() { public boolean get() { return s.boolValue; } public void set(boolean v) { s.boolValue = v; } }); }
    public static ToggleWidget forModule(final Module m) { return new ToggleWidget(new BoolBind() { public boolean get() { return m.enabled; } public void set(boolean v) { m.setEnabled(v); } }); }

    private void setValue(boolean nv) {
        if (nv != bind.get()) {
            bind.set(nv);
            S1mp1eConfig.save();
        }
    }

    private void wellTo(float goal) { well.ios(goal > 0.5f ? IosSpec.SWITCH_WELL_ON : IosSpec.SWITCH_WELL_OFF).retarget(goal); }

    // geometry: the 63 x 28 pt switch scaled to the bounds (k GUI px per pt)
    private float k() { return (y1 - y0) / IosSpec.SWITCH_H; }
    private float knobHalfW() { return IosSpec.SWITCH_KNOB_W / 2f * k(); }
    private float travelX0() { return x0 + 2f * k() + knobHalfW(); }
    private float travelX1() { return x1 - 2f * k() - knobHalfW(); }
    private float span() { return Math.max(1f, travelX1() - travelX0()); }

    @Override public void draw(GuiGraphicsExtractor g, int mouseX, int mouseY, float pt, float alpha) {
        float dt = clock.tick();
        pressAge += dt;
        if (!dragging) {                                  // a change from elsewhere (keybind, reset): knob and colour move
            float want = bind.get() ? 1f : 0f;
            if (travel.target != want) { travel.ios(Ios.SWITCH_TRAVEL).retarget(want); wellTo(want); }
        }
        if (unliftIn >= 0f && (unliftIn -= dt) <= 0f) {
            unliftIn = -1f;
            lift.ios(IosSpec.SWITCH_UNLIFT).retarget(0f);
        }
        if (!dragged) {                                   // while dragged the knob is the pointer's
            travel.update(dt);
            travel.settle(0.0005f);
        }
        lift.update(dt);
        lift.settle(0.002f);
        well.update(dt);
        well.settle(0.001f);

        float kpt = k();
        // past an end only while dragged (the rubber band); the springs never overshoot
        float tp = Math.max(-0.6f, Math.min(1.6f, travel.x)), cx = travelX0() + span() * tp;
        // the knob's own speed (from its travel, so a layout move of the whole switch is no speed)
        if (!Float.isNaN(lastKnobPx) && dt > 0f) {
            float v = (tp - lastKnobPx) * span() / dt / kpt;   // pt / s
            velSlow += (v - velSlow) * (1f - (float) Math.exp(-dt / IosSpec.SLIDER_JELLY_TAU));
            jelly.retarget(IosSpec.SLIDER_JELLY_GAIN * (v - velSlow));
        }
        lastKnobPx = tp;
        jelly.update(dt);
        jelly.settle(0.0002f);

        int a = Math.round(alpha * 255f); if (a <= 0) return;
        float h = y1 - y0, r = h / 2f, cy = (y0 + y1) / 2f;
        float on = Motion.clamp01(well.x);
        GlassWidgets.fillRound(g, x0, y0, x1, y1, ((int) (a * OFF_ALPHA) << 24) | OFF_TRACK, r);
        if (on > 0.003f) GlassWidgets.fillRound(g, x0, y0, x1, y1, ((int) (a * on) << 24) | ON_TRACK, r);

        // knob -> lens: the size follows the lift spring through its overshoot; the material crossfades on it
        float p = Math.max(-0.2f, lift.x);
        float hw = kpt * IosSpec.SWITCH_KNOB_W / 2f * (1f + (IosSpec.SWITCH_LENS_W / IosSpec.SWITCH_KNOB_W - 1f) * p);
        float hh = kpt * IosSpec.SWITCH_KNOB_H / 2f * (1f + (IosSpec.SWITCH_LENS_H / IosSpec.SWITCH_KNOB_H - 1f) * p);
        float js = Math.max(-0.3f, Math.min(0.3f, jelly.x)), sx = 1f + js;
        float lx = cx - IosSpec.SLIDER_JELLY_SHIFT * 2f * hw * js;   // the trailing side stretches
        hw *= sx;
        hh /= sx;
        int band = HudGlass.lerpArgb(((int) (255f * OFF_ALPHA) << 24) | OFF_TRACK, 0xFF000000 | ON_TRACK, on);   // the track the lens sees
        // the iOS control lens; it refracts the well drawn above (GlassWidgets.iosLens)
        GlassWidgets.iosLens(g, lx, cy, hw, hh, Math.max(0f, p), alpha);
    }

    @Override public boolean mouseClickedPrecise(double mx, double my, int btn) {
        if (btn != 0 || !inBounds((int) mx, (int) my)) return false;
        dragging = true;
        dragged = false;
        pressMx = mx; lastMx = mx; lastMy = my; maxDragPx = 0.0;
        pressPos = Motion.clamp01(travel.x);
        // Anchor on the PRESS point, not on where the pointer is when the drag is recognised: a knob already
        // resting against its end would otherwise forget the movement the clamp swallowed.
        grabDX = mx - (travelX0() + span() * pressPos);
        lastDragPos = pressPos;
        dragVel = 0f;
        lastDragNano = 0L;
        pressAge = 0f;
        unliftIn = -1f;
        lift.ios(Ios.LENS_LIFT).retarget(1f);           // finger down: the knob becomes the lens at once
        lift.v = Math.max(lift.v, IosSpec.SWITCH_LIFT_KICK);
        return true;
    }

    @Override public void mouseDraggedPrecise(double mx, double my, int btn) {
        if (!dragging) return;
        lastMx = mx; lastMy = my;
        maxDragPx = Math.max(maxDragPx, Math.abs(mx - pressMx));
        if (!dragged) {
            if (Math.abs(mx - pressMx) < DRAG_SLOP_PX) return;   // hand drift during a click is not a drag
            dragged = true;
            float here = Motion.clamp01(travel.x);
            if (Math.abs(here - pressPos) > 0.001f) {           // it kept flying while held: re-anchor, no jump
                grabDX = mx - (travelX0() + span() * here);
                lastDragPos = here;
            }
            lastDragNano = net.minecraft.util.Util.getNanos();
        }
        float raw = (float) ((mx - grabDX - travelX0()) / span());
        float pos = Motion.clamp01(raw);
        // the track's colour turns once the finger is 4.5 pt past the far end (iOS labs rL9, rN2, rN3), not at the middle
        float flip = IosSpec.px(IosSpec.SWITCH_WELL_FLIP_PAST) / span();
        if (raw >= 1f + flip && well.target < 0.5f) wellTo(1f);
        else if (raw <= -flip && well.target > 0.5f) wellTo(0f);
        long now = net.minecraft.util.Util.getNanos();
        float edt = lastDragNano == 0L ? 1f / 60f
                : Math.max(1f / 240f, Math.min(0.05f, (now - lastDragNano) / 1.0e9f));
        lastDragNano = now;
        dragVel += ((pos - lastDragPos) / edt - dragVel) * Motion.ema(edt, 0.04f);   // throws per second
        lastDragPos = pos;
        // past an end the knob follows UIScrollView's rubber band (1 - 1 / (x * 0.55 / d + 1)) * d, in pt
        float pastPt = (raw - pos) * span() / k(), d = IosSpec.SWITCH_RUBBER;
        float over = Math.signum(pastPt) * (1f - 1f / (Math.abs(pastPt) * 0.55f / d + 1f)) * d;
        float shown = pos + over * k() / span();
        travel.x = shown;                                // 1:1 with the pointer, like the slider thumb
        travel.target = shown;
        travel.v = 0f;
    }

    @Override public void mouseReleased() {
        if (!dragging) return;
        dragging = false;
        long now = net.minecraft.util.Util.getNanos();
        unliftIn = Math.max(0f, IosSpec.SWITCH_MIN_LIFT - pressAge);   // no sooner than 0.18 s after the press
        // a UISwitch has no "outside" (rN4: let go 160 / 220 / 300 / 450 pt below it, 250 pt to its right, 120 pt above —
        // every one flipped): any release flips the value
        if (!dragged) {                                  // plain tap: flip
            boolean nv = !bind.get();
            setValue(nv);
            travel.ios(Ios.SWITCH_TRAVEL).retarget(nv ? 1f : 0f);
            wellTo(nv ? 1f : 0f);
            return;
        }
        // iOS's release rule (rN1–rN4, every case read): let go, the value flips wherever the knob was dragged (to 30 %, to
        // the far end and back, a 5 pt nudge) and wherever the pointer is
        boolean nv = !bind.get();
        float goal = nv ? 1f : 0f;
        travel.ios(Ios.SWITCH_TRAVEL_DRAG);
        travel.target = goal;
        float age = lastDragNano == 0L ? 1f : (now - lastDragNano) / 1.0e9f;
        float v = age > 0.05f ? 0f : Math.max(-VEL_MAX, Math.min(VEL_MAX, dragVel));   // stale speed = no speed
        travel.v = travel.x == goal ? 0f : v;
        travel.settleMonotonic();                        // never swing back past the side it committed to
        setValue(nv);
        wellTo(goal);                                    // the colour ends on the committed side
        dragged = false;
    }

    @Override public boolean captures() { return dragging; }

    /** DevShot: the knob centre now, its travel, the well's colour (0 off .. 1 on) and the value. */
    public float knobXForTest() { return travelX0() + span() * Math.max(-0.6f, Math.min(1.6f, travel.x)); }
    public float spanForTest() { return span(); }
    public float wellForTest() { return well.x; }
    public boolean valueForTest() { return bind.get(); }
}
