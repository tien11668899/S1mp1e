//! 最近更新 on 開始遊戲: iOS 26's home-screen widget stack — SpringBoard's SBHWidgetStackViewController with its
//! SBHWidgetStackScrollView — read live from the user's iOS 26.6.2 in ios26rt (iOS lab rW1–rW3, 2026-12-12, probes
//! glassprobe46–48: the stack's view and layer tree, its controller's ivars and settings objects, the scroll view's own
//! paging ivars, every layer every frame through drags, flicks and 2-s holds). Every number is iOS's unless it says fit.
//!
//! - Size: a small widget, 162.667 pt square (the user's own stack), continuous corners of 27.653 pt; the widget's
//!   container background (0.1098, 0.1098, 0.1176).
//! - Its rim: the CHUISSolariumEffectView's CASDFKeyFillHighlightEffect — key and fill white, amounts 0.5, spreads π/2,
//!   the global light — through the vibrantColorMatrix (1.0087, −0.6438, −0.0649 | 0.7 …): a 1-pt band, grey 0.733.
//! - Paging: UIScrollView's own (paging on): every millisecond v ← v·_pagingFriction + (target − x)·_pagingSpringPull,
//!   x ← x + v (0.970725852, 0.000286519886); the finger's velocity × _velocityScaleFactor (0.001) starts it. Replayed on
//!   the iOS frames: 0.53 pt rms. The stack is circular (UIKit keeps three pages and recentres after each settle).
//! - While it scrolls, on the controller's _animationSettings (SBFFluidBehaviorSettings: damping 1, response 0.35):
//!   the clip grows 3 pt each way (162.667 → 168.667) with its corner 27.653 → 32.633 while the finger is down, 30.653
//!   once it is let go; the page control (scale 0.65, SBHWidgetSettings.stackPageControlScale) fades in and moves out
//!   with it; 0.8 s after the scroll stops (the controller's hiding timer, timed in rW1 and rW2) all of it springs back.
//! - The pages: each heads for 1 − 0.2723·|d| (d = pages from the centre, at most 1), 0.0369 less while the finger
//!   holds the stack, on the controller's _animationSettings (damping 1, response 0.35) — the targets a fit, checked on
//!   every page frame of rW1 and rW2 (1187 frames through presses, drags, holds, flicks and releases: 0.0037 rms). So a
//!   page grows back as the finger lifts and is whole once it settles (+0.22 s), while the clip waits for the hide.
//! - The page control: vertical, dots 5.63 pt every 10.84 pt, 3.35 pt outside the clip; the current page white, the
//!   others white 0.45; at the release the new page lights at once and the old one dims over 0.25 s (0, 0, 0.58, 1).
//!   When the stack first appears it flashes (SBHWidgetSettings.stackFlashesPageControlOnAppearance): in, out 0.6 s on.

use crate::motion::Spring;

/// The widget: iOS's small widget on that device (user 2026-12-12: 「我要正方形」).
pub const SIZE: [f32; 2] = [162.667, 162.667];
pub const CORNER: f32 = 27.653;
/// While scrolling: the clip's outset, and its corner with the finger down / let go.
pub const OUTSET: f32 = 3.0;
pub const CORNER_TRACKING: f32 = 32.633;
pub const CORNER_RELEASED: f32 = 30.653;
/// The widget's container background (dark).
pub const BACKGROUND: [f32; 4] = [0.1098, 0.1098, 0.1176, 1.0];
/// The rim: the highlight's colour through its vibrant matrix over the background, and its amount.
pub const RIM: [f32; 4] = [0.733, 0.733, 0.742, 1.0];
pub const RIM_AMOUNT: f32 = 0.5;

const FRICTION: f32 = 0.970_725_85;
const PULL: f32 = 0.000_286_519_9;
const VELOCITY_SCALE: f32 = 0.001;
/// A release faster than this goes to the next page whatever the position (UIScrollView's paging swipe; its own
/// threshold is not read — a short 30-pt flick in 60 ms turned the page, a 0.25-page hold let go did not).
const FLICK: f32 = 250.0;
/// _animationSettings
const SPRING: (f32, f32) = (0.35, 1.0);
/// the pages' scale targets (fit): smaller by this much per page from the centre, and by this much more while held
const SCALE_PER_PAGE: f32 = 0.2723;
const SCALE_HELD: f32 = 0.0369;
/// the page control hides this long after the scroll stops
const HIDE_AFTER: f32 = 0.8;
const FLASH_FOR: f32 = 0.6;
/// the page control: dot, pitch, distance from the clip
pub const DOT: f32 = 5.63;
pub const DOT_PITCH: f32 = 10.84;
pub const DOT_GAP: f32 = 3.35;
pub const DOT_DIM: f32 = 0.45;
const DOT_FADE: f32 = 0.25;

