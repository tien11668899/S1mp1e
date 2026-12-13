//! The account page's look: the active account's skin on the 3D model (skin3d.rs), turned by dragging it the way a
//! scroll view's content moves — sideways it turns round and round and coasts on after a flick, slowing by UIKit's
//! deceleration; up and down it tilts within a range and past it follows UIScrollView's rubber band, springing back
//! when let go — and the editor that pastes pictures onto the model's parts (core::skin_edit), with undo.

use crate::core::skin_edit::{self as edit, Part, Paste};
use crate::motion::{Spring, STEP};
use image::RgbaImage;
use std::collections::{HashMap, VecDeque};
use std::sync::Arc;

/// UIKit's deceleration per millisecond: read in the user's iOS, every SBFFluidBehaviorSettings in SpringBoard has
/// `_deceleration` 0.998 (rW2, rW6) — UIScrollView's normal rate. A flicked model coasts on and slows by it.
pub const DECELERATION: f32 = 0.998;
/// UIScrollView's rubber band past an end: (1 − 1 / (x · 0.55 / d + 1)) · d.
const RUBBER_C: f32 = 0.55;
/// The tilt's free range (radians: from a little below to well above) and the rubber band's dimension past it.
pub const PITCH_MIN: f32 = -0.35;
pub const PITCH_MAX: f32 = 0.7;
const PITCH_RUBBER: f32 = 0.35;
/// Let go past the range, the tilt springs back the way a slider's knob does past its end (iOS lab rL4: critically
/// damped, response 0.4), carrying the finger's speed.
const BOUNCE: (f32, f32) = super::style::slider::RETURN;
/// A tap beside the model brings it back to rest on UIKit's default spring.
const HOME: (f32, f32) = super::style::spring::DEFAULT;
/// The resting turn and tilt: three-quarters toward the viewer's right, seen a little from above.
pub const REST_YAW: f32 = 0.42;
pub const REST_PITCH: f32 = 0.14;
/// Below this speed (radians a second) a coasting turn stops.
const STOP: f32 = 0.02;
/// A press that moves less than this (pt) is a tap; past it the drag starts from where the finger is then (UIKit's
/// pan does not jump by the distance it waited for).
const TAP_SLOP: f32 = 8.0;
/// Fastest coasting turn (radians a second).
const MAX_SPEED: f32 = 4.0 * std::f32::consts::PI;
/// The finger's speed is taken over its last this-long (s); held still longer before letting go, there is none.
const VELOCITY_WINDOW: f32 = 0.08;
/// Changes kept for undo.
const HISTORY: usize = 30;
/// The point this many texels from the axis follows the finger exactly: turning by one radian per (GRIP × a texel's
/// length) of drag.
const GRIP: f32 = 6.0;

struct Drag {
    start: [f32; 2],
    yaw0: f32,
    /// the tilt where the finger took it, before the rubber band
    pitch0: f32,
    moved: bool,
    samples: VecDeque<(f32, [f32; 2])>,
}

pub struct SkinEditor {
    /// the skins the core sent, by account: PNG bytes, slim
    pngs: HashMap<String, (Arc<Vec<u8>>, bool)>,
    /// the account on show, its skin as the game draws it and its arms
    pub account: Option<String>,
    pub base: Option<Arc<RgbaImage>>,
    pub base_slim: bool,
    /// the skin with the player's changes (none yet: the account's own)
    pub edited: Option<Arc<RgbaImage>>,
    /// the arms the player picked (none: the account's)
    pub slim_choice: Option<bool>,
    /// what to step back to: the skin and the arms before each change
    history: Vec<(Option<Arc<RgbaImage>>, Option<bool>)>,
    /// bumped by every change (the GPU's copy of the skin follows it)
    pub generation: u64,
    pub part: Part,
    /// pictures go onto the part's outer layer
    pub outer: bool,
    /// the model shows the outer layer
    pub show_outer: bool,
    pub paste: Paste,
    pub yaw: f32,
    yaw_v: f32,
    yaw_home: Option<Spring>,
    pub pitch: f32,
    pitch_v: f32,
    pitch_back: Option<Spring>,
    drag: Option<Drag>,
    /// the model's view as last drawn (pt)
    pub rect: [f32; 4],
    /// the last picture pasted (its file name), for the drop overlay and notices
    pub last_picture: Option<String>,
    /// when the account on show was first shown (s): with no skin long after, the blank figure stands in
    pub shown_at: f32,
}

