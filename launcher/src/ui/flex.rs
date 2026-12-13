//! iOS 26's press on glass buttons: UIKit's `_UIFlexInteraction`, read from the iOS 26.6.2 dyld cache on 2026-12-10
//! (the `_UIFlexInteraction*VariantSpec` `setDefaultValues` bodies, `_UIFlexInteractionSpec dynamicWithSize:`,
//! `updateFlex`, `showGlowAt:`, `moveGlowTo:shouldDissipate:`). The same interaction drives the tab bar
//! (`crate::tabbar`), whose glows were measured frame by frame, so capsules use the bar's measured springs.
//!
//! - A pressed button lifts: both axes scale by (longer side + liftScalePoints) / longer side.
//! - Two lights, clipped to the button. BigGlow is a button-sized white layer whose vibrantColorMatrix (a 1.2, b −0.2,
//!   offset 0.05) recolours what is under it at bigGlowOpacity × press. LittleGlow is a white shadow 1.5 × the
//!   button's height across: it appears where the finger touched (`showGlowAt:`, at littleGlowOpacity × press ×
//!   (1 − m/2)) and follows the finger on a tracking spring (`moveGlowTo:`). Once the finger has travelled
//!   littleGlowDissipationDistance it dissipates, growing ×(1 + m). Let go, it spreads to ×4 as both lights fade.
//! - While held, the finger stretches the button toward itself:
//!   k = ((|t| − |t_in|) + 40 · |t_in| / size) / scaleDistanceThreshold per axis (t = travel since the touch, t_in
//!   the part inside the button); scale x = lift + kx − ky, scale y = lift − kx + ky; drift = size · k toward the
//!   finger.
//! - Which variant: a button whose longer side is under 120 pt is ultraSmall (small with threshold 2000 and a full
//!   LittleGlow); larger ones blend small → large by the shorter side, 44 → 160 pt (this gives the tab bar's 0.845 /
//!   0.284 glows, read on the real bar).

/// One `_UIFlexInteractionVariantSpec` (the fields a press uses).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Spec {
    pub big: f32,
    pub little: f32,
    pub dissipation: f32,
    pub lift: f32,
    pub threshold: f32,
    /// the transform's tracking spring while held (response s, damping): `trackingSpring`
    pub track: (f32, f32),
    /// the transform's spring back to identity once let go (response s, damping): `scaleSpring`
    pub settle: (f32, f32),
}

const SMALL_DIM: f32 = 44.0;
const LARGE_DIM: f32 = 160.0;
// The transform springs are the specs' own (UIKitCore setDefaultValues: small tracking 0.625 / 0.262, scale 0.375 / 0.4;
// large tracking 0.625 / 0.314, scale 0.6 / 0.36, damping / response), confirmed frame by frame: a 68 × 47 UIButton
// (rA1: 0.268 / 0.620 held, 0.404 / 0.375 let go) and Clock's tab bar platter (rA9: 0.314 / 0.625, 0.36 / 0.6).
const SMALL: Spec = Spec { big: 1.0, little: 0.3, dissipation: 50.0, lift: 16.0, threshold: 6000.0, track: (0.262, 0.625), settle: (0.4, 0.375) };
const LARGE: Spec = Spec { big: 0.0, little: 0.2, dissipation: 50.0, lift: 4.0, threshold: 24000.0, track: (0.314, 0.625), settle: (0.36, 0.6) };
const ULTRA_SMALL: Spec = Spec { threshold: 2000.0, little: 1.0, ..SMALL };
/// The menu variant (pressing inside an open menu): no lift, no BigGlow, LittleGlow 0.5 (UIKitCore spec; rA2: a
/// 160 pt LittleGlow at 0.5 following the finger through a 250 × 127 menu); the list view's stretch springs back on
/// (0.6, 0.5) (rA8).
pub const MENU: Spec = Spec { big: 0.0, little: 0.5, dissipation: 50.0, lift: 0.0, threshold: 6000.0, track: (0.262, 0.625), settle: (0.6, 0.5) };
/// The menu variant's LittleGlow diameter (pt), whatever the menu's size (rA2).
pub const MENU_GLOW: f32 = 160.0;

/// `_UIFlexInteractionSpec dynamicWithSize:`.
pub fn spec(w: f32, h: f32) -> Spec {
    if w.max(h) < 120.0 {
        return ULTRA_SMALL;
    }
    let t = ((w.min(h) - SMALL_DIM) / (LARGE_DIM - SMALL_DIM)).clamp(0.0, 1.0);
    let l = |a: f32, b: f32| a + (b - a) * t;
    Spec {
        big: l(SMALL.big, LARGE.big),
        little: l(SMALL.little, LARGE.little),
        dissipation: l(SMALL.dissipation, LARGE.dissipation),
        lift: l(SMALL.lift, LARGE.lift),
        threshold: l(SMALL.threshold, LARGE.threshold),
        track: (l(SMALL.track.0, LARGE.track.0), l(SMALL.track.1, LARGE.track.1)),
        settle: (l(SMALL.settle.0, LARGE.settle.0), l(SMALL.settle.1, LARGE.settle.1)),
    }
}

