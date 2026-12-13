// S1mp1e launcher — the tab bar's content and flex glows, composited over layer2 (iOS 26 Clock tab bar, read
// 2026-12-04, rC2–rC4).
//
// - Content is two white masks: the unselected copy (`mask`) and the selected copy (`mask_sel`, already grown ×1.16p
//   about each button). The selected copy shows only inside the lens (a portal of SelectedContentView), the
//   unselected copy everywhere else (the lens's DestOutView cuts it). Each takes its colour from the pixels under it
//   through its vibrantColorMatrix: unselected a 1.0, b −0.95, offset 0.95; selected 0.5·c + (1, 0.573, 0.188).
// - Inside a lifted lens the selected copy is displaced like the lifted content: −17.5p over the lensing view's SDF
//   bevel (14p pt). (The warp wrapper inside the portal source has the same amount over 11.2 pt; applying both doubled
//   the rim shift to ~35 pt and shredded the icons, so only one is applied until the portal's filter handling is read.)
//   The innerShadowView (black, 0.12p, offset (0, 7p), radius 3p) darkens it from the top edge.
// - UIFlexInteraction, clipped to the platter: BigGlow, a white platter-sized layer whose vibrantColorMatrix (a 1.2,
//   b −0.2, offset 0.05) recolours what is under it at opacity 0.845·press; LittleGlow, a white shadow (radius 46.5,
//   the 93 pt circle) with a vibrantColorMatrix of a 15, b −5 under the finger.

struct Vibrant {
    normal: vec4<f32>,
    sel_scale: vec4<f32>,
    sel_offset: vec4<f32>,
    screen: vec4<f32>,      // width px, height px, px per pt
    lens: vec4<f32>,        // centre px, half size pt
    lens2: vec4<f32>,       // corner radius pt, content warp amount pt, 1/height (wrapper), 1/height (lensing view)
    shade: vec4<f32>,       // inner shadow opacity, y offset pt, sigma pt
    bar: vec4<f32>,         // platter centre px, half size pt
    glow: vec4<f32>,        // little glow centre px, sigma pt, peak alpha
    big: vec4<f32>,         // big glow opacity, little glow vibrantColorMatrix a, b
    // pressed glass capsules / an open menu (ui::flex): 5 vec4 each — clip box A (centre px, half pt), clip box B
    // (half 0 = none), (radius A, radius B, BigGlow opacity, -), LittleGlow (centre px, sigma pt, peak), its matrix (a, b)
    flex: array<vec4<f32>, 20>,
    flex_n: vec4<f32>,
};

@group(0) @binding(0) var<uniform> vib: Vibrant;
@group(0) @binding(1) var base: texture_2d<f32>;
@group(0) @binding(2) var base_smp: sampler;
@group(0) @binding(3) var mask: texture_2d<f32>;
@group(0) @binding(4) var mask_sel: texture_2d<f32>;

struct FOut {
    @builtin(position) pos: vec4<f32>,
    @location(0) uv: vec2<f32>,
};

@vertex
fn vs_full(@builtin(vertex_index) vi: u32) -> FOut {
    let q = vec2<f32>(f32((vi << 1u) & 2u), f32(vi & 2u));
    var o: FOut;
    o.pos = vec4<f32>(q * vec2<f32>(2.0, -2.0) + vec2<f32>(-1.0, 1.0), 0.0, 1.0);
    o.uv = q;
    return o;
}

const LUMA: vec3<f32> = vec3<f32>(0.2125, 0.7154, 0.0721);

fn sat(x: f32) -> f32 { return clamp(x, 0.0, 1.0); }

