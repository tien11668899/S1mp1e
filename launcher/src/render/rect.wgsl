// S1mp1e launcher — solid rounded rectangles (list sections, separators, switch tracks, progress bars), with iOS
// continuous corners per corner (the same supercircle as glass.wgsl §2.2) and premultiplied output.

struct Frame {
    screen: vec4<f32>,      // width px, height px, px per pt, time
};

struct Rect {
    rect: vec4<f32>,        // centre px, half size pt
    radii: vec4<f32>,       // corner radius pt: top-left, top-right, bottom-right, bottom-left
    color: vec4<f32>,       // straight-alpha sRGB colour
    extra: vec4<f32>,       // opacity, ring width pt (0 = filled; < 0: a soft shadow, Gaussian sigma = −y pt), vertical fade (1 = on), glow (1 = on)
};
// glow (extra.w = 1, UIFlexInteraction's little glow clipped to its button): the rect is a capsule (radius = half its
// height); radii = glow centre offset from the rect centre (pt), Gaussian sigma (pt), unused
// inner shadow (extra.w = 2, a _UILiquidLensView's innerShadowView): radii = corner radius, y offset, Gaussian sigma (pt);
// the region outside the shape, moved down by the offset and blurred, seen inside the shape
// rim (extra.w = 3, a widget's CHUISSolariumEffectView: CASDFKeyFillHighlightEffect, key and fill at 0.5, spread π/2):
// radii = corner radius, the light's direction (x, y down), amount; a 1-pt band inside the edge (1 → 0.3 across it, as
// glass.wgsl's highlight band), lit where the edge faces the light or away from it

@group(0) @binding(0) var<uniform> frame: Frame;
@group(0) @binding(1) var<storage, read> rects: array<Rect>;

struct VOut {
    @builtin(position) pos: vec4<f32>,
    @location(0) p_pt: vec2<f32>,
    @location(1) @interpolate(flat) idx: u32,
};

@vertex
fn vs_rect(@builtin(vertex_index) vi: u32, @builtin(instance_index) ii: u32) -> VOut {
    let r = rects[ii];
    let s = frame.screen.z;
    // a soft shadow reaches 3 sigma past its shape
    let half_pt = r.rect.zw + vec2<f32>(1.0 + 3.0 * max(-r.extra.y, 0.0));
    let corner = vec2<f32>(f32(vi & 1u), f32((vi >> 1u) & 1u)) * 2.0 - 1.0;
    let p_pt = corner * half_pt;
    let px = r.rect.xy + p_pt * s;
    var o: VOut;
    o.pos = vec4<f32>(px.x / frame.screen.x * 2.0 - 1.0, 1.0 - px.y / frame.screen.y * 2.0, 0.0, 1.0);
    o.p_pt = p_pt;
    o.idx = ii;
    return o;
}

const K: f32 = 1.528665;

fn sat(x: f32) -> f32 { return clamp(x, 0.0, 1.0); }

// 0.5 erfc(u) on [-2, 2] (glass.wgsl shadow_falloff)
fn soft_edge(u0: f32) -> f32 {
    let u = clamp(u0, -2.0, 2.0);
    let u2 = u * u;
    return 0.5 + u * (-0.560546875 + u2 * (0.168212890625 + u2 * (-0.034454345703125 + u2 * 0.0029544830322265625)));
}

// first-quadrant continuous corner (glass.wgsl corner_sdf without the normal), circular when the edge is too short
fn corner_dist(p: vec2<f32>, h: vec2<f32>, radius: f32) -> f32 {
    if (radius <= 0.0) {
        let q = p - h;
        return min(max(q.x, q.y), 0.0) + length(max(q, vec2<f32>(0.0)));
    }
    let r = radius;
    let k = vec2<f32>(sat((K - h.x / r) / (K - 1.0)), sat((K - h.y / r) / (K - 1.0)));
    let R = K * r;
    let E = mix(R, r, max(k.x, k.y));
    let c = p - h + E;
    let u = max((p - h + R) / R, vec2<f32>(0.0));
    let rho = length(u);
    let hi = max(u.x, u.y);
    var tau = 0.0;
    if (hi > 0.0) { tau = sat(min(u.x, u.y) / hi); }
    let Q = (((3.15601 - 0.926054 * tau) * tau - 3.64122) * tau + 1.26803) * tau + 0.268531;
    let d_cont = rho + 1.0 - 1.0 / (1.0 - tau * tau * sat(rho) * Q);
    let rho_c = length(max(u * K - (K - 1.0), vec2<f32>(0.0)));
    let d_circ = rho_c / K + (1.0 - 1.0 / K);
    var side = -1.0;
    if (u.y > u.x) { side = 1.0; }
    let w = sat(0.5 - side + side * tau);
    let D = mix(mix(d_cont, d_circ, k.x), mix(d_cont, d_circ, k.y), w);
    return min(max(c.x, c.y), 0.0) + R * (D - 1.0);
}

