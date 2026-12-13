//! The window's own title bar (the system one is hidden): the window controls at the top left — close, minimize,
//! zoom — and the strip around them that moves the window (main.rs: drag, double-click to zoom, right-click for the
//! system menu; the edges resize).
//!
//! The controls are iPadOS's (iOS and iPadOS 27 UI Kit in Figma, "_Window Controls", read through its CSS and SVG
//! exports): at rest a 41 × 22 capsule holding three 6 pt dots 4.5 pt apart — glass with the coloured dots while the
//! window is the active one; a quaternary fill, a hairline edge and secondary-label dots while it is not. With the
//! pointer over it the capsule grows, as iPadOS's does when its dots are tapped, around macOS's full-size buttons
//! (macOS 27 UI Kit, "Window Controls/Standard": 14 pt circles 9 pt apart, the first 18 pt from the left, centred in
//! the 40 pt strip), each showing its glyph; it keeps the 8 pt it has around the dots, its ends round with the outer
//! buttons. The glass is iOS's regular glass at the capsule's height (`Material::regular`).
//!
//! macOS's buttons are fills under inner shadows with their own blend modes (overlay deepens the top and the edge,
//! plus-lighter draws the crest and the light lines, normal draws the rims) and, in light mode, a faint glow below.
//! They are rasterized here on the CPU the way the SVG filters compose, at the exact pixel size, and drawn as
//! pictures; the glyphs (the kit has none) are our own.

use super::icons::Icon;
use super::images;
use super::style::{self, spring};
use super::{inside, Hit, Key, Layer, Painter, Ui, WindowAction};
use crate::core::IconSrc;
use crate::glass::Material;
use std::sync::Arc;

/// Height of the strip at the top that moves the window (pt).
pub const TITLE_BAR: f32 = 40.0;
/// The launcher's top row: the window controls, 開始遊戲's account chip and 最近更新's ✕ share its centre line and keep
/// the same distance from their edge of the window (user 2026-12-12: 「紅綠燈的位置怪怪的」 — the controls sat in the
/// corner above the row —, 「✕上下距離要和左右一樣」: a 44 pt item 22 from the top and 22 from the side).
pub const ROW_CY: f32 = 44.0;
pub const ROW_EDGE: f32 = 22.0;
/// iPadOS's capsule at rest, and its three dots, centred in it.
const REST: [f32; 2] = [41.0, 22.0];
const DOT: f32 = 6.0;
const DOT_GAP: f32 = 4.5;
/// macOS's buttons the capsule grows around: 14 pt, 9 pt apart, the first where the capsule's padding puts it with the
/// capsule's left end on the row's edge distance.
const DIAMETER: f32 = 14.0;
const GAP: f32 = 9.0;
const LEFT: f32 = ROW_EDGE + PAD;
/// The room the capsule keeps around what it holds: (22 − 6) / 2 at rest, the same around the grown buttons.
const PAD: f32 = (REST[1] - DOT) * 0.5;
/// The inactive capsule's hairline, outside its edge.
const EDGE: f32 = 0.5;
/// The picture each button is drawn into: the button in the middle, room around it for its glow.
const BOX: f32 = 20.0;
/// How far grown the controls must be for a press on them to count.
const GROWN: f32 = 0.9;

const fn rgba(r: u8, g: u8, b: u8, a: f32) -> [f32; 4] {
    [r as f32 / 255.0, g as f32 / 255.0, b as f32 / 255.0, a]
}

