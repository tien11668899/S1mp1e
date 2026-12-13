#version 330
#extension GL_ARB_separate_shader_objects : require

// The loading screens' liquid drop (LiquidLoader): two discs joined by a smooth-min neck, one-pixel box AA — the 26.3
// port of 1.21.1's liquid.fsh. No backdrop sampler. vColor = fill colour (straight alpha).
//
// 26.x batches GUI elements, so there is no per-draw uniform. LiquidRenderState turns the quad so the two discs lie on
// its local x axis (the spin lives in the geometry) and encodes the rest as integer offsets on the UVs:
//   u = local.x + 4*ks   ks = half the disc distance, 0..255 over 0..1 of the half-size
//   v = local.y + 4*kr   kr = the disc radius, same scale
// A constant offset leaves the derivatives alone; local spans [0, 1], so floor((uv + 1.5) / 4) recovers ks / kr. The
// neck (the smooth-min width) is fixed at NECK: LiquidLoader's 6 px neck on its 16 px HALF.

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

layout(location = 0) in vec2 vLocal;
layout(location = 1) in vec4 vColor;
layout(location = 0) out vec4 fragColor;

const float NECK = 0.375;

float smin(float a, float b, float k) {
    float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
    return mix(b, a, h) - k * h * (1.0 - h);
}

void main() {
    vec2  code   = floor((vLocal + 1.5) / 4.0);
    vec2  local  = vLocal - 4.0 * code;
    float sep    = code.x / 255.0;
    float radius = code.y / 255.0;

    // the quad may be turned, so the pixel size comes from the gradient's length, not fwidth (which grows at 45°)
    float stepPx = length(vec2(dFdx(local.x), dFdy(local.x)));
    float halfPx = 0.5 / max(stepPx, 1e-5);
    vec2  p      = (local - 0.5) * 2.0;

    float da  = length(p + vec2(sep, 0.0)) - radius;
    float db  = length(p - vec2(sep, 0.0)) - radius;
    float d   = smin(da, db, NECK) * halfPx;
    float cov = clamp(0.5 - d, 0.0, 1.0);
    if (cov <= 0.001) discard;

    fragColor = vec4(vColor.rgb, vColor.a * cov) * ColorModulator;
}
