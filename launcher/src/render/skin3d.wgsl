// S1mp1e launcher — the account page's 3D skin (render/skin3d.rs): the model's faces, already projected on the CPU
// (skin3d.rs), with the skin's texels sampled sharp and never outside the face's own rectangle, lit per face; the
// outer layer's clear texels are left out and its half-clear ones blend.

struct Model {
    // the highlight's colour (rgb) and strength (a)
    tint: vec4<f32>,
};

@group(0) @binding(0) var<uniform> model: Model;
@group(0) @binding(1) var skin: texture_2d<f32>;
@group(0) @binding(2) var skin_smp: sampler;

struct VIn {
    @location(0) pos: vec4<f32>,
    @location(1) uv: vec2<f32>,
    // the face's light, its highlight
    @location(2) light: vec2<f32>,
    // the face's own texture rectangle: u0, v0, u1, v1
    @location(3) bounds: vec4<f32>,
};

struct VOut {
    @builtin(position) pos: vec4<f32>,
    // at the covered samples' centroid: with multisampling an edge pixel's centre can lie outside its face
    @location(0) @interpolate(perspective, centroid) uv: vec2<f32>,
    @location(1) @interpolate(flat) light: vec2<f32>,
    @location(2) @interpolate(flat) bounds: vec4<f32>,
};

@vertex
fn vs_model(v: VIn) -> VOut {
    var o: VOut;
    o.pos = v.pos;
    o.uv = v.uv;
    o.light = v.light;
    o.bounds = v.bounds;
    return o;
}

fn texel(in: VOut) -> vec4<f32> {
    return textureSampleLevel(skin, skin_smp, clamp(in.uv, in.bounds.xy, in.bounds.zw), 0.0);
}

fn lit(c: vec3<f32>, light: vec2<f32>) -> vec3<f32> {
    return mix(c * light.x, model.tint.rgb, clamp(light.y * model.tint.a, 0.0, 1.0));
}

// the base layer: opaque, as the game draws it
@fragment
fn fs_inner(in: VOut) -> @location(0) vec4<f32> {
    let c = texel(in);
    return vec4<f32>(lit(c.rgb, in.light), 1.0);
}

// the outer layer: premultiplied, clear texels left out
@fragment
fn fs_outer(in: VOut) -> @location(0) vec4<f32> {
    let c = texel(in);
    if (c.a < 0.004) {
        discard;
    }
    return vec4<f32>(lit(c.rgb, in.light) * c.a, c.a);
}
