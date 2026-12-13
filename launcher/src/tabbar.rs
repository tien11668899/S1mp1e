//! The Clock app's floating tab bar as an interaction model, in bar-local points (x 0 … 351, y 0 … 62).
//!
//! Every number is iOS 26.6.2's own, read from the Clock app with the read-only probe (2026-12-04): per-frame layer
//! values at 120 Hz (rC3), the layer tree at full lift (rC4), springs fitted to those per-frame series. Tables and
//! fits: C:\ios26pm\logs\clock-tabbar-2026-12-04.md.
//!
//! - Press: the lens (`_UILiquidLensView`) lifts 102 × 54 → 118 × 70 (critically damped, response 0.253 s); the
//!   selected-content copy seen through it grows ×1.16, the resting selection capsule fades out (1 − p), the lens glass
//!   fades in 4× faster (opacityPair min(1, 4p)), the whole platter grows 4.3 %. A press on another tab sends the lens
//!   there at once (damping 0.848, response 0.401).
//! - Drag: the lens follows the finger keeping the grab offset (overdamped, time constant 1/34.6 s; the offset decays
//!   with response 6.28 s), clamped to 51 … 300.
//! - Squish: Δwidth from a second-order filter (response 0.325, damping 0.321) of the lens speed and its change;
//!   Δheight = −0.97·Δwidth, extra x shift −0.2·Δwidth. This one is a fit with ~2 pt residual, not a read formula.
//! - UIFlexInteraction: the bar-wide BigGlow (opacity 0.845 · press) and the LittleGlow under the finger
//!   (0.284 · press · (1 − m/2), scale 1 + m while dragging, → 4 after release).
//! - Release: the lens goes to the nearest tab and lands (lift → 0 no earlier than 0.155 s after touch-down).

use crate::motion::{Filter2, Spring, STEP};

pub const SIZE: [f32; 2] = [418.25, 62.0];
/// Six tabs on the read five-tab geometry (UITabBarController in iOS 26, lab rT2): buttons 74 × 54, one every 67.25 pt,
/// 4 pt in from the platter's ends, so the platter is 2 · 41 + 5 · 67.25 wide; the selection rests as the button's own
/// 74 × 54 capsule.
pub const CENTRES: [f32; 6] = [41.0, 108.25, 175.5, 242.75, 310.0, 377.25];
pub const REST: [f32; 2] = [74.0, 54.0];
pub const LIFT_GROWTH: f32 = 16.0;
/// A lifted lens may hang 4 pt past the outer tab centres (51 … 300).
const REACH: f32 = 4.0;

const LIFT: (f32, f32) = (0.2529, 1.0);
const LIFT_MIN: f32 = 0.155;
const TRAVEL: (f32, f32) = (0.401, 0.848);
const FOLLOW_RATE: f32 = 34.6;
const OFFSET_DECAY: f32 = 6.278;
const SQUISH: (f32, f32) = (0.325, 0.321);
const SQUISH_KV: f32 = 0.011708;
const SQUISH_KA: f32 = -0.0011524;
const PRESS_IN: (f32, f32) = (0.094, 1.0);
const PRESS_OUT: (f32, f32) = (0.472, 1.0);
pub const BIG_GLOW_OPACITY: f32 = 0.845;
pub const LITTLE_GLOW_OPACITY: f32 = 0.284;
const MOVING: (f32, f32) = (0.53, 1.0);
const MOVING_DELAY: f32 = 0.235;
const GLOW_RELEASE_RATE: f32 = 10.0;
const GLOW_FOLLOW: (f32, f32) = (0.1, 1.0);
/// The platter's own UIFlexInteraction, read frame by frame on the Clock bar (rA9, 2026-12-11: the transform presentation
/// modifier on the _UIMultiLayer UIKit wraps _UITabBarPlatterView in while it is pressed). Its target is the lift plus the
/// finger's updateFlex stretch and drift — per axis k = ((|t| − |t_in|) + 40·|t_in| / min(size, 160)) / 8793 (t: travel
/// since the touch, t_in: the part inside the platter); scale x = 1 + lift + kx − ky, scale y = 1 + lift − kx + ky;
/// drift = size·k toward the finger; lift = 14.14 pt / the longer side (0.04028 on Clock's 351 pt bar, exactly) — and
/// the presented transform follows it on springs: held (0.314, 0.625), let go back to identity (0.36, 0.6) (fits on five
/// drags: 0.306–0.326 / 0.62–0.64, release 0.348–0.350 / 0.59–0.60). The lens and the content go with the platter.
const PLATTER_LIFT_PT: f32 = 14.14;
const PLATTER_THRESHOLD: f32 = 8793.0;
const PLATTER_INSIDE_MAX: f32 = 160.0;
const PLATTER_PRESS: (f32, f32) = (0.314, 0.625);
const PLATTER_RELEASE: (f32, f32) = (0.36, 0.6);
pub const BUTTON_LIFT: f32 = 0.16;

