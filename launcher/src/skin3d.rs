//! The player model the account page turns: the game's own boxes (PlayerModel's sizes and pivots: classic arms 4 wide
//! at the shoulder line, slim arms 3 wide and half a texel lower) with the skin's faces on them (`skin_edit::faces`),
//! every face a quad projected on the CPU. The renderer draws them (render/skin3d.rs); the UI finds the part under the
//! pointer and where the feet stand with the same numbers.
//!
//! Model space is in texels, y up, the feet's middle at the origin, the player facing +z (their right arm at −x).

use crate::core::skin_edit::{faces, Face, Part};

/// How the model is turned and what is lit up this frame.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Pose {
    /// turn about the vertical axis (radians; 0 faces the viewer, positive turns the front to the viewer's right)
    pub yaw: f32,
    /// tilt (radians; positive is seen from above)
    pub pitch: f32,
    pub slim: bool,
    /// the outer layer (hat, jacket, sleeves, trousers) is drawn
    pub outer: bool,
    /// a part lit in the accent colour: its index in `Part::ALL`, how much (0 … 1)
    pub highlight: Option<(u8, f32)>,
}

/// One face ready to draw: its corners in clip space (top-left, top-right, bottom-right, bottom-left as the texture
/// has them), texture coordinates (0 … 1), the face's own texture rectangle (u0, v0, u1, v1: sampling never leaves it),
/// its light and highlight, what it belongs to, and how far its middle is from the camera.
#[derive(Clone, Copy, Debug)]
pub struct Quad {
    pub clip: [[f32; 4]; 4],
    pub uv: [[f32; 2]; 4],
    pub bounds: [f32; 4],
    pub shade: f32,
    pub tint: f32,
    pub part: u8,
    pub outer: bool,
    pub depth: f32,
}

/// The camera stands this far from the model's middle (texels), seeing a sphere of SPHERE texels round it (every pose,
/// hat and arms included) with MARGIN to spare.
const DISTANCE: f32 = 64.0;
const SPHERE: f32 = 18.4;
const MARGIN: f32 = 0.93;
const NEAR: f32 = DISTANCE - 32.0;
const FAR: f32 = DISTANCE + 32.0;
/// The model's middle, texels above the feet: the point it turns about.
const MIDDLE: f32 = 16.0;
/// The arms hang this far out from the body (radians; the game's idle pose sways them between 0 and 0.1).
const ARM_ROLL: f32 = 0.06;

/// Light, fixed to the camera (view space, normalised in `shade`): a key light from above-left-front, a weaker fill from
/// the right, and the ambient share.
const KEY: [f32; 3] = [-0.42, 0.78, 0.62];
const FILL: [f32; 3] = [0.7, 0.1, 0.55];
const AMBIENT: f32 = 0.46;
const KEY_AMOUNT: f32 = 0.46;
const FILL_AMOUNT: f32 = 0.16;

/// A part's base box (min, max texels), the point it turns about and its roll about the z axis.
struct Bx {
    min: [f32; 3],
    max: [f32; 3],
    pivot: [f32; 3],
    roll: f32,
}

fn part_box(part: Part, slim: bool) -> Bx {
    // PlayerModel: arms at the shoulder pivots (±5, 2) — slim ones (±5, 2.5), half a texel lower — the legs below the
    // body, the head on top (y-down model units turned into y-up texels above the feet)
    let (aw, top, py) = if slim { (3.0, 23.5, 21.5) } else { (4.0, 24.0, 22.0) };
    let still = |min, max| Bx { min, max, pivot: [0.0; 3], roll: 0.0 };
    match part {
        Part::Head => still([-4.0, 24.0, -4.0], [4.0, 32.0, 4.0]),
        Part::Body => still([-4.0, 12.0, -2.0], [4.0, 24.0, 2.0]),
        Part::RightArm => Bx { min: [-4.0 - aw, top - 12.0, -2.0], max: [-4.0, top, 2.0], pivot: [-5.0, py, 0.0], roll: -ARM_ROLL },
        Part::LeftArm => Bx { min: [4.0, top - 12.0, -2.0], max: [4.0 + aw, top, 2.0], pivot: [5.0, py, 0.0], roll: ARM_ROLL },
        Part::RightLeg => still([-4.0, 0.0, -2.0], [0.0, 12.0, 2.0]),
        Part::LeftLeg => still([0.0, 0.0, -2.0], [4.0, 12.0, 2.0]),
    }
}

