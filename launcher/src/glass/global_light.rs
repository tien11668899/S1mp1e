//! iOS 26's global light, turned by the cursor.
//!
//! On iOS the private LightSourceSupport framework turns one light with the device's attitude and hands the window
//! server its angle, opacity and spread (`-[CAWindowServerDisplay setGlobalLightParameters:]`); every glass highlight
//! marked global (menus, sheets, the Dock, widgets) follows it. Read from the iOS 26.6.2 dyld cache on 2026-12-10
//! (`+[LSSSettings _defaultSettings]`, `-[LSSMotionBasedProvider _update:timestamp:]`,
//! `-[LSSMotionBasedLightSource updateTargetDirectionWithOrientation:goToRest:timestamp:]`,
//! `-[LSSRotationAccumulator update:]`, `_LSSCAParamsMake`), the same port as the game's `GlobalLight.java`.
//!
//! A desktop has no attitude sensor: the cursor turns a virtual device instead (one window height = a 45° tilt, our
//! choice). Everything else is iOS's own:
//! - the light sits 18° off the screen normal at azimuth −108° (lightDefaultAltitude / Azimuth): device-frame
//!   direction (0.0955, −0.2939, −0.9511), a screen angle of 72° at rest;
//! - it is pinned to an anchor attitude; at rest the anchor follows the device (the highlight stays put), once the
//!   device moves the anchor stays, so turning makes the highlight run round the glass;
//! - motion level: the angle between successive screen normals per 1/30 s update, minus a 0.001 noise floor, capped
//!   at 0.2, summed over the last 90 updates (3 s); the light follows above 0.2 and rests below 0.1
//!   (motion_orientationActivate / DeactivateThreshold);
//! - states: 4 settled, 0 free (the normal 12.5° away for 10 s or 25° for 5 s starts a reset), 1 fading out, 2 / 3
//!   fading in after the swap; a reset fades over 1.5 s with u (8 − 16 u), u = (p − 0.5)², and moves the anchor to the
//!   device halfway, while dark;
//! - window-server parameters: t = clamp(|d.xy| / sin 18°, 0, 1); angle = atan2(−d.y, d.x); opacity =
//!   intensity · (1 − (1 − t)²); spread = π/4 + 3π/4 · (1 − t)⁶. A global highlight adds the angle + π/2 to its key /
//!   fill angles, takes the spread and multiplies its colour by the opacity (`CA::OGL::SDFNode::apply`).

use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::time::Instant;

const AZIMUTH_DEG: f64 = -108.0;
const ALTITUDE_DEG: f64 = 18.0;
const RESET_SMALL_DEG: f64 = 12.5;
const RESET_LARGE_DEG: f64 = 25.0;
const RESET_TIMEOUT_SMALL: f64 = 10.0;
const RESET_TIMEOUT_LARGE: f64 = 5.0;
const FADE: f64 = 1.5;
const ACTIVATE: f64 = 0.2;
const DEACTIVATE: f64 = 0.1;
const MAX_DELTA: f64 = 0.2;
const NOISE_FLOOR: f64 = 0.001;
const TICK: f64 = 1.0 / 30.0;
const WINDOW: usize = 90;
/// The anchor counts as the device when every quaternion component is this close.
const SAME: f64 = 1.0e-4;
/// Cursor travel of one window height = this tilt (degrees).
const CURSOR_TILT_DEG: f64 = 45.0;
/// Nothing drawn for this long: iOS re-anchors after an update gap of 1 s or more.
const GAP: f64 = 1.0;

/// A unit quaternion (x, y, z, w).
#[derive(Clone, Copy, Debug, PartialEq)]
struct Quat {
    x: f64,
    y: f64,
    z: f64,
    w: f64,
}

impl Quat {
    const IDENTITY: Quat = Quat { x: 0.0, y: 0.0, z: 0.0, w: 1.0 };

    fn axis_angle(axis: [f64; 3], angle: f64) -> Quat {
        let (s, c) = (angle * 0.5).sin_cos();
        Quat { x: axis[0] * s, y: axis[1] * s, z: axis[2] * s, w: c }
    }

    /// Hamilton product: `self` applied after `b`.
    fn mul(self, b: Quat) -> Quat {
        Quat {
            x: self.w * b.x + self.x * b.w + self.y * b.z - self.z * b.y,
            y: self.w * b.y - self.x * b.z + self.y * b.w + self.z * b.x,
            z: self.w * b.z + self.x * b.y - self.y * b.x + self.z * b.w,
            w: self.w * b.w - self.x * b.x - self.y * b.y - self.z * b.z,
        }
    }

