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
    /// UIKit's own glass (buttons, bar items, glass effects): its face follows the luma behind it (glass.wgsl)
    pub adaptive: Adaptive,
    /// the edge bleed (`glass_background_sdf_lph`; alerts)
    pub bleed: Bleed,
}

/// glassBackground's edge bleed, as `glass_background_sdf_lph` draws it (read 2026-12-11: the function's AIR printed
/// from QuartzCore's default.metallib, field layout `GlassBackgroundUniforms` 8–10 / 19–21 / 35–37 / 39, values from
/// the alerts' CA filters and the GPU dumps). Near the rim the backdrop is sampled again, shifted outward by the bevel
/// (amount · (1 − √(t(2 − t))), t = depth / height) and blurred by its own radius, put through its own colour matrix
/// (black / white / saturation) and mixed over the glass by (k² · w)² · opacity: w = the distance ramp 0 → 1 between
/// distance0 and distance1 (1 inside the shape), k = x · luma(glass) + y with (x, y) = (blend, 1 − max(blend, 0)) from
/// BleedDarkenBlend (0 → (0, 1); the light alert's 1 → (1, 0), read on the Reset sheet's GPU uniforms; −1 → (−1, 1)).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Bleed {
    pub amount: f32,
    pub height: f32,
    pub blur_radius: f32,
    pub opacity: f32,
    pub distance: [f32; 2],
    pub black: f32,
    pub white: f32,
    pub saturation: f32,
    pub darken: f32,
}

impl Bleed {
    pub const NONE: Bleed =
        Bleed { amount: 0.0, height: 1.0, blur_radius: 0.0, opacity: 0.0, distance: [1.0, 0.0], black: 0.0, white: 1.0, saturation: 1.0, darken: 0.0 };

    fn lerp(a: &Bleed, b: &Bleed, t: f32) -> Bleed {
        let l = |x: f32, y: f32| x + (y - x) * t;
        Bleed {
            amount: l(a.amount, b.amount),
            height: l(a.height, b.height),
            blur_radius: l(a.blur_radius, b.blur_radius),
            opacity: l(a.opacity, b.opacity),
            distance: [l(a.distance[0], b.distance[0]), l(a.distance[1], b.distance[1])],
            black: l(a.black, b.black),
            white: l(a.white, b.white),
            saturation: l(a.saturation, b.saturation),
            darken: l(a.darken, b.darken),
        }
    }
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
    /// the home-screen widget stack's glass well (rW3, 2026-12-12): a 1.3, b −0.4, offset +0.3
    StackWell,
}

impl Vibrant {
    fn coefficients(self) -> [f32; 3] {
        match self {
            Vibrant::Controls => [3.0, -1.65, 0.15],
            Vibrant::Lens => [1.5, -1.0, 0.75],
            Vibrant::BarLight => [1.5, -1.4, 0.9],
            Vibrant::StackWell => [1.3, -0.4, 0.3],
        }
    }
}

pub mod global_light;

