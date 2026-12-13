#version 330
#extension GL_ARB_separate_shader_objects : require

// Translucent glass BUTTON (no backdrop sampler — works on the title screen
// where no world grab exists; the panorama shows through via normal alpha
// blending). Full-capsule rounded body + white Fresnel rim + drop shadow.
// vColor knobs: R=corner scale (1 = full capsule), G = 1-lift (hover),
// B = opacity, A = enabled dim (1 = active).

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

layout(location = 0) in vec2 vLocal;
layout(location = 1) in vec4 vColor;
layout(location = 2) flat in vec2 vPad;   // the quad's padding as a fraction of the element (glass.vsh)

// The drop shadow fades out over the outer 60 % of the padded quad instead of stopping at its edge: the cut showed as a
// faint square around glass buttons on light backgrounds (a 6-level step at GUI scale 2).
float lgPadFade(vec2 padFrac, vec2 elemPx, vec2 halfPx, vec2 p) {
    vec2 padPx = max(padFrac, vec2(0.0)) * elemPx;
    float reach = min(padPx.x, padPx.y);
    if (reach < 0.5) return 1.0;
    vec2 toEdge = halfPx + padPx - abs(p);
    return smoothstep(0.0, reach * 0.6, min(toEdge.x, toEdge.y));
}
layout(location = 0) out vec4 fragColor;

const float BODY_A      = 0.0;   // resting body opacity (white): none since the glass under it is iOS's (2026-12-11)
const float LIFT_A      = 0.14;  // extra body opacity at full hover lift
const float RIM_A       = 0.0;   // rim strength: none (iOS's glass draws its own edge light)
const float RIM_PX      = 2.5;
const float SHADOW_EXPAND = 14.0;
const float SHADOW_FACTOR = 0.0;    // iOS's glass casts its own shadow
const vec2  SHADOW_OFFSET = vec2(0.0, 2.0);

void main() {
    vec2 fw = fwidth(vLocal);
    vec2 elemPx = 1.0 / max(fw, vec2(1e-5));
    vec2 halfPx = elemPx * 0.5;
    vec2 p = (vLocal - 0.5) * elemPx;
    float radius = min(halfPx.x, halfPx.y) * vColor.r;   // r=1 -> full capsule

    vec2 bb = halfPx - vec2(radius);
    vec2 w = abs(p) - bb;
    float gsd = max(w.x, w.y);
    vec2 q = max(w, 0.0);
    float l = length(q);
    float d = (gsd > 0.0) ? l - radius : gsd - radius;

    float aa = max(fwidth(d), 1e-4);
    float cov = 1.0 - smoothstep(-aa, aa, d);

    // drop shadow (offset down), only where the body doesn't cover
    vec2 ps = p - SHADOW_OFFSET;
    vec2 ws = abs(ps) - bb;
    float gs2 = max(ws.x, ws.y);
    float ds = (gs2 > 0.0) ? length(max(ws, 0.0)) - radius : gs2 - radius;
    float shadow = exp(-abs(ds) / SHADOW_EXPAND) * 0.6 * SHADOW_FACTOR * lgPadFade(vPad, elemPx, halfPx, p);

    if (cov <= 0.001 && shadow <= 0.004) discard;

    float lift = 1.0 - vColor.g;
    float depth = max(-d, 0.0);
    float rim = exp(-depth / RIM_PX);

    float bodyA = BODY_A + LIFT_A * lift;
    float alphaIn = clamp(bodyA + rim * RIM_A, 0.0, 1.0);

    vec4 glassPx = vec4(1.0, 1.0, 1.0, alphaIn);          // white glass
    vec4 shadowPx = vec4(0.0, 0.0, 0.0, shadow);
    fragColor = mix(shadowPx, glassPx, cov) * ColorModulator;
    fragColor.a *= vColor.b * vColor.a;                    // opacity * enabled dim
}