    fn conj(self) -> Quat {
        Quat { x: -self.x, y: -self.y, z: -self.z, w: self.w }
    }

    fn normalized(self) -> Quat {
        let l = (self.x * self.x + self.y * self.y + self.z * self.z + self.w * self.w).sqrt();
        if l < 1e-12 {
            Quat::IDENTITY
        } else {
            Quat { x: self.x / l, y: self.y / l, z: self.z / l, w: self.w / l }
        }
    }

    fn rotate(self, v: [f64; 3]) -> [f64; 3] {
        let q = [self.x, self.y, self.z];
        let t = cross(q, v).map(|c| c * 2.0);
        let u = cross(q, t);
        [v[0] + self.w * t[0] + u[0], v[1] + self.w * t[1] + u[1], v[2] + self.w * t[2] + u[2]]
    }

    fn same(self, b: Quat) -> bool {
        (self.x - b.x).abs() < SAME && (self.y - b.y).abs() < SAME && (self.z - b.z).abs() < SAME && (self.w - b.w).abs() < SAME
    }
}

fn cross(a: [f64; 3], b: [f64; 3]) -> [f64; 3] {
    [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]]
}

fn dot(a: [f64; 3], b: [f64; 3]) -> f64 {
    a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

/// The light in the device frame at rest: (0, 0, −1) turned by the altitude about y, then by −azimuth about z.
fn local_direction() -> [f64; 3] {
    let q = Quat::axis_angle([0.0, 0.0, 1.0], -AZIMUTH_DEG.to_radians()).mul(Quat::axis_angle([0.0, 1.0, 0.0], ALTITUDE_DEG.to_radians()));
    q.rotate([0.0, 0.0, -1.0])
}

/// The window server's parameters this frame: angle (rad, screen y down), opacity, cos(spread).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Params {
    pub angle: f32,
    pub opacity: f32,
    pub cos_spread: f32,
}

static ANGLE: AtomicU32 = AtomicU32::new(0);
static OPACITY: AtomicU32 = AtomicU32::new(0);
static COS_SPREAD: AtomicU32 = AtomicU32::new(0);
static PUBLISHED: AtomicBool = AtomicBool::new(false);
static USED: AtomicBool = AtomicBool::new(false);

/// This frame's light (the resting light until the first update).
pub fn current() -> Params {
    if !PUBLISHED.load(Ordering::Relaxed) {
        return GlobalLight::default().params();
    }
    Params {
        angle: f32::from_bits(ANGLE.load(Ordering::Relaxed)),
        opacity: f32::from_bits(OPACITY.load(Ordering::Relaxed)),
        cos_spread: f32::from_bits(COS_SPREAD.load(Ordering::Relaxed)),
    }
}

fn publish(p: Params) {
    ANGLE.store(p.angle.to_bits(), Ordering::Relaxed);
    OPACITY.store(p.opacity.to_bits(), Ordering::Relaxed);
    COS_SPREAD.store(p.cos_spread.to_bits(), Ordering::Relaxed);
    PUBLISHED.store(true, Ordering::Relaxed);
}

/// A frame starts: nothing has used the light yet.
pub fn begin_frame() {
    USED.store(false, Ordering::Relaxed);
}

/// A globally lit element was drawn this frame (`Material::to_gpu`).
pub fn mark_used() {
    USED.store(true, Ordering::Relaxed);
}

/// Did the last frame draw anything lit by the global light? (Only then does a moving light keep the window drawing.)
pub fn used() -> bool {
    USED.load(Ordering::Relaxed)
}

/// LightSourceSupport's motion-based light, on a virtual device turned by the cursor.
#[derive(Clone, Debug)]
pub struct GlobalLight {
    att: Quat,
    anchor: Quat,
    prev_normal: [f64; 3],
    ring: [f64; WINDOW],
    ring_pos: usize,
    motion: f64,
    state: u8,
    elapsed: f64,
    intensity: f64,
    in_motion: bool,
    tick_acc: f64,
    cursor0: Option<[f64; 2]>,
    last_wall: Option<Instant>,
}

impl Default for GlobalLight {
    fn default() -> Self {
        GlobalLight {
            att: Quat::IDENTITY,
            anchor: Quat::IDENTITY,
            prev_normal: [0.0, 0.0, 1.0],
            ring: [0.0; WINDOW],
            ring_pos: 0,
            motion: 0.0,
            state: 4,
            elapsed: 0.0,
            intensity: 1.0,
            in_motion: false,
            tick_acc: 0.0,
            cursor0: None,
            last_wall: None,
        }
    }
}

