//! Liquid Glass materials.
//!
//! Every preset is the set of `glassBackground` inputs iOS 26 itself puts on that element, read live from the user's
//! iOS (ios26rt + glassprobe, 2026-11-09 … 11-28; tables in launcher/reference/liquid-glass-components.md §5.2,
//! glass-live-values.md, settings-ui-2026-11-15.md). Nothing here is tuned by eye. `to_gpu` packs them the way
//! QuartzCore packs its `GlassBackgroundUniforms` (§3.2 of the components doc).
//!
//! Values iOS did not hand us yet (read next probe round):
//! - shadow radius / opacity / contribution of the Edit capsule and Edit menu (the 44 pt button and the action sheet
//!   were read: radius 24);
//! - how CA BlurRadius maps to texels (capture scale per element) — here the radius is used in points;
//! - vibrantColorMatrix offset and rows 2–3 (highlights, content);
//! - the tab bar lens squish: UIKit's exact formula (a 2nd-order fit for now, ~2 pt residual);
//! - UIFlexInteraction's LittleGlow shadowPath (taken as the 93 pt circle) and the platter scale timing (taken as the
//!   lift);
//! - light appearance: the 44 pt round button's own glass and the flex glows' matrices (taken from dark);
//! - keyColor / fillColor of CASDFKeyFillHighlightEffect;
//! - edge bleed (nav button, search bar): the no-bleed body is drawn for now.

use bytemuck::{Pod, Zeroable};

/// Rec. 709 luma weights as iOS's colour matrices use them.
const LUMA: [f32; 3] = [0.2126, 0.7152, 0.0722];

/// A continuous-corner rounded rectangle (iOS `cornerCurve = .continuous`), in points.
#[derive(Clone, Copy, Debug)]
pub struct Shape {
    pub half: [f32; 2],
    pub radius: f32,
}

impl Shape {
    pub fn new(width: f32, height: f32, radius: f32) -> Self {
        Shape { half: [width * 0.5, height * 0.5], radius }
    }
    pub fn capsule(width: f32, height: f32) -> Self {
        Self::new(width, height, height * 0.5)
    }
    /// Edge continuity (§2.3 `glassEdgeK`): 0 = full continuous curve, 1 = circular arc when the edge is too short for
    /// the curve to reach K·r along it (capsule ends are circular; the Dock's short edge gives 0.369, as read).
    pub fn continuity(&self) -> [f32; 2] {
        const K: f32 = 1.528665;
        let k = |half_len: f32| ((K - half_len / self.radius.max(1e-6)) / (K - 1.0)).clamp(0.0, 1.0);
        [k(self.half[0]), k(self.half[1])]
    }
}

/// iOS's Reduce Transparency, as the player set it (read by every `Material::to_gpu`).
pub static REDUCE_TRANSPARENCY: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// `glassBackground` CA inputs (names as in iOS, lengths in pt).
#[derive(Clone, Copy, Debug)]
pub struct Material {
    pub inner_refraction: [f32; 2], // amount, height
    pub outer_refraction: [f32; 2],
    pub refraction_distance: [f32; 2],
    pub refraction_opacity: f32,
    pub blur_radius: f32,
    pub blur_distance: [f32; 4],
    pub blur_opacity: [f32; 5],
    pub face_black: f32,
    pub face_white: f32,
    pub face_saturation: f32,
    pub fill: [f32; 4],
    pub face_opacity: f32,
    pub shadow: [f32; 2],        // amount, height
    pub shadow_offset: [f32; 2], // as set on the layer (y down)
    pub shadow_radius: f32,
    pub shadow_blur_radius: f32,
    pub shadow_opacity: f32,
    pub sdr_shadow_opacity: f32,
    pub shadow_saturation: f32,
    pub shadow_fill: [f32; 4],
    pub shadow_contribution: f32,
    pub clamp: f32,
    /// the highlight layer (CASDFKeyFillHighlightEffect) and its vibrantColorMatrix
    pub light: Light,
    pub curvature: f32,
    pub vibrant: Vibrant,
}

