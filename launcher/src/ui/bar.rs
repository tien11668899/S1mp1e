//! Draws the Clock-app tab bar from `tabbar::BarState` (all motion lives in tabbar.rs; sizes read from iOS 26,
//! C:\ios26pm\logs\clock-tabbar-2026-12-04.md): 351 × 62 capsule 21 pt above the bottom, selection capsule 102 × 54
//! inset 4, icons centred 23.5 pt below the top, 12 pt label boxes 39 pt below it (label 10 pt).

use super::icons::Icon;
use super::Painter;
use crate::glass::{Material, Shape};
use crate::scene::{Align, PillGpu, Text, VibrantGpu, Weight};
use crate::tabbar::{BarState, CENTRES, SIZE};

/// In the bar's order (slot); `ui::SLOT_PAGE` says which page each one shows.
pub const TABS: [(&str, Icon); 6] =
    [("開始遊戲", Icon::Play), ("世界", Icon::Globe), ("連機", Icon::People), ("模組", Icon::Puzzle), ("帳號", Icon::Person), ("設定", Icon::Gear)];

/// Where the bar sits in the window (top-left, points): centred, 21 pt above the bottom.
pub fn origin(w: f32, h: f32) -> [f32; 2] {
    [(w - SIZE[0]) * 0.5, h - 21.0 - SIZE[1]]
}

/// Luma-based matrix rows a·e_i + b·w + offset (Rec. 709 weights as iOS uses them).
pub fn luma_rows(a: f32, b: f32, offset: f32) -> [[f32; 4]; 3] {
    const W: [f32; 3] = [0.2125, 0.7154, 0.0721];
    let mut rows = [[0.0f32; 4]; 3];
    for (i, row) in rows.iter_mut().enumerate() {
        for j in 0..3 {
            row[j] = b * W[j] + if i == j { a } else { 0.0 };
        }
        row[3] = offset;
    }
    rows
}

/// A Gaussian-blurred disk of radius R with sigma R (CALayer shadowRadius = sigma) has its peak at 1 − e^(−1/2) and
/// the mass of a Gaussian with sigma 1.127·R.
const GLOW_RADIUS: f32 = 46.5;
pub const GLOW_PEAK: f32 = 0.3935;
pub const GLOW_SIGMA: f32 = 1.127 * GLOW_RADIUS;

/// The minimized bar (tabBarMinimizeBehavior, read rT1): the 351 × 62 platter becomes a 48 pt circle inset 7 pt at its
/// left end, holding only the selected tab's icon.
pub fn circle(w: f32, h: f32) -> [f32; 4] {
    let [x, y] = origin(w, h);
    [x + 7.0, y + 7.0, 48.0, 48.0]
}

/// The platter at minimize amount `m` (0 expanded, 1 minimized).
pub fn platter_rect(w: f32, h: f32, m: f32) -> [f32; 4] {
    let [x, y] = origin(w, h);
    lerp4([x, y, SIZE[0], SIZE[1]], circle(w, h), m)
}

/// The bottom accessory (UITabAccessory, read rT1): 48 tall, as wide as the bar and 8 pt above it; with the bar
/// minimized it sits in the bar's row right of the circle, 8 pt from it, the row inset 7 pt like the circle.
pub fn accessory_rect(w: f32, h: f32, m: f32) -> [f32; 4] {
    let [x, y] = origin(w, h);
    let up = [x, y - 8.0 - 48.0, SIZE[0], 48.0];
    let down = [x + 7.0 + 48.0 + 8.0, y + 7.0, SIZE[0] - 14.0 - 56.0, 48.0];
    lerp4(up, down, m)
}

pub fn lerp4(a: [f32; 4], b: [f32; 4], t: f32) -> [f32; 4] {
    std::array::from_fn(|i| a[i] + (b[i] - a[i]) * t)
}

pub fn lerp2(a: [f32; 2], b: [f32; 2], t: f32) -> [f32; 2] {
    [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t]
}