@fragment
fn fs_rect(in: VOut) -> @location(0) vec4<f32> {
    let r = rects[in.idx];
    if (r.extra.w > 2.5) {
        let rad = min(r.radii.x, min(r.rect.z, r.rect.w));
        let d = corner_dist(abs(in.p_pt), r.rect.zw, rad);
        let fw = max(fwidth(d), 1e-4);
        let x = -d;
        let t = sat(x);
        var full = 0.0;
        if (t < 1.0) { full = 1.0; }
        let prof = mix(full, 1.0 - t, 0.7);
        let band = sat(x / fw + 0.5) * prof * sat((1.0 - x) / fw + 0.5);
        // the outward normal: the distance's gradient on screen (x right, y down)
        var n = vec2<f32>(dpdx(d), dpdy(d));
        n = n / max(length(n), 1e-6);
        let l = r.radii.yz;
        let lit = sat(dot(l, n)) + sat(dot(-l, n));
        let a = band * lit * r.radii.w * r.color.a * r.extra.x;
        return vec4<f32>(r.color.rgb * a, a);
    }
    if (r.extra.w > 1.5) {
        let rr = min(r.radii.x, min(r.rect.z, r.rect.w));
        let d = corner_dist(abs(in.p_pt), r.rect.zw, rr);
        let cov = sat(0.5 - d / max(fwidth(d), 1e-4));
        let ds = corner_dist(abs(in.p_pt - vec2<f32>(0.0, r.radii.y)), r.rect.zw, rr);
        let a = cov * soft_edge(-ds / (max(r.radii.z, 1e-3) * 1.41421356)) * r.color.a * r.extra.x;
        return vec4<f32>(r.color.rgb * a, a);
    }
    if (r.extra.w > 0.5) {
        let rr = min(r.rect.z, r.rect.w);
        let q = abs(in.p_pt) - r.rect.zw + vec2<f32>(rr);
        let dc = length(max(q, vec2<f32>(0.0))) + min(max(q.x, q.y), 0.0) - rr;
        let cov_c = sat(0.5 - dc / max(fwidth(dc), 1e-4));
        let g = in.p_pt - r.radii.xy;
        let sg = max(r.radii.z, 1e-3);
        let a = cov_c * exp(-dot(g, g) / (2.0 * sg * sg)) * r.color.a * r.extra.x;
        return vec4<f32>(r.color.rgb * a, a);
    }
    // pick the corner of this quadrant (y down: top = negative y)
    var radius = r.radii.x;
    if (in.p_pt.x >= 0.0 && in.p_pt.y < 0.0) { radius = r.radii.y; }
    if (in.p_pt.x >= 0.0 && in.p_pt.y >= 0.0) { radius = r.radii.z; }
    if (in.p_pt.x < 0.0 && in.p_pt.y >= 0.0) { radius = r.radii.w; }
    let rad = min(radius, min(r.rect.z, r.rect.w));
    let d = corner_dist(abs(in.p_pt), r.rect.zw, rad);
    let fw = max(fwidth(d), 1e-4);
    var cov = sat(0.5 - d / fw);
    if (r.extra.y < 0.0) {
        // a soft shadow (CALayer shadowRadius = sigma): the shape blurred, 0.5 erfc(d / (sigma sqrt 2))
        cov = soft_edge(d / (-r.extra.y * 1.41421356));
    } else if (r.extra.y > 0.0) {
        // a ring: everything within `extra.y` inside the edge
        cov = cov - sat(0.5 - (d + r.extra.y) / fw);
    }
    if (r.extra.z > 0.0) {
        // a vertical fade: full at the top edge, none at the bottom (scroll-edge veils)
        cov = cov * clamp(0.5 - in.p_pt.y / (2.0 * r.rect.w), 0.0, 1.0);
    } else if (r.extra.z < 0.0) {
        // upward: full at the bottom edge, none at the top (the bottom scroll edge)
        cov = cov * clamp(0.5 + in.p_pt.y / (2.0 * r.rect.w), 0.0, 1.0);
    }
    cov = cov * r.color.a * r.extra.x;
    return vec4<f32>(r.color.rgb * cov, cov);
}