/// Which key / fill setup iOS puts on the element (components doc §5.1; spread π/2, height 1 pt, amount 0.5 for all).
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Light {
    /// key −π/4, fill 3π/4: buttons, capsules, the search bar
    Local,
    /// key 0, fill π, turned by the global light angle + π/2: menus, the Dock
    Global,
}

/// vibrantColorMatrix of the highlight: row_i = a·e_i + b·luma + offset (read in full with probe v11, 2026-11-15).
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Vibrant {
    /// controls, menus, search bar: a 3.0, b −1.65, offset +0.15
    Controls,
    /// the tab bar's lifted lens: a 1.5, b −1.0, offset +0.75 (rC4, 2026-12-04)
    Lens,
    /// light tab bar (Phone, light, rLt2): a 1.5, b −1.4, offset +0.9
    BarLight,
}

impl Vibrant {
    fn coefficients(self) -> [f32; 3] {
        match self {
            Vibrant::Controls => [3.0, -1.65, 0.15],
            Vibrant::Lens => [1.5, -1.0, 0.75],
            Vibrant::BarLight => [1.5, -1.4, 0.9],
        }
    }
}

/// On an upright desktop screen the light comes from the top (iOS takes this angle from the device attitude; ios26rt
/// has no sensors and uses 0). Components doc §4.6 `globalLightUpright`.
pub const GLOBAL_LIGHT_ANGLE: f32 = -std::f32::consts::FRAC_PI_2;

impl Material {
    const BASE: Material = Material {
        inner_refraction: [0.0, 1.0],
        outer_refraction: [0.0, 1.0],
        refraction_distance: [-1.0, -0.667],
        refraction_opacity: 0.0,
        blur_radius: 0.0,
        blur_distance: [0.0; 4],
        blur_opacity: [1.0; 5],
        face_black: 0.0,
        face_white: 1.0,
        face_saturation: 1.0,
        fill: [0.0; 4],
        face_opacity: 1.0,
        shadow: [0.0, 1.0],
        shadow_offset: [0.0, 8.0],
        shadow_radius: 24.0,
        shadow_blur_radius: 0.0,
        shadow_opacity: 1.0,
        sdr_shadow_opacity: 0.08,
        shadow_saturation: 1.2,
        shadow_fill: [0.0, 0.0, 0.0, 0.1],
        shadow_contribution: 0.0,
        clamp: 1.0,
        light: Light::Local,
        curvature: 0.7,
        vibrant: Vibrant::Controls,
    };

    /// Home-screen "Edit" capsule, 66 × 28 r14 (light = dark).
    pub const EDIT_CAPSULE: Material = Material {
        inner_refraction: [-12.0, 4.32],
        outer_refraction: [2.4, 1.5],
        blur_radius: 1.0,
        blur_distance: [-6.0, -1.0, 0.0, 0.0],
        blur_opacity: [1.0, 1.0, 1.0, 1.0, 1.0],
        face_black: 0.15,
        face_white: 0.96,
        face_saturation: 1.06,
        fill: [1.0, 1.0, 1.0, 0.0],
        shadow: [7.5, 4.8],
        ..Material::BASE
    };

    /// The Edit menu that capsule opens, 250 × 162.67 r32 continuous (light = dark).
    pub const EDIT_MENU: Material = Material {
        inner_refraction: [-48.0, 17.28],
        outer_refraction: [9.6, 6.0],
        refraction_opacity: 0.0,
        blur_radius: 3.0,
        blur_distance: [-24.0, -1.0, 0.0, 0.0],
        blur_opacity: [1.0, 0.5, 0.5, 1.0, 1.0],
        face_black: 0.15,
        face_white: 0.70,
        face_saturation: 1.40,
        fill: [1.0, 1.0, 1.0, 0.04],
        shadow: [30.0, 19.2],
        light: Light::Global,
        ..Material::BASE
    };