/// `m`: how far the bar is minimized (0..1); `sel`: the selected tab (the one left in the circle); `face`: the bar's
/// luma-following face (Ui::glass_face) — its look (0 dark … 1 light) also sets the content's and the selection's
/// colour matrices, which iOS switches with the look.
pub fn draw(p: &mut Painter, bar: &BarState, w: f32, h: f32, m: f32, sel: usize, face: &crate::glass::Face) {
    let look = face.look;
    let scale = p.scale;
    let [bar_x, bar_y] = origin(w, h);
    // the platter's flex (UIFlexInteraction: lift, and the finger's stretch and drift); the lens and the content go with it
    let [psx, psy] = bar.platter_scale;
    let drift = bar.platter_drift;
    let ps = (psx + psy) * 0.5;
    let local_c = [SIZE[0] * 0.5, SIZE[1] * 0.5];
    let centre0 = [bar_x + local_c[0] + drift[0], bar_y + local_c[1] + drift[1]];
    let map = |l: [f32; 2]| [centre0[0] + (l[0] - local_c[0]) * psx, centre0[1] + (l[1] - local_c[1]) * psy];
    let px = |q: [f32; 2]| [q[0] * scale, q[1] * scale];
    // minimized: the platter shrinks to its circle and the content gathers into it
    let plat = platter_rect(w, h, m);
    let centre = [plat[0] + plat[2] * 0.5 + drift[0], plat[1] + plat[3] * 0.5 + drift[1]];
    let half = [plat[2] * psx * 0.5, plat[3] * psy * 0.5];
    let mut mat = Material::CLOCK_TAB_BAR.with_face(face, SIZE[1]);
    if look >= 0.5 {
        mat.vibrant = Material::TAB_BAR_LIGHT.vibrant;
    }
    // the bar, its bottom accessory (and a minimized bar's circle) are one glass group, as UITabBar's container is
    // (smoothness 6, the bar's material): dragged into the accessory the bar merges with it
    p.scene
        .glass
        .push(mat.to_gpu(&Shape::capsule(half[0] * 2.0, half[1] * 2.0), px(centre), 1.0).grouped(crate::glass::GROUP_TAB_BAR, crate::glass::SMOOTH_TAB_BAR));
    let circ = circle(w, h);
    let circ_c = [circ[0] + circ[2] * 0.5, circ[1] + circ[3] * 0.5];

    // lens geometry (visual, squished), in window points; minimized, the circle itself is the selection (its icon is
    // drawn as the selected copy)
    let lens_c = lerp2(map(bar.lens_centre), circ_c, m);
    let lens_half0 = [bar.lens_size[0] * psx * 0.5, bar.lens_size[1] * psy * 0.5];
    let lens_half = [lens_half0[0] + (circ[2] * 0.5 - lens_half0[0]) * m, lens_half0[1] + (circ[3] * 0.5 - lens_half0[1]) * m];
    let lens_r = lens_half[0].min(lens_half[1]);
    let selection = bar.selection_opacity * (1.0 - m);
    // resting selection capsule (fades as the lens lifts): layer1 captured at 1/4 scale, gaussian 2,
    // colour matrix a 1.116 b −0.158 offset 0.135
    if selection > 0.001 {
        let capture_px_per_pt = 0.25 * 3.0;
        let lod = (scale / capture_px_per_pt).max(1.0).log2() + 2.0f32.log2();
        // dark (Clock, rC2): a 1.116, b −0.158, offset 0.135; light (Phone, rLt2): a 1.2, b −0.07, offset −0.2
        let (cd, cl) = (luma_rows(1.116, -0.158, 0.135), luma_rows(1.2, -0.07, -0.2));
        let cm: [[f32; 4]; 3] = std::array::from_fn(|i| lerp4(cd[i], cl[i], look));
        p.scene.pills.push(PillGpu {
            rect: [lens_c[0] * scale, lens_c[1] * scale, lens_half[0], lens_half[1]],
            shape: [lens_r, lod, selection, 0.0],
            cm0: cm[0],
            cm1: cm[1],
            cm2: cm[2],
        });
    }
    if bar.lift > 0.001 {
        p.scene.lens = Some(Material::lens_gpu(bar.lift, &Shape::new(lens_half[0] * 2.0, lens_half[1] * 2.0, lens_r), px(lens_c)));
    }

    // tab content: the unselected copy at rest size, the selected copy (seen only through the lens) grown about each
    // button's centre
    for (i, (label, icon)) in TABS.iter().enumerate() {
        let button = [CENTRES[i], local_c[1]];
        // minimizing: the other tabs and every label fade as they gather into the circle
        let icon_a = if i == sel { 1.0 } else { (1.0 - 1.8 * m).clamp(0.0, 1.0) };
        let label_a = (1.0 - 2.0 * m).clamp(0.0, 1.0);
        for (copy, k_button) in [(0usize, 1.0f32), (1, bar.button_scale)] {
            let at = |l: [f32; 2]| map([button[0] + (l[0] - button[0]) * k_button, button[1] + (l[1] - button[1]) * k_button]);
            let k = k_button * ps;
            let icon_c = lerp2(at([CENTRES[i], 23.5]), circ_c, m);
            let size = 26.0 * k;
            let e = p.atlas.get(*icon, size * scale);
            let s = e.size as f32;
            let sprite = crate::scene::SpriteGpu { rect: [icon_c[0] * scale - s * 0.5, icon_c[1] * scale - s * 0.5, s, s], uv: e.uv, color: [icon_a; 4] };
            let label_c = lerp2(at([CENTRES[i], 44.5]), [circ_c[0], circ_c[1] + 21.0], m);
            let text = Text {
                content: (*label).into(),
                x: label_c[0],
                y: label_c[1] - 6.5 * k,
                size: 10.0 * k,
                line_height: 13.0 * k,
                weight: if copy == 1 { Weight::Semibold } else { Weight::Medium },
                align: Align::Center,
                color: [255, 255, 255, (label_a * 255.0).round() as u8],
                ..Text::default()
            };
            let (sprites, texts) = if copy == 0 {
                (&mut p.scene.vibrant_sprites, &mut p.scene.vibrant_texts)
            } else {
                (&mut p.scene.selected_sprites, &mut p.scene.selected_texts)
            };
            if icon_a > 0.003 {
                sprites.push(sprite);
            }
            if label_a > 0.003 {
                texts.push(text);
            }
        }
    }

    let lift = bar.lift;
    let glow = match &bar.glow {
        Some(g) if g.opacity > 0.0005 => {
            let c = px(map(g.centre));
            [c[0], c[1], GLOW_SIGMA * g.scale * ps, g.opacity * GLOW_PEAK]
        }
        _ => [0.0; 4],
    };
    // content vibrantColorMatrix: unselected dark a 1.0 b −0.95 offset 0.95 (Clock), light a 1.0 b −0.9 offset 0
    // (Phone); selected 0.5·c + tint (dark) or 0.5·c + (tint − 0.5) (light). The tint is the app's accent: Clock's is
    // orange, ours is Settings' systemBlue (style::Palette::tint).
    let tint = p.tint;
    let normal = lerp4([1.0, -0.95, 0.95, 0.0], [1.0, -0.9, 0.0, 0.0], look);
    let sel_offset = lerp4([tint[0], tint[1], tint[2], 0.0], [tint[0] - 0.5, tint[1] - 0.5, tint[2] - 0.5, 0.0], look);
    p.scene.vibrant = VibrantGpu {
        normal,
        sel_scale: [0.5, 0.5, 0.5, 0.0],
        sel_offset,
        screen: [w * scale, h * scale, scale, 0.0],
        lens: [lens_c[0] * scale, lens_c[1] * scale, lens_half[0], lens_half[1]],
        // lifted content: displacement −17.5p over the lensing view's SDF (14p)
        lens2: [lens_r, -17.5 * lift * ps, 1.0 / (11.2 * ps), 1.0 / (14.0 * lift * ps).max(1e-3)],
        // innerShadowView: black, opacity 0.12p, offset (0, 7p), radius 3p
        shade: [0.12 * lift, 7.0 * lift * ps, 3.0 * lift * ps, 0.0],
        bar: [centre[0] * scale, centre[1] * scale, half[0], half[1]],
        glow,
        // LittleGlow vibrantColorMatrix: dark a 15 b −5 (Clock rC4), light a 2.727 b −0.91 (Phone rS1)
        big: [bar.big_glow, 15.0 + (2.727 - 15.0) * look, -5.0 + (-0.91 + 5.0) * look, 0.0],
        ..Default::default()
    };
}

/// True when a point (window pt) is on the bar.
pub fn contains(w: f32, h: f32, pt: [f32; 2]) -> Option<f32> {
    let [x, y] = origin(w, h);
    let l = [pt[0] - x, pt[1] - y];
    ((0.0..=SIZE[0]).contains(&l[0]) && (0.0..=SIZE[1]).contains(&l[1])).then_some(l[0])
}