/// The outer layer stands this far off its base box (PlayerModel: the hat 0.5, the rest 0.25).
fn inflate(part: Part) -> f32 {
    if part == Part::Head {
        0.5
    } else {
        0.25
    }
}

/// A face's corners (top-left, top-right, bottom-right, bottom-left as its texture lies) and outward normal.
fn corners(face: Face, a: [f32; 3], b: [f32; 3]) -> ([[f32; 3]; 4], [f32; 3]) {
    let ([x0, y0, z0], [x1, y1, z1]) = (a, b);
    match face {
        Face::Front => ([[x0, y1, z1], [x1, y1, z1], [x1, y0, z1], [x0, y0, z1]], [0.0, 0.0, 1.0]),
        Face::Back => ([[x1, y1, z0], [x0, y1, z0], [x0, y0, z0], [x1, y0, z0]], [0.0, 0.0, -1.0]),
        Face::Right => ([[x0, y1, z0], [x0, y1, z1], [x0, y0, z1], [x0, y0, z0]], [-1.0, 0.0, 0.0]),
        Face::Left => ([[x1, y1, z1], [x1, y1, z0], [x1, y0, z0], [x1, y0, z1]], [1.0, 0.0, 0.0]),
        // top and bottom: the texture's left edge on the player's right, its top edge at the back (the game's layout)
        Face::Top => ([[x0, y1, z0], [x1, y1, z0], [x1, y1, z1], [x0, y1, z1]], [0.0, 1.0, 0.0]),
        Face::Bottom => ([[x0, y0, z0], [x1, y0, z0], [x1, y0, z1], [x0, y0, z1]], [0.0, -1.0, 0.0]),
    }
}

/// The camera's projection for a viewport of this shape: x and y scale.
fn lens(size: [f32; 2]) -> (f32, f32) {
    let half = (SPHERE / DISTANCE).asin() / MARGIN;
    let f = 1.0 / half.tan();
    let aspect = size[0] / size[1].max(1.0);
    if aspect >= 1.0 {
        (f / aspect, f)
    } else {
        (f, f * aspect)
    }
}

/// The model turned by `pose`: a point (texels) into view space (camera at the origin looking down −z).
struct Turn {
    cy: f32,
    sy: f32,
    cp: f32,
    sp: f32,
}

impl Turn {
    fn new(pose: &Pose) -> Turn {
        Turn { cy: pose.yaw.cos(), sy: pose.yaw.sin(), cp: pose.pitch.cos(), sp: pose.pitch.sin() }
    }

    fn dir(&self, v: [f32; 3]) -> [f32; 3] {
        let x = v[0] * self.cy + v[2] * self.sy;
        let z = -v[0] * self.sy + v[2] * self.cy;
        let y = v[1] * self.cp - z * self.sp;
        let z = v[1] * self.sp + z * self.cp;
        [x, y, z]
    }

    fn point(&self, p: [f32; 3]) -> [f32; 3] {
        let [x, y, z] = self.dir([p[0], p[1] - MIDDLE, p[2]]);
        [x, y, z - DISTANCE]
    }
}

fn roll(p: [f32; 3], pivot: [f32; 3], a: f32) -> [f32; 3] {
    if a == 0.0 {
        return p;
    }
    let (c, s) = (a.cos(), a.sin());
    let (x, y) = (p[0] - pivot[0], p[1] - pivot[1]);
    [pivot[0] + x * c - y * s, pivot[1] + x * s + y * c, p[2]]
}

fn clip(v: [f32; 3], (sx, sy): (f32, f32)) -> [f32; 4] {
    let r = FAR / (NEAR - FAR);
    [v[0] * sx, v[1] * sy, r * v[2] + r * NEAR, -v[2]]
}

fn norm(v: [f32; 3]) -> [f32; 3] {
    let l = (v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).sqrt().max(1e-6);
    [v[0] / l, v[1] / l, v[2] / l]
}