impl Default for SkinEditor {
    fn default() -> Self {
        SkinEditor {
            pngs: HashMap::new(),
            account: None,
            base: None,
            base_slim: false,
            edited: None,
            slim_choice: None,
            history: Vec::new(),
            generation: 1,
            part: Part::Head,
            outer: false,
            show_outer: true,
            paste: Paste::Every,
            yaw: REST_YAW,
            yaw_v: 0.0,
            yaw_home: None,
            pitch: REST_PITCH,
            pitch_v: 0.0,
            pitch_back: None,
            drag: None,
            rect: [0.0, 0.0, 1.0, 1.0],
            last_picture: None,
            shown_at: 0.0,
        }
    }
}

/// UIScrollView's rubber band past the tilt's range.
fn band(raw: f32) -> f32 {
    let c = raw.clamp(PITCH_MIN, PITCH_MAX);
    let past = raw - c;
    c + past.signum() * (1.0 - 1.0 / (past.abs() * RUBBER_C / PITCH_RUBBER + 1.0)) * PITCH_RUBBER
}

/// The rubber band undone: where the finger would be for a tilt drawn at `shown`.
fn unband(shown: f32) -> f32 {
    let c = shown.clamp(PITCH_MIN, PITCH_MAX);
    let over = ((shown - c).abs() / PITCH_RUBBER).min(0.95);
    c + (shown - c).signum() * (1.0 / (1.0 - over) - 1.0) * PITCH_RUBBER / RUBBER_C
}

impl SkinEditor {
    /// The skin shown: the player's changes, or the account's own.
    pub fn texture(&self) -> Option<Arc<RgbaImage>> {
        self.edited.clone().or_else(|| self.base.clone())
    }

    /// The arms shown: the player's pick, or the account's.
    pub fn slim(&self) -> bool {
        self.slim_choice.unwrap_or(self.base_slim)
    }

    /// Something differs from the account's own skin.
    pub fn changed(&self) -> bool {
        self.edited.is_some() || self.slim_choice.is_some_and(|s| s != self.base_slim)
    }

    pub fn can_undo(&self) -> bool {
        !self.history.is_empty()
    }

    /// A skin came from the core for account `id` (kept; shown at once when that account is on show).
    pub fn received(&mut self, id: String, png: Arc<Vec<u8>>, slim: bool) {
        let shown = self.account.as_deref() == Some(id.as_str());
        self.pngs.insert(id.clone(), (png, slim));
        if shown {
            self.load(&id);
        }
    }

    /// Show account `id`: another account starts over, the same one keeps the player's changes.
    pub fn show(&mut self, id: &str, now: f32) {
        if self.account.as_deref() != Some(id) {
            self.account = Some(id.to_string());
            self.shown_at = now;
            self.base = None;
            self.edited = None;
            self.slim_choice = None;
            self.history.clear();
            self.generation += 1;
        }
        if self.base.is_none() {
            self.load(id);
        }
    }

    /// No skin came for the account on show: the editor's own blank figure stands in (never one of Mojang's skins).
    pub fn use_blank(&mut self) {
        if self.base.is_none() {
            self.base = Some(Arc::new(edit::blank()));
            self.base_slim = false;
            self.generation += 1;
        }
    }

