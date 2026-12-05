// S1mp1e launcher — Liquid Glass body + shadow (iOS 26 `glass_background_sdf_no_bleed`).
//
// A WGSL port of our own rewrite of the math read from QuartzCore's default.metallib (launcher/reference/
// glass-model.glsl, §-numbers refer to that file and liquid-glass-components.md). Algorithm and numbers only; no Apple
// code. Distances are in points (pt), y points down, colours are sRGB-encoded (the whole UI composites in gamma space,
// like the reference demo), the backdrop is premultiplied RGBA with a blurred mip chain (blur.wgsl).

struct Frame {
    // width px, height px, px per pt, time s
    screen: vec4<f32>,
};

struct Glass {
    rect: vec4<f32>,        // centre (px), half size (pt)
    shape: vec4<f32>,       // corner radius (pt), k.x, k.y (edge continuity 0 = continuous … 1 = circular), quad margin (pt)
    refr: vec4<f32>,        // inner amount, inner 1/height, outer amount, outer 1/height
    refr2: vec4<f32>,       // refraction threshold0, threshold1, refraction_opacity, complex_refraction
    blur: vec4<f32>,        // blur radius (pt), shadow blur radius (pt), face_opacity, appear amount f
    blur_alpha: vec4<f32>,  // alpha0..3 (alpha_i = op_{i-1} - op_i)
    blur_dist: vec4<f32>,   // dist0..3 (pt)
    shadow: vec4<f32>,      // amount, 1/height, offset (pt, already negated as the GPU field)
    shadow2: vec4<f32>,     // 1/radius, contribution, face opacity, opacity
    shadow3: vec4<f32>,     // dist offset, clamp limit, preserve hue, unused
    face_cm0: vec4<f32>,
    face_cm1: vec4<f32>,
    face_cm2: vec4<f32>,
    shadow_cm0: vec4<f32>,
    shadow_cm1: vec4<f32>,
    shadow_cm2: vec4<f32>,
    // CASDFKeyFillHighlightEffect, packed like SDFNode::apply: key light dir, fill light dir (L(θ) = (sin θ, −cos θ))
    hl_dirs: vec4<f32>,
    hl: vec4<f32>,          // height (pt), cos spread, curvature, Schlick bias (1/amount − 2)
    vib: vec4<f32>,         // vibrantColorMatrix a, b (row_i = a·e_i + b·luma), offset, input clamp
    warp: vec4<f32>,        // extra backdrop displacement amount (pt), its 1/height, highlight opacity, unused
    aberr: vec4<f32>,       // glassForeground: aberration amount (pt), angle (rad), edge band (pt), opacity
    morph: vec4<f32>,       // a second shape in the same SDF (menu morph): centre offset from the first (pt), half size
    morph2: vec4<f32>,      // its corner radius, smooth-union radius (CASDFLayer.gaussianRadius), on (> 0), unused
};

@group(0) @binding(0) var<uniform> frame: Frame;
@group(0) @binding(1) var backdrop: texture_2d<f32>;
@group(0) @binding(2) var backdrop_smp: sampler;
@group(0) @binding(3) var<storage, read> glasses: array<Glass>;

struct VOut {
    @builtin(position) pos: vec4<f32>,
    @location(0) p_pt: vec2<f32>,                     // element-local position, pt
    @location(1) @interpolate(flat) idx: u32,
};

// one quad per element, grown by the margin so the soft shadow fits
@vertex
fn vs_main(@builtin(vertex_index) vi: u32, @builtin(instance_index) ii: u32) -> VOut {
    let g = glasses[ii];
    let s = frame.screen.z;
    let half_pt = g.rect.zw + vec2<f32>(g.shape.w);
    let corner = vec2<f32>(f32(vi & 1u), f32((vi >> 1u) & 1u)) * 2.0 - 1.0;
    let p_pt = corner * half_pt;
    let px = g.rect.xy + p_pt * s;
    let ndc = vec2<f32>(px.x / frame.screen.x * 2.0 - 1.0, 1.0 - px.y / frame.screen.y * 2.0);
    var o: VOut;
    o.pos = vec4<f32>(ndc, 0.0, 1.0);
    o.p_pt = p_pt;
    o.idx = ii;
    return o;
}