    /// Settings' 44 pt round navigation button, dark mode (no-bleed body; its bleed 15.4 is not drawn yet).
    pub const NAV_BUTTON: Material = Material {
        inner_refraction: [-35.2, 11.0],
        outer_refraction: [8.8, 5.5],
        refraction_opacity: 0.3,
        blur_radius: 0.667,
        blur_distance: [-22.0, -1.0, 0.0, 0.0],
        face_black: 0.10,
        face_white: 0.45,
        face_saturation: 1.30,
        fill: [0.0, 0.0, 0.0, 0.0],
        shadow: [27.5, 17.6],
        shadow_opacity: 0.5,
        ..Material::BASE
    };

    /// Settings' floating search bar, 337 × 48 r24, dark mode (read 2026-11-15).
    pub const SEARCH_BAR: Material = Material {
        inner_refraction: [-38.4, 12.0],
        outer_refraction: [9.6, 6.0],
        refraction_opacity: 0.3,
        blur_radius: 0.0,
        blur_distance: [-24.0, -1.0, 0.0, 0.0],
        face_black: 0.10,
        face_white: 0.579,
        face_saturation: 1.30,
        fill: [0.0, 0.0, 0.0, 0.0],
        shadow: [30.0, 19.2],
        shadow_opacity: 0.5,
        ..Material::BASE
    };

    /// The Clock app's floating tab bar, 351 × 62 capsule, dark mode (read 2026-12-04, rC2;
    /// C:\ios26pm\logs\clock-tabbar-2026-12-04.md). Its bleed (21.7, opacity 0) is not drawn.
    pub const CLOCK_TAB_BAR: Material = Material {
        inner_refraction: [-49.6, 15.5],
        outer_refraction: [12.4, 7.75],
        refraction_opacity: 0.3,
        blur_radius: 0.6667,
        blur_distance: [-31.0, -1.0, 0.0, 0.0],
        blur_opacity: [1.0, 0.5, 0.5, 1.0, 1.0],
        face_black: 0.1,
        face_white: 0.45,
        face_saturation: 1.3,
        fill: [0.0, 0.0, 0.0, 0.0],
        shadow: [38.75, 24.8],
        shadow_offset: [0.0, 8.0],
        shadow_radius: 24.0,
        shadow_opacity: 0.38125,
        sdr_shadow_opacity: 0.1,
        ..Material::BASE
    };

    /// Every field linearly between two materials (iOS interpolates the whole glassBackground by the morph progress;
    /// the light setup and vibrant matrix switch at the midpoint).
    pub fn lerp(a: &Material, b: &Material, t: f32) -> Material {
        let l = |x: f32, y: f32| x + (y - x) * t;
        let l2 = |x: [f32; 2], y: [f32; 2]| [l(x[0], y[0]), l(x[1], y[1])];
        let l4 = |x: [f32; 4], y: [f32; 4]| [l(x[0], y[0]), l(x[1], y[1]), l(x[2], y[2]), l(x[3], y[3])];
        Material {
            inner_refraction: l2(a.inner_refraction, b.inner_refraction),
            outer_refraction: l2(a.outer_refraction, b.outer_refraction),
            refraction_distance: l2(a.refraction_distance, b.refraction_distance),
            refraction_opacity: l(a.refraction_opacity, b.refraction_opacity),
            blur_radius: l(a.blur_radius, b.blur_radius),
            blur_distance: l4(a.blur_distance, b.blur_distance),
            blur_opacity: [0, 1, 2, 3, 4].map(|i| l(a.blur_opacity[i], b.blur_opacity[i])),
            face_black: l(a.face_black, b.face_black),
            face_white: l(a.face_white, b.face_white),
            face_saturation: l(a.face_saturation, b.face_saturation),
            fill: l4(a.fill, b.fill),
            face_opacity: l(a.face_opacity, b.face_opacity),
            shadow: l2(a.shadow, b.shadow),
            shadow_offset: l2(a.shadow_offset, b.shadow_offset),
            shadow_radius: l(a.shadow_radius, b.shadow_radius),
            shadow_blur_radius: l(a.shadow_blur_radius, b.shadow_blur_radius),
            shadow_opacity: l(a.shadow_opacity, b.shadow_opacity),
            sdr_shadow_opacity: l(a.sdr_shadow_opacity, b.sdr_shadow_opacity),
            shadow_saturation: l(a.shadow_saturation, b.shadow_saturation),
            shadow_fill: l4(a.shadow_fill, b.shadow_fill),
            shadow_contribution: l(a.shadow_contribution, b.shadow_contribution),
            clamp: l(a.clamp, b.clamp),
            light: if t < 0.5 { a.light } else { b.light },
            curvature: l(a.curvature, b.curvature),
            vibrant: if t < 0.5 { a.vibrant } else { b.vibrant },
        }
    }