    fn load(&mut self, id: &str) {
        let Some((png, slim)) = self.pngs.get(id).cloned() else { return };
        let Ok((img, _)) = edit::read_skin(&png) else { return };
        if self.base.as_ref().is_some_and(|b| b.as_raw() == img.as_raw()) && self.base_slim == slim {
            return;
        }
        // what the player made came back as the account's skin (it was just uploaded): no change is left
        if self.edited.as_ref().is_some_and(|e| e.as_raw() == img.as_raw()) && self.slim() == slim {
            self.edited = None;
            self.slim_choice = None;
            self.history.clear();
        }
        self.base = Some(Arc::new(img));
        self.base_slim = slim;
        if self.slim_choice == Some(slim) {
            self.slim_choice = None;
        }
        self.generation += 1;
    }

    fn remember(&mut self) {
        self.history.push((self.edited.clone(), self.slim_choice));
        if self.history.len() > HISTORY {
            self.history.remove(0);
        }
    }

    /// Keep `img` as the skin now (back to the account's own: no change).
    fn commit(&mut self, img: RgbaImage) {
        self.edited = if self.base.as_ref().is_some_and(|b| b.as_raw() == img.as_raw()) { None } else { Some(Arc::new(img)) };
        self.generation += 1;
    }

    /// Paste a picture onto the chosen part; a skin file gives its own part (both layers). What was done, for a notice.
    pub fn apply(&mut self, pic: &edit::Picture) -> Option<String> {
        let mut img = (*self.texture()?).clone();
        self.remember();
        let part = self.part;
        let msg = match &pic.skin {
            Some((s, _)) => {
                edit::copy_part(&mut img, s, part);
                format!("{}和{}換成這個外觀的", part.name(), part.outer_name())
            }
            None => {
                edit::paste(&mut img, part, self.outer, self.slim(), &pic.img, self.paste);
                let what = if self.outer { part.outer_name() } else { part.name() };
                format!("圖片貼到了{what}的{}", self.paste.name())
            }
        };
        self.commit(img);
        Some(msg)
    }

    /// Clear the chosen part's outer layer. False when it had none.
    pub fn clear_outer(&mut self) -> bool {
        let Some(t) = self.texture() else { return false };
        if !edit::has_outer(&t, self.part, self.slim()) {
            return false;
        }
        let mut img = (*t).clone();
        self.remember();
        edit::clear_outer(&mut img, self.part);
        self.commit(img);
        true
    }

    /// A whole skin file in place of the one shown (its arms with it).
    pub fn load_whole(&mut self, skin: RgbaImage, slim: bool) {
        self.remember();
        self.slim_choice = (slim != self.base_slim).then_some(slim);
        self.commit(skin);
    }

    pub fn set_slim(&mut self, slim: bool) {
        if slim == self.slim() {
            return;
        }
        self.remember();
        self.slim_choice = (slim != self.base_slim).then_some(slim);
        self.generation += 1;
    }

    /// Step back one change. False when there was none.
    pub fn undo(&mut self) -> bool {
        let Some((img, slim)) = self.history.pop() else { return false };
        self.edited = img;
        self.slim_choice = slim;
        self.generation += 1;
        true
    }

    /// Back to the account's own skin (a step undo can take back).
    pub fn reset(&mut self) {
        if !self.changed() {
            return;
        }
        self.remember();
        self.edited = None;
        self.slim_choice = None;
        self.generation += 1;
    }

    /// The skin shown as a PNG file's bytes.
    pub fn png(&self) -> Option<Vec<u8>> {
        edit::encode_png(self.texture()?.as_ref()).ok()
    }

    /// How the model stands this frame (`highlight`: a part lit, how much).
    pub fn pose(&self, highlight: Option<(u8, f32)>) -> crate::skin3d::Pose {
        crate::skin3d::Pose { yaw: self.yaw, pitch: self.pitch, slim: self.slim(), outer: self.show_outer, highlight }
    }

    // ------------------------------------------------------------- turning

    pub fn dragging(&self) -> bool {
        self.drag.is_some()
    }

    /// Radians of turn per point of drag at the model's current size.
    fn grip(&self) -> f32 {
        let texel = crate::skin3d::texel([self.rect[2].max(1.0), self.rect[3].max(1.0)]);
        1.0 / (GRIP * texel).max(1e-3)
    }

