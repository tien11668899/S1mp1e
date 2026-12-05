// S1mp1e launcher — layers that sample what is already composited beneath them (iOS: a nested CABackdropLayer).
//
// 1) Selection capsule of the Clock-style tab bar at rest (UITabSelectionView, read 2026-12-04): the backdrop under it
//    (background + the bar's glass), captured at 1/4 scale, gaussian radius 2, then a colour matrix
//    row_i = a·e_i + b·luma + offset (a 1.116, b −0.158, offset 0.135).
// 2) Vibrant content: tab icons and labels are drawn as masks (R = unselected, G = selected); their colour is the
//    vibrantColorMatrix applied to the pixels under them (unselected a 1.0, b −0.95, offset 0.95; selected
//    0.5·c + (1, 0.573, 0.188)), as UIKit's vibrantColorMatrix filter does.

struct Frame {
    screen: vec4<f32>,      // width px, height px, px per pt, time
};

struct Pill {
    rect: vec4<f32>,        // centre (px), half size (pt)
    shape: vec4<f32>,       // corner radius (pt), lod, opacity, unused
    cm0: vec4<f32>,         // colour matrix rows (xyz) + offset (w)
    cm1: vec4<f32>,
    cm2: vec4<f32>,
};

@group(0) @binding(0) var<uniform> frame: Frame;
@group(0) @binding(1) var under: texture_2d<f32>;
@group(0) @binding(2) var under_smp: sampler;
@group(0) @binding(3) var<storage, read> pills: array<Pill>;

struct VOut {
    @builtin(position) pos: vec4<f32>,
    @location(0) p_pt: vec2<f32>,
    @location(1) @interpolate(flat) idx: u32,
};

@vertex
fn vs_pill(@builtin(vertex_index) vi: u32, @builtin(instance_index) ii: u32) -> VOut {
    let p = pills[ii];
    let s = frame.screen.z;
    let half_pt = p.rect.zw + vec2<f32>(1.0);
    let corner = vec2<f32>(f32(vi & 1u), f32((vi >> 1u) & 1u)) * 2.0 - 1.0;
    let p_pt = corner * half_pt;
    let px = p.rect.xy + p_pt * s;
    var o: VOut;
    o.pos = vec4<f32>(px.x / frame.screen.x * 2.0 - 1.0, 1.0 - px.y / frame.screen.y * 2.0, 0.0, 1.0);
    o.p_pt = p_pt;
    o.idx = ii;
    return o;
}

fn rounded_box(p: vec2<f32>, h: vec2<f32>, r: f32) -> f32 {
    let q = abs(p) - h + vec2<f32>(r);
    return length(max(q, vec2<f32>(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

@fragment
fn fs_pill(in: VOut) -> @location(0) vec4<f32> {
    let p = pills[in.idx];
    let d = rounded_box(in.p_pt, p.rect.zw, p.shape.x);
    let fw = max(fwidth(d), 1e-4);
    let cov = clamp(0.5 - d / fw, 0.0, 1.0) * p.shape.z;
    let uv = in.pos.xy / frame.screen.xy;
    let c = textureSampleLevel(under, under_smp, uv, p.shape.y).rgb;
    let m = vec3<f32>(dot(c, p.cm0.xyz), dot(c, p.cm1.xyz), dot(c, p.cm2.xyz)) + vec3<f32>(p.cm0.w, p.cm1.w, p.cm2.w);
    return vec4<f32>(clamp(m, vec3<f32>(0.0), vec3<f32>(1.0)) * cov, cov);
}