impl GlobalLight {
    /// The cursor (pt, window coordinates) turns the virtual device the way a mouse turns a camera: right = yaw right,
    /// down = pitch down, one window height = 45°.
    pub fn cursor(&mut self, pt: [f32; 2], window_height: f32) {
        let p = [f64::from(pt[0]), f64::from(pt[1])];
        let c0 = *self.cursor0.get_or_insert(p);
        let k = CURSOR_TILT_DEG.to_radians() / f64::from(window_height).max(1.0);
        let yaw = (p[0] - c0[0]) * k;
        let pitch = (p[1] - c0[1]) * k;
        self.att = Quat::axis_angle([0.0, 1.0, 0.0], -yaw).mul(Quat::axis_angle([1.0, 0.0, 0.0], -pitch)).normalized();
    }

    /// Steps the light by `dt` seconds (iOS updates it 30 times a second) and publishes this frame's parameters.
    pub fn advance(&mut self, dt: f32) {
        let now = Instant::now();
        if self.last_wall.is_some_and(|t| now.duration_since(t).as_secs_f64() >= GAP) {
            self.settle();
        }
        self.last_wall = Some(now);
        self.tick_acc += f64::from(dt.max(0.0));
        let mut n = 0;
        while self.tick_acc >= TICK && n < 8 {
            self.tick_acc -= TICK;
            self.tick();
            n += 1;
        }
        if self.tick_acc >= TICK {
            self.tick_acc = 0.0;
        }
        publish(self.params());
    }

    /// Settled on the device (Reduce Motion, or after a long gap): the highlight sits where a still iPhone keeps it.
    pub fn settle(&mut self) {
        self.anchor = self.att;
        self.prev_normal = self.att.rotate([0.0, 0.0, 1.0]);
        self.ring = [0.0; WINDOW];
        self.motion = 0.0;
        self.in_motion = false;
        self.state = 4;
        self.elapsed = 0.0;
        self.intensity = 1.0;
        publish(self.params());
    }

    /// Still moving, fading or counting down (keep drawing while something lit by it is on screen).
    pub fn animating(&self) -> bool {
        self.state != 4 || self.in_motion || self.motion > 0.0 || self.intensity < 1.0 - 1e-6
    }

    /// One 1/30 s update (`-[LSSMotionBasedProvider _update:timestamp:]`, light feature, no pausing).
    fn tick(&mut self) {
        let n = self.att.rotate([0.0, 0.0, 1.0]);
        let a = dot(n, self.prev_normal).clamp(-1.0, 1.0).acos();
        self.prev_normal = n;
        self.ring[self.ring_pos] = (a - NOISE_FLOOR).clamp(0.0, MAX_DELTA);
        self.ring_pos = (self.ring_pos + 1) % WINDOW;
        self.motion = self.ring.iter().sum();
        if !self.in_motion && self.motion > ACTIVATE {
            self.in_motion = true;
        } else if self.in_motion && self.motion < DEACTIVATE {
            self.in_motion = false;
        }
        self.step(!self.in_motion, TICK);
    }

    /// `-[LSSMotionBasedLightSource updateTargetDirectionWithOrientation:goToRest:timestamp:]`.
    fn step(&mut self, go_to_rest: bool, dt: f64) {
        match self.state {
            4 => {
                if go_to_rest {
                    self.anchor = self.att;
                } else {
                    self.state = 0;
                    self.elapsed = 0.0;
                }
            }
            0 => {
                if go_to_rest {
                    self.elapsed = 0.0;
                    self.state = if self.anchor.same(self.att) { 4 } else { 1 };
                } else {
                    let c = dot(self.anchor.rotate([0.0, 0.0, 1.0]), self.att.rotate([0.0, 0.0, 1.0]));
                    self.elapsed = if c < RESET_SMALL_DEG.to_radians().cos() { self.elapsed + dt } else { 0.0 };
                    let timeout = if c < RESET_LARGE_DEG.to_radians().cos() { RESET_TIMEOUT_LARGE } else { RESET_TIMEOUT_SMALL };
                    if self.elapsed >= timeout {
                        self.elapsed = 0.0;
                        self.state = 1;
                    }
                }
            }
            3 => {
                self.anchor = self.att;
                if !go_to_rest {
                    self.state = 2;
                }
                self.fade(go_to_rest, dt);
            }
            _ => self.fade(go_to_rest, dt),
        }
    }