    /// The finger is down on the model: whatever it was doing stops where it is (a touch stops a scroll view).
    pub fn press(&mut self, pt: [f32; 2], now: f32) {
        if let Some(s) = self.yaw_home.take() {
            self.yaw = s.x;
        }
        if let Some(s) = self.pitch_back.take() {
            self.pitch = s.x;
        }
        self.yaw_v = 0.0;
        self.pitch_v = 0.0;
        self.drag = Some(Drag { start: pt, yaw0: self.yaw, pitch0: unband(self.pitch), moved: false, samples: VecDeque::from([(now, pt)]) });
    }

    pub fn drag_to(&mut self, pt: [f32; 2], now: f32) {
        let k = self.grip();
        let (yaw, pitch) = (self.yaw, self.pitch);
        let Some(d) = &mut self.drag else { return };
        if !d.moved {
            if (pt[0] - d.start[0]).hypot(pt[1] - d.start[1]) < TAP_SLOP {
                return;
            }
            d.moved = true;
            d.start = pt;
            d.yaw0 = yaw;
            d.pitch0 = unband(pitch);
        }
        self.yaw = d.yaw0 + (pt[0] - d.start[0]) * k;
        self.pitch = band(d.pitch0 + (pt[1] - d.start[1]) * k);
        d.samples.push_back((now, pt));
        while d.samples.len() > 2 && now - d.samples[0].0 > VELOCITY_WINDOW * 2.0 {
            d.samples.pop_front();
        }
    }

    /// The finger is up: a flick coasts on, a tilt past its range springs back. Some(point) when it was a tap there.
    pub fn release(&mut self, pt: [f32; 2], now: f32) -> Option<[f32; 2]> {
        let k = self.grip();
        let d = self.drag.take()?;
        if !d.moved {
            return Some(pt);
        }
        // the finger's speed over its last movement (UIPanGestureRecognizer's velocity: the recent touches)
        let first = d.samples.iter().find(|(t, _)| now - t <= VELOCITY_WINDOW);
        let v = match (first, d.samples.back()) {
            (Some((t0, p0)), Some((t1, p1))) if t1 - t0 > 1e-3 && now - t1 < 0.05 => [(p1[0] - p0[0]) / (t1 - t0), (p1[1] - p0[1]) / (t1 - t0)],
            _ => [0.0, 0.0],
        };
        self.yaw_v = (v[0] * k).clamp(-MAX_SPEED, MAX_SPEED);
        let pv = (v[1] * k).clamp(-MAX_SPEED, MAX_SPEED);
        if (PITCH_MIN..=PITCH_MAX).contains(&self.pitch) {
            self.pitch_v = pv;
        } else {
            self.bounce(pv * 0.5);
        }
        None
    }

    /// The tilt back inside its range, from where it is, carrying `v`.
    fn bounce(&mut self, v: f32) {
        let mut s = Spring::new(self.pitch, BOUNCE.0, BOUNCE.1);
        s.target = self.pitch.clamp(PITCH_MIN, PITCH_MAX);
        s.v = v;
        self.pitch_v = 0.0;
        self.pitch_back = Some(s);
    }

    /// Back to the resting turn (the nearest whole turn of it) and tilt.
    pub fn go_home(&mut self) {
        let tau = std::f32::consts::TAU;
        let mut y = Spring::new(self.yaw, HOME.0, HOME.1);
        y.target = REST_YAW + ((self.yaw - REST_YAW) / tau).round() * tau;
        y.v = self.yaw_v;
        self.yaw_v = 0.0;
        self.yaw_home = Some(y);
        let mut p = Spring::new(self.pitch, HOME.0, HOME.1);
        p.target = REST_PITCH;
        p.v = self.pitch_v;
        self.pitch_v = 0.0;
        self.pitch_back = Some(p);
    }