    /// This material while pressed by q (0 … 1): the body fades to a clear lens — face opacity, refraction and blur go to
    /// zero so the backdrop shows sharp (glass-live-values.md "Press (lift)"); every field moves linearly, as iOS's
    /// material transitions do.
    pub fn pressed(&self, q: f32) -> Material {
        let k = 1.0 - q;
        Material {
            inner_refraction: [self.inner_refraction[0] * k, self.inner_refraction[1]],
            outer_refraction: [self.outer_refraction[0] * k, self.outer_refraction[1]],
            refraction_opacity: self.refraction_opacity * k,
            blur_radius: self.blur_radius * k,
            face_opacity: self.face_opacity * k,
            ..*self
        }
    }

    /// The Clock tab bar's lens (`_UILiquidLensView` ClearGlassView) at lift p (0 … 1). Every animated input is
    /// p × its lifted value, as the per-frame read shows (rC3); lifted values from the layer tree at full lift (rC4).
    pub fn lens(p: f32) -> Material {
        Material {
            inner_refraction: [-17.5 * p, 7.0 * p],
            outer_refraction: [0.0, 0.0],
            refraction_distance: [-p, -0.6667 * p],
            refraction_opacity: 0.0,
            blur_radius: 0.0,
            blur_distance: [-10.0 * p, 0.0, 0.0, 0.0],
            blur_opacity: [0.0; 5],
            face_black: 0.0,
            face_white: 1.0,
            face_saturation: 1.0,
            fill: [1.0, 1.0, 1.0, 0.0],
            face_opacity: p,
            shadow: [17.5 * p, 0.0],
            shadow_offset: [0.0, 7.0],
            shadow_radius: 8.0 * p,
            shadow_blur_radius: 0.0,
            shadow_opacity: 0.1 * p,
            sdr_shadow_opacity: 0.1114 * p,
            shadow_saturation: 1.0,
            shadow_fill: [0.0, 0.0, 0.0, p],
            shadow_contribution: 0.0,
            clamp: 1.0,
            light: Light::Local,
            curvature: 0.7 + 0.1 * p,
            vibrant: Vibrant::Lens,
        }
    }

    /// The lens packed for glass.wgsl: its glass fades in through the opacityPair filter (min(1, 4p)), the backdrop
    /// under it is displaced by 9p over an SDF bevel of 36 pt (the lens's own BackdropView), and its highlight layer's
    /// opacity is p.
    pub fn lens_gpu(p: f32, shape: &Shape, centre_px: [f32; 2]) -> GlassGpu {
        let mut g = Material::lens(p).to_gpu(shape, centre_px, (4.0 * p).min(1.0));
        g.warp = [9.0 * p, 1.0 / 36.0, p, 0.0];
        // glassForeground (rC4, at full lift): AberrationAmount 3.684, Angle −15°, EdgeStart −14, EdgeOpacity 1 → 0
        g.aberr = [3.684 * p, -0.2618 * p + std::f32::consts::FRAC_PI_2 * (1.0 - p), 14.0 * p, p];
        g
    }