const EPS: f32 = 1e-4;
const K: f32 = 1.528665;   // how far an iOS continuous corner reaches along its edges, in radii (§2.2)

fn sat(x: f32) -> f32 { return clamp(x, 0.0, 1.0); }
fn depth_t(x: f32, inv_h: f32) -> f32 { return sat(x * min(inv_h, 1e20)); }
// §3.3 quarter-circle bevel: 1 on the edge, 0 once deeper than the bevel height
fn bevel(t: f32) -> f32 { return 1.0 - sqrt(max(t * (2.0 - t), 0.0)); }
fn ramp(x: f32, a: f32, b: f32) -> f32 {
    let span = b - a;
    if (span != 0.0) { return sat((x - a) / span); }
    return 0.0;
}
fn unpremul(c: vec4<f32>) -> vec3<f32> { return c.rgb / max(c.a, EPS); }
fn mat3x4_apply(c: vec3<f32>, r0: vec4<f32>, r1: vec4<f32>, r2: vec4<f32>) -> vec3<f32> {
    return vec3<f32>(dot(c, r0.xyz), dot(c, r1.xyz), dot(c, r2.xyz)) + vec3<f32>(r0.w, r1.w, r2.w);
}

// §2.2 first-quadrant continuous corner (supercircle): (distance, normal)
fn corner_sdf(p: vec2<f32>, h: vec2<f32>, radius: f32, k: vec2<f32>) -> vec3<f32> {
    let r = max(abs(radius), 1e-6);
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
    let d = min(max(c.x, c.y), 0.0) + R * (D - 1.0);
    let cp = max(c, vec2<f32>(0.0));
    var n = vec2<f32>(0.0, 1.0);
    if (cp.x + cp.y > 0.0) {
        n = normalize(cp);
    } else if (c.x > c.y) {
        n = vec2<f32>(1.0, 0.0);
    }
    return vec3<f32>(d, n);
}

// §2.1 mode 4: all four corners share the radius; returns (d, outward normal)
fn shape_sdf(p: vec2<f32>, h: vec2<f32>, radius: f32, k: vec2<f32>) -> vec3<f32> {
    var sgn = vec2<f32>(1.0);
    if (p.x < 0.0) { sgn.x = -1.0; }
    if (p.y < 0.0) { sgn.y = -1.0; }
    let r = corner_sdf(abs(p), h, radius, k);
    return vec3<f32>(r.x, r.yz * sgn);
}

// The element's shape: one continuous-corner rounded rect, or — while a menu morphs out of its button — the smooth
// union of two (iOS draws both as CASDFElementLayers in one CASDFLayer and blends them by its gaussianRadius).
fn element_sdf(g: Glass, p: vec2<f32>) -> vec3<f32> {
    let a = shape_sdf(p, g.rect.zw, g.shape.x, g.shape.yz);
    if (g.morph2.z <= 0.0) {
        return a;
    }
    let h2 = g.morph.zw;
    let r2 = min(g.morph2.x, min(h2.x, h2.y));
    let k2 = vec2<f32>(clamp((K - h2.x / max(r2, 1e-3)) / (K - 1.0), 0.0, 1.0), clamp((K - h2.y / max(r2, 1e-3)) / (K - 1.0), 0.0, 1.0));
    let b = shape_sdf(p - g.morph.xy, h2, r2, k2);
    let k = max(g.morph2.y, 1e-3);
    let hh = clamp(0.5 + 0.5 * (b.x - a.x) / k, 0.0, 1.0);
    let d = mix(b.x, a.x, hh) - k * hh * (1.0 - hh);
    let n = normalize(mix(b.yz, a.yz, hh) + vec2<f32>(1e-6, 0.0));
    return vec3<f32>(d, n);
}

// §3.5 blur radius (texels of the backdrop) → LOD; smooth below 2 texels
fn blur_lod(radius_px: f32) -> f32 {
    var r = radius_px;
    if (r < 2.0) { r = 1.0 + 0.5 * r; }
    return log2(max(r, 1.0));
}

fn sample_blurred(uv: vec2<f32>, radius_pt: f32) -> vec4<f32> {
    return textureSampleLevel(backdrop, backdrop_smp, uv, blur_lod(radius_pt * frame.screen.z));
}