    pub fn advance(&mut self, dt: f32, steps: u32, reduce: bool) {
        if self.drag.is_some() {
            return;
        }
        let decay = DECELERATION.powf(dt * 1000.0);
        let run = |s: &mut Spring| {
            if reduce {
                s.x = s.target;
                s.v = 0.0;
            } else {
                for _ in 0..steps {
                    s.step(STEP);
                }
            }
        };
        if let Some(s) = &mut self.yaw_home {
            run(s);
            self.yaw = s.x;
            if s.settled(1e-4) {
                self.yaw = s.target;
                self.yaw_home = None;
            }
        } else {
            if self.yaw_v.abs() > STOP {
                self.yaw += self.yaw_v * dt;
                self.yaw_v *= decay;
            } else {
                self.yaw_v = 0.0;
            }
            // whole turns do not matter: keep the number small
            let tau = std::f32::consts::TAU;
            self.yaw = (self.yaw + std::f32::consts::PI).rem_euclid(tau) - std::f32::consts::PI;
        }
        if let Some(s) = &mut self.pitch_back {
            run(s);
            self.pitch = s.x;
            if s.settled(1e-4) {
                self.pitch = s.target;
                self.pitch_back = None;
            }
        } else if self.pitch_v.abs() > STOP {
            self.pitch += self.pitch_v * dt;
            self.pitch_v *= decay;
            // coasting into an end: the scroll view's bounce
            if !(PITCH_MIN..=PITCH_MAX).contains(&self.pitch) {
                let v = self.pitch_v;
                self.bounce(v);
            }
        } else {
            self.pitch_v = 0.0;
        }
    }

    /// Turned or tilted away from the resting pose (the button that brings it back shows).
    pub fn away(&self) -> bool {
        let tau = std::f32::consts::TAU;
        let dy = (self.yaw - REST_YAW + std::f32::consts::PI).rem_euclid(tau) - std::f32::consts::PI;
        let target_home = self.yaw_home.is_some() && self.pitch_back.as_ref().is_some_and(|s| (s.target - REST_PITCH).abs() < 1e-4);
        !target_home && (dy.abs() > 0.06 || (self.pitch - REST_PITCH).abs() > 0.06)
    }