    fn fade(&mut self, go_to_rest: bool, dt: f64) {
        self.elapsed += dt;
        let p = self.elapsed / FADE;
        self.intensity = if p >= 1.0 {
            1.0
        } else if p <= 0.0 {
            0.0
        } else {
            let s = f64::from(p as f32) - 0.5;
            let u = s * s;
            u * (8.0 - 16.0 * u)
        };
        if p > 0.5 && self.state == 1 {
            // halfway, while dark: the light moves back to its place on the device
            self.anchor = self.att;
            self.state = if go_to_rest { 3 } else { 2 };
            return;
        }
        if p >= 1.0 {
            self.state = if self.state == 3 { 4 } else { 0 };
        }
    }

    /// `_LSSCAParamsMake` on the direction the screen sees now.
    pub fn params(&self) -> Params {
        let world = self.anchor.rotate(local_direction());
        let d = self.att.conj().rotate(world);
        let angle = if d[0].abs() < 1e-6 && d[1].abs() < 1e-6 { 0.0 } else { (-d[1]).atan2(d[0]) };
        let t = ((d[0] * d[0] + d[1] * d[1]).sqrt() / ALTITUDE_DEG.to_radians().sin()).clamp(0.0, 1.0);
        let u = 1.0 - t;
        let u2 = u * u;
        let spread = std::f64::consts::FRAC_PI_4 + 3.0 * std::f64::consts::FRAC_PI_4 * u2 * u2 * u2;
        Params { angle: angle as f32, opacity: (self.intensity * (1.0 - u2)) as f32, cos_spread: spread.cos() as f32 }
    }

    /// For tests and the SEQ log: state, motion level, following, intensity.
    pub fn debug(&self) -> (u8, f64, bool, f64) {
        (self.state, self.motion, self.in_motion, self.intensity)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn deg(r: f32) -> f32 {
        r.to_degrees()
    }

    #[test]
    fn rests_where_ios_keeps_it() {
        let d = local_direction();
        assert!((d[0] - 0.0955).abs() < 1e-3 && (d[1] + 0.2939).abs() < 1e-3 && (d[2] + 0.9511).abs() < 1e-3, "{d:?}");
        let p = GlobalLight::default().params();
        assert!((deg(p.angle) - 72.0).abs() < 0.05, "{p:?}");
        assert!((p.opacity - 1.0).abs() < 1e-6);
        assert!((p.cos_spread - std::f32::consts::FRAC_PI_4.cos()).abs() < 1e-6);
    }

    #[test]
    fn a_cursor_sweep_turns_the_light_and_it_comes_back() {
        let mut l = GlobalLight::default();
        let h = 900.0;
        l.cursor([600.0, 450.0], h);
        l.advance(1.0 / 120.0);
        // sweep right 600 pt over 0.5 s (30° of virtual tilt)
        for i in 0..60 {
            l.cursor([600.0 + 10.0 * i as f32, 450.0], h);
            l.advance(1.0 / 120.0);
        }
        let moved = l.params();
        assert!(l.debug().2, "following after the sweep: {:?}", l.debug());
        assert!((deg(moved.angle) - 72.0).abs() > 10.0, "the highlight turned: {moved:?}");
        // still: about 3 s for the motion window to drain, 1.5 s of fade
        for _ in 0..(120 * 6) {
            l.advance(1.0 / 120.0);
        }
        let back = l.params();
        assert_eq!(l.debug().0, 4, "settled again");
        assert!((deg(back.angle) - 72.0).abs() < 0.05 && (back.opacity - 1.0).abs() < 1e-6, "{back:?}");
        assert!(!l.animating());
    }

    #[test]
    fn small_moves_do_not_detach_the_light() {
        let mut l = GlobalLight::default();
        let h = 900.0;
        // 100 pt (5° of tilt) within a second: below the 0.2 rad motion level
        for i in 0..120 {
            l.cursor([500.0 + i as f32 * 100.0 / 120.0, 450.0], h);
            l.advance(1.0 / 120.0);
        }
        assert!(!l.debug().2, "{:?}", l.debug());
        // the resting anchor follows at iOS's 30 Hz, so it may trail the cursor by a few frames (a fraction of a degree)
        let p = l.params();
        assert!((deg(p.angle) - 72.0).abs() < 1.0, "{p:?}");
    }

    #[test]
    fn the_reset_fade_goes_dark_halfway() {
        let mut l = GlobalLight { state: 1, elapsed: 0.0, ..Default::default() };
        let mut darkest = 1.0f64;
        for _ in 0..45 {
            l.fade(false, TICK);
            darkest = darkest.min(l.intensity);
        }
        assert!(darkest < 0.05, "{darkest}");
        assert_eq!(l.state, 0, "faded back in and free again");
        assert!((l.intensity - 1.0).abs() < 1e-9);
    }
}