fn blur_factor(g: Glass, x: f32) -> f32 {
    return g.blur_alpha.x
        - g.blur_alpha.y * ramp(x, g.blur_dist.x, g.blur_dist.y)
        - g.blur_alpha.z * ramp(x, g.blur_dist.y, g.blur_dist.z)
        - g.blur_alpha.w * ramp(x, g.blur_dist.z, g.blur_dist.w);
}

// §3.7 sample shifted along the outward normal; the blur follows the SDF value at the sample point
fn refracted(g: Glass, src_uv: vec2<f32>, dir_uv: vec2<f32>, d: f32, amount: f32, inv_h: f32) -> vec4<f32> {
    // the backdrop under a lifted lens is already displaced by its own BackdropView (amount over a long bevel)
    let shift = amount * bevel(depth_t(-d, inv_h)) + g.warp.x * bevel(depth_t(-d, g.warp.y));
    return sample_blurred(src_uv + shift * dir_uv, g.blur.x * blur_factor(g, d + shift));
}

// §3.7–3.8 the glass body: always opaque
fn face_color(g: Glass, src_uv: vec2<f32>, dir_uv: vec2<f32>, d: f32) -> vec4<f32> {
    var col: vec4<f32>;
    if (g.refr2.w != 0.0) {
        col = refracted(g, src_uv, dir_uv, d, g.refr.x, g.refr.y);
        if (g.refr2.z > 0.0) {
            let outer = refracted(g, src_uv, dir_uv, d, g.refr.z, g.refr.w);
            col = mix(col, outer, g.refr2.z * ramp(d, g.refr2.x, g.refr2.y));
        }
    } else {
        col = sample_blurred(src_uv, g.blur.x);
    }
    var c = unpremul(col);
    if (g.blur.z > 0.0) {
        c = mix(c, mat3x4_apply(c, g.face_cm0, g.face_cm1, g.face_cm2), g.blur.z);
    }
    return vec4<f32>(c, 1.0);
}

// §3.6 shadow edge: 0.5·erfc(u) on [-2, 2]
fn shadow_falloff(u0: f32) -> f32 {
    let u = clamp(u0, -2.0, 2.0);
    let u2 = u * u;
    return 0.5 + u * (-0.560546875 + u2 * (0.168212890625 + u2 * (-0.034454345703125 + u2 * 0.0029544830322265625)));
}

// §3.6 shadow colour before the mask, premultiplied: a fixed colour (the matrix offset, alpha = face opacity) unless
// part of it comes from the backdrop (contribution > 0)
fn shadow_color(g: Glass, src_uv: vec2<f32>, dir_uv: vec2<f32>, d: f32) -> vec4<f32> {
    let ofs = vec3<f32>(g.shadow_cm0.w, g.shadow_cm1.w, g.shadow_cm2.w);
    if (g.shadow2.y <= 1e-4) { return vec4<f32>(ofs, g.shadow2.z); }
    let shift = g.shadow.x * bevel(depth_t(-(d + g.shadow3.x), g.shadow.y));
    let c = unpremul(sample_blurred(src_uv + shift * dir_uv, g.blur.y));
    let m = vec3<f32>(dot(c, g.shadow_cm0.xyz), dot(c, g.shadow_cm1.xyz), dot(c, g.shadow_cm2.xyz));
    return vec4<f32>(g.shadow2.y * m + ofs, mix(g.shadow2.z, 1.0, g.shadow2.y));
}

// §3.11 brightness clamp on the unpremultiplied colour
fn finish(g: Glass, col_in: vec4<f32>) -> vec4<f32> {
    var col = col_in;
    if (g.shadow3.y > 0.0) {
        var c = unpremul(col);
        if (g.shadow3.z > 0.0) {
            let peak = max(c.r, max(c.g, c.b));
            if (peak > g.shadow3.y) { c = c * (g.shadow3.y / peak); }
        } else {
            c = clamp(c, vec3<f32>(-0.75), vec3<f32>(g.shadow3.y));
        }
        col = vec4<f32>(c * col.a, col.a);
    }
    return col;
}

