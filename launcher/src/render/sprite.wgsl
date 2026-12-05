// S1mp1e launcher — sprites: our own vector icons (coverage from the icon atlas, R8, times a colour) and pictures
// (mod and project icons from the RGBA image atlas, premultiplied, clipped to a continuous-corner rounded rect).
// A sprite is a picture when its uv starts at x >= 2 (uv - 2 in the image atlas); its colour is then
// (corner radius px, unused, unused, opacity).

struct Frame {
    screen: vec4<f32>,      // width px, height px, px per pt, time
};

struct Sprite {
    rect: vec4<f32>,        // top-left px, size px
    uv: vec4<f32>,          // atlas uv: left, top, right, bottom
    color: vec4<f32>,       // straight-alpha colour
};

@group(0) @binding(0) var<uniform> frame: Frame;
@group(0) @binding(1) var atlas: texture_2d<f32>;
@group(0) @binding(2) var atlas_smp: sampler;
@group(0) @binding(3) var<storage, read> sprites: array<Sprite>;
@group(0) @binding(4) var images: texture_2d<f32>;

struct VOut {
    @builtin(position) pos: vec4<f32>,
    @location(0) uv: vec2<f32>,
    @location(1) @interpolate(flat) idx: u32,
    // position inside the sprite, px from its centre
    @location(2) local: vec2<f32>,
};

@vertex
fn vs_sprite(@builtin(vertex_index) vi: u32, @builtin(instance_index) ii: u32) -> VOut {
    let s = sprites[ii];
    let f = vec2<f32>(f32(vi & 1u), f32((vi >> 1u) & 1u));
    let px = s.rect.xy + f * s.rect.zw;
    var o: VOut;
    o.pos = vec4<f32>(px.x / frame.screen.x * 2.0 - 1.0, 1.0 - px.y / frame.screen.y * 2.0, 0.0, 1.0);
    o.uv = mix(s.uv.xy, s.uv.zw, f);
    o.idx = ii;
    o.local = (f - 0.5) * s.rect.zw;
    return o;
}

const K: f32 = 1.528665;

fn sat(x: f32) -> f32 { return clamp(x, 0.0, 1.0); }

// iOS continuous corner (the same supercircle as rect.wgsl), first quadrant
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
fn fs_sprite(in: VOut) -> @location(0) vec4<f32> {
    let s = sprites[in.idx];
    // the picture's rounded edge (derivatives outside the branch: uniform control flow)
    let half = s.rect.zw * 0.5;
    let d = corner_dist(abs(in.local), half, min(max(s.color.x, 0.0), min(half.x, half.y)));
    let fw = max(fwidth(d), 1e-4);
    if (s.uv.x >= 2.0) {
        let c = textureSampleLevel(images, atlas_smp, in.uv - vec2<f32>(2.0, 0.0), 0.0);
        let cov = sat(0.5 - d / fw);
        return c * (cov * s.color.a);
    }
    let a = textureSampleLevel(atlas, atlas_smp, in.uv, 0.0).r * s.color.a;
    return vec4<f32>(s.color.rgb * a, a);
}