/// The dots of the active window (the kit's close, minimize, expand).
const DOTS: [[f32; 4]; 3] = [rgba(0xFF, 0x5F, 0x57, 1.0), rgba(0xFE, 0xBC, 0x2F, 1.0), rgba(0x27, 0xC8, 0x40, 1.0)];
/// The inactive window's dots and capsule, [light, dark]: the kit's secondary label and quaternary fill (dark mode
/// takes the same system colours' dark values), and its edge — #EBEBEB laid on with plus-darker, everything under it
/// 0.078 darker, which black at 0.078 is on a light window (dark mode the same, lighter).
const IDLE_DOT: [[f32; 4]; 2] = [rgba(60, 60, 67, 0.6), rgba(235, 235, 245, 0.6)];
const IDLE_FILL: [[f32; 4]; 2] = [rgba(116, 116, 128, 0.08), rgba(118, 118, 128, 0.18)];
const IDLE_EDGE: [[f32; 4]; 2] = [rgba(0, 0, 0, 0.078), rgba(255, 255, 255, 0.078)];

/// How an effect is laid onto what is under it (Figma's effect blend modes, from the kit's SVG export).
#[derive(Clone, Copy, PartialEq)]
enum Blend {
    Normal,
    /// hard light with the layers swapped: deepens the colour under it
    Overlay,
    /// added, clamped: lightens
    PlusLighter,
}

/// One effect of a button, as Figma's SVG export spells it (pt): an inner shadow is everything inside the circle but
/// the circle grown by `grow`, moved by (`dx`, `dy`) and blurred (σ = `sd`); a drop shadow is the circle moved and
/// blurred, outside the circle only.
#[derive(Clone, Copy)]
struct Effect {
    drop: bool,
    dx: f32,
    dy: f32,
    sd: f32,
    grow: f32,
    color: [f32; 4],
    blend: Blend,
}

const fn inner(dx: f32, dy: f32, sd: f32, grow: f32, color: [f32; 4], blend: Blend) -> Effect {
    Effect { drop: false, dx, dy, sd, grow, color, blend }
}

const fn drop(dy: f32, sd: f32, color: [f32; 4]) -> Effect {
    Effect { drop: true, dx: 0.0, dy, sd, grow: 0.0, color, blend: Blend::Normal }
}

/// A button as the kit draws it: its fill and its effects in the order they are applied (the last on top).
struct Look {
    fill: [f32; 4],
    effects: &'static [Effect],
}

use Blend::{Normal, Overlay, PlusLighter};

/// Light mode: a faint glow below; a deeper top (overlay); a lighter crest (plus-lighter); the edge and the left /
/// right rims in the button's deep colour.
const fn light_active(glow: [f32; 4], top: f32, crest: u8, rim: [f32; 4]) -> [Effect; 6] {
    [
        drop(1.5, 0.5, glow),
        inner(0.0, 11.0, 4.5, 5.0, rgba(0, 0, 0, top), Overlay),
        inner(0.0, 5.0, 2.0, 5.0, rgba(crest, crest, crest, 1.0), PlusLighter),
        inner(0.0, 0.0, 0.5, 0.0, [rim[0], rim[1], rim[2], 0.4], Normal),
        inner(2.0, 0.0, 0.125, 1.5, rim, Normal),
        inner(-2.0, 0.0, 0.125, 1.5, rim, Normal),
    ]
}
const LIGHT_CLOSE: [Effect; 6] = light_active(rgba(250, 129, 120, 0.15), 0.55, 26, rgba(196, 0, 0, 1.0));
const LIGHT_MINIMIZE: [Effect; 6] = light_active(rgba(255, 215, 89, 0.15), 1.0, 13, rgba(158, 10, 0, 1.0));
const LIGHT_ZOOM: [Effect; 6] = light_active(rgba(173, 227, 146, 0.15), 0.94, 13, rgba(0, 86, 0, 1.0));

