// S1mp1e launcher — the 3D skin's finished picture (premultiplied, the same pixel size as its place) laid onto the
// page content like a picture, with an opacity.

struct Comp {
    // its place: top-left px, size px
    rect: vec4<f32>,
    // the target's width px, height px, the opacity
    screen: vec4<f32>,
};

@group(0) @binding(0) var<uniform> comp: Comp;
@group(0) @binding(1) var pic: texture_2d<f32>;
@group(0) @binding(2) var pic_smp: sampler;

struct VOut {
    @builtin(position) pos: vec4<f32>,
    @location(0) uv: vec2<f32>,
};

@vertex
fn vs_comp(@builtin(vertex_index) vi: u32) -> VOut {
    let f = vec2<f32>(f32(vi & 1u), f32((vi >> 1u) & 1u));
    let px = comp.rect.xy + f * comp.rect.zw;
    var o: VOut;
    o.pos = vec4<f32>(px.x / comp.screen.x * 2.0 - 1.0, 1.0 - px.y / comp.screen.y * 2.0, 0.0, 1.0);
    o.uv = f;
    return o;
}

@fragment
fn fs_comp(in: VOut) -> @location(0) vec4<f32> {
    return textureSampleLevel(pic, pic_smp, in.uv, 0.0) * comp.screen.z;
}