// highlight band of one light (UberShader::sdf_key_fill_highlight): x = depth inside the edge in pt
fn light_term(x: f32, fw: f32, n: vec2<f32>, height: f32, cos_spread: f32, l: vec2<f32>, curvature: f32) -> f32 {
    let t = sat(x / height);
    var flat_ = 0.0;
    if (t < 1.0) { flat_ = 1.0; }
    let prof = mix(flat_, 1.0 - t, curvature);
    let band = sat(x / fw + 0.5) * prof * sat((height - x) / fw + 0.5);
    let ang = sat((dot(l, n) - cos_spread) / max(1.0 - cos_spread, 1e-3));
    if (x < -5.0) { return 0.0; }
    return band * ang;
}

fn schlick(i: f32, bias: f32) -> f32 { return i / max(1.0 + (1.0 - i) * bias, 1e-3); }

// The highlight layer: key + fill band intensity (white lights, alpha clamped to 1), then vibrantColorMatrix — the body
// colour under the band is saturated and lifted (a·c + b·luma(c) + offset) and composited over it with that intensity.
fn with_highlight(g: Glass, body: vec4<f32>, d: f32, n: vec2<f32>, fw: f32) -> vec4<f32> {
    let x = -d;
    let ik = light_term(x, fw, n, g.hl.x, g.hl.y, g.hl_dirs.xy, g.hl.z);
    let i_f = light_term(x, fw, n, g.hl.x, g.hl.y, g.hl_dirs.zw, g.hl.z);
    let hl = min(schlick(ik, g.hl.w) + schlick(i_f, g.hl.w), 1.0) * g.warp.z;
    if (hl < 1e-3 || body.a <= 0.0) { return body; }
    let c = unpremul(body);
    let luma = dot(c, vec3<f32>(0.2125, 0.7154, 0.0721));
    let v = g.vib.x * c + vec3<f32>(g.vib.y * luma) + vec3<f32>(g.vib.z);
    let a = sat(body.a) * hl;
    var vc = v;
    if (g.vib.w > 0.0) { vc = clamp(v, vec3<f32>(-0.75), vec3<f32>(g.vib.w)); }
    let o = vec4<f32>(vc * a, a);
    return o + body * (1.0 - o.a);
}

@fragment
fn fs_main(in: VOut) -> @location(0) vec4<f32> {
    let g = glasses[in.idx];
    let s = frame.screen.z;
    let src_uv = in.pos.xy / frame.screen.xy;
    // pt in the SDF → uv in the backdrop
    let to_uv = vec2<f32>(s / frame.screen.x, s / frame.screen.y);

    let f = element_sdf(g, in.p_pt);
    let fw = fwidth(f.x);
    let alpha = sat(0.5 - f.x / max(fw, EPS));
    let d = f.x;
    let dir_uv = f.yz * to_uv;

    // shadow: the shape moved by the (negated) offset, soft edge over 2/radius
    let fs = element_sdf(g, in.p_pt + g.shadow.zw);
    let mask = shadow_falloff(fs.x * min(g.shadow2.x, 1e20)) * g.shadow2.w;
    var shadow = vec4<f32>(0.0);
    if (alpha < 1.0 && mask > 1e-4) {
        shadow = shadow_color(g, src_uv, dir_uv, d) * mask;
    }
    var face = vec4<f32>(0.0);
    if (alpha > 0.0) {
        face = face_color(g, src_uv, dir_uv, d);
        // glassForeground: inside the rim band, red and blue are taken from either side of the edge normal (turned
        // by the aberration angle), fading to none at the band's inner end
        if (g.aberr.x > 0.0 && g.aberr.z > 0.0 && -d < g.aberr.z) {
            let wgt = sat(1.0 - (-d) / g.aberr.z) * g.aberr.w;
            let ca = cos(g.aberr.y);
            let sa = sin(g.aberr.y);
            let n = f.yz;
            let nr = vec2<f32>(n.x * ca - n.y * sa, n.x * sa + n.y * ca);
            let shift = nr * to_uv * g.aberr.x * wgt;
            let cr = face_color(g, src_uv + shift, dir_uv, d);
            let cb = face_color(g, src_uv - shift, dir_uv, d);
            face = vec4<f32>(cr.r, face.g, cb.b, face.a);
        }
    }
    var col = finish(g, mix(shadow, face, alpha));
    col = with_highlight(g, col, d, f.yz, fw);
    // appear / disappear: iOS scales every input by one amount f; at the end points this is the same as fading the
    // composited result, which is what the static prototype needs
    return col * g.blur.w;
}