/// Where a bar's tabs are, in bar-local points along its length: their centres, the bar's size (along, across) and a
/// tab's resting selection capsule (along, across). The bottom tab bar is the read Clock geometry (`Layout::bottom`);
/// the account page's vertical bar reuses the same motion with its own layout (along = down the bar).
#[derive(Clone, Debug, PartialEq)]
pub struct Layout {
    pub centres: Vec<f32>,
    pub size: [f32; 2],
    pub rest: [f32; 2],
}

impl Layout {
    pub fn bottom() -> Layout {
        Layout { centres: CENTRES.to_vec(), size: SIZE, rest: REST }
    }
}

struct Touch {
    down_t: f32,
    down_x: f32,
    x: f32,
    down_y: f32,
    y: f32,
    moved: bool,
    up_t: Option<f32>,
    tab: usize,
}

pub struct TabBar {
    pub selected: usize,
    layout: Layout,
    t: f32,
    touch: Option<Touch>,
    lift: Spring,
    lens: Spring,
    follow: bool,
    offset0: f32,
    squish: Filter2,
    prev_x: f32,
    prev_speed: f32,
    /// time not yet integrated (less than one STEP)
    step_acc: f32,
    press: Spring,
    moving: Spring,
    glow_x: Spring,
    glow_release: Option<(f32, f32)>,
    glow_on: bool,
    /// the platter's flex: scale x, scale y, drift x, drift y (pt), each following the finger's target
    plat: [Spring; 4],
}

pub struct Glow {
    pub centre: [f32; 2],
    pub scale: f32,
    pub opacity: f32,
}

/// What the renderer needs this frame (bar-local points, before the platter scale).
pub struct BarState {
    /// the platter's flex scale per axis and its drift toward the finger (pt)
    pub platter_scale: [f32; 2],
    pub platter_drift: [f32; 2],
    pub lens_centre: [f32; 2],
    pub lens_size: [f32; 2],
    pub lift: f32,
    /// opacityPair of the lens glass, min(1, 4p) (packed by Material::lens_gpu)
    #[allow(dead_code)]
    pub glass_opacity: f32,
    pub selection_opacity: f32,
    pub button_scale: f32,
    pub big_glow: f32,
    pub glow: Option<Glow>,
    /// for the frame-by-frame comparison with iOS: lens position (no squish), bounds, squish scales, shift
    pub ios: [f32; 7],
}

/// The tab whose centre is nearest to `x`.
fn nearest_in(centres: &[f32], x: f32) -> usize {
    let mut best = 0;
    for (i, c) in centres.iter().enumerate() {
        if (x - c).abs() < (x - centres[best]).abs() {
            best = i;
        }
    }
    best
}

impl TabBar {
    pub fn new(selected: usize) -> Self {
        Self::with_layout(selected, Layout::bottom())
    }