    /// The lens a UISwitch / UISlider knob lifts into (read in Settings' control lab, rL3 2026-12-05): the tab bar's
    /// lens, except that its refraction and shadow follow its height h — inner refraction −h/2 over 0.18 h, shadow
    /// amount h/4 — and the knob under it casts a shadow (opacity 0.12, radius 3, 7 pt down) while lifted.
    pub fn control_lens(p: f32, h: f32) -> Material {
        let q = p.min(1.0);
        Material {
            inner_refraction: [-0.5 * h * q, 0.18 * h * q],
            shadow: [0.25 * h * q, 0.0],
            shadow_offset: [0.0, 7.0 * q],
            shadow_radius: 3.0 * q,
            shadow_opacity: 0.12 * q,
            ..Material::lens(p)
        }
    }

    /// The switch / slider lens packed for glass.wgsl: as `lens_gpu`, with the control's foreground: aberration 1.9 at
    /// −15°, its edge starting h/5 in (iOS at the lift peak: 2.11 and −8.02 for a 40.1 pt lens).
    pub fn control_lens_gpu(p: f32, shape: &Shape, centre_px: [f32; 2]) -> GlassGpu {
        let h = shape.half[1] * 2.0;
        let mut g = Material::control_lens(p, h).to_gpu(shape, centre_px, (4.0 * p).min(1.0));
        g.warp = [9.0 * p, 1.0 / 36.0, p, 0.0];
        g.aberr = [1.9 * p, -0.2618 * p + std::f32::consts::FRAC_PI_2 * (1.0 - p), 0.2 * h * p, p];
        g
    }

    /// The floating tab bar in light appearance (Phone app, light, probe v17 rLt2 2026-12-05; Clock itself is dark-only).
    pub const TAB_BAR_LIGHT: Material = Material {
        inner_refraction: [-49.6, 15.5],
        outer_refraction: [12.4, 7.75],
        refraction_opacity: 0.3,
        blur_radius: 1.666667,
        blur_distance: [-31.0, -1.0, 0.0, 0.0],
        blur_opacity: [1.0, 0.5, 0.5, 1.0, 1.0],
        face_black: 0.85,
        face_white: 1.03,
        face_saturation: 1.0,
        fill: [1.0, 1.0, 1.0, 0.25],
        shadow: [38.75, 24.8],
        shadow_offset: [0.0, 8.0],
        shadow_radius: 24.0,
        shadow_opacity: 0.46875,
        sdr_shadow_opacity: 0.1,
        shadow_saturation: 1.8,
        shadow_fill: [0.0, 0.0, 0.0, 0.05],
        clamp: 1.06961,
        vibrant: Vibrant::BarLight,
        ..Material::BASE
    };

    /// Settings' floating search bar, light (rLt1 2026-12-05).
    pub const SEARCH_BAR_LIGHT: Material = Material {
        inner_refraction: [-38.4, 12.0],
        outer_refraction: [9.6, 6.0],
        refraction_opacity: 0.3,
        blur_radius: 0.6667,
        blur_distance: [-24.0, -1.0, 0.0, 0.0],
        face_black: 0.8,
        face_white: 1.03,
        face_saturation: 1.1,
        fill: [1.0, 1.0, 1.0, 0.0],
        shadow: [30.0, 19.2],
        shadow_opacity: 0.5,
        sdr_shadow_opacity: 0.08,
        shadow_saturation: 1.8,
        shadow_fill: [0.0, 0.0, 0.0, 0.05],
        clamp: 1.06961,
        ..Material::BASE
    };

