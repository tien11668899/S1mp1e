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
    shadow3: vec4<f32>,     // dist offset, clamp limit, preserve hue, adaptive face (UIKit glass, face from the backdrop's luma: > 0 dark look, < 0 light look)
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
    morph2: vec4<f32>,      // its corner radius, smooth-union radius (CASDFLayer.gaussianRadius), on (> 0), covered by a sheet (0 … 1)
    bleed: vec4<f32>,       // edge bleed: amount (pt), 1/height, blur radius (pt), opacity (0 = none)
    bleed2: vec4<f32>,      // its distance ramp d0, d1 (pt), darkening k = z · luma(glass) + w
    bleed_cm0: vec4<f32>,   // its 3x4 colour matrix
    bleed_cm1: vec4<f32>,
    bleed_cm2: vec4<f32>,
    // glass group (iOS glass container, glass/mod.rs resolve_groups): members (0 = none), smoothness (pt), the member
    // whose material the group uses, this element's slot; then the members' indices in `glasses` (−1 = none)
    group: vec4<f32>,
    members: vec4<f32>,
    members2: vec4<f32>,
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

// iOS's CASDFLayer union (QuartzCore ShaderUtils<half>::sdf_union, printed from default.metallib's AIR 2026-12-11):
// `a` is the element being added, `b` the field so far, both (distance, gradient). A polynomial smooth minimum whose
// radius is the layer's smoothness k scaled by saturate(0.5 − 0.5·dot(∇a, ∇b)): full where the two shapes face each
// other across a gap, nothing where their fields point the same way, so only the gap between them fills in and the
// outer sides never swell. The gradient is blended with the same weight and, like iOS's, not renormalised.
fn ios_union(a: vec3<f32>, b: vec3<f32>, k: f32) -> vec3<f32> {
    let kk = sat(0.5 - 0.5 * dot(a.yz, b.yz)) * k;
    let h = sat(0.5 * (b.x - a.x) / max(kk, 1e-4) + 0.5);
    let d = mix(b.x, a.x, h) - kk * h * (1.0 - h);
    return vec3<f32>(d, mix(b.yz, a.yz, h));
}

fn member_at(own: Glass, i: u32) -> i32 {
    if (i < 4u) { return i32(own.members[i]); }
    return i32(own.members2[i - 4u]);
}

// The group's one distance field at `p` (pt, local to `own`): every member's own shape added in drawing order, as iOS
// renders a container's CASDFElementLayers into one field. w: 1 when `own` is the member nearest to `p` (raw distance,
// ties to the earlier slot) — each pixel of the merged glass is drawn once, by the member it belongs to.
fn group_field(own: Glass, p: vec2<f32>) -> vec4<f32> {
    let s = frame.screen.z;
    let n = u32(own.group.x);
    let me = u32(own.group.w);
    var f = vec3<f32>(10000.0, 0.0, 0.0);
    var best = 1e9;
    var best_slot = 0u;
    for (var i = 0u; i < n; i = i + 1u) {
        let j = member_at(own, i);
        if (j < 0) { continue; }
        let m = glasses[u32(j)];
        let q = p + (own.rect.xy - m.rect.xy) / s;
        let e = element_sdf(m, q);
        if (e.x < best) {
            best = e.x;
            best_slot = i;
        }
        f = select(ios_union(e, f, own.group.y), e, i == 0u);
    }
    return vec4<f32>(f, select(0.0, 1.0, best_slot == me));
}