/// S1MP1E_LIGHT_DEBUG (devtools builds only): global highlight bands drawn tall and white.
fn light_debug() -> bool {
    static ON: std::sync::OnceLock<bool> = std::sync::OnceLock::new();
    *ON.get_or_init(|| crate::dev::on("S1MP1E_LIGHT_DEBUG"))
}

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
        adaptive: Adaptive::Off,
        bleed: Bleed::NONE,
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

    /// The home-screen widget stack's glass well (iOS lab rW3, 2026-12-12: SpringBoard's _GlassGroupView →
    /// UISDFBackdropView's glassBackground, read while the stack was scrolled): behind the paging widgets, 168.667 pt
    /// with a corner of 30.653 – 32.633 (ui/stack.rs). Weak refraction, a 2-pt blur, no shadow.
    pub const STACK_WELL: Material = Material {
        inner_refraction: [-12.6, 3.81],
        outer_refraction: [0.0, 1.0],
        refraction_distance: [-1.0, -0.6667],
        refraction_opacity: 0.2,
        blur_radius: 2.0,
        blur_distance: [-15.0, -1.0, 0.0, 0.0],
        blur_opacity: [1.0, 0.5, 0.5, 1.0, 1.0],
        face_black: 0.075,
        face_white: 0.95,
        face_saturation: 1.06,
        fill: [0.0, 0.0, 0.0, 0.1],
        shadow: [18.75, 12.0],
        shadow_opacity: 0.0,
        light: Light::Global,
        vibrant: Vibrant::StackWell,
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
        adaptive: Adaptive::Bar,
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
            adaptive: if t < 0.5 { a.adaptive } else { b.adaptive },
            bleed: Bleed::lerp(&a.bleed, &b.bleed, t),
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
            adaptive: Adaptive::Off,
            bleed: Bleed::NONE,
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

    /// The lens a UISlider knob (and a UISwitch knob, a segmented control's selection: every control lens) lifts into, as
    /// iOS draws it: the Brightness slider's lifted lens read from the GPU's glass
    /// uniforms (glass-dump2.txt, 57.33 × 37; glass-live-values.md) — inner refraction −h/2 over 0.18 h, no outer
    /// refraction, blur 9.6 with a clear centre (opacity 0 → 0.25 → 0.6 → 0.8 from 10 pt inside to the rim), face levels
    /// 0.9 + 0.1 at saturation 1.11, shadow h/4 moved 7 down over a radius of 8 (opacity 0.18, face 1.08, colour
    /// (0.34, 0.46, 0.56) − 0.08 × backdrop: a blue-grey halo on black). (The knob's
    /// 0.12 / 3 / 7 shadow is its innerShadowView, drawn inside the lens: Painter::inner_shadow.)
    pub fn slider_lens(p: f32, h: f32) -> Material {
        let q = p.clamp(0.0, 1.0);
        Material {
            inner_refraction: [-0.5 * h * q, 0.18 * h * q],
            outer_refraction: [0.0, 0.0],
            // 9.6 on the 37 pt lens; every input of this lens follows its height (the switch's aberration 2.11 and
            // offset 22.3 at 40.1 pt are the slider's 1.947 and 20.56 scaled)
            blur_radius: 9.6 / 37.0 * h * q,
            blur_distance: [-10.0, 0.0, 0.0, 0.0],
            blur_opacity: [0.0, 0.25, 0.6, 0.8, 0.8],
            face_black: 0.1,
            face_white: 1.0,
            face_saturation: 1.11,
            face_opacity: q,
            shadow: [0.25 * h * q, 0.0],
            shadow_offset: [0.0, 7.0],
            shadow_radius: 8.0 * q,
            shadow_opacity: 0.18 * q,
            // its colour (0.34, 0.46, 0.56) − 0.08 × backdrop: this fill at full weight plus the SDR 0.08 (face 1.08)
            sdr_shadow_opacity: 0.08 * q,
            shadow_fill: [0.34, 0.46, 0.56, q],
            ..Material::lens(p)
        }
    }

    /// `slider_lens` packed for glass.wgsl, with its glassForeground (read): aberration 1.947 at −15°, the edge ramp from
    /// h/5 in (7.4 on a 37 pt lens), opacity 1 → 0. `warp` = the content lensing's (amount, bevel) pt, (0, 0) for none.
    pub fn slider_lens_gpu(p: f32, shape: &Shape, centre_px: [f32; 2], warp: [f32; 2]) -> GlassGpu {
        let h = shape.half[1] * 2.0;
        let q = p.clamp(0.0, 1.0);
        Self::lens_pack(Material::slider_lens(p, h), p, shape, centre_px, [warp[0] * q, if warp[1] > 0.0 { 1.0 / (warp[1] * q).max(1e-3) } else { 0.0 }])
    }

    /// A UISwitch knob's lens (rL3, rL7): every input the slider lens's scaled by its height (inner −19.17 / 6.9, shadow
    /// 9.58, aberration 2.018 / offset 21.3 at 38.33 pt), and its BackdropView displaced by 9 while held (the slider's 0) —
    /// the tab bar lens's displacement, 9 over 36 pt.
    pub fn switch_lens_gpu(p: f32, shape: &Shape, centre_px: [f32; 2]) -> GlassGpu {
        let h = shape.half[1] * 2.0;
        let q = p.clamp(0.0, 1.0);
        Self::lens_pack(Material::slider_lens(p, h), p, shape, centre_px, [9.0 * q, 1.0 / 36.0])
    }

    /// A UISegmentedControl's selection lens (rL7, 140 × 44 held): inner refraction −h/4 over 0.1 h (−11 / 4.4), shadow
    /// h/4 moved 7 down over 8 at 0.1 in black (SDR 0.08), the same glassForeground as the others (2.316 / 24.44 at
    /// 44 pt) and the BackdropView displaced by 9; blur and face as the slider lens.
    pub fn segment_lens_gpu(p: f32, shape: &Shape, centre_px: [f32; 2]) -> GlassGpu {
        let h = shape.half[1] * 2.0;
        let q = p.clamp(0.0, 1.0);
        let m = Material {
            inner_refraction: [-0.25 * h * q, 0.1 * h * q],
            shadow_opacity: 0.1 * q,
            shadow_fill: [0.0, 0.0, 0.0, q],
            ..Material::slider_lens(p, h)
        };
        Self::lens_pack(m, p, shape, centre_px, [9.0 * q, 1.0 / 36.0])
    }

    fn lens_pack(m: Material, p: f32, shape: &Shape, centre_px: [f32; 2], warp: [f32; 2]) -> GlassGpu {
        let h = shape.half[1] * 2.0;
        let q = p.clamp(0.0, 1.0);
        let mut g = m.to_gpu(shape, centre_px, (4.0 * p).min(1.0));
        g.warp = [warp[0], warp[1], q, 0.0];
        g.aberr = [1.947 / 37.0 * h * q, -0.2618 * q + std::f32::consts::FRAC_PI_2 * (1.0 - q), 0.2 * h * q, q];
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
        adaptive: Adaptive::Button,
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

    /// UIKit's regular glass on a control `h` pt tall (UIButton's glass configuration, UIGlassEffect, bar items in the
    /// catalog; rK1 / rA1 / rA2 2026-12-09/10). Every length is a fixed fraction of the height — inner refraction
    /// −0.8 h over h/4, outer refraction 0.2 h over h/8, blur distance −h/2, shadow 0.625 h over 0.4 h (read at 24.33,
    /// 31, 44, 47, 48 and 64 pt). Blur, shadow opacity and SDR shadow run from the 48 pt glass's to the large
    /// platter's over 48 … 160 pt (1.333 → 4, base → 0.25, 0.08 → 0.24; read at 47, 64, 127, 152.33, 264 pt). The face
    /// follows the luma behind it (glass.wgsl `adaptive_face`); the look is the appearance's own: dark (black fill,
    /// shadow 0.4) in dark mode, light (white fill, shadow 0.5 tinted black 0.05 at saturation 1.8, clamp 1.06961 once
    /// white reaches 1.03) in light mode. iOS flips the look over very bright (dark mode, m > 0.9) or very dark (light
    /// mode, m < 0.2) backdrops together with the content on it; that flip is not drawn (the labels on the glass would
    /// have to flip with it).
    pub fn regular(h: f32, light: bool) -> Material {
        let s = ((h - 48.0) / 112.0).clamp(0.0, 1.0);
        let base = if light { 0.5 } else { 0.4 };
        let dark = Material {
            blur_radius: 1.333 + 2.667 * s,
            blur_distance: [-22.0, -1.0, 0.0, 0.0],
            blur_opacity: [1.0, 0.5, 0.5, 1.0, 1.0],
            face_black: 0.1,
            face_white: 0.45,
            face_saturation: 1.0,
            fill: [0.0, 0.0, 0.0, 0.25],
            refraction_opacity: 0.3,
            shadow_opacity: base - (base - 0.25) * s,
            shadow_radius: 24.0,
            shadow_offset: [0.0, 8.0],
            sdr_shadow_opacity: 0.08 + 0.16 * s,
            shadow_saturation: 1.0,
            adaptive: Adaptive::Button,
            ..Material::BASE
        };
        // the light look over white (the shader takes the face from the luma)
        let face = if light {
            Material {
                face_black: 0.85,
                face_white: 1.03,
                fill: [1.0, 1.0, 1.0, 0.25],
                shadow_saturation: 1.8,
                shadow_fill: [0.0, 0.0, 0.0, 0.05],
                clamp: 1.06961,
                ..dark
            }
        } else {
            dark
        };
        let mut blur_distance = face.blur_distance;
        blur_distance[0] = -0.5 * h;
        Material {
            // capped at −60 over 20 pt on large glass (the alert platter's read)
            inner_refraction: [-(0.8 * h).min(60.0), (0.25 * h).min(20.0)],
            outer_refraction: [0.2 * h, 0.125 * h],
            blur_distance,
            shadow: [0.625 * h, 0.4 * h],
            ..face
        }
    }

    /// UIKit's bar glass on a bar item `h` pt tall: a navigation bar's item group, a toolbar, a tab bar, a tab accessory
    /// (read in real apps: Clock's navigation bar group 393 × 54 and tab bar, rA4 2026-12-10; Settings' bottom search
    /// bar, rA3; Clock's tab bar, rC2). The lengths are `regular`'s fractions of the height; in dark mode the face is
    /// saturation 1.3 without a fill (white 0.45 + m, black max(0.1, m − 0.15): glass.wgsl), blur 0.6667 at every
    /// size, shadow `regular`'s opacity (0.4 → 0.25 over 48 … 160 pt; Clock's 62 pt bar 0.38125) and SDR 0.08 → 0.24
    /// (Clock 0.1). Light mode reads the button glass's light look (Phone's tab bar: black 0.85, white 1.03, white
    /// fill 0.25, blur 1.667, shadow 0.46875 at 62 pt), so it is `regular`'s light material.
    /// (The catalog window over Settings drew bars with the button face, S 1 + black fill; the real apps never do.)
    pub fn bar(h: f32, light: bool) -> Material {
        let r = Material::regular(h, light);
        if light {
            return r;
        }
        Material { blur_radius: 0.6667, face_saturation: 1.3, fill: [0.0, 0.0, 0.0, 0.0], adaptive: Adaptive::Bar, ..r }
    }

    /// This (luma-following) material with a face the CPU worked out (`Face`, animated per element); the shader then
    /// draws it as a fixed face. `h`: the element's resting height (the shadow's size dependence).
    pub fn with_face(self, f: &Face, h: f32) -> Material {
        let s = ((h - 48.0) / 112.0).clamp(0.0, 1.0);
        Material {
            face_black: f.black,
            face_white: f.white,
            face_saturation: f.saturation,
            fill: [f.fill_grey, f.fill_grey, f.fill_grey, f.fill_a],
            blur_radius: f.blur,
            shadow_opacity: f.shadow_base - (f.shadow_base - 0.25) * s,
            shadow_saturation: f.shadow_saturation,
            shadow_fill: [0.0, 0.0, 0.0, f.shadow_fill],
            clamp: f.clamp,
            adaptive: Adaptive::Off,
            ..self
        }
    }

    /// UIAlertController's glass on an alert `h` pt tall (rK1 alert1–3 and the action sheet / popover, dark, 2026-12-09):
    /// inner refraction −60 over 20 (capped), outer 0.2 h over h/8, blur 4 from −h/2, face black 0.2 / white 0.6 /
    /// saturation 1 with a black fill at 0.4, shadow 75 over 0.4 h at 0.25 (radius 24, offset 8), SDR 0.24. Its edge
    /// bleed (0.35 h at 0.8) is not drawn (no bleed pass yet); the light appearance is not read yet (the dark values).
    pub fn alert(h: f32, light: bool) -> Material {
        // the size-dependent inputs run from the 64 pt glass's to the large platter's over 64 … 160 pt (rA2: a 152.33 pt
        // alert, t 0.920 → blur 3.817, shadow 0.260, SDR 0.229, contribution 0.920; rK1: 264 pt → 4 / 0.25 / 0.24 / 1;
        // a 127 pt menu, t 0.656 → 3.214 / 0.294 / 0.193 / 0.656)
        let t = ((h - 64.0) / 96.0).clamp(0.0, 1.0);
        let dark = Material {
            inner_refraction: [-60.0, 20.0],
            outer_refraction: [0.2 * h, 0.125 * h],
            refraction_opacity: 0.3,
            blur_radius: 1.714 + 2.286 * t,
            blur_distance: [-0.5 * h, -1.0, 0.0, 0.0],
            blur_opacity: [1.0, 0.5, 0.5, 1.0, 1.0],
            face_black: 0.2,
            face_white: 0.6,
            face_saturation: 1.0,
            fill: [0.0, 0.0, 0.0, 0.4],
            shadow: [75.0, 0.4 * h],
            shadow_offset: [0.0, 8.0],
            shadow_radius: 24.0,
            shadow_blur_radius: 40.0,
            shadow_opacity: 0.379 - 0.129 * t,
            sdr_shadow_opacity: 0.103 + 0.137 * t,
            shadow_saturation: 1.0,
            shadow_fill: [0.0, 0.0, 0.0, 0.0],
            shadow_contribution: t,
            // edge bleed (rA2 alertover, 152.33 pt: amount = height 53.32 = 0.35 h, blur 106.63 = 0.7 h, opacity
            // 0.7361 = 0.8 t, colour black 0 / white 0.5 / saturation 1, no darkening; rA1 lightalert, 264.33 pt: blur 160
            // = the cap)
            bleed: Bleed {
                amount: 0.35 * h,
                height: 0.35 * h,
                blur_radius: (0.7 * h).min(160.0),
                opacity: 0.8 * t,
                distance: [1.0, 0.0],
                black: 0.0,
                white: 0.5,
                saturation: 1.0,
                darken: 0.0,
            },
            ..Material::BASE
        };
        if !light {
            return dark;
        }
        // light (rA1 lightalert): face black 0.5 / white 1.03 with a white fill at 0.4, shadow tinted black 0.12 at
        // saturation 1.8, clamp 1.06961
        // the light alert's bleed: near white (black 0.9 / white 1 / saturation 1.2) at 0.5, darkened by the glass's luma
        Material {
            face_black: 0.5,
            face_white: 1.03,
            fill: [1.0, 1.0, 1.0, 0.4],
            shadow_saturation: 1.8,
            shadow_fill: [0.0, 0.0, 0.0, 0.12],
            clamp: 1.06961,
            bleed: Bleed { opacity: 0.5 * t, black: 0.9, white: 1.0, saturation: 1.2, darken: 1.0, ..dark.bleed },
            ..dark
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
        // a global highlight takes the global light's spread and multiplies its colour by its opacity
        // (CA::OGL::SDFNode::apply); the frame that draws one keeps drawing while the light moves
        let global = (self.light == Light::Global).then(|| {
            global_light::mark_used();
            global_light::current()
        });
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
        let b = self.bleed;
        let bleed_cm = saturation_rows(b.saturation, b.white - b.black, [b.black; 3]);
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
            // the adaptive face: 1 UIKit button glass, 2 bar glass; negative in the light look (it has a white fill)
            shadow3: [
                0.0,
                self.clamp,
                0.0,
                match self.adaptive {
                    Adaptive::Off => 0.0,
                    _ if self.fill[0] > 0.5 && self.fill[3] > 0.0 => -1.0,
                    Adaptive::Button => 1.0,
                    Adaptive::Bar => 2.0,
                },
            ],
            face_cm0: face[0],
            face_cm1: face[1],
            face_cm2: face[2],
            shadow_cm0: shadow[0],
            shadow_cm1: shadow[1],
            shadow_cm2: shadow[2],
            hl_dirs: self.light_dirs(),
            // height 1 pt, spread π/2 (cos 0) or the global light's, amount 0.5 (Schlick bias 1/0.5 − 2 = 0)
            // (S1MP1E_LIGHT_DEBUG, devtools: a global band 6 pt tall in plain white, to see where the light puts it)
            hl: [if global.is_some() && light_debug() { 6.0 } else { 1.0 }, global.map_or(0.0, |g| g.cos_spread), self.curvature, 0.0],
            vib: if global.is_some() && light_debug() { [0.0, 0.0, 1.0, 1.2] } else { [vib[0], vib[1], vib[2], 1.2] },
            warp: [0.0, 0.0, global.map_or(1.0, |g| g.opacity), 0.0],
            aberr: [0.0; 4],
            morph: [0.0; 4],
            morph2: [0.0; 4],
            bleed: [b.amount, inv(b.height), b.blur_radius, b.opacity],
            bleed2: [b.distance[0], b.distance[1], b.darken, 1.0 - b.darken.max(0.0)],
            bleed_cm0: bleed_cm[0],
            bleed_cm1: bleed_cm[1],
            bleed_cm2: bleed_cm[2],
            group: [0.0; 4],
            members: [-1.0; 4],
            members2: [-1.0; 4],
        }
    }
}

impl Material {
    /// Key and fill light directions, L(θ) = (sin θ, −cos θ) with y down.
    fn light_dirs(&self) -> [f32; 4] {
        use std::f32::consts::{FRAC_PI_2, FRAC_PI_4, PI};
        let (key, fill) = match self.light {
            Light::Local => (-FRAC_PI_4, 3.0 * FRAC_PI_4),
            // iOS turns this with the device; here the cursor does (global_light)
            Light::Global => {
                let g = global_light::current().angle;
                (g + FRAC_PI_2, PI + g + FRAC_PI_2)
            }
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

/// The backdrop's luma at a coarse level, read back from the GPU (render::luma): `w` × `h` texels, each covering
/// `sx` × `sy` window px.
#[derive(Clone, Debug)]
pub struct LumaMap {
    pub w: u32,
    pub h: u32,
    pub sx: f32,
    pub sy: f32,
    pub data: Vec<f32>,
}

impl LumaMap {
    /// The mean luma under a window rectangle (px), or None when it lies outside the map.
    pub fn mean(&self, r: [f32; 4]) -> Option<f32> {
        let x0 = (r[0] / self.sx).floor().max(0.0) as i64;
        let y0 = (r[1] / self.sy).floor().max(0.0) as i64;
        let x1 = ((r[0] + r[2]) / self.sx).ceil().min(self.w as f32) as i64;
        let y1 = ((r[1] + r[3]) / self.sy).ceil().min(self.h as f32) as i64;
        if x1 <= x0 || y1 <= y0 {
            return None;
        }
        let mut sum = 0.0;
        let mut n = 0.0;
        for y in y0..y1 {
            for x in x0..x1 {
                sum += self.data[(y as u32 * self.w + x as u32) as usize];
                n += 1.0;
            }
        }
        Some(sum / n)
    }
}

/// The face a luma-following UIKit glass shows (rA1 / rA2 / rA4 / rA5, 2026-12-10/11), m = the luma it samples
/// (30/31 of the mean behind it): black max(0.1, m − 0.15); white 0.45 + m up to 0.9 in the dark look, 1.03 in the
/// light look; the button's dark look adds black at min(0.5, 0.25 + 5m/14), the bar's has saturation 1.3 and no fill;
/// the light look adds white at min(0.6, 0.75 − m/2), its shadow is 0.5-based, tinted black 0.05 at saturation 1.8,
/// with the clamp opened to 1.06961 once white reaches 1.03. A bar's dark look blurs 0.6667, everything else blurs
/// by its height. When m or the look changes every value moves on one critically damped 0.5 s spring, about 80 ms
/// after the backdrop changed (rA5, 30 Hz read) — ui::Ui::glass_face runs that.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Face {
    pub black: f32,
    pub white: f32,
    pub saturation: f32,
    /// the fill's grey (0 black … 1 white) and alpha
    pub fill_grey: f32,
    pub fill_a: f32,
    /// 0 dark look … 1 light look (the content on the glass follows it)
    pub look: f32,
    pub shadow_base: f32,
    pub shadow_saturation: f32,
    pub shadow_fill: f32,
    pub clamp: f32,
    pub blur: f32,
}

impl Face {
    pub const N: usize = 11;

    pub fn of(kind: Adaptive, light_look: bool, m: f32, h: f32) -> Face {
        let s = ((h - 48.0) / 112.0).clamp(0.0, 1.0);
        let blur = 1.333 + 2.667 * s;
        let black = (m - 0.15).max(0.1);
        if light_look {
            let white = (0.45 + m).min(1.03);
            return Face {
                black,
                white,
                saturation: 1.0,
                fill_grey: 1.0,
                fill_a: (0.75 - 0.5 * m).min(0.6),
                look: 1.0,
                shadow_base: 0.5,
                shadow_saturation: 1.8,
                shadow_fill: 0.05,
                clamp: if white >= 1.03 - 1e-4 { 1.06961 } else { 1.0 },
                blur,
            };
        }
        let white = (0.45 + m).min(0.9);
        let bar = kind == Adaptive::Bar;
        Face {
            black,
            white,
            saturation: if bar { 1.3 } else { 1.0 },
            fill_grey: 0.0,
            fill_a: if bar { 0.0 } else { (0.25 + m * 5.0 / 14.0).min(0.5) },
            look: 0.0,
            shadow_base: 0.4,
            shadow_saturation: 1.0,
            shadow_fill: 0.0,
            clamp: 1.0,
            blur: if bar { 0.6667 } else { blur },
        }
    }

    pub fn to_array(self) -> [f32; Face::N] {
        [
            self.black,
            self.white,
            self.saturation,
            self.fill_grey,
            self.fill_a,
            self.look,
            self.shadow_base,
            self.shadow_saturation,
            self.shadow_fill,
            self.clamp,
            self.blur,
        ]
    }

    pub fn from_array(a: [f32; Face::N]) -> Face {
        Face {
            black: a[0],
            white: a[1],
            saturation: a[2],
            fill_grey: a[3],
            fill_a: a[4],
            look: a[5].clamp(0.0, 1.0),
            shadow_base: a[6],
            shadow_saturation: a[7],
            shadow_fill: a[8],
            clamp: a[9],
            blur: a[10],
        }
    }
}

/// How a glass's face follows the luma behind it (CABackdropLayer tracksLuma; glass.wgsl `adaptive_face`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Adaptive {
    /// a fixed face (menus, alerts, the lens, the Edit capsule)
    Off,
    /// UIKit's button glass: saturation 1, a black fill in the dark look / a white fill in the light look
    Button,
    /// UIKit's bar glass: saturation 1.3, no fill (dark look)
    Bar,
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
    /// edge bleed: amount pt, 1/height, blur radius pt, opacity
    pub bleed: [f32; 4],
    /// its distance ramp d0, d1 (pt) and darkening k = x · luma + y
    pub bleed2: [f32; 4],
    pub bleed_cm0: [f32; 4],
    pub bleed_cm1: [f32; 4],
    pub bleed_cm2: [f32; 4],
    /// glass group (`resolve_groups`): x members (0 = none), y smoothness pt, z the member whose material the group uses
    /// (index in this scene's glass list), w this element's slot in the group — before resolving, w is the group id
    pub group: [f32; 4],
    /// the members' indices in this scene's glass list (−1 = none), at most `GROUP_MAX`
    pub members: [f32; 4],
    pub members2: [f32; 4],
}

// ---------------------------------------------------------------- glass groups
//
// iOS 26 draws the glass of one container (UIKit's _GlassGroupView / SwiftUI's GlassEffectContainer) as ONE CASDFLayer:
// every element is a CASDFElementLayer ("union") rendered into a single distance field, so two pieces of glass that come
// close grow a liquid bridge and merge, and the whole group has one glass material (its CABackdropLayer's one
// glassBackground filter). Read 2026-12-11 from the user's iOS 26.6.2 (ios26rt, probe v38 layer trees of 16 apps):
// - the tab bar's container (_UITabBarContainerWrapperView: bar, bottom accessory, search tab): smoothness 6, its glass
//   the tab bar's (Music: inner refraction −49.6 = −0.8 × 62 with the 48 pt accessory in the group);
// - the navigation bar's (NavigationBarPlatterContainer) and the floating toolbar's (SwiftUI FloatingBarContainer):
//   smoothness 12;
// - single-element glass (lenses, buttons on their own): 0.
// The union itself is QuartzCore's ShaderUtils::sdf_union (printed from the AIR, glass.wgsl `ios_union`).

/// Tab bar + its bottom accessory (UITabBar's glass group, smoothness 6).
pub const GROUP_TAB_BAR: u32 = 1;
/// The Play row above the tab bar: version picker + Play (a floating bar's items, smoothness 12).
pub const GROUP_PLAY_ROW: u32 = 2;
/// Navigation bar items on a page's title row (smoothness 12).
pub const GROUP_NAV: u32 = 3;
/// The Mods page's select-mode toolbar (smoothness 12).
pub const GROUP_TOOLBAR: u32 = 4;
/// iOS's smoothness of the tab bar's group and of the navigation bar's / toolbars' (pt).
pub const SMOOTH_TAB_BAR: f32 = 6.0;
pub const SMOOTH_BAR: f32 = 12.0;
/// At most this many members per group (two vec4 of indices).
pub const GROUP_MAX: usize = 8;

impl GlassGpu {
    /// This glass joins group `id` (merged with the group's other glass by `resolve_groups`).
    pub fn grouped(mut self, id: u32, smoothness: f32) -> GlassGpu {
        self.group = [0.0, smoothness, 0.0, id as f32];
        self
    }
}

/// Before drawing: for every group with two or more visible members, write each member's group record (count,
/// smoothness, the material member, its slot) and the member list. A menu morphing out of a button (its own two-shape
/// glass) leaves its group, as iOS presents menus in a container of their own. The material member is the tallest (then
/// widest), as iOS's tab bar group takes the bar's material.
pub fn resolve_groups(glass: &mut [GlassGpu]) {
    // (id, smoothness, members in drawing order)
    let mut groups: Vec<(f32, f32, Vec<usize>)> = Vec::new();
    for (i, g) in glass.iter().enumerate() {
        let id = g.group[3];
        if id <= 0.0 || g.morph2[2] > 0.0 || g.blur[3] <= 0.0 {
            continue;
        }
        match groups.iter_mut().find(|(gid, _, _)| *gid == id) {
            Some((_, _, m)) if m.len() < GROUP_MAX => m.push(i),
            Some(_) => {}
            None => groups.push((id, g.group[1], vec![i])),
        }
    }
    for g in glass.iter_mut() {
        g.group = [0.0; 4];
        g.members = [-1.0; 4];
        g.members2 = [-1.0; 4];
    }
    for (_, k, m) in groups.iter().filter(|(_, _, m)| m.len() >= 2) {
        let k = *k;
        let leader = *m
            .iter()
            .max_by(|&&a, &&b| {
                let (ha, hb) = (glass[a].rect[3], glass[b].rect[3]);
                ha.partial_cmp(&hb)
                    .unwrap_or(std::cmp::Ordering::Equal)
                    .then(glass[a].rect[2].partial_cmp(&glass[b].rect[2]).unwrap_or(std::cmp::Ordering::Equal))
            })
            .unwrap_or(&m[0]);
        let idx: [f32; GROUP_MAX] = std::array::from_fn(|i| m.get(i).map_or(-1.0, |&j| j as f32));
        for (slot, &j) in m.iter().enumerate() {
            glass[j].group = [m.len() as f32, k, leader as f32, slot as f32];
            glass[j].members = [idx[0], idx[1], idx[2], idx[3]];
            glass[j].members2 = [idx[4], idx[5], idx[6], idx[7]];
        }
    }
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
    /// Glass groups (iOS glass containers): members find each other, the tallest lends its material, a lone member, a
    /// faded one and a morphing menu stay out.
    #[test]
    fn glass_groups_resolve_like_ios_containers() {
        let m = Material::bar(48.0, false);
        let bar = m.to_gpu(&Shape::capsule(351.0, 62.0), [500.0, 700.0], 1.0).grouped(GROUP_TAB_BAR, SMOOTH_TAB_BAR);
        let acc = m.to_gpu(&Shape::capsule(351.0, 48.0), [500.0, 630.0], 1.0).grouped(GROUP_TAB_BAR, SMOOTH_TAB_BAR);
        let lone = m.to_gpu(&Shape::capsule(44.0, 44.0), [100.0, 50.0], 1.0).grouped(GROUP_NAV, SMOOTH_BAR);
        let plain = m.to_gpu(&Shape::capsule(44.0, 44.0), [200.0, 50.0], 1.0);
        let mut gone = m.to_gpu(&Shape::capsule(44.0, 44.0), [260.0, 50.0], 0.0).grouped(GROUP_NAV, SMOOTH_BAR);
        gone.blur[3] = 0.0;
        let mut list = vec![acc, plain, bar, lone, gone];
        resolve_groups(&mut list);
        // the accessory and the bar: two members, smoothness 6, the bar (taller, index 2) lends the material
        assert_eq!(list[0].group, [2.0, 6.0, 2.0, 0.0]);
        assert_eq!(list[2].group, [2.0, 6.0, 2.0, 1.0]);
        assert_eq!(list[0].members, [0.0, 2.0, -1.0, -1.0]);
        assert_eq!(list[2].members2, [-1.0; 4]);
        // a group of one (the faded member does not count) and ungrouped glass draw on their own
        for i in [1, 3, 4] {
            assert_eq!(list[i].group, [0.0; 4]);
            assert_eq!(list[i].members, [-1.0; 4]);
        }
        // a menu morphing out of a grouped button leaves the group
        let mut morph = m.to_gpu(&Shape::capsule(120.0, 48.0), [300.0, 600.0], 1.0).grouped(GROUP_PLAY_ROW, SMOOTH_BAR);
        morph.morph2[2] = 1.0;
        let play = m.to_gpu(&Shape::capsule(230.0, 48.0), [480.0, 600.0], 1.0).grouped(GROUP_PLAY_ROW, SMOOTH_BAR);
        let mut row = vec![morph, play];
        resolve_groups(&mut row);
        assert_eq!(row[0].group[0], 0.0);
        assert_eq!(row[1].group[0], 0.0);
    }

    /// The GPU struct stays a whole number of vec4s (glass.wgsl's `struct Glass`: 31 vec4).
    #[test]
    fn glass_gpu_layout_matches_the_shader() {
        assert_eq!(std::mem::size_of::<GlassGpu>(), 31 * 16);
    }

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
        // the light look, and the size-dependent inputs (rA1: 64 pt → blur 1.714, shadow 0.3786 dark / 0.4643 light,
        // SDR 0.1029; rK1: 264 pt alert platter → 4 / 0.25 / 0.24)
        let light = Material::regular(22.0, true);
        assert!(light.fill[0] > 0.5 && close(light.shadow_opacity, 0.5) && light.adaptive == Adaptive::Button);
        let (d64, l64) = (Material::regular(64.0, false), Material::regular(64.0, true));
        assert!(close(d64.blur_radius, 1.714) || (d64.blur_radius - 1.714).abs() < 2e-3, "{}", d64.blur_radius);
        assert!((d64.shadow_opacity - 0.3786).abs() < 2e-4 && (l64.shadow_opacity - 0.4643).abs() < 2e-4);
        assert!((d64.sdr_shadow_opacity - 0.1029).abs() < 2e-4);
        let big = Material::regular(264.0, false);
        assert!(close(big.blur_radius, 4.0) && close(big.shadow_opacity, 0.25) && close(big.sdr_shadow_opacity, 0.24));
    }
}
