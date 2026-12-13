//! Springs with iOS parameters: `response` is the period of the undamped oscillation (s), `damping` the damping ratio
//! (UIKit `UISpringTimingParameters(dampingRatio:response:)`, SwiftUI `.spring(response:dampingFraction:)`).
//! A CASpringAnimation (mass m, stiffness k, damping c) is response 2π·√(m/k), ratio c / (2√(k·m)).

use std::f32::consts::TAU;

/// Fixed integration step: semi-implicit Euler at 0.5 ms is stable for every spring the tab bar uses
/// (the stiffest is ω ≈ 67 rad/s).
pub const STEP: f32 = 0.0005;

/// CAMediaTimingFunction easeInEaseOut, cubic-bezier (0.42, 0, 0.58, 1): progress at time fraction `t` (0…1).
pub fn ease_in_out(t: f32) -> f32 {
    let t = t.clamp(0.0, 1.0);
    // solve x(u) = t for the bezier parameter u by Newton, then y(u)
    let (x1, y1, x2, y2) = (0.42f32, 0.0f32, 0.58f32, 1.0f32);
    let bez = |u: f32, a: f32, b: f32| 3.0 * (1.0 - u) * (1.0 - u) * u * a + 3.0 * (1.0 - u) * u * u * b + u * u * u;
    let dbez = |u: f32, a: f32, b: f32| 3.0 * (1.0 - u) * (1.0 - u) * a + 6.0 * (1.0 - u) * u * (b - a) + 3.0 * u * u * (1.0 - b);
    let mut u = t;
    for _ in 0..8 {
        let d = dbez(u, x1, x2);
        if d.abs() < 1e-6 {
            break;
        }
        u = (u - (bez(u, x1, x2) - t) / d).clamp(0.0, 1.0);
    }
    bez(u, y1, y2)
}

/// A CAMediaTimingFunction / CSS cubic-bezier (x1, y1, x2, y2): progress at time fraction `t` (0…1).
pub fn cubic_bezier(x1: f32, y1: f32, x2: f32, y2: f32, t: f32) -> f32 {
    let t = t.clamp(0.0, 1.0);
    let bez = |u: f32, a: f32, b: f32| 3.0 * (1.0 - u) * (1.0 - u) * u * a + 3.0 * (1.0 - u) * u * u * b + u * u * u;
    let dbez = |u: f32, a: f32, b: f32| 3.0 * (1.0 - u) * (1.0 - u) * a + 6.0 * (1.0 - u) * u * (b - a) + 3.0 * u * u * (1.0 - b);
    let mut u = t;
    for _ in 0..8 {
        let d = dbez(u, x1, x2);
        if d.abs() < 1e-6 {
            break;
        }
        u = (u - (bez(u, x1, x2) - t) / d).clamp(0.0, 1.0);
    }
    bez(u, y1, y2)
}

/// A measured curve (time s, value) read at `t` with Catmull-Rom interpolation; returns the value and its slope (/s).
/// Before the first point it holds the first value, after the last the last.
pub fn sample_curve(table: &[(f32, f32)], t: f32) -> (f32, f32) {
    let n = table.len();
    if n == 0 {
        return (0.0, 0.0);
    }
    if t <= table[0].0 {
        return (table[0].1, 0.0);
    }
    if t >= table[n - 1].0 {
        return (table[n - 1].1, 0.0);
    }
    let i = table.iter().position(|p| p.0 > t).unwrap_or(n - 1).max(1) - 1;
    let (t1, p1) = table[i];
    let (t2, p2) = table[i + 1];
    let (t0, p0) = if i > 0 { table[i - 1] } else { (t1 - (t2 - t1), p1) };
    let (t3, p3) = if i + 2 < n { table[i + 2] } else { (t2 + (t2 - t1), p2) };
    // tangents scaled to the segment (non-uniform Catmull-Rom)
    let h = t2 - t1;
    let m1 = (p2 - p0) / (t2 - t0) * h;
    let m2 = (p3 - p1) / (t3 - t1) * h;
    let u = (t - t1) / h;
    let (u2, u3) = (u * u, u * u * u);
    let v = (2.0 * u3 - 3.0 * u2 + 1.0) * p1 + (u3 - 2.0 * u2 + u) * m1 + (-2.0 * u3 + 3.0 * u2) * p2 + (u3 - u2) * m2;
    let dv = ((6.0 * u2 - 6.0 * u) * p1 + (3.0 * u2 - 4.0 * u + 1.0) * m1 + (-6.0 * u2 + 6.0 * u) * p2 + (3.0 * u2 - 2.0 * u) * m2) / h;
    (v, dv)
}

