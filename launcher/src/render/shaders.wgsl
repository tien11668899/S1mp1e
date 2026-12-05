// S1mp1e launcher — full-screen passes: background (cover fit), backdrop mip chain, blit, blur groups.

struct Cover {
    // uv scale, uv offset: maps the screen 0..1 to the image so it covers the window without stretching
    xform: vec4<f32>,
};

@group(0) @binding(0) var<uniform> cover: Cover;
@group(0) @binding(1) var src: texture_2d<f32>;
@group(0) @binding(2) var src_smp: sampler;

struct VOut {
    @builtin(position) pos: vec4<f32>,
    @location(0) uv: vec2<f32>,
};

// one triangle covering the target
@vertex
fn vs_full(@builtin(vertex_index) vi: u32) -> VOut {
    let p = vec2<f32>(f32((vi << 1u) & 2u), f32(vi & 2u));
    var o: VOut;
    o.pos = vec4<f32>(p * vec2<f32>(2.0, -2.0) + vec2<f32>(-1.0, 1.0), 0.0, 1.0);
    o.uv = p;
    return o;
}

@fragment
fn fs_cover(in: VOut) -> @location(0) vec4<f32> {
    let uv = in.uv * cover.xform.xy + cover.xform.zw;
    return vec4<f32>(textureSampleLevel(src, src_smp, uv, 0.0).rgb, 1.0);
}

// Backdrop mip i from mip i-1: the "dual filter" downsample (centre ×4 + four diagonal bilinear taps, each covering 2×2
// source texels) — a 4×4 tent, so trilinear sampling between levels reads as a soft blur instead of blocks.
// cover.xform.xy = one source texel in uv.
@fragment
fn fs_down(in: VOut) -> @location(0) vec4<f32> {
    let hp = cover.xform.xy;
    var c = textureSampleLevel(src, src_smp, in.uv, 0.0) * 4.0;
    c += textureSampleLevel(src, src_smp, in.uv - hp, 0.0);
    c += textureSampleLevel(src, src_smp, in.uv + hp, 0.0);
    c += textureSampleLevel(src, src_smp, in.uv + vec2<f32>(hp.x, -hp.y), 0.0);
    c += textureSampleLevel(src, src_smp, in.uv - vec2<f32>(hp.x, -hp.y), 0.0);
    return c * 0.125;
}

@fragment
fn fs_blit(in: VOut) -> @location(0) vec4<f32> {
    return textureSampleLevel(src, src_smp, in.uv, 0.0);
}

// The page's edge where content scrolls under a bar (iOS's scroll edge): the content there, blurred — the backdrop's
// own mip chain (src starts at mip 1), read trilinearly — a little darker or lighter, fading out from `solid` to
// `fade` (uv y; the top edge has fade below solid, the bottom edge above). Heavier blur where it is solid, lighter
// as it fades (a progressive blur). cover.xform = (solid, fade, opacity, dim: > 0 toward black, < 0 toward white).
@fragment
fn fs_frost(in: VOut) -> @location(0) vec4<f32> {
    let solid = cover.xform.x;
    let fade = cover.xform.y;
    var d = fade - solid;
    if (abs(d) < 1e-4) {
        d = select(-1e-4, 1e-4, d >= 0.0);
    }
    let k = clamp((fade - in.uv.y) / d, 0.0, 1.0);
    let a = k * k * (3.0 - 2.0 * k) * cover.xform.z;
    if (a <= 0.002) {
        discard;
    }
    var c = textureSampleLevel(src, src_smp, in.uv, mix(1.5, 3.5, k)).rgb;
    let dim = cover.xform.w;
    if (dim >= 0.0) {
        c = c * (1.0 - dim);
    } else {
        c = mix(c, vec3<f32>(1.0), -dim);
    }
    return vec4<f32>(c * a, a);
}

// One direction of a separable Gaussian over premultiplied content (blur groups).
// cover.xform = (step u, step v, sigma px, opacity). Pairs of taps share one bilinear fetch (offset weighted between the
// two texels), so a sigma of s px costs about 1.5·s fetches per side.
@fragment
fn fs_blur(in: VOut) -> @location(0) vec4<f32> {
    let dir = cover.xform.xy;
    let sigma = cover.xform.z;
    var acc = textureSampleLevel(src, src_smp, in.uv, 0.0);
    if (sigma > 0.2) {
        let k = -0.5 / (sigma * sigma);
        let n = min(i32(ceil(sigma * 3.0)), 96);
        var wsum = 1.0;
        for (var i = 1; i <= n; i = i + 2) {
            let a = f32(i);
            let b = a + 1.0;
            let wa = exp(a * a * k);
            let wb = exp(b * b * k);
            let w = wa + wb;
            let o = (a * wa + b * wb) / w;
            acc += (textureSampleLevel(src, src_smp, in.uv + dir * o, 0.0) + textureSampleLevel(src, src_smp, in.uv - dir * o, 0.0)) * w;
            wsum += 2.0 * w;
        }
        acc = acc / wsum;
    }
    return acc * cover.xform.w;
}