/// Dark mode: the deep colour over the top and around the edge (overlay), a lighter crest, and light lines along the
/// top and the bottom (plus-lighter).
const fn dark_active(deep: [u8; 3], top: f32, edge: f32, crest: u8) -> [Effect; 5] {
    [
        inner(0.0, 17.0, 2.0, 10.0, rgba(deep[0], deep[1], deep[2], top), Overlay),
        inner(0.0, 0.0, 1.5, 0.0, rgba(deep[0], deep[1], deep[2], edge), Overlay),
        inner(0.0, 5.0, 2.0, 3.0, rgba(crest, crest, crest, 1.0), PlusLighter),
        inner(0.0, -1.25, 0.25, 0.75, rgba(128, 128, 128, 1.0), PlusLighter),
        inner(0.0, 1.25, 0.25, 0.75, rgba(153, 153, 153, 1.0), PlusLighter),
    ]
}
const DARK_CLOSE: [Effect; 5] = dark_active([153, 31, 0], 0.4, 0.6, 38);
const DARK_MINIMIZE: [Effect; 5] = dark_active([77, 46, 15], 1.0, 1.0, 22);
const DARK_ZOOM: [Effect; 5] = dark_active([17, 51, 0], 0.6, 0.8, 38);

/// The buttons (close, minimize, zoom) of the active window, [light, dark] — the controls only grow under the
/// pointer, which makes them active as on macOS.
static LOOKS: [[Look; 3]; 2] = [
    [
        Look { fill: rgba(250, 152, 145, 1.0), effects: &LIGHT_CLOSE },
        Look { fill: rgba(255, 218, 102, 1.0), effects: &LIGHT_MINIMIZE },
        Look { fill: rgba(173, 227, 146, 1.0), effects: &LIGHT_ZOOM },
    ],
    [
        Look { fill: rgba(240, 110, 106, 1.0), effects: &DARK_CLOSE },
        Look { fill: rgba(255, 205, 48, 1.0), effects: &DARK_MINIMIZE },
        Look { fill: rgba(88, 199, 59, 1.0), effects: &DARK_ZOOM },
    ],
];

/// The look of button `i` (close, minimize, zoom).
fn look(i: usize, dark: bool) -> &'static Look {
    &LOOKS[usize::from(dark)][i.min(2)]
}

/// The glyphs' colours: the deep tone of each button (the kit's dark-mode overlay colours).
const GLYPHS: [[f32; 4]; 3] = [rgba(153, 31, 0, 0.9), rgba(77, 46, 15, 0.9), rgba(17, 51, 0, 0.9)];

/// The standard normal distribution's CDF (Abramowitz & Stegun 7.1.26 for erf: |error| < 1.5e-7).
fn phi(x: f32) -> f32 {
    let z = x / std::f32::consts::SQRT_2;
    let t = 1.0 / (1.0 + 0.327_591_1 * z.abs());
    let y = 1.0 - (((((1.061_405_4 * t - 1.453_152_1) * t) + 1.421_413_7) * t - 0.284_496_74) * t + 0.254_829_6) * t * (-z * z).exp();
    0.5 * (1.0 + if z >= 0.0 { y } else { -y })
}