struct Drag {
    y0: f32,
    pos0: f32,
    /// the finger has moved the pages (a press that never moves is a tap)
    moved: bool,
    /// (time s, y pt) of the latest moves, for the release velocity
    samples: Vec<(f32, f32)>,
}

pub struct Stack {
    /// scroll position along the pages (pt; page k is centred at k · SIZE[1]); circular
    pos: f32,
    /// paging velocity, pt per millisecond (UIScrollView's unit)
    vel: f32,
    target: Option<f32>,
    drag: Option<Drag>,
    ms_acc: f32,
    /// the clip's growth 0..1, its corner (pt), the page control's opacity (and its move out)
    grow: Spring,
    corner: Spring,
    dots: Spring,
    /// per page index: its scale
    scales: Vec<(i64, Spring)>,
    /// when the scroll stopped (the page control hides HIDE_AFTER later); None while it scrolls or after the hide
    stopped_at: Option<f32>,
    /// the page the page control shows, and the page that dims (index, since)
    current: i64,
    dimming: Option<(i64, f32)>,
    flashed: bool,
    flash_until: Option<f32>,
    /// the number of pages (news entries)
    pub count: usize,
}

impl Default for Stack {
    fn default() -> Self {
        Stack {
            pos: 0.0,
            vel: 0.0,
            target: None,
            drag: None,
            ms_acc: 0.0,
            grow: Spring::new(0.0, SPRING.0, SPRING.1),
            corner: Spring::new(CORNER, SPRING.0, SPRING.1),
            dots: Spring::new(0.0, SPRING.0, SPRING.1),
            scales: Vec::new(),
            stopped_at: None,
            current: 0,
            dimming: None,
            flashed: false,
            flash_until: None,
            count: 0,
        }
    }
}

/// cubic-bezier(0, 0, 0.58, 1) at t (the dot's dimming)
fn ease_out(t: f32) -> f32 {
    crate::motion::cubic_bezier(0.0, 0.0, 0.58, 1.0, t.clamp(0.0, 1.0))
}

/// What to draw this frame.
pub struct Look {
    /// the clip's rect relative to the widget's origin, and its corner
    pub clip: [f32; 4],
    pub corner: f32,
    /// pages to draw: (page index, entry index, centre y offset from the widget's centre (pt), scale)
    pub pages: Vec<(i64, usize, f32, f32)>,
    /// the page control's opacity (it moves out with the clip), each dot's opacity (0.45 .. 1)
    pub dots_alpha: f32,
    pub dot_alpha: Vec<f32>,
    /// the clip has grown at all (the glass well shows)
    pub grown: f32,
}

impl Stack {
    fn h() -> f32 {
        SIZE[1]
    }

    pub fn scrolling(&self) -> bool {
        self.drag.is_some() || self.target.is_some()
    }

    fn page_now(&self) -> i64 {
        (self.pos / Self::h()).round() as i64
    }

    /// The page in the middle now (where it is heading while it pages).
    pub fn shown_page(&self) -> i64 {
        self.current
    }

    /// The entry shown on page `k`.
    pub fn entry(&self, k: i64) -> usize {
        if self.count == 0 {
            0
        } else {
            k.rem_euclid(self.count as i64) as usize
        }
    }

    /// The entry in the middle now.
    #[cfg(test)]
    pub fn current_entry(&self) -> usize {
        self.entry(self.current)
    }

    fn begin(&mut self, now: f32) {
        self.stopped_at = None;
        self.flash_until = None;
        self.grow.target = 1.0;
        self.dots.target = 1.0;
        let _ = now;
    }

    /// A press on the stack: the finger takes the pages (a press during paging catches them where they are).
    pub fn press(&mut self, y: f32, now: f32) {
        if self.count < 2 {
            return;
        }
        self.target = None;
        self.vel = 0.0;
        self.drag = Some(Drag { y0: y, pos0: self.pos, moved: false, samples: vec![(now, y)] });
    }

    pub fn dragging(&self) -> bool {
        self.drag.is_some()
    }