/// The finger's stretch and drift now: (kx, ky, drift x, drift y pt) for a press that began at `start` on `rect`
/// (window pt) with the finger at `pointer` (`updateFlex`).
pub fn target(s: &Spec, rect: [f32; 4], start: [f32; 2], pointer: [f32; 2]) -> [f32; 4] {
    let t = [pointer[0] - start[0], pointer[1] - start[1]];
    let t_in = [pointer[0].clamp(rect[0], rect[0] + rect[2]) - start[0], pointer[1].clamp(rect[1], rect[1] + rect[3]) - start[1]];
    let kx = stretch(s, t[0], t_in[0], rect[2]);
    let ky = stretch(s, t[1], t_in[1], rect[3]);
    [kx, ky, rect[2] * kx * t[0].signum(), rect[3] * ky * t[1].signum()]
}

/// The lift scale of a button `w` × `h` pt.
pub fn lift_scale(s: &Spec, w: f32, h: f32) -> f32 {
    let m = w.max(h).max(1.0);
    (m + s.lift) / m
}

/// The finger's stretch on one axis (`updateFlex`): travel `t` since the touch, `t_in` of it inside the button.
pub fn stretch(s: &Spec, t: f32, t_in: f32, size: f32) -> f32 {
    if t == 0.0 || s.threshold <= 0.0 {
        return 0.0;
    }
    // movementMin/MaxScale 0.9 … 1.1: a mouse can go far past where a finger could
    (((t.abs() - t_in.abs()) + 40.0 * t_in.abs() / size.max(1.0)) / s.threshold).min(0.1)
}

// Springs (response s, damping ratio), read frame by frame on a UIButton glass button (rA1 touch stage) and matching
// the spec's numbers.
/// lights in: critically damped 0.1 s (`showGlowAt:`; fit 0.100, three presses)
pub const GLOW_IN: (f32, f32) = (0.1, 1.0);
/// let go: the lights fade and LittleGlow spreads to ×4 on one critically damped 0.5 s spring (`dissipate`; fits
/// 0.492–0.500 for both)
pub const GLOW_OUT: (f32, f32) = (0.5, 1.0);
/// LittleGlow following the finger (`moveGlowTo:`, a tracking spring), its centre kept inside the button
pub const GLOW_FOLLOW: (f32, f32) = (0.1, 1.0);
/// LittleGlow dissipating once the finger has travelled far enough (`moveGlowTo: shouldDissipate:` asks for 0.5)
pub const DISSIPATE: (f32, f32) = (0.5, 1.0);
/// LittleGlow radius as a share of the button's height (the Edit capsule 21 / 28, the tab bar 46.5 / 62)
pub const GLOW_RADIUS: f32 = 0.75;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_tab_bar_gets_the_glows_read_on_it() {
        // the 351 × 62 platter: BigGlow 0.845, LittleGlow 0.284 (rC4)
        let s = spec(351.0, 62.0);
        assert!((s.big - 0.845).abs() < 0.001, "{s:?}");
        assert!((s.little - 0.2845).abs() < 0.001, "{s:?}");
    }

    #[test]
    fn small_buttons_are_ultra_small() {
        let s = spec(110.0, 44.0);
        assert_eq!(s, ULTRA_SMALL);
        // a 102 pt tab button lifts by 16 pt: ×1.157 (read: 1.159)
        assert!((lift_scale(&s, 102.0, 54.0) - 1.157).abs() < 0.001);
    }

    /// The tab bar platter's springs (read on it, rA9) come out of the size blend for its 351 × 62 platter... nearly:
    /// its shorter side is 62, so the blend sits near small; the bar keeps its own read values (tabbar.rs).
    #[test]
    fn transform_springs_blend_by_size() {
        assert_eq!(spec(60.0, 44.0).track, (0.262, 0.625));
        assert_eq!(spec(60.0, 44.0).settle, (0.4, 0.375));
        let big = spec(400.0, 160.0);
        assert!((big.track.0 - 0.314).abs() < 1e-6 && (big.settle.0 - 0.36).abs() < 1e-6 && (big.settle.1 - 0.6).abs() < 1e-6);
    }

    #[test]
    fn stretch_grows_with_travel() {
        let s = spec(300.0, 48.0);
        assert_eq!(stretch(&s, 0.0, 0.0, 300.0), 0.0);
        let inside = stretch(&s, 100.0, 100.0, 300.0);
        let outside = stretch(&s, 200.0, 100.0, 300.0);
        assert!(inside > 0.0 && outside > inside);
    }
}
