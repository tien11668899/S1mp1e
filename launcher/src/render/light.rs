//! Software drawing's stand-ins (Renderer::draw_light). On Windows' software adapter (WARP) every pass over the whole
//! window costs about a tenth of a second, so the frame there is the background copied in and one pass of small
//! shapes: glass becomes a flat rounded fill in the colour its own material gives a typical backdrop, the tab bar's
//! content is drawn in the colours its vibrancy would give it, scroll edges become fades, and blur groups are drawn
//! without their blur. Everything is worked out from the same Scene the GPU path draws.

use crate::glass::GlassGpu;
use crate::scene::{PillGpu, RectGpu, Scene, SpriteGpu, Text, VibrantGpu};

/// The grey a glass element is assumed to sit on: a light page, or a dark one.
pub fn backdrop(light: bool) -> f32 {
    if light {
        0.93
    } else {
        0.18
    }
}

/// A colour-matrix row (rgb weights, offset) applied to a grey.
fn row(r: [f32; 4], grey: f32) -> f32 {
    ((r[0] + r[1] + r[2]) * grey + r[3]).clamp(0.0, 1.0)
}

/// A glass element as a flat rounded fill — its face matrix applied to `grey`, nearly opaque, with a hairline edge —
/// or, for a clear lens (`fill` false), the edge alone.
pub fn glass(g: &GlassGpu, grey: f32, light: bool, fill: bool, out: &mut Vec<RectGpu>) {
    let appear = g.blur[3].clamp(0.0, 1.0);
    if appear <= 0.002 || g.rect[2] <= 0.0 || g.rect[3] <= 0.0 {
        return;
    }
    let radius = g.shape[0].min(g.rect[2]).min(g.rect[3]).max(0.0);
    if fill {
        let face = g.blur[2].clamp(0.0, 1.0);
        let c = [g.face_cm0, g.face_cm1, g.face_cm2].map(|r| grey + (row(r, grey) - grey) * face);
        out.push(RectGpu { rect: g.rect, radii: [radius; 4], color: [c[0], c[1], c[2], 0.94 * appear], extra: [1.0, 0.0, 0.0, 0.0] });
    }
    let edge = if light { [0.0, 0.0, 0.0, 0.10] } else { [1.0, 1.0, 1.0, 0.16] };
    out.push(RectGpu { rect: g.rect, radii: [radius; 4], color: [edge[0], edge[1], edge[2], edge[3] * appear], extra: [1.0, 1.0, 0.0, 0.0] });
}

/// The grey of the tab bar's platter in software drawing (its material on the page).
pub fn bar_grey(light: bool) -> f32 {
    if light {
        1.0
    } else {
        0.16
    }
}

/// The tab bar's resting selection capsule: its colour matrix applied to the platter, at its opacity.
pub fn pill(p: &PillGpu, light: bool) -> Option<RectGpu> {
    let opacity = p.shape[2].clamp(0.0, 1.0);
    if opacity <= 0.002 {
        return None;
    }
    let grey = bar_grey(light);
    let c = [p.cm0, p.cm1, p.cm2].map(|r| row(r, grey));
    let radius = p.shape[0].min(p.rect[2]).min(p.rect[3]).max(0.0);
    Some(RectGpu { rect: p.rect, radii: [radius; 4], color: [c[0], c[1], c[2], opacity], extra: [1.0, 0.0, 0.0, 0.0] })
}

/// Inside the lens (window px)? The vibrancy pass shows the selected copy there and the unselected one elsewhere.
fn in_lens(v: &VibrantGpu, x: f32, y: f32) -> bool {
    let s = v.screen[2].max(0.01);
    (x - v.lens[0]).abs() <= v.lens[2] * s && (y - v.lens[1]).abs() <= v.lens[3] * s
}

/// The tab bar's content in plain colours: each tab's unselected copy outside the lens in the colour the vibrancy
/// matrix gives it on the platter, the selected copy inside the lens in the tint.
pub fn vibrant(scene: &Scene, light: bool) -> (Vec<SpriteGpu>, Vec<Text>) {
    let v = &scene.vibrant;
    let grey = bar_grey(light);
    let plain = ((v.normal[0] + v.normal[1]) * grey + v.normal[2]).clamp(0.0, 1.0);
    let tint = [0, 1, 2].map(|i| (v.sel_scale[i] * grey + v.sel_offset[i]).clamp(0.0, 1.0));
    let s = v.screen[2].max(0.01);
    let mut sprites = Vec::new();
    let mut texts = Vec::new();
    for (copy, (list_s, list_t)) in [(&scene.vibrant_sprites, &scene.vibrant_texts), (&scene.selected_sprites, &scene.selected_texts)].into_iter().enumerate() {
        let selected = copy == 1;
        let colour = if selected { tint } else { [plain; 3] };
        for sp in list_s {
            let inside = in_lens(v, sp.rect[0] + sp.rect[2] * 0.5, sp.rect[1] + sp.rect[3] * 0.5);
            if inside == selected {
                sprites.push(SpriteGpu { color: [colour[0], colour[1], colour[2], sp.color[3]], ..*sp });
            }
        }
        for t in list_t {
            let inside = in_lens(v, t.x * s, (t.y + t.line_height * 0.5) * s);
            if inside == selected {
                let mut t = t.clone();
                t.color = [to8(colour[0]), to8(colour[1]), to8(colour[2]), t.color[3]];
                texts.push(t);
            }
        }
    }
    (sprites, texts)
}