    pub fn animating(&self) -> bool {
        self.drag.is_some() || self.yaw_v != 0.0 || self.pitch_v != 0.0 || self.yaw_home.is_some() || self.pitch_back.is_some()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn run(s: &mut SkinEditor, secs: f32) {
        let mut acc = 0.0;
        for _ in 0..(secs * 120.0) as u32 {
            let steps = crate::motion::steps_for(&mut acc, 1.0 / 120.0);
            s.advance(1.0 / 120.0, steps, false);
        }
    }

    /// Dragged sideways the model turns with the finger (nothing before the tap slop, no jump after it); flicked, it
    /// coasts on and slows by 0.998 a millisecond until it stops; a tap is reported as one.
    #[test]
    fn a_flick_coasts_and_slows_like_a_scroll_view() {
        let mut s = SkinEditor { rect: [0.0, 0.0, 600.0, 340.0], ..Default::default() };
        let y0 = s.yaw;
        s.press([300.0, 170.0], 0.0);
        s.drag_to([305.0, 170.0], 0.01);
        assert_eq!(s.yaw, y0, "inside the tap slop nothing turns");
        s.drag_to([310.0, 170.0], 0.02);
        assert!((s.yaw - y0).abs() < 1e-6, "the drag starts where the finger is once it counts");
        for i in 1..=10 {
            s.drag_to([310.0 + 3.0 * i as f32, 170.0], 0.02 + 0.01 * i as f32);
        }
        let turned = s.yaw - y0;
        assert!((turned - 30.0 * s.grip()).abs() < 1e-4, "30 pt turned it {turned}");
        assert!(s.release([340.0, 170.0], 0.125).is_none());
        let at_release = s.yaw;
        run(&mut s, 0.1);
        let early = s.yaw - at_release;
        run(&mut s, 4.0);
        assert!(!s.animating(), "it stops");
        let total = (s.yaw - at_release).rem_euclid(std::f32::consts::TAU);
        // v · τ with τ = −1 / ln(0.998) ms = 0.4995 s: the coast is about half a second's worth of the flick's speed
        let v = 300.0 * s.grip();
        assert!(v < MAX_SPEED && v * 0.4995 < std::f32::consts::TAU);
        assert!(early > 0.0 && (total - v * 0.4995).abs() < 0.2, "coasted {total} for {v} rad/s");
        // a tap
        s.press([100.0, 100.0], 5.0);
        assert_eq!(s.release([102.0, 101.0], 5.05), Some([102.0, 101.0]));
        assert!(!s.animating());
    }

    /// Up and down it tilts freely inside its range and past it follows the rubber band; let go there it springs back
    /// into the range; a tap beside it goes home.
    #[test]
    fn the_tilt_bands_and_springs_back() {
        let mut s = SkinEditor { rect: [0.0, 0.0, 600.0, 340.0], ..Default::default() };
        s.press([300.0, 100.0], 0.0);
        s.drag_to([300.0, 120.0], 0.02);
        for i in 1..=40 {
            s.drag_to([300.0, 120.0 + 20.0 * i as f32], 0.02 + 0.02 * i as f32);
        }
        assert!(s.pitch > PITCH_MAX && s.pitch < PITCH_MAX + PITCH_RUBBER, "rubber band: {}", s.pitch);
        // hold still, then let go: it springs back to the end of the range
        s.drag_to([300.0, 920.0], 1.0);
        assert!(s.release([300.0, 920.0], 1.2).is_none());
        run(&mut s, 1.5);
        assert!((s.pitch - PITCH_MAX).abs() < 1e-3 && !s.animating(), "{}", s.pitch);
        s.go_home();
        run(&mut s, 2.0);
        assert!((s.pitch - REST_PITCH).abs() < 1e-3 && (s.yaw - REST_YAW).abs() < 1e-3);
        // band and unband agree
        for x in [-1.2f32, -0.4, 0.0, 0.5, 0.9, 1.6] {
            assert!((unband(band(x)) - x).abs() < 1e-3, "{x}");
        }
    }

    /// Pictures change the shown skin, undo steps back, reset goes to the account's skin, and the account's skin coming
    /// back as the edited one (uploaded) clears the changes.
    #[test]
    fn edits_undo_and_settle_after_an_upload() {
        let skin = RgbaImage::from_fn(64, 64, |_, _| image::Rgba([90, 90, 90, 255]));
        let png = Arc::new(edit::encode_png(&skin).unwrap_or_default());
        let mut s = SkinEditor::default();
        s.show("acc", 0.0);
        assert!(s.texture().is_none());
        s.received("acc".into(), png, false);
        assert!(s.texture().is_some() && !s.changed());
        let pic = edit::Picture { img: RgbaImage::from_fn(8, 8, |_, _| image::Rgba([255, 0, 0, 255])), skin: None };
        s.part = Part::Head;
        assert!(s.apply(&pic).is_some());
        assert!(s.changed());
        assert_eq!(s.texture().map(|t| t.get_pixel(8, 8).0), Some([255, 0, 0, 255]));
        s.set_slim(true);
        assert!(s.slim());
        assert!(s.undo() && !s.slim());
        assert!(s.undo() && !s.changed());
        assert!(!s.undo());
        s.apply(&pic);
        let made = s.png().unwrap_or_default();
        s.received("acc".into(), Arc::new(made), false);
        assert!(!s.changed(), "the uploaded skin is the account's now");
        assert_eq!(s.texture().map(|t| t.get_pixel(8, 8).0), Some([255, 0, 0, 255]));
        s.show("other", 1.0);
        assert!(s.texture().is_none() && !s.can_undo());
        s.use_blank();
        assert!(s.texture().is_some_and(|t| t.get_pixel(8, 8)[3] == 255 && t.get_pixel(40, 8)[3] == 0));
    }
}