/// 0 below `a`, 1 above `b`, smooth between.
fn smoothstep(a: f32, b: f32, x: f32) -> f32 {
    let t = ((x - a) / (b - a)).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

/// Lay `color` (straight, its alpha times `mask`) onto the premultiplied `dst` with `blend` (W3C Compositing: the
/// separable modes mix the blended colour in by the backdrop's alpha; plus-lighter adds and clamps).
fn lay(dst: [f32; 4], color: [f32; 4], mask: f32, blend: Blend) -> [f32; 4] {
    let a = (color[3] * mask).clamp(0.0, 1.0);
    if a <= 0.0 {
        return dst;
    }
    let ab = dst[3];
    let mut out = [0.0f32; 4];
    match blend {
        Blend::PlusLighter => {
            for c in 0..3 {
                out[c] = (dst[c] + color[c] * a).min(1.0);
            }
            out[3] = (ab + a).min(1.0);
        }
        Blend::Normal | Blend::Overlay => {
            for c in 0..3 {
                let cb = if ab > 0.0 { dst[c] / ab } else { 0.0 };
                let mixed = match blend {
                    Blend::Overlay if cb <= 0.5 => 2.0 * cb * color[c],
                    Blend::Overlay => 1.0 - 2.0 * (1.0 - cb) * (1.0 - color[c]),
                    _ => color[c],
                };
                out[c] = color[c] * a * (1.0 - ab) + dst[c] * (1.0 - a) + a * ab * mixed;
            }
            out[3] = a + ab * (1.0 - a);
        }
    }
    out
}

/// Button `look` as Figma renders the kit's SVG, `px` pixels for its `BOX` points: premultiplied RGBA in the top-left
/// of a picture slot (the rest transparent). Inside the circle: the fill, then each inner shadow laid on with its
/// blend (and, held down, 20 % black, as macOS darkens a pressed button); outside: the drop shadow; the circle's edge
/// is anti-aliased between the two.
fn rasterize(look: &Look, pressed: bool, px: u32) -> Vec<u8> {
    let n = images::ICON as usize;
    let mut out = vec![0u8; n * n * 4];
    let k = px as f32 / BOX;
    let r = DIAMETER * 0.5;
    // a pixel's own width keeps an unblurred edge smooth
    let sigma = |sd: f32| (sd * sd + (0.45 / k).powi(2)).sqrt();
    for y in 0..(px as usize).min(n) {
        for x in 0..(px as usize).min(n) {
            let p = [(x as f32 + 0.5) / k - BOX * 0.5, (y as f32 + 0.5) / k - BOX * 0.5];
            let dist = |dx: f32, dy: f32| ((p[0] - dx).powi(2) + (p[1] - dy).powi(2)).sqrt();
            let cov = (0.5 + (r - dist(0.0, 0.0)) * k).clamp(0.0, 1.0);
            let mut inside = [look.fill[0] * look.fill[3], look.fill[1] * look.fill[3], look.fill[2] * look.fill[3], look.fill[3]];
            let mut outside = [0.0f32; 4];
            for e in look.effects {
                // how much of the moved, grown, blurred circle covers this point
                let covered = phi((r + e.grow - dist(e.dx, e.dy)) / sigma(e.sd));
                if e.drop {
                    outside = lay(outside, e.color, covered, Blend::Normal);
                } else {
                    inside = lay(inside, e.color, 1.0 - covered, e.blend);
                }
            }
            if pressed {
                inside = lay(inside, [0.0, 0.0, 0.0, 1.0], 0.2, Blend::Normal);
            }
            let i = (y * n + x) * 4;
            for c in 0..4 {
                let v = inside[c] * cov + outside[c] * (1.0 - cov);
                out[i + c] = (v.clamp(0.0, 1.0) * 255.0).round() as u8;
            }
        }
    }
    out
}

/// The controls `e` of the way from rest (0) to grown (1): the capsule (x, y, w, h), the three centres' x, and the
/// dots' diameter. The capsule keeps its left edge and the top row's centre line; at rest the dots sit in its middle,
/// grown the buttons sit as macOS spaces them.
fn layout(e: f32) -> ([f32; 4], [f32; 3], f32) {
    let lerp = |a: f32, b: f32| a + (b - a) * e;
    let x = LEFT - PAD;
    let w = lerp(REST[0], 3.0 * DIAMETER + 2.0 * GAP + 2.0 * PAD);
    let h = lerp(REST[1], DIAMETER + 2.0 * PAD);
    let first = x + (REST[0] - 3.0 * DOT - 2.0 * DOT_GAP) * 0.5 + DOT * 0.5;
    let centres = [0.0f32, 1.0, 2.0].map(|i| lerp(first + (DOT + DOT_GAP) * i, LEFT + DIAMETER * 0.5 + (DIAMETER + GAP) * i));
    ([x, ROW_CY - h * 0.5, w, h], centres, lerp(DOT, DIAMETER))
}

/// Where the controls end at rest (pt from the window's left edge): page columns on their row keep clear of it.
pub fn controls_rest_right() -> f32 {
    let (cap, _, _) = layout(0.0);
    cap[0] + cap[2]
}

/// The buttons, left to right.
const BUTTONS: [(Hit, Icon); 3] = [(Hit::WinClose, Icon::WindowClose), (Hit::WinMinimize, Icon::WindowMinimize), (Hit::WinZoom, Icon::WindowZoom)];

fn is_control(h: Option<Hit>) -> bool {
    matches!(h, Some(Hit::WinClose | Hit::WinMinimize | Hit::WinZoom))
}

impl Ui {
    /// The window controls, above everything (a sheet or menu included, as on macOS and iPadOS). They grow while the
    /// pointer is over them or one is held, which also gives an inactive window's controls their colours; grown, all
    /// three buttons show their glyph and the one held down darkens.
    pub(super) fn draw_window_buttons(&mut self, p: &mut Painter) {
        let over = is_control(self.hover) || is_control(self.down);
        // the capsule resizes on the spring iOS resizes its glass tab bar with (critically damped, response 0.34 s);
        // the active look comes and goes on the list spring (0.3 s)
        let e = self.anim(Key::WinGrow, if over { 1.0 } else { 0.0 }, spring::BAR_MINIMIZE).clamp(0.0, 1.0);
        let act = self.anim(Key::WinActive, if self.window_active || over { 1.0 } else { 0.0 }, spring::LIST).clamp(0.0, 1.0);
        let quiet = 1.0 - act;
        let dark = !self.pal.light;
        let k = usize::from(dark);
        let (cap, centres, d) = layout(e);
        let cy = ROW_CY;
        // the capsule is pressed the iOS way, as the launcher's other glass capsules (UIFlexInteraction: it lifts, its
        // lights come up with LittleGlow under the pointer, it stretches and drifts after a drag and springs back): the
        // press of whichever button began it
        let held = self.flex.iter().rev().find(|f| is_control(Some(f.hit))).map_or(Hit::WinClose, |f| f.hit);
        let xf = if act > 0.002 {
            let face = self.glass_face(super::LookKey::TitleBar, crate::glass::Adaptive::Button, cap, cap[3], p.scale);
            Some(self.flex_glass(p, held, Material::regular(cap[3], p.light).with_face(&face, cap[3]), cap, act))
        } else {
            None
        };
        // the capsule as drawn now, and where a point of it at rest goes (with the press)
        let now = xf.map_or(cap, |f| f.rect());
        let s = xf.map_or(1.0, |f| f.s());
        let to = |x: f32, y: f32| xf.map_or([x, y], |f| f.at(x - cap[0], y - cap[1]));
        let r = now[3] * 0.5;
        p.rect(Layer::Overlay, now, [r; 4], style::with_alpha(IDLE_FILL[k], quiet));
        if quiet > 0.002 {
            let ring = [now[0] - EDGE, now[1] - EDGE, now[2] + 2.0 * EDGE, now[3] + 2.0 * EDGE];
            p.ring(Layer::Overlay, ring, r + EDGE, EDGE, style::with_alpha(IDLE_EDGE[k], quiet));
        }
        // the flat dots give way to macOS's buttons as they grow; the glyphs come in over the last stretch
        let flat = 1.0 - smoothstep(0.9, 1.0, e);
        let glyphs = smoothstep(0.6, 1.0, e) * act;
        let shown = e * act;
        let px = (BOX * p.scale).round().clamp(4.0, images::ICON as f32) as u32;
        // each button answers in its share of the capsule (split halfway between centres), so moving across never
        // flickers
        let cuts = [cap[0], (centres[0] + centres[1]) * 0.5, (centres[1] + centres[2]) * 0.5, cap[0] + cap[2]];
        for (i, (hit, icon)) in BUTTONS.into_iter().enumerate() {
            let area = [cuts[i], cap[1], cuts[i + 1] - cuts[i], cap[3]];
            // each button rides with the pressed capsule
            let [cx, cyb] = to(centres[i], cy);
            let d = d * s;
            let dot = [cx - d * 0.5, cyb - d * 0.5, d, d];
            p.rect(Layer::Overlay, dot, [d * 0.5; 4], style::with_alpha(IDLE_DOT[k], quiet));
            p.rect(Layer::Overlay, dot, [d * 0.5; 4], style::with_alpha(DOTS[i], act * flat));
            if shown > 0.0005 {
                let pressed = self.down == Some(hit) && self.window_armed && inside(area, self.pointer);
                // made once per look and pixel size, kept with the other pictures
                let id = (i as u16) | (u16::from(dark) << 2) | (u16::from(pressed) << 3) | ((px as u16) << 4);
                let src = IconSrc::Chrome(id);
                if p.images.get(&src).is_none() {
                    p.images.insert(src.clone(), Arc::new(rasterize(look(i, dark), pressed, px)), images::ICON);
                }
                let b = BOX * d / DIAMETER;
                p.picture_part(Layer::Overlay, [cx - b * 0.5, cyb - b * 0.5, b, b], &src, px, shown);
                p.icon(Layer::Overlay, icon, [cx, cyb], DIAMETER * s, style::with_alpha(GLYPHS[i], glyphs));
            }
            p.hit(hit, area);
        }
    }

    /// The controls' capsule now (a press on them presses all of it, `FlexPress`).
    pub(super) fn controls_rect(&self) -> [f32; 4] {
        layout(self.val(Key::WinGrow, 0.0).clamp(0.0, 1.0)).0
    }

    /// A press on the window controls counts only once they have grown: a press on the small dots just grows them,
    /// as a tap does on iPadOS, so a button that moved under the pointer is never pressed by mistake.
    pub(super) fn window_press(&mut self, h: Option<Hit>) {
        self.window_armed = is_control(h) && self.val(Key::WinGrow, 0.0) > GROWN;
    }

    /// A window button was clicked.
    pub(super) fn window_button(&mut self, h: Hit) {
        if !std::mem::take(&mut self.window_armed) {
            return;
        }
        match h {
            Hit::WinClose => self.window.push(WindowAction::Quit),
            Hit::WinMinimize => self.window.push(WindowAction::Minimize),
            Hit::WinZoom => self.window.push(WindowAction::ToggleMaximize),
            _ => {}
        }
    }

    /// A press here moves the window: the strip at the top where there is nothing to press. The window controls, and
    /// a page's own controls while it is at rest, stay pressable; content scrolled up under the strip does not (a
    /// title bar is not see-through to clicks); a sheet's dimmed backdrop and 最近更新 opened full screen do not stop the
    /// window from moving.
    pub fn title_drag_at(&self, pt: [f32; 2]) -> bool {
        if pt[1] >= TITLE_BAR || pt[0] < 0.0 || pt[0] > self.size[0] {
            return false;
        }
        match self.hit_at(pt) {
            None | Some(Hit::SheetScrim | Hit::NewsView) => true,
            Some(Hit::WinClose | Hit::WinMinimize | Hit::WinZoom | Hit::NewsClose | Hit::MenuScrim | Hit::MenuCard | Hit::SheetCard) => false,
            Some(_) => self.scroll[self.page()].value > 1.0,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The rasterized buttons: opaque in the middle, nothing outside their glow, the kit's shading — the top of a
    /// light-mode button darker than its bottom (the inset shadows from above) — and a held button darker.
    #[test]
    fn buttons_rasterize_like_the_kit() {
        let px = 40u32;
        let n = images::ICON as usize;
        let at = |img: &[u8], x: usize, y: usize| {
            let i = (y * n + x) * 4;
            [img[i], img[i + 1], img[i + 2], img[i + 3]]
        };
        let img = rasterize(look(0, false), false, px);
        let centre = at(&img, 20, 20);
        assert_eq!(centre[3], 255, "opaque in the middle");
        let (top, bottom) = (at(&img, 20, 8), at(&img, 20, 32));
        assert!(u16::from(top[0]) + u16::from(top[1]) < u16::from(bottom[0]) + u16::from(bottom[1]), "darker at the top: {top:?} vs {bottom:?}");
        assert_eq!(at(&img, 0, 0)[3], 0, "the corner of the box is empty");
        assert_eq!(at(&img, 60, 60)[3], 0, "outside the drawn square nothing");
        let held = rasterize(look(0, false), true, px);
        assert!(at(&held, 20, 20)[0] < centre[0], "held is darker");
        // every look draws something, and phi behaves
        for dark in [false, true] {
            for i in 0..3 {
                assert!(rasterize(look(i, dark), false, px).chunks(4).any(|c| c[3] > 0));
            }
        }
        assert!((phi(0.0) - 0.5).abs() < 1e-6 && phi(4.0) > 0.9999 && phi(-4.0) < 1e-4);
    }

    /// The kit's geometry: at rest the 41 × 22 capsule with its dots 10.5 pt apart in its middle; grown, macOS's
    /// buttons where macOS puts them and 8 pt of capsule around them, its ends round with the outer buttons.
    #[test]
    fn controls_grow_from_ipados_to_macos() {
        let (cap, c, d) = layout(0.0);
        assert_eq!((cap[2], cap[3], d), (41.0, 22.0, 6.0));
        assert_eq!(cap[1] + cap[3] * 0.5, ROW_CY, "on the top row's centre line");
        assert_eq!(cap[0], ROW_EDGE, "as far from the left edge as the row's other items from theirs");
        assert!((c[0] - cap[0] - 10.0).abs() < 1e-5 && (c[1] - c[0] - 10.5).abs() < 1e-5 && (cap[0] + cap[2] - c[2] - 10.0).abs() < 1e-5, "{c:?}");
        let (big, c, d) = layout(1.0);
        assert_eq!(d, DIAMETER);
        assert_eq!(c, [37.0, 60.0, 83.0], "14 pt buttons 9 pt apart, the first inside the capsule's padding");
        assert_eq!(big[3], DIAMETER + 2.0 * PAD);
        assert_eq!(c[0] - big[0], big[3] * 0.5, "the left end round with the close button");
        assert_eq!(big[0] + big[2] - c[2], big[3] * 0.5, "the right end round with the zoom button");
        assert_eq!(big[0], cap[0], "it grows to the right from where it is");
    }

    /// All six buttons at 96 px for their 20 pt box, as they are and held, on a mid-grey like Figma's canvas, as one
    /// PNG for comparing with the kit: S1MP1E_TEST_OUT=<file.png> cargo test --release buttons_sheet -- --ignored
    #[test]
    #[ignore]
    fn buttons_sheet() {
        let Ok(path) = std::env::var("S1MP1E_TEST_OUT") else { return };
        let (cell, n) = (96u32, images::ICON as usize);
        let mut sheet = image::RgbaImage::from_pixel(cell * 6, cell * 2, image::Rgba([102, 102, 102, 255]));
        for (row, pressed) in [false, true].into_iter().enumerate() {
            for (half, dark) in [false, true].into_iter().enumerate() {
                for i in 0..3 {
                    let img = rasterize(look(i, dark), pressed, cell);
                    for y in 0..cell {
                        for x in 0..cell {
                            let j = (y as usize * n + x as usize) * 4;
                            let a = f32::from(img[j + 3]) / 255.0;
                            let px = sheet.get_pixel_mut((half * 3 + i) as u32 * cell + x, row as u32 * cell + y);
                            for c in 0..3 {
                                px[c] = (f32::from(img[j + c]) + f32::from(px[c]) * (1.0 - a)).round().min(255.0) as u8;
                            }
                        }
                    }
                }
            }
        }
        sheet.save(&path).unwrap();
    }
}
