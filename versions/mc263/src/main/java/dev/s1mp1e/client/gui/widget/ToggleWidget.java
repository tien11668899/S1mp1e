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
 *       on its own, slower spring (0.68 s to on, 0.4 s to off), and never changes during a drag. The lens returns to
 *       the knob on the 0.70 / 0.485 spring at the finger up, but no sooner than 0.18 s after it went down.</li>
 *   <li>Drag: the knob follows the pointer 1:1 as the lens; on release it settles to the nearer side.</li>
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
    private final Motion.Spring jelly = new Motion.Spring(IosSpec.LENS_JELLY, 0F);  // lens x-stretch - 1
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
        float tp = Motion.clamp01(travel.x), cx = travelX0() + span() * tp;
        // the knob's own speed (from its travel, so a layout move of the whole switch is no speed)
        if (!Float.isNaN(lastKnobPx) && dt > 0f) jelly.retarget(IosSpec.LENS_JELLY_GAIN * (tp - lastKnobPx) * span() / dt / kpt);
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
        float sx = 1f + Math.max(-0.05f, Math.min(0.05f, jelly.x));
        hw *= sx;
        hh /= sx;
        int band = HudGlass.lerpArgb(((int) (255f * OFF_ALPHA) << 24) | OFF_TRACK, 0xFF000000 | ON_TRACK, on);   // the track the lens sees
        GlassWidgets.knobLens(g, cx, cy, hw, hh, Motion.clamp01(p), 1f, 1f, 1f, x0, x1, r, Float.NaN, band, band, alpha);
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
        float pos = Motion.clamp01((float) ((mx - grabDX - travelX0()) / span()));
        long now = net.minecraft.util.Util.getNanos();
        float edt = lastDragNano == 0L ? 1f / 60f
                : Math.max(1f / 240f, Math.min(0.05f, (now - lastDragNano) / 1.0e9f));
        lastDragNano = now;
        dragVel += ((pos - lastDragPos) / edt - dragVel) * Motion.ema(edt, 0.04f);   // throws per second
        lastDragPos = pos;
        travel.x = pos;                                  // 1:1 with the pointer, like the slider thumb
        travel.target = pos;
        travel.v = 0f;
    }

    @Override public void mouseReleased() {
        if (!dragging) return;
        dragging = false;
        long now = net.minecraft.util.Util.getNanos();
        unliftIn = Math.max(0f, IosSpec.SWITCH_MIN_LIFT - pressAge);   // no sooner than 0.18 s after the press
        boolean onWidget = lastMx >= x0 - CANCEL_SLOP_PX && lastMx <= x1 + CANCEL_SLOP_PX
                && lastMy >= y0 - CANCEL_SLOP_PX && lastMy <= y1 + CANCEL_SLOP_PX;
        if (!dragged) {
            if (onWidget) {                              // plain tap: flip
                boolean nv = !bind.get();
                setValue(nv);
                travel.ios(Ios.SWITCH_TRAVEL).retarget(nv ? 1f : 0f);
                wellTo(nv ? 1f : 0f);
            }
            return;                                      // released away from the switch: cancelled
        }
        boolean nv = travel.x >= 0.5f;
        // A click with a little drift crosses the slop but not the halfway point, so it would commit back to the
        // side it started on and do nothing. If the pointer never really left the press point, treat it as a tap.
        if (nv == bind.get() && maxDragPx < knobHalfW() && onWidget) nv = !nv;
        float goal = nv ? 1f : 0f;
        travel.ios(Ios.SWITCH_TRAVEL_DRAG);
        travel.target = goal;
        float age = lastDragNano == 0L ? 1f : (now - lastDragNano) / 1.0e9f;
        float v = age > 0.05f ? 0f : Math.max(-VEL_MAX, Math.min(VEL_MAX, dragVel));   // stale speed = no speed
        travel.v = travel.x == goal ? 0f : v;
        travel.settleMonotonic();                        // never swing back past the side it committed to
        setValue(nv);
        wellTo(goal);                                    // the colour changes only now, at the commit
        dragged = false;
    }

    @Override public boolean captures() { return dragging; }
}