fn rounded_box(p: vec2<f32>, h: vec2<f32>, r: f32) -> f32 {
    let q = abs(p) - h + vec2<f32>(r);
    return length(max(q, vec2<f32>(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

// outward normal of rounded_box
fn rounded_box_normal(p: vec2<f32>, h: vec2<f32>, r: f32) -> vec2<f32> {
    let q = abs(p) - h + vec2<f32>(r);
    var n = vec2<f32>(0.0, 1.0);
    if (q.x > 0.0 && q.y > 0.0) {
        n = normalize(q);
    } else if (q.x > q.y) {
        n = vec2<f32>(1.0, 0.0);
    }
    return n * sign(p + vec2<f32>(1e-6));
}

// quarter-circle bevel: 1 on the edge, 0 once deeper than the bevel height
fn bevel(t: f32) -> f32 { return 1.0 - sqrt(max(t * (2.0 - t), 0.0)); }

// standard normal CDF (Abramowitz–Stegun 7.1.26 through erf)
fn phi(z: f32) -> f32 {
    let x = abs(z) * 0.70710678;
    let t = 1.0 / (1.0 + 0.3275911 * x);
    let e = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-x * x);
    return 0.5 * (1.0 + sign(z) * e);
}

fn coverage(d: f32) -> f32 {
    return sat(0.5 - d / max(fwidth(d), 1e-4));
}

// coverage() without screen-space derivatives, for loops (`d` in pt, a pixel is 1/s pt): Direct3D's FXC — the
// compiler on Windows' software renderer — refuses gradient instructions in a loop it cannot unroll
fn coverage_px(d: f32, s: f32) -> f32 {
    return sat(0.5 - d * s);
}

@fragment
fn fs_vibrant(in: FOut) -> @location(0) vec4<f32> {
    let s = vib.screen.z;
    let px = in.uv * vib.screen.xy;
    let dst = textureSampleLevel(base, base_smp, in.uv, 0.0).rgb;
    var out = dst;

    // lens region
    let lp = (px - vib.lens.xy) / s;
    let dl = rounded_box(lp, vib.lens.zw, vib.lens2.x);
    let in_lens = coverage(dl);

    // unselected copy outside the lens
    let mn = textureSampleLevel(mask, base_smp, in.uv, 0.0).r * (1.0 - in_lens);
    if (mn > 0.0) {
        let luma = dot(dst, LUMA);
        let v = vib.normal.x * dst + vec3<f32>(vib.normal.y * luma + vib.normal.z);
        out = mix(out, clamp(v, vec3<f32>(0.0), vec3<f32>(1.0)), mn);
    }

    if (in_lens > 0.0) {
        // selected copy, displaced toward the centre near the rim (negative amount = sample further inside)
        let n = rounded_box_normal(lp, vib.lens.zw, vib.lens2.x);
        let depth = -dl;
        let shift = vib.lens2.y * bevel(sat(depth * vib.lens2.w));
        let uv_s = in.uv + n * shift * s / vib.screen.xy;
        let ms = textureSampleLevel(mask_sel, base_smp, uv_s, 0.0).r * in_lens;
        if (ms > 0.0) {
            let v = vib.sel_scale.xyz * dst + vib.sel_offset.xyz;
            out = mix(out, clamp(v, vec3<f32>(0.0), vec3<f32>(1.0)), ms);
        }
        // inner shadow: the region outside the lens, moved down and blurred, seen inside it
        if (vib.shade.x > 0.0) {
            let ds = rounded_box(lp - vec2<f32>(0.0, vib.shade.y), vib.lens.zw, vib.lens2.x);
            let a = vib.shade.x * phi(ds / max(vib.shade.z, 1e-3)) * in_lens;
            out = out * (1.0 - a);
        }
    }

    // UIFlexInteraction glows, clipped to the platter
    let bp = (px - vib.bar.xy) / s;
    let in_bar = coverage(rounded_box(bp, vib.bar.zw, min(vib.bar.z, vib.bar.w)));
    if (in_bar > 0.0) {
        if (vib.big.x > 0.0) {
            let luma = dot(out, LUMA);
            let v = 1.2 * out + vec3<f32>(-0.2 * luma + 0.05);
            out = mix(out, clamp(v, vec3<f32>(0.0), vec3<f32>(1.0)), vib.big.x * in_bar);
        }
        if (vib.glow.w > 0.0) {
            let r = length(px - vib.glow.xy) / s;
            let a = vib.glow.w * exp(-r * r / (2.0 * vib.glow.z * vib.glow.z)) * in_bar;
            let luma = dot(out, LUMA);
            let v = vib.big.y * out + vec3<f32>(vib.big.z * luma);
            out = mix(out, clamp(v, vec3<f32>(0.0), vec3<f32>(1.0)), a);
        }
    }

    // the same two glows on pressed glass capsules and menus, each clipped to its own shape (at most 4: the array
    // holds 20 vec4; a fixed bound and no gradients inside, so FXC can compile it)
    let nf = min(u32(vib.flex_n.x), 4u);
    for (var i = 0u; i < 4u; i = i + 1u) {
        if (i >= nf) {
            break;
        }
        let fa = vib.flex[i * 5u];
        let fb = vib.flex[i * 5u + 1u];
        let fr = vib.flex[i * 5u + 2u];
        let fg = vib.flex[i * 5u + 3u];
        let fm = vib.flex[i * 5u + 4u];
        var cov = coverage_px(rounded_box((px - fa.xy) / s, fa.zw, fr.x), s);
        if (fb.z > 0.0) {
            cov = max(cov, coverage_px(rounded_box((px - fb.xy) / s, fb.zw, fr.y), s));
        }
        if (cov <= 0.0) {
            continue;
        }
        if (fr.z > 0.0) {
            let luma = dot(out, LUMA);
            let v = 1.2 * out + vec3<f32>(-0.2 * luma + 0.05);
            out = mix(out, clamp(v, vec3<f32>(0.0), vec3<f32>(1.0)), fr.z * cov);
        }
        if (fg.w > 0.0) {
            let r = length(px - fg.xy) / s;
            let a = fg.w * exp(-r * r / (2.0 * fg.z * fg.z)) * cov;
            let luma = dot(out, LUMA);
            let v = fm.x * out + vec3<f32>(fm.y * luma);
            out = mix(out, clamp(v, vec3<f32>(0.0), vec3<f32>(1.0)), a);
        }
    }
    return vec4<f32>(out, 1.0);
}