    /// The 44 pt round button in light appearance: the light search bar's face on the button's own geometry (its
    /// light read is still open; see UNREAD).
    pub const NAV_BUTTON_LIGHT: Material = Material {
        inner_refraction: [-35.2, 11.0],
        outer_refraction: [8.8, 5.5],
        refraction_opacity: 0.3,
        blur_radius: 0.667,
        blur_distance: [-22.0, -1.0, 0.0, 0.0],
        face_black: 0.8,
        face_white: 1.03,
        face_saturation: 1.1,
        fill: [1.0, 1.0, 1.0, 0.0],
        shadow: [27.5, 17.6],
        shadow_opacity: 0.5,
        shadow_saturation: 1.8,
        shadow_fill: [0.0, 0.0, 0.0, 0.05],
        clamp: 1.06961,
        ..Material::BASE
    };

    /// iOS's regular glass on a control `h` pt tall, with the face of the 44 pt round button (`NAV_BUTTON`, light or
    /// dark), for glass iOS was not read on (iPadOS's window controls). The round button, the search bar and the tab
    /// bar were read as one family whose lengths are fixed fractions of the height — inner refraction −0.8 h over
    /// h/4, outer refraction 0.2 h over h/8, blur distance −h/2, shadow 0.625 h over 0.4 h — exactly, at 44, 48 and
    /// 62 pt.
    pub fn regular(h: f32, light: bool) -> Material {
        let face = if light { Material::NAV_BUTTON_LIGHT } else { Material::NAV_BUTTON };
        let mut blur_distance = face.blur_distance;
        blur_distance[0] = -0.5 * h;
        Material {
            inner_refraction: [-0.8 * h, 0.25 * h],
            outer_refraction: [0.2 * h, 0.125 * h],
            blur_distance,
            shadow: [0.625 * h, 0.4 * h],
            ..face
        }
    }

    /// The material for this appearance (the Edit capsule, Edit menu and lens read the same in both).
    pub fn themed(&self, light: bool) -> Material {
        if !light {
            return *self;
        }
        let same = |a: &Material, b: &Material| a.inner_refraction == b.inner_refraction && a.face_white == b.face_white && a.shadow == b.shadow;
        if same(self, &Material::CLOCK_TAB_BAR) {
            Material::TAB_BAR_LIGHT
        } else if same(self, &Material::SEARCH_BAR) {
            Material::SEARCH_BAR_LIGHT
        } else if same(self, &Material::NAV_BUTTON) {
            Material::NAV_BUTTON_LIGHT
        } else {
            *self
        }
    }

    /// Pack for glass.wgsl. `appear` is the iOS appear amount f (0 … 1).
    pub fn to_gpu(self, shape: &Shape, centre_px: [f32; 2], appear: f32) -> GlassGpu {
        // 「降低透明度」: the glass gets a nearly opaque fill of its own tone (iOS Reduce Transparency)
        let mut m = self;
        if REDUCE_TRANSPARENCY.load(std::sync::atomic::Ordering::Relaxed) {
            let light = self.fill[0] + self.fill[1] + self.fill[2] > 1.5 && self.fill[3] > 0.0;
            m.fill = if light { [0.95, 0.95, 0.965, 0.9] } else { [0.11, 0.11, 0.118, 0.9] };
        }
        m.to_gpu_raw(shape, centre_px, appear)
    }