    /// A bar with its own tabs (at least one).
    pub fn with_layout(selected: usize, layout: Layout) -> Self {
        let layout = if layout.centres.is_empty() { Layout { centres: vec![layout.size[0] * 0.5], ..layout } } else { layout };
        let selected = selected.min(layout.centres.len() - 1);
        let x = layout.centres[selected];
        TabBar {
            selected,
            layout,
            t: 0.0,
            touch: None,
            lift: Spring::new(0.0, LIFT.0, LIFT.1),
            lens: Spring::new(x, TRAVEL.0, TRAVEL.1),
            follow: false,
            offset0: 0.0,
            squish: Filter2::default(),
            prev_x: x,
            prev_speed: 0.0,
            step_acc: 0.0,
            press: Spring::new(0.0, PRESS_IN.0, PRESS_IN.1),
            moving: Spring::new(0.0, MOVING.0, MOVING.1),
            glow_x: Spring::new(x, GLOW_FOLLOW.0, GLOW_FOLLOW.1),
            glow_release: None,
            glow_on: false,
            plat: [1.0, 1.0, 0.0, 0.0].map(|x| Spring::new(x, PLATTER_PRESS.0, PLATTER_PRESS.1)),
        }
    }

    pub fn is_touching(&self) -> bool {
        self.touch.as_ref().is_some_and(|t| t.up_t.is_none())
    }

    /// New tabs (the accounts changed): the selection stays on its tab when there still is one; nothing jumps.
    pub fn set_layout(&mut self, layout: Layout) {
        if layout == self.layout || layout.centres.is_empty() || self.is_touching() {
            return;
        }
        let sel = self.selected.min(layout.centres.len() - 1);
        let x = layout.centres[sel];
        self.layout = layout;
        self.selected = sel;
        self.lens = Spring::new(x, TRAVEL.0, TRAVEL.1);
        self.prev_x = x;
        self.glow_x = Spring::new(x, GLOW_FOLLOW.0, GLOW_FOLLOW.1);
    }

    fn nearest(&self, x: f32) -> usize {
        nearest_in(&self.layout.centres, x)
    }

    /// Finger down at bar-local x (on the bar's centre line).
    pub fn press(&mut self, x: f32) {
        self.press_at([x, self.layout.size[1] * 0.5]);
    }

    /// Finger down at a bar-local point.
    pub fn press_at(&mut self, p: [f32; 2]) {
        if self.is_touching() {
            return;
        }
        let x = p[0];
        let tab = self.nearest(x);
        self.touch = Some(Touch { down_t: self.t, down_x: x, x, down_y: p[1], y: p[1], moved: false, up_t: None, tab });
        for s in &mut self.plat {
            s.retune(PLATTER_PRESS.0, PLATTER_PRESS.1);
        }
        self.lift.target = 1.0;
        self.lens.retune(TRAVEL.0, TRAVEL.1);
        self.lens.target = self.layout.centres[tab];
        self.follow = false;
        self.offset0 = self.layout.centres[tab] - x;
        self.press.retune(PRESS_IN.0, PRESS_IN.1);
        self.press.target = 1.0;
        self.moving = Spring::new(0.0, MOVING.0, MOVING.1);
        self.glow_x = Spring::new(x, GLOW_FOLLOW.0, GLOW_FOLLOW.1);
        self.glow_release = None;
        self.glow_on = true;
    }

    pub fn drag(&mut self, x: f32) {
        let y = self.touch.as_ref().map_or(self.layout.size[1] * 0.5, |t| t.y);
        self.drag_at([x, y]);
    }

    /// The finger at a bar-local point (it may be off the bar).
    pub fn drag_at(&mut self, p: [f32; 2]) {
        let x = p[0];
        let Some(t) = self.touch.as_mut().filter(|t| t.up_t.is_none()) else { return };
        t.x = x;
        t.y = p[1];
        if !t.moved && (x - t.down_x).abs() > 0.01 {
            t.moved = true;
            self.follow = true;
        }
    }

    /// Finger up: returns the tab that is now selected.
    pub fn release(&mut self) -> usize {
        let now = self.t;
        let Some(t) = self.touch.as_mut().filter(|t| t.up_t.is_none()) else { return self.selected };
        t.up_t = Some(now);
        let tab = if self.follow { nearest_in(&self.layout.centres, self.lens.x) } else { t.tab };
        self.selected = tab;
        self.follow = false;
        self.lens.retune(TRAVEL.0, TRAVEL.1);
        self.lens.target = self.layout.centres[tab];
        self.press.retune(PRESS_OUT.0, PRESS_OUT.1);
        self.press.target = 0.0;
        for (s, rest) in self.plat.iter_mut().zip([1.0, 1.0, 0.0, 0.0]) {
            s.retune(PLATTER_RELEASE.0, PLATTER_RELEASE.1);
            s.target = rest;
        }
        self.glow_release = Some((1.0 + self.moving.x, now));
        tab
    }