    /// The finger moved: the pages follow it (no rubber band: the stack is circular).
    pub fn drag_to(&mut self, y: f32, now: f32) {
        let Some(d) = self.drag.as_mut() else { return };
        d.samples.push((now, y));
        if d.samples.len() > 8 {
            d.samples.remove(0);
        }
        d.moved |= (y - d.y0).abs() > 0.5;
        let moved = d.moved;
        self.pos = d.pos0 - (y - d.y0);
        if moved {
            self.begin(now);
            self.corner.target = CORNER_TRACKING;
        }
    }

    /// Let go: UIScrollView's paging carries the pages to the page the release points at. True when it was a tap (the
    /// finger never moved the pages and left without speed).
    pub fn release(&mut self, now: f32) -> bool {
        let Some(d) = self.drag.take() else { return false };
        // the velocity over the last 60 ms of moves (pt/s, positive = the content moving up)
        let recent: Vec<&(f32, f32)> = d.samples.iter().filter(|s| now - s.0 <= 0.06).collect();
        let v = if recent.len() >= 2 {
            let (a, b) = (recent[0], recent[recent.len() - 1]);
            if b.0 - a.0 > 1e-4 {
                -(b.1 - a.1) / (b.0 - a.0)
            } else {
                0.0
            }
        } else {
            0.0
        };
        let moved = (self.pos - d.pos0).abs() > 0.5;
        if !d.moved && !moved && v.abs() < FLICK {
            // a tap: nothing scrolled
            return true;
        }
        let h = Self::h();
        let start = (d.pos0 / h).round();
        let p = self.pos / h;
        let mut k = if v.abs() >= FLICK { (p + 0.5 * v.signum()).round() } else { p.round() };
        k = k.clamp(start - 1.0, start + 1.0);
        self.go(k as i64, v * VELOCITY_SCALE, now);
        false
    }

    /// Page `k` with an initial velocity (pt/ms), as UIScrollView's paging does.
    fn go(&mut self, k: i64, vel: f32, now: f32) {
        self.target = Some(k as f32 * Self::h());
        self.vel = vel;
        self.begin(now);
        self.corner.target = CORNER_RELEASED;
        if k != self.current {
            self.dimming = Some((self.current, now));
            self.current = k;
        }
    }

    /// A wheel notch (or a key): the next / previous page, scrolled like a release.
    pub fn step_page(&mut self, dir: i32, now: f32) {
        if self.count < 2 || self.drag.is_some() {
            return;
        }
        let base = self.target.unwrap_or(self.pos) / Self::h();
        let k = base.round() as i64 + dir.signum() as i64;
        self.go(k, 0.0, now);
    }

    /// The page control flashes the first time the stack is shown (in, then out FLASH_FOR later).
    pub fn appear(&mut self, now: f32) {
        if self.flashed || self.count < 2 {
            return;
        }
        self.flashed = true;
        self.dots.target = 1.0;
        self.flash_until = Some(now + FLASH_FOR);
    }