fn to8(x: f32) -> u8 {
    (x.clamp(0.0, 1.0) * 255.0).round() as u8
}

/// The scroll edges as fades of the page's colour: the top band from the window's top down to its end, the bottom one
/// from its start to the window's bottom ([solid, fade, opacity, dim] in pt, as Painter::frost keeps them).
pub fn frost(bands: &[[f32; 4]], size_px: [f32; 2], scale: f32, light: bool, out: &mut Vec<RectGpu>) {
    let page = if light { [0.97, 0.97, 0.98] } else { [0.0, 0.0, 0.0] };
    let (w, h) = (size_px[0] / scale, size_px[1] / scale);
    for b in bands {
        let top = b[1] >= b[0];
        let (y0, y1) = if top { (0.0, b[1]) } else { (b[1], h) };
        if y1 - y0 <= 0.5 || b[2] <= 0.002 {
            continue;
        }
        let rect = [w * 0.5 * scale, (y0 + y1) * 0.5 * scale, w * 0.5, (y1 - y0) * 0.5];
        let colour = [page[0], page[1], page[2], 0.9 * b[2].clamp(0.0, 1.0)];
        out.push(RectGpu { rect, radii: [0.0; 4], color: colour, extra: [1.0, 0.0, if top { 1.0 } else { -1.0 }, 0.0] });
    }
}

/// A blur group's content drawn straight, faded by the group's opacity (its blur is left out).
pub fn group(rects: &[RectGpu], sprites: &[SpriteGpu], texts: &[Text], opacity: f32) -> (Vec<RectGpu>, Vec<SpriteGpu>, Vec<Text>) {
    let o = opacity.clamp(0.0, 1.0);
    let rects = rects.iter().map(|r| RectGpu { color: [r.color[0], r.color[1], r.color[2], r.color[3] * o], ..*r }).collect();
    let sprites = sprites.iter().map(|s| SpriteGpu { color: [s.color[0], s.color[1], s.color[2], s.color[3] * o], ..*s }).collect();
    let texts = texts
        .iter()
        .map(|t| {
            let mut t = t.clone();
            t.color[3] = (f32::from(t.color[3]) * o).round() as u8;
            t
        })
        .collect();
    (rects, sprites, texts)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::glass::{Material, Shape};

    /// Glass turns into a fill as dark as its material makes a dark page (and as light on a light one), with an edge;
    /// a lens only has its edge.
    #[test]
    fn glass_becomes_a_flat_fill_in_its_own_tone() {
        let dark = Material::NAV_BUTTON.to_gpu(&Shape::capsule(100.0, 44.0), [200.0, 100.0], 1.0);
        let mut out = Vec::new();
        glass(&dark, backdrop(false), false, true, &mut out);
        assert_eq!(out.len(), 2);
        assert!(out[0].color[0] < 0.4 && out[0].color[3] > 0.9, "dark glass stays dark: {:?}", out[0].color);
        assert_eq!(out[0].radii[0], 22.0);
        let light = Material::NAV_BUTTON_LIGHT.to_gpu(&Shape::capsule(100.0, 44.0), [200.0, 100.0], 1.0);
        let mut out = Vec::new();
        glass(&light, backdrop(true), true, true, &mut out);
        assert!(out[0].color[0] > 0.8, "light glass stays light: {:?}", out[0].color);
        let mut out = Vec::new();
        glass(&light, backdrop(true), true, false, &mut out);
        assert_eq!(out.len(), 1, "a lens is only its edge");
        assert!(out[0].extra[1] > 0.0);
    }

    /// The tab bar: the selected tab's copy inside the lens in the tint, every other tab outside it in the plain colour.
    #[test]
    fn tab_content_splits_at_the_lens() {
        let mut scene = Scene::default();
        scene.vibrant.screen = [800.0, 600.0, 1.0, 0.0];
        scene.vibrant.lens = [100.0, 500.0, 37.0, 27.0];
        scene.vibrant.normal = [1.0, -0.95, 0.95, 0.0];
        scene.vibrant.sel_scale = [0.5, 0.5, 0.5, 0.0];
        scene.vibrant.sel_offset = [0.0, 0.48, 1.0, 0.0];
        let icon = |x: f32| SpriteGpu { rect: [x - 13.0, 487.0, 26.0, 26.0], uv: [0.0; 4], color: [1.0; 4] };
        scene.vibrant_sprites = vec![icon(100.0), icon(170.0)];
        scene.selected_sprites = vec![icon(100.0), icon(170.0)];
        let (sprites, _) = vibrant(&scene, false);
        assert_eq!(sprites.len(), 2, "one copy of each tab");
        let sel = sprites.iter().find(|s| s.rect[0] < 100.0).unwrap();
        let other = sprites.iter().find(|s| s.rect[0] > 100.0).unwrap();
        assert!(sel.color[2] > 0.9 && sel.color[0] < 0.2, "the selected one in the tint: {:?}", sel.color);
        assert!(other.color[0] > 0.8, "the others light on the dark bar: {:?}", other.color);
    }
}