    /// Select a tab without a touch (a link elsewhere in the UI): the selection travels there on the tab spring
    /// without lifting, as UITabBarController's selectedIndex does.
    pub fn select(&mut self, tab: usize) {
        if self.is_touching() || tab >= self.layout.centres.len() {
            return;
        }
        self.selected = tab;
        self.follow = false;
        self.lens.retune(TRAVEL.0, TRAVEL.1);
        self.lens.target = self.layout.centres[tab];
    }

    pub fn advance(&mut self, dt: f32) {
        let steps = crate::motion::steps_for(&mut self.step_acc, dt);
        for _ in 0..steps {
            self.step();
        }
    }

    fn step(&mut self) {
        self.t += STEP;
        let t = self.t;
        // lift ends no earlier than LIFT_MIN after touch-down
        let mut done = false;
        if let Some(touch) = &self.touch {
            if let Some(up) = touch.up_t {
                if t >= up.max(touch.down_t + LIFT_MIN) {
                    self.lift.target = 0.0;
                    done = true;
                }
            }
        }
        if done {
            self.touch = None;
        }
        self.lift.step(STEP);

        // lens position
        let touching = self.is_touching();
        if let Some(touch) = self.touch.as_ref().filter(|_| self.follow && touching) {
            let w = std::f32::consts::TAU / OFFSET_DECAY;
            let tau = t - touch.down_t;
            let offset = self.offset0 * (1.0 + w * tau) * (-w * tau).exp();
            let c = &self.layout.centres;
            let target = (touch.x + offset).clamp(c[0] - REACH, c[c.len() - 1] + REACH);
            let k = 1.0 - (-FOLLOW_RATE * STEP).exp();
            let nx = self.lens.x + (target - self.lens.x) * k;
            self.lens.v = (nx - self.lens.x) / STEP;
            self.lens.x = nx;
            self.lens.target = target;
        } else {
            self.lens.step(STEP);
        }
        let v = (self.lens.x - self.prev_x) / STEP;
        self.prev_x = self.lens.x;
        let speed = v.abs();
        let accel = (speed - self.prev_speed) / STEP;
        self.prev_speed = speed;
        // squish: in follow mode the target moves with the lens, so only the change of speed drives it
        let drive_v = if self.follow && touching { 0.0 } else { speed };
        self.squish.step(SQUISH_KV * drive_v + SQUISH_KA * accel, SQUISH.0, SQUISH.1, STEP);

        // flex interaction
        self.press.step(STEP);
        let size = self.layout.size;
        if let Some(tc) = self.touch.as_ref().filter(|tc| tc.up_t.is_none()) {
            let t = [tc.x - tc.down_x, tc.y - tc.down_y];
            let t_in = [tc.x.clamp(0.0, size[0]) - tc.down_x, tc.y.clamp(0.0, size[1]) - tc.down_y];
            let k: [f32; 2] = std::array::from_fn(|a| {
                if t[a] == 0.0 {
                    0.0
                } else {
                    // movementMin/MaxScale 0.9 … 1.1: a mouse can go far past where a finger could
                    (((t[a].abs() - t_in[a].abs()) + 40.0 * t_in[a].abs() / size[a].min(PLATTER_INSIDE_MAX)) / PLATTER_THRESHOLD).min(0.1)
                }
            });
            let lift = PLATTER_LIFT_PT / size[0].max(size[1]);
            let target = [1.0 + lift + k[0] - k[1], 1.0 + lift - k[0] + k[1], size[0] * k[0] * t[0].signum(), size[1] * k[1] * t[1].signum()];
            for (s, x) in self.plat.iter_mut().zip(target) {
                s.target = x;
            }
        }
        for s in &mut self.plat {
            s.step(STEP);
        }
        let dragging = self.touch.as_ref().is_some_and(|tc| tc.up_t.is_none() && tc.moved && t - tc.down_t >= MOVING_DELAY);
        if dragging {
            self.moving.target = 1.0;
        }
        self.moving.step(STEP);
        if let Some(tc) = self.touch.as_ref().filter(|tc| tc.up_t.is_none()) {
            self.glow_x.target = tc.x;
        }
        self.glow_x.step(STEP);
        if self.glow_release.is_some() && self.press.x < 0.002 && self.press.target == 0.0 {
            self.glow_on = false;
            self.glow_release = None;
        }
    }