    pub fn advance(&mut self, dt: f32, steps: u32, now: f32, reduce_motion: bool) {
        // paging, millisecond by millisecond
        if let Some(t) = self.target {
            if reduce_motion {
                self.pos = t;
                self.vel = 0.0;
            } else {
                self.ms_acc += dt * 1000.0;
                let n = (self.ms_acc + 1e-3).floor().min(2000.0);
                self.ms_acc -= n;
                for _ in 0..n as u32 {
                    self.vel = self.vel * FRICTION + (t - self.pos) * PULL;
                    self.pos += self.vel;
                }
            }
            if (t - self.pos).abs() < 0.05 && self.vel.abs() < 0.002 {
                self.pos = t;
                self.vel = 0.0;
                self.target = None;
                self.stopped_at = Some(now);
                // recentre (UIKit keeps the middle page centred): only the page number changes
                let n = self.count.max(1) as i64;
                let k = self.page_now();
                let wrapped = k.rem_euclid(n);
                if wrapped != k {
                    let shift = (wrapped - k) as f32 * Self::h();
                    self.pos += shift;
                    self.current += wrapped - k;
                    for s in &mut self.scales {
                        s.0 += wrapped - k;
                    }
                    if let Some(dm) = self.dimming.as_mut() {
                        dm.0 += wrapped - k;
                    }
                }
            }
        } else {
            self.ms_acc = 0.0;
        }
        // the page control hides HIDE_AFTER after the scroll stopped; the flash ends on its own
        if let Some(t0) = self.stopped_at {
            if now - t0 >= HIDE_AFTER && !self.scrolling() {
                self.stopped_at = None;
                self.grow.target = 0.0;
                self.dots.target = 0.0;
                self.corner.target = CORNER;
            }
        }
        if let Some(t1) = self.flash_until {
            if now >= t1 {
                self.flash_until = None;
                if !self.scrolling() && self.stopped_at.is_none() {
                    self.dots.target = 0.0;
                }
            }
        }
        // the pages' scales follow where they are (and the finger), whether or not the clip is still grown
        let held = self.drag.as_ref().is_some_and(|d| d.moved);
        let h = Self::h();
        let centre = self.pos / h;
        let k0 = centre.floor() as i64;
        let mut want: Vec<i64> = (k0 - 1..=k0 + 2).filter(|k| ((*k as f32) - centre).abs() < 1.6).collect();
        if !self.scrolling() {
            want.retain(|k| ((*k as f32) - centre).abs() < 0.999);
        }
        self.scales.retain(|(k, s)| want.contains(k) || !s.settled(1e-3));
        for k in want {
            let d = (k as f32 - centre).abs();
            let goal = 1.0 - SCALE_PER_PAGE * d.min(1.0) - if held { SCALE_HELD } else { 0.0 };
            if let Some((_, s)) = self.scales.iter_mut().find(|(kk, _)| *kk == k) {
                s.target = goal;
            } else {
                let mut s = Spring::new(goal, SPRING.0, SPRING.1);
                s.target = goal;
                self.scales.push((k, s));
            }
        }
        for s in [&mut self.grow, &mut self.corner, &mut self.dots].into_iter().chain(self.scales.iter_mut().map(|(_, s)| s)) {
            if reduce_motion || s.settled(1e-4) {
                s.x = s.target;
                s.v = 0.0;
                continue;
            }
            for _ in 0..steps {
                s.step(crate::motion::STEP);
            }
        }
        if let Some((_, t0)) = self.dimming {
            if now - t0 > DOT_FADE {
                self.dimming = None;
            }
        }
    }

    pub fn animating(&self, now: f32) -> bool {
        self.scrolling()
            || self.stopped_at.is_some()
            || self.flash_until.is_some()
            || self.dimming.is_some_and(|(_, t0)| now - t0 <= DOT_FADE)
            || !self.grow.settled(1e-4)
            || !self.corner.settled(1e-3)
            || !self.dots.settled(1e-4)
            || self.scales.iter().any(|(_, s)| !s.settled(1e-4))
    }