    fn to_gpu_raw(self, shape: &Shape, centre_px: [f32; 2], appear: f32) -> GlassGpu {
        let inv = |h: f32| if h.abs() > 1e-6 { 1.0 / h } else { 1e20 };
        // face matrix = k · saturate(s) + offset, k = (white − black)(1 − fill.a), offset = black(1 − fill.a) + fill·fill.a
        let k = (self.face_white - self.face_black) * (1.0 - self.fill[3]);
        let face_ofs = [0, 1, 2].map(|i| self.face_black * (1.0 - self.fill[3]) + self.fill[i] * self.fill[3]);
        let face = saturation_rows(self.face_saturation, k, face_ofs);
        // shadow: saturation matrix with the fill colour as offset (contribution 0 → only the offset is used)
        let shadow_ofs = [0, 1, 2].map(|i| self.shadow_fill[i] * self.shadow_fill[3]);
        let shadow = saturation_rows(self.shadow_saturation, 1.0, shadow_ofs);
        let alpha_diff = [
            self.blur_opacity[0],
            self.blur_opacity[0] - self.blur_opacity[1],
            self.blur_opacity[1] - self.blur_opacity[2],
            self.blur_opacity[2] - self.blur_opacity[3],
        ];
        let k_edges = shape.continuity();
        let vib = self.vibrant.coefficients();
        // the quad must hold the shadow: offset + its soft edge (erfc over ±2 radii) + the shift
        let margin = self.shadow_offset[1].abs() + 2.0 * self.shadow_radius + 2.0;
        GlassGpu {
            rect: [centre_px[0], centre_px[1], shape.half[0], shape.half[1]],
            shape: [shape.radius, k_edges[0], k_edges[1], margin],
            refr: [self.inner_refraction[0], inv(self.inner_refraction[1]), self.outer_refraction[0], inv(self.outer_refraction[1])],
            refr2: [self.refraction_distance[0], self.refraction_distance[1], self.refraction_opacity, 1.0],
            blur: [self.blur_radius, self.shadow_blur_radius, self.face_opacity, appear],
            blur_alpha: alpha_diff,
            blur_dist: self.blur_distance,
            shadow: [self.shadow[0], inv(self.shadow[1]), -self.shadow_offset[0], -self.shadow_offset[1]],
            shadow2: [inv(self.shadow_radius), self.shadow_contribution, self.sdr_shadow_opacity + self.shadow_fill[3], self.shadow_opacity],
            shadow3: [0.0, self.clamp, 0.0, 0.0],
            face_cm0: face[0],
            face_cm1: face[1],
            face_cm2: face[2],
            shadow_cm0: shadow[0],
            shadow_cm1: shadow[1],
            shadow_cm2: shadow[2],
            hl_dirs: self.light_dirs(),
            // height 1 pt, spread π/2 (cos 0), amount 0.5 (Schlick bias 1/0.5 − 2 = 0)
            hl: [1.0, 0.0, self.curvature, 0.0],
            vib: [vib[0], vib[1], vib[2], 1.2],
            warp: [0.0, 0.0, 1.0, 0.0],
            aberr: [0.0; 4],
            morph: [0.0; 4],
            morph2: [0.0; 4],
        }
    }
}

impl Material {
    /// Key and fill light directions, L(θ) = (sin θ, −cos θ) with y down.
    fn light_dirs(&self) -> [f32; 4] {
        use std::f32::consts::{FRAC_PI_2, FRAC_PI_4, PI};
        let (key, fill) = match self.light {
            Light::Local => (-FRAC_PI_4, 3.0 * FRAC_PI_4),
            Light::Global => (GLOBAL_LIGHT_ANGLE + FRAC_PI_2, PI + GLOBAL_LIGHT_ANGLE + FRAC_PI_2),
        };
        [key.sin(), -key.cos(), fill.sin(), -fill.cos()]
    }
}

/// Rows of `k · saturate(s)` with a per-row offset in w.
fn saturation_rows(s: f32, k: f32, offset: [f32; 3]) -> [[f32; 4]; 3] {
    let mut rows = [[0.0f32; 4]; 3];
    for i in 0..3 {
        for j in 0..3 {
            let id = if i == j { 1.0 } else { 0.0 };
            rows[i][j] = k * ((1.0 - s) * LUMA[j] + s * id);
        }
        rows[i][3] = offset[i];
    }
    rows
}