    /// Anything still moving (the window keeps drawing while true).
    pub fn animating(&self) -> bool {
        self.touch.is_some()
            || !self.lift.settled(0.0005)
            || !self.lens.settled(0.01)
            || self.squish.s.abs() > 0.01
            || self.squish.v.abs() > 0.2
            || self.glow_on
            || self.press.x > 0.001
            || !self.plat[0].settled(0.0002)
            || !self.plat[1].settled(0.0002)
            || !self.plat[2].settled(0.01)
            || !self.plat[3].settled(0.01)
    }

    pub fn state(&self) -> BarState {
        let p = self.lift.x.clamp(0.0, 1.0);
        let rest = self.layout.rest;
        let w = rest[0] + LIFT_GROWTH * p;
        let h = rest[1] + LIFT_GROWTH * p;
        // across the bar: its middle (31 on the bottom bar), the LittleGlow a point below it (32)
        let mid = self.layout.size[1] * 0.5;
        let dw = self.squish.s;
        let dh = -0.97 * dw;
        let shift = -0.2 * dw;
        let glow = self.glow_on.then(|| {
            let m = self.moving.x.clamp(0.0, 1.0);
            let scale = match self.glow_release {
                Some((s0, t0)) => 4.0 - (4.0 - s0) * (-(GLOW_RELEASE_RATE) * (self.t - t0)).exp(),
                None => 1.0 + m,
            };
            Glow { centre: [self.glow_x.x, mid + 1.0], scale, opacity: LITTLE_GLOW_OPACITY * self.press.x.max(0.0) * (1.0 - 0.5 * m) }
        });
        BarState {
            platter_scale: [self.plat[0].x, self.plat[1].x],
            platter_drift: [self.plat[2].x, self.plat[3].x],
            lens_centre: [self.lens.x + shift, mid],
            lens_size: [w + dw, h + dh],
            lift: p,
            glass_opacity: (4.0 * p).min(1.0),
            selection_opacity: 1.0 - p,
            button_scale: 1.0 + BUTTON_LIFT * p,
            big_glow: BIG_GLOW_OPACITY * self.press.x.max(0.0),
            glow,
            ios: [self.lens.x, w, h, (w + dw) / w, (h + dh) / h, shift, p],
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A press on the selected tab: lifted after ~0.3 s, back at rest and settled after release.
    #[test]
    fn press_lift_release() {
        let mut bar = TabBar::new(0);
        bar.press(40.0);
        bar.advance(0.4);
        let s = bar.state();
        assert!(s.lift > 0.95, "lift {}", s.lift);
        assert!((s.lens_size[0] - (REST[0] + LIFT_GROWTH)).abs() < 1.5);
        assert_eq!(bar.release(), 0);
        bar.advance(1.5);
        assert!(!bar.animating());
        assert!(bar.state().lift < 0.01);
    }

    /// A tap on another tab moves the lens there and selects it.
    #[test]
    fn tap_selects_other_tab() {
        let mut bar = TabBar::new(1);
        bar.press(CENTRES[2] + 8.0);
        bar.advance(0.08);
        assert_eq!(bar.release(), 2);
        bar.advance(2.0);
        assert!((bar.state().lens_centre[0] - CENTRES[2]).abs() < 0.05);
    }

    /// Dragging across the bar ends on the tab under the lens.
    #[test]
    fn drag_to_first_tab() {
        let mut bar = TabBar::new(3);
        bar.press(313.0);
        let mut x = 313.0;
        for _ in 0..94 {
            bar.advance(0.016);
            x -= 275.1 / 94.0;
            bar.drag(x);
        }
        bar.advance(0.016);
        assert_eq!(bar.release(), 0);
    }
}