fn dot(a: [f32; 3], b: [f32; 3]) -> f32 {
    a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

/// A face's light from its view-space normal.
fn shade(n: [f32; 3]) -> f32 {
    (AMBIENT + KEY_AMOUNT * dot(n, norm(KEY)).max(0.0) + FILL_AMOUNT * dot(n, norm(FILL)).max(0.0)).min(1.0)
}

/// Every face to draw for a viewport of `size` (any unit: only its shape counts): the base layer's faces that face the
/// camera, then — when the outer layer is shown — all of its faces from the farthest to the nearest (it has clear
/// texels, so its inside shows through them, as the game draws it without culling).
pub fn quads(pose: &Pose, size: [f32; 2]) -> Vec<Quad> {
    let turn = Turn::new(pose);
    let proj = lens(size);
    let mut inner = Vec::with_capacity(24);
    let mut outer = Vec::with_capacity(36);
    for (pi, part) in Part::ALL.iter().enumerate() {
        let bx = part_box(*part, pose.slim);
        let tint = pose.highlight.filter(|h| h.0 as usize == pi).map_or(0.0, |h| h.1.clamp(0.0, 1.0));
        for layer in [false, true] {
            if layer && !pose.outer {
                continue;
            }
            let g = if layer { inflate(*part) } else { 0.0 };
            let (a, b) = ([bx.min[0] - g, bx.min[1] - g, bx.min[2] - g], [bx.max[0] + g, bx.max[1] + g, bx.max[2] + g]);
            for (face, [rx, ry, rw, rh]) in faces(*part, layer, pose.slim) {
                let (cs, n) = corners(face, a, b);
                let n = turn.dir(roll(n, [0.0; 3], bx.roll));
                let vs = cs.map(|c| turn.point(roll(c, bx.pivot, bx.roll)));
                let mid = [(vs[0][0] + vs[2][0]) * 0.5, (vs[0][1] + vs[2][1]) * 0.5, (vs[0][2] + vs[2][2]) * 0.5];
                // the base layer's faces turned away are hidden by the box itself
                if !layer && dot(n, mid) >= 0.0 {
                    continue;
                }
                let t = |x: u32| x as f32 / 64.0;
                let (u0, v0, u1, v1) = (t(rx), t(ry), t(rx + rw), t(ry + rh));
                // a hair inside the face's own texels: neighbours on the skin never bleed in
                let e = 0.002 / 64.0;
                let q = Quad {
                    clip: vs.map(|v| clip(v, proj)),
                    uv: [[u0, v0], [u1, v0], [u1, v1], [u0, v1]],
                    bounds: [u0 + e, v0 + e, u1 - e, v1 - e],
                    // an outer face seen from inside is lit as its inside
                    shade: shade(if dot(n, mid) >= 0.0 { n.map(|x| -x) } else { n }),
                    tint,
                    part: pi as u8,
                    outer: layer,
                    depth: -mid[2],
                };
                if layer {
                    outer.push(q);
                } else {
                    inner.push(q);
                }
            }
        }
    }
    outer.sort_by(|a, b| b.depth.total_cmp(&a.depth));
    inner.extend(outer);
    inner
}

/// Clip space to a point in a viewport of `size` (same unit as `size`, y down).
fn to_screen(c: [f32; 4], size: [f32; 2]) -> [f32; 2] {
    let w = c[3].max(1e-4);
    [(c[0] / w * 0.5 + 0.5) * size[0], (0.5 - c[1] / w * 0.5) * size[1]]
}

/// The part under `at` (in the viewport, same unit as `size`), as an index into `Part::ALL`: the nearest base-layer
/// face that covers it.
pub fn pick(pose: &Pose, size: [f32; 2], at: [f32; 2]) -> Option<u8> {
    let mut best: Option<(f32, u8)> = None;
    for q in quads(&Pose { outer: false, ..*pose }, size) {
        let s = q.clip.map(|c| to_screen(c, size));
        // inside the convex quad: the same side of all four edges
        let side = |a: [f32; 2], b: [f32; 2]| (b[0] - a[0]) * (at[1] - a[1]) - (b[1] - a[1]) * (at[0] - a[0]);
        let e = [side(s[0], s[1]), side(s[1], s[2]), side(s[2], s[3]), side(s[3], s[0])];
        let inside = e.iter().all(|v| *v >= 0.0) || e.iter().all(|v| *v <= 0.0);
        if inside && best.is_none_or(|(d, _)| q.depth < d) {
            best = Some((q.depth, q.part));
        }
    }
    best.map(|b| b.1)
}

/// Where the middle of `part`'s box is in the viewport (same unit as `size`): for scripted taps.
pub fn locate(pose: &Pose, size: [f32; 2], part: Part) -> [f32; 2] {
    let bx = part_box(part, pose.slim);
    let mid = [(bx.min[0] + bx.max[0]) * 0.5, (bx.min[1] + bx.max[1]) * 0.5, bx.max[2]];
    to_screen(clip(Turn::new(pose).point(roll(mid, bx.pivot, bx.roll)), lens(size)), size)
}

/// Where the feet stand in the viewport (same unit as `size`), and how long one texel is there: for the shadow under
/// the model.
pub fn feet(pose: &Pose, size: [f32; 2]) -> ([f32; 2], f32) {
    let turn = Turn::new(pose);
    let proj = lens(size);
    let at = |p: [f32; 3]| to_screen(clip(turn.point(p), proj), size);
    let c = at([0.0, 0.0, 0.0]);
    let side = at([1.0, 0.0, 0.0]);
    let texel = ((side[0] - c[0]).powi(2) + (side[1] - c[1]).powi(2)).sqrt().max(0.01);
    // seen from above or below the ground is foreshortened, not the texel across it: one texel across the screen
    let flat = (proj.0 / DISTANCE) * size[0] * 0.5;
    (c, texel.max(flat * 0.5).min(flat * 2.0))
}

/// How long one texel at the model's middle is in a viewport of `size` (same unit): turning the model by one radian
/// moves a point this many texels from its axis by that much.
pub fn texel(size: [f32; 2]) -> f32 {
    let (sx, _) = lens(size);
    sx / DISTANCE * size[0] * 0.5
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pose(yaw: f32, pitch: f32) -> Pose {
        Pose { yaw, pitch, slim: false, outer: true, highlight: None }
    }

    /// Facing the viewer: the head's front is in the middle near the top, the right arm on the viewer's left; turned
    /// half way round the back shows; the whole model stays inside the viewport at every turn and tilt.
    #[test]
    fn the_model_faces_the_viewer_and_stays_in_view() {
        let size = [400.0, 400.0];
        let front = pose(0.0, 0.0);
        let t = texel(size);
        assert_eq!(pick(&front, size, [200.0, 200.0 - 12.0 * t]), Some(Part::Head.index() as u8));
        assert_eq!(pick(&front, size, [200.0, 200.0 + 2.0 * t]), Some(Part::Body.index() as u8));
        // the right arm on the viewer's left, the left leg low on the right
        assert_eq!(pick(&front, size, [200.0 - 6.0 * t, 200.0 + 2.0 * t]), Some(Part::RightArm.index() as u8));
        assert_eq!(pick(&front, size, [200.0 + 2.0 * t, 200.0 + 10.0 * t]), Some(Part::LeftLeg.index() as u8));
        assert_eq!(pick(&front, size, [10.0, 10.0]), None);
        // from the front, the faces drawn are the fronts (and the outer layer's back faces first, farthest)
        let qs = quads(&Pose { outer: false, ..front }, size);
        assert!(qs.iter().all(|q| q.depth < DISTANCE + 8.0));
        for yaw in [0.0f32, 0.7, 1.6, 3.1, 4.5] {
            for pitch in [-0.6f32, 0.0, 0.9] {
                for q in quads(&pose(yaw, pitch), size) {
                    for c in q.clip {
                        let s = to_screen(c, size);
                        assert!(s[0] > 0.0 && s[0] < 400.0 && s[1] > 0.0 && s[1] < 400.0, "out of view at {yaw} {pitch}: {s:?}");
                        assert!(c[2] / c[3] > 0.0 && c[2] / c[3] < 1.0, "outside the depth range");
                    }
                }
            }
        }
        // half way round: the head's back faces the camera
        let back = quads(&Pose { outer: false, ..pose(std::f32::consts::PI, 0.0) }, size);
        let head_faces: Vec<[f32; 4]> = back.iter().filter(|q| q.part == 0).map(|q| q.bounds).collect();
        assert!(head_faces.iter().any(|b| (b[0] * 64.0 - 24.0).abs() < 0.01), "the back (24, 8) shows: {head_faces:?}");
    }

    /// The outer layer is drawn after the base, farthest first; the feet stand below the middle.
    #[test]
    fn outer_faces_come_last_far_to_near() {
        let qs = quads(&pose(0.4, 0.2), [300.0, 500.0]);
        let first_outer = qs.iter().position(|q| q.outer).unwrap();
        assert!(qs[..first_outer].iter().all(|q| !q.outer));
        assert!(qs[first_outer..].windows(2).all(|w| w[0].depth >= w[1].depth));
        let (f, t) = feet(&pose(0.0, 0.0), [300.0, 500.0]);
        assert!(f[1] > 250.0 && (f[0] - 150.0).abs() < 1.0 && t > 1.0, "{f:?} {t}");
    }
}