/// Run fixed STEPs for `dt` seconds, carrying the remainder to the next frame so the integrated time equals the real
/// time on any refresh rate (rounding dt / STEP made 240 Hz animations 4 % slow and 120 Hz ones 2 % fast).
pub fn steps_for(acc: &mut f32, dt: f32) -> u32 {
    *acc += dt;
    let n = (*acc / STEP).floor().max(0.0);
    *acc -= n * STEP;
    n as u32
}

/// A target change that takes effect `delay` s from now (UIKit animations added with a delay), applied inside `step`
/// so it lands on the 0.5 ms grid rather than on the next frame.
#[derive(Clone, Copy, Debug)]
struct Pending {
    delay: f32,
    target: f32,
    v0: f32,
    omega: f32,
    zeta: f32,
}

#[derive(Clone, Copy, Debug)]
pub struct Spring {
    pub x: f32,
    pub v: f32,
    pub target: f32,
    omega: f32,
    zeta: f32,
    pending: Option<Pending>,
}

impl Spring {
    pub fn new(x: f32, response: f32, damping: f32) -> Self {
        Spring { x, v: 0.0, target: x, omega: TAU / response, zeta: damping, pending: None }
    }

    /// Change the parameters, keeping position and velocity (UIKit retargets springs the same way).
    pub fn retune(&mut self, response: f32, damping: f32) {
        self.omega = TAU / response;
        self.zeta = damping;
    }

    /// Head for `target` with these parameters `delay` s from now, adding `v0` to the velocity then (delay 0: now).
    /// Replaces any change still waiting.
    pub fn schedule(&mut self, delay: f32, target: f32, response: f32, damping: f32, v0: f32) {
        let p = Pending { delay, target, v0, omega: TAU / response, zeta: damping };
        if delay <= 0.0 {
            self.apply(p);
        } else {
            self.pending = Some(p);
        }
    }

    fn apply(&mut self, p: Pending) {
        self.target = p.target;
        self.omega = p.omega;
        self.zeta = p.zeta;
        self.v += p.v0;
        self.pending = None;
    }

    pub fn step(&mut self, dt: f32) {
        let a = self.omega * self.omega * (self.target - self.x) - 2.0 * self.zeta * self.omega * self.v;
        self.v += a * dt;
        self.x += self.v * dt;
        if let Some(mut p) = self.pending {
            p.delay -= dt;
            if p.delay <= 1e-7 {
                self.apply(p);
            } else {
                self.pending = Some(p);
            }
        }
    }

    /// At rest on its target with nothing scheduled.
    pub fn settled(&self, eps: f32) -> bool {
        self.pending.is_none() && (self.x - self.target).abs() < eps && self.v.abs() < eps * 20.0
    }
}

/// A second-order filter driven by an input u: s'' = ω²(u − s) − 2ζω s'.
#[derive(Clone, Copy, Debug, Default)]
pub struct Filter2 {
    pub s: f32,
    pub v: f32,
}

impl Filter2 {
    pub fn step(&mut self, u: f32, response: f32, damping: f32, dt: f32) {
        let w = TAU / response;
        let a = w * w * (u - self.s) - 2.0 * damping * w * self.v;
        self.v += a * dt;
        self.s += self.v * dt;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A critically damped spring with response r reaches 1 − (1 + 2π)e^(−2π) ≈ 0.986 after one response.
    #[test]
    fn critically_damped_step() {
        let mut s = Spring::new(0.0, 0.25, 1.0);
        s.target = 1.0;
        let mut t = 0.0;
        while t < 0.25 - 1e-6 {
            s.step(STEP);
            t += STEP;
        }
        let want = 1.0 - (1.0 + TAU) * (-TAU).exp();
        assert!((s.x - want).abs() < 0.005, "{} vs {}", s.x, want);
    }
}