    /// The frame's geometry (relative to the widget's top-left).
    pub fn look(&self, now: f32) -> Look {
        let [w, h] = SIZE;
        let g = OUTSET * self.grow.x;
        let centre = self.pos / h;
        let mut pages = Vec::new();
        for (k, s) in &self.scales {
            let dy = (*k as f32 - centre) * h;
            if dy.abs() > h * 1.6 {
                continue;
            }
            pages.push((*k, self.entry(*k), dy, s.x));
        }
        if pages.is_empty() {
            pages.push((self.page_now(), self.entry(self.page_now()), (self.page_now() as f32 - centre) * h, 1.0));
        }
        let n = self.count.max(1);
        let cur = self.entry(self.current);
        let dot_alpha = (0..n)
            .map(|i| {
                if i == cur {
                    1.0
                } else if let Some((k, t0)) = self.dimming.filter(|(k, _)| self.entry(*k) == i) {
                    let _ = k;
                    1.0 + (DOT_DIM - 1.0) * ease_out((now - t0) / DOT_FADE)
                } else {
                    DOT_DIM
                }
            })
            .collect();
        Look {
            clip: [-g, -g, w + 2.0 * g, h + 2.0 * g],
            corner: self.corner.x,
            pages,
            dots_alpha: self.dots.x.clamp(0.0, 1.0),
            dot_alpha,
            grown: self.grow.x.clamp(0.0, 1.0),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn run(s: &mut Stack, secs: f32, now: &mut f32) {
        let dt = 1.0 / 120.0;
        let mut acc = 0.0;
        let n = (secs / dt) as u32;
        for _ in 0..n {
            *now += dt;
            let steps = crate::motion::steps_for(&mut acc, dt);
            s.advance(dt, steps, *now, false);
        }
    }

    #[test]
    fn paging_follows_uiscrollview_and_settles_on_a_page() {
        // iOS lab rW1: from 40.333 pt off with no velocity; UIScrollView's per-millisecond paging gives 18.264 pt after
        // 99 steps (the iOS frames, 8 ms of sampler lag taken off, match it within 0.53 pt rms)
        let mut s = Stack { count: 3, ..Default::default() };
        s.pos = 40.333;
        s.target = Some(0.0);
        let mut now = 0.0;
        let mut acc = 0.0;
        let mut t = 0.0;
        while t < 0.099 {
            t += 0.001;
            now += 0.001;
            let steps = crate::motion::steps_for(&mut acc, 0.001);
            s.advance(0.001, steps, now, false);
        }
        assert!((s.pos - 18.264).abs() < 0.05, "{}", s.pos);
        run(&mut s, 0.5, &mut now);
        assert!(s.target.is_none() && s.pos.abs() < 0.01);
    }

    #[test]
    fn a_flick_turns_one_page_and_a_slow_short_drag_springs_back() {
        let mut now = 0.0;
        let mut s = Stack { count: 3, ..Default::default() };
        // flick: 30 pt up in 60 ms
        s.press(100.0, now);
        for i in 1..=6 {
            now += 0.01;
            s.drag_to(100.0 - 5.0 * i as f32, now);
        }
        s.release(now);
        assert_eq!(s.current, 1);
        run(&mut s, 0.6, &mut now);
        // circular: page 1 of 3 stays page 1, centred
        assert!((s.pos - SIZE[1]).abs() < 0.01, "{}", s.pos);
        // slow: a quarter page over half a second, held, let go
        s.press(100.0, now);
        for i in 1..=50 {
            now += 0.01;
            s.drag_to(100.0 - 0.8 * i as f32, now);
        }
        now += 0.5;
        s.release(now);
        assert_eq!(s.current, 1);
        run(&mut s, 0.6, &mut now);
        assert!((s.pos - SIZE[1]).abs() < 0.01);
    }

    #[test]
    fn the_stack_is_circular() {
        let mut now = 0.0;
        let mut s = Stack { count: 3, ..Default::default() };
        for _ in 0..4 {
            s.step_page(1, now);
            run(&mut s, 0.6, &mut now);
        }
        assert_eq!(s.current_entry(), 1);
        assert!(s.pos.abs() < SIZE[1] * 3.0);
        s.step_page(-1, now);
        run(&mut s, 0.6, &mut now);
        assert_eq!(s.current_entry(), 0);
    }

    /// iOS lab rW1 (8461.75): a page let go a quarter page out is whole 0.22 s after it settles — long before the clip
    /// and the page control hide (0.8 s) — and a page held by the finger stays 0.0369 smaller than one let go.
    #[test]
    fn a_page_grows_back_as_it_settles_not_when_the_page_control_hides() {
        let mut now = 0.0;
        let mut s = Stack { count: 3, ..Default::default() };
        s.press(100.0, now);
        for i in 1..=40 {
            run(&mut s, 0.01, &mut now);
            s.drag_to(100.0 - i as f32, now);
        }
        // held a quarter page out for a while: 1 − 0.2723·0.246 − 0.0369
        run(&mut s, 1.0, &mut now);
        let held = s.scales.iter().find(|(k, _)| *k == 0).map(|(_, sp)| sp.x).unwrap();
        assert!((held - (1.0 - SCALE_PER_PAGE * 40.0 / SIZE[1] - SCALE_HELD)).abs() < 0.003, "{held}");
        s.release(now);
        let mut settled_at = None;
        for _ in 0..240 {
            run(&mut s, 1.0 / 120.0, &mut now);
            if settled_at.is_none() && !s.scrolling() {
                settled_at = Some(now);
            }
            if let Some(t) = settled_at {
                if now - t >= 0.22 {
                    break;
                }
            }
        }
        let l = s.look(now);
        let centre = l.pages.iter().find(|pg| pg.2.abs() < 1.0).map(|pg| pg.3).unwrap();
        assert!(centre > 0.995, "{centre}");
        assert!(l.grown > 0.9, "the clip is still out");
    }

    #[test]
    fn the_clip_grows_while_scrolling_and_springs_back_after_it_stops() {
        let mut now = 0.0;
        let mut s = Stack { count: 3, ..Default::default() };
        s.step_page(1, now);
        run(&mut s, 0.4, &mut now);
        let l = s.look(now);
        assert!(l.grown > 0.9 && l.dots_alpha > 0.9);
        run(&mut s, 2.0, &mut now);
        let l = s.look(now);
        assert!(l.grown < 0.01 && l.dots_alpha < 0.01 && (l.corner - CORNER).abs() < 0.01);
        assert!(!s.animating(now));
    }
}