// The shape this element draws: its own, or its group's merged field.
fn shape_field(own: Glass, p: vec2<f32>) -> vec3<f32> {
    if (own.group.x > 1.5) {
        return group_field(own, p).xyz;
    }
    return element_sdf(own, p);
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
fn refracted(g: Glass, src_uv: vec2<f32>, dir_uv: vec2<f32>, d: f32, amount: f32, inv_h: f32, blur_r: f32) -> vec4<f32> {
    // the backdrop under a lifted lens is already displaced by its own BackdropView (amount over a long bevel)
    let shift = amount * bevel(depth_t(-d, inv_h)) + g.warp.x * bevel(depth_t(-d, g.warp.y));
    return sample_blurred(src_uv + shift * dir_uv, blur_r * blur_factor(g, d + shift));
}

// The backdrop's mean luma under the element (CABackdropLayer tracksLuma): five taps across it at the mip level whose
// texel is the element's shorter side.
fn backdrop_luma(g: Glass) -> f32 {
    let c = g.rect.xy / frame.screen.xy;
    let hpx = g.rect.zw * frame.screen.z;
    let lod = log2(max(2.0 * min(hpx.x, hpx.y), 1.0));
    var sum = 0.0;
    for (var i = -2; i <= 2; i = i + 1) {
        let off = vec2<f32>(f32(i) * 0.4 * hpx.x, 0.0) / frame.screen.xy;
        sum = sum + dot(unpremul(textureSampleLevel(backdrop, backdrop_smp, c + off, lod)), vec3<f32>(0.2126, 0.7152, 0.0722));
    }
    return clamp(sum / 5.0, 0.0, 1.0);
}

// A face matrix of saturation 1: (1 − a) · (black + (white − black) · c) + a · fill, a grey fill (0 black, 1 white).
fn face_rows(black: f32, white: f32, a: f32, fill: f32) -> mat3x4<f32> {
    let k = (white - black) * (1.0 - a);
    let o = black * (1.0 - a) + fill * a;
    return mat3x4<f32>(vec4<f32>(k, 0.0, 0.0, o), vec4<f32>(0.0, k, 0.0, o), vec4<f32>(0.0, 0.0, k, o));
}

// The same with saturation s (row_i = k·((1 − s)·luma + s·e_i) + offset), no fill.
fn face_rows_sat(black: f32, white: f32, s: f32) -> mat3x4<f32> {
    let k = white - black;
    let l = vec3<f32>(0.2126, 0.7152, 0.0722) * (1.0 - s) * k;
    return mat3x4<f32>(vec4<f32>(l.x + k * s, l.y, l.z, black), vec4<f32>(l.x, l.y + k * s, l.z, black),
        vec4<f32>(l.x, l.y, l.z + k * s, black));
}

// UIKit's luma-following face (rA1 dark / rA2 light / rA4 bars, 2026-12-10), m = the luma iOS samples (30/31 of the
// mean): black max(0.1, m − 0.15), white 0.45 + m up to 0.9 (dark look) or 1.03 (light look); the button's dark look
// adds black at min(0.5, 0.25 + 5m/14) (saturation 1), the bar's has saturation 1.3 and no fill, the light look adds
// white at min(0.6, 0.75 − m/2). Under a presented sheet (cov) the dark look is 0.05 brighter and the light look's
// black 0.05 lower with white up to 0.97 (rA4: Clock's own sheet over the grid).
fn adaptive_face(look: f32, luma: f32, cov: f32) -> mat3x4<f32> {
    let m = luma * 30.0 / 31.0;
    if (look > 1.5) {
        return face_rows_sat(max(0.1, m - 0.15 + 0.05 * cov), min(0.9, 0.45 + m + 0.05 * cov), 1.3);
    }
    if (look > 0.0) {
        return face_rows(max(0.1, m - 0.15 + 0.05 * cov), min(0.9, 0.45 + m + 0.05 * cov), min(0.5, 0.25 + m * 5.0 / 14.0), 0.0);
    }
    return face_rows(max(0.1, m - 0.15 - 0.05 * cov), min(1.03 - 0.06 * cov, 0.45 + m), min(0.6, 0.75 - 0.5 * m), 1.0);
}

// §3.7–3.8 the glass body: always opaque
fn face_color(g: Glass, src_uv: vec2<f32>, dir_uv: vec2<f32>, d: f32, luma: f32) -> vec4<f32> {
    // under a presented sheet iOS flattens the glass behind it (rA1 sheetover): no outer refraction, refraction
    // opacity 0, blur 2, face white 0.5
    let cov = clamp(g.morph2.w, 0.0, 1.0);
    // under a presented sheet the blur grows by half (rA4: button 1.333 → 2, tab bar 0.6667 → 1)
    let blur_r = g.blur.x * (1.0 + 0.5 * cov);
    var col: vec4<f32>;
    if (g.refr2.w != 0.0) {
        col = refracted(g, src_uv, dir_uv, d, g.refr.x, g.refr.y, blur_r);
        let ro = g.refr2.z * (1.0 - cov);
        if (ro > 0.0) {
            let outer = refracted(g, src_uv, dir_uv, d, g.refr.z, g.refr.w, blur_r);
            col = mix(col, outer, ro * ramp(d, g.refr2.x, g.refr2.y));
        }
    } else {
        col = sample_blurred(src_uv, blur_r);
    }
    var c = unpremul(col);
    if (g.blur.z > 0.0) {
        var m = mat3x4<f32>(g.face_cm0, g.face_cm1, g.face_cm2);
        // iOS 26's UIKit glass follows the luma behind it (and is a little brighter under a sheet)
        if (g.shadow3.w != 0.0) {
            m = adaptive_face(g.shadow3.w, luma, cov);
        }
        c = mix(c, mat3x4_apply(c, m[0], m[1], m[2]), g.blur.z);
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

// §3.11 brightness clamp on the unpremultiplied colour (limit `lim`)
fn finish(g: Glass, col_in: vec4<f32>, lim: f32) -> vec4<f32> {
    var col = col_in;
    if (lim > 0.0) {
        var c = unpremul(col);
        if (g.shadow3.z > 0.0) {
            let peak = max(c.r, max(c.g, c.b));
            if (peak > lim) { c = c * (lim / peak); }
        } else {
            c = clamp(c, vec3<f32>(-0.75), vec3<f32>(lim));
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
    let own = glasses[in.idx];
    let s = frame.screen.z;
    let src_uv = in.pos.xy / frame.screen.xy;
    // pt in the SDF → uv in the backdrop
    let to_uv = vec2<f32>(s / frame.screen.x, s / frame.screen.y);

    // a member of a glass group draws its share of the group's merged shape, in the group's one material (its tallest
    // member's, whose place also sets the luma the face follows), at its own appear amount
    var g = own;
    var f = element_sdf(own, in.p_pt);
    var owns = true;
    if (own.group.x > 1.5) {
        let gf = group_field(own, in.p_pt);
        f = gf.xyz;
        owns = gf.w > 0.5;
        g = glasses[u32(own.group.z)];
        g.blur.w = own.blur.w;
    }
    // appear / disappear (read on iOS: a nav button's glass during a push; glassBackground animates every input from
    // 0): not an opacity fade — one amount f scales the refraction, outer refraction, bleed and shadow amounts, the
    // face opacity and the blur alpha, and each colour matrix goes I + f (M − I) (face opacity × f). A fading glass melts
    // into its backdrop; an opacity fade showed the backdrop sharp through a blurred copy (a closing menu's page text
    // seemed to sit on top of it). Only the last quarter still fades its coverage, so nothing is drawn at f = 0.
    let fa = clamp(g.blur.w, 0.0, 1.0);
    g.refr.x = g.refr.x * fa;
    g.refr.z = g.refr.z * fa;
    g.warp.x = g.warp.x * fa;
    g.warp.z = g.warp.z * fa;
    g.blur.z = g.blur.z * fa;
    g.blur_alpha = g.blur_alpha * fa;
    g.shadow.x = g.shadow.x * fa;
    g.shadow2.w = g.shadow2.w * fa;
    g.aberr.w = g.aberr.w * fa;
    g.bleed.w = g.bleed.w * fa;
    let fw = fwidth(f.x);
    if (!owns) {
        discard;
    }
    let alpha = sat(0.5 - f.x / max(fw, EPS));
    let d = f.x;
    let dir_uv = f.yz * to_uv;

    // shadow: the shape moved by the (negated) offset, soft edge over 2/radius
    let fs = shape_field(own, in.p_pt + g.shadow.zw);
    let mask = shadow_falloff(fs.x * min(g.shadow2.x, 1e20)) * g.shadow2.w * (1.0 - clamp(g.morph2.w, 0.0, 1.0));
    var shadow = vec4<f32>(0.0);
    if (alpha < 1.0 && mask > 1e-4) {
        shadow = shadow_color(g, src_uv, dir_uv, d) * mask;
    }
    // the luma under a UIKit glass (one value for the whole element); the light look's clamp opens to 1.06961 once its
    // white has reached 1.03 (rA2)
    var luma = 0.0;
    var lim = g.shadow3.y;
    if (g.shadow3.w != 0.0) {
        luma = backdrop_luma(g);
        if (g.shadow3.w < 0.0) {
            lim = select(1.0, 1.06961, 0.45 + luma * 30.0 / 31.0 >= 1.03);
        }
    }
    var face = vec4<f32>(0.0);
    if (alpha > 0.0) {
        face = face_color(g, src_uv, dir_uv, d, luma);
        // glassForeground: inside the rim band, red and blue are taken from either side of the edge normal (turned
        // by the aberration angle), fading to none at the band's inner end
        if (g.aberr.x > 0.0 && g.aberr.z > 0.0 && -d < g.aberr.z) {
            let wgt = sat(1.0 - (-d) / g.aberr.z) * g.aberr.w;
            let ca = cos(g.aberr.y);
            let sa = sin(g.aberr.y);
            let n = f.yz;
            let nr = vec2<f32>(n.x * ca - n.y * sa, n.x * sa + n.y * ca);
            let shift = nr * to_uv * g.aberr.x * wgt;
            let cr = face_color(g, src_uv + shift, dir_uv, d, luma);
            let cb = face_color(g, src_uv - shift, dir_uv, d, luma);
            face = vec4<f32>(cr.r, face.g, cb.b, face.a);
        }
    }
    // edge bleed (glass_background_sdf_lph, read from QuartzCore's AIR 2026-12-11): the backdrop sampled again, pushed
    // outward by the bevel near the rim, blurred, recoloured, and mixed over the glass by (k² · w)² · opacity
    if (alpha > 0.0 && g.bleed.w > 0.0) {
        let shift = g.bleed.x * bevel(depth_t(-d, g.bleed.y));
        var bc = unpremul(sample_blurred(src_uv + shift * dir_uv, g.bleed.z));
        bc = select(bc, vec3<f32>(0.0), abs(bc) < vec3<f32>(1e-4));
        let b = mat3x4_apply(bc, g.bleed_cm0, g.bleed_cm1, g.bleed_cm2);
        let wd = ramp(d, g.bleed2.x, g.bleed2.y);
        let k = g.bleed2.z * sat(dot(face.rgb, vec3<f32>(0.2125, 0.7154, 0.0721))) + g.bleed2.w;
        let kw = k * k * wd;
        face = vec4<f32>(mix(face.rgb, b, kw * kw * g.bleed.w), face.a);
    }
    // the brightness clamp is an input too: it comes in with f (none at 0, where the glass is its backdrop)
    let raw = mix(shadow, face, alpha);
    var col = mix(raw, finish(g, raw, lim), fa);
    // the edge light follows the shape's normal (a merged group's blended gradient is shorter than 1 in the bridge)
    col = with_highlight(g, col, d, f.yz / max(length(f.yz), 1e-4), fw);
    // appear / disappear scaled the inputs above (iOS); the coverage only fades over the last quarter, so a glass at
    // f = 0 draws nothing over what lies under it
    return col * sat(fa * 4.0);
}