/// GPU layout of one element, matching `struct Glass` in glass.wgsl.
#[repr(C)]
#[derive(Clone, Copy, Debug, Pod, Zeroable)]
pub struct GlassGpu {
    pub rect: [f32; 4],
    pub shape: [f32; 4],
    pub refr: [f32; 4],
    pub refr2: [f32; 4],
    pub blur: [f32; 4],
    pub blur_alpha: [f32; 4],
    pub blur_dist: [f32; 4],
    pub shadow: [f32; 4],
    pub shadow2: [f32; 4],
    pub shadow3: [f32; 4],
    pub face_cm0: [f32; 4],
    pub face_cm1: [f32; 4],
    pub face_cm2: [f32; 4],
    pub shadow_cm0: [f32; 4],
    pub shadow_cm1: [f32; 4],
    pub shadow_cm2: [f32; 4],
    pub hl_dirs: [f32; 4],
    pub hl: [f32; 4],
    pub vib: [f32; 4],
    /// extra backdrop displacement (amount pt, 1/height), highlight layer opacity, unused
    pub warp: [f32; 4],
    /// glassForeground chromatic aberration: amount pt, angle rad, edge band pt, opacity
    pub aberr: [f32; 4],
    /// a second shape unioned in (menu morph): centre offset pt, half size pt
    pub morph: [f32; 4],
    /// its corner radius, smooth-union radius, on, unused
    pub morph2: [f32; 4],
}

/// What the next probe round must read so no value above is a stand-in.
#[cfg(test)]
mod tests {
    use super::*;

    /// The face matrix iOS's GPU uniforms carry for the Edit menu (read 2026-11-09): k 0.528, offset 0.184.
    #[test]
    fn edit_menu_face_matrix_matches_the_gpu_read() {
        let g = Material::EDIT_MENU.to_gpu(&Shape::new(250.0, 162.67, 32.0), [0.0, 0.0], 1.0);
        let k = 0.528;
        let s = 1.4;
        assert!((g.face_cm0[0] - k * ((1.0 - s) * LUMA[0] + s)).abs() < 1e-5);
        assert!((g.face_cm0[3] - 0.184).abs() < 1e-5);
    }

    /// The Dock's short edge is the one read as smoothing 0.369; capsules are circular at the ends.
    #[test]
    fn continuity_matches_the_reads() {
        let dock = Shape::new(369.0, 109.33, 41.0).continuity();
        assert!((dock[1] - 0.369).abs() < 0.002, "{dock:?}");
        assert_eq!(dock[0], 0.0);
        let cap = Shape::capsule(66.0, 28.0).continuity();
        assert!((cap[1] - 1.0).abs() < 1e-6);
        let menu = Shape::new(250.0, 162.67, 32.0).continuity();
        assert_eq!(menu, [0.0, 0.0], "the Edit menu is read as smoothing 0 (fully continuous)");
    }

    /// The regular glass at 44, 48 and 62 pt has the lengths read on the round button, the search bar and the tab
    /// bar; in light mode it has the light face.
    #[test]
    fn regular_glass_scales_like_the_reads() {
        let close = |a: f32, b: f32| (a - b).abs() < 1e-4;
        for (h, m) in [(44.0, Material::NAV_BUTTON), (48.0, Material::SEARCH_BAR), (62.0, Material::CLOCK_TAB_BAR)] {
            let r = Material::regular(h, false);
            assert!(close(r.inner_refraction[0], m.inner_refraction[0]) && close(r.inner_refraction[1], m.inner_refraction[1]), "{h}");
            assert!(close(r.outer_refraction[0], m.outer_refraction[0]) && close(r.outer_refraction[1], m.outer_refraction[1]), "{h}");
            assert!(close(r.blur_distance[0], m.blur_distance[0]) && close(r.blur_distance[1], m.blur_distance[1]), "{h}");
            assert!(close(r.shadow[0], m.shadow[0]) && close(r.shadow[1], m.shadow[1]), "{h}");
        }
        let light = Material::regular(22.0, true);
        assert!(close(light.face_black, Material::NAV_BUTTON_LIGHT.face_black) && close(light.face_white, Material::NAV_BUTTON_LIGHT.face_white));
    }
}
