#version 330
#extension GL_ARB_separate_shader_objects : require

// An iOS 26 home-screen widget's body (SpringBoard's small widget, iOS lab rW1–rW3; the launcher's 最近更新 is drawn
// the same way): an opaque rounded square with iOS's continuous corners (the supercircle of the launcher's rect.wgsl
// corner_dist), and the widget's rim — CHUISSolariumEffectView's CASDFKeyFillHighlightEffect, key and fill at 0.5,
// spread π/2, following the global light: a 1 pt band inside the edge (1 → 0.3 across it), lit where the edge faces
// the light or away from it, in the highlight's colour through the effect's vibrant matrix (1.2, −0.9, 0.7) over the
// body (0.733 0.733 0.742 over #1C1C1E).
// Vertex data as glass_round.fsh (RoundRectRenderState): vColor = the body (straight alpha); the corner rides on U as
// 4·round(corner·63), corner = radius / half the short side.

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

// GlobalLight.java: x globalLightAngle (rad, y down), y opacity, z cos(spread), w framebuffer px per GUI px
layout(std140) uniform LiquidLight {
    vec4 GlobalLight;
};

layout(location = 0) in vec2 vLocal;
layout(location = 1) in vec4 vColor;
layout(location = 0) out vec4 fragColor;

const float K = 1.528665;
const vec3 RIM = vec3(0.733, 0.733, 0.742);
const float RIM_AMOUNT = 0.5;

float sat(float x) { return clamp(x, 0.0, 1.0); }

// first-quadrant continuous corner (the launcher's rect.wgsl corner_dist), circular when the edge is too short
float cornerDist(vec2 p, vec2 h, float r) {
    if (r <= 0.0) {
        vec2 q0 = p - h;
        return min(max(q0.x, q0.y), 0.0) + length(max(q0, vec2(0.0)));
    }
    vec2 k = vec2(sat((K - h.x / r) / (K - 1.0)), sat((K - h.y / r) / (K - 1.0)));
    float R = K * r;
    float E = mix(R, r, max(k.x, k.y));
    vec2 c = p - h + E;
    vec2 u = max((p - h + R) / R, vec2(0.0));
    float rho = length(u);
    float hi = max(u.x, u.y);
    float tau = hi > 0.0 ? sat(min(u.x, u.y) / hi) : 0.0;
    float Q = (((3.15601 - 0.926054 * tau) * tau - 3.64122) * tau + 1.26803) * tau + 0.268531;
    float dCont = rho + 1.0 - 1.0 / (1.0 - tau * tau * sat(rho) * Q);
    float rhoC = length(max(u * K - (K - 1.0), vec2(0.0)));
    float dCirc = rhoC / K + (1.0 - 1.0 / K);
    float side = u.y > u.x ? 1.0 : -1.0;
    float w = sat(0.5 - side + side * tau);
    float D = mix(mix(dCont, dCirc, k.x), mix(dCont, dCirc, k.y), w);
    return min(max(c.x, c.y), 0.0) + R * (D - 1.0);
}

// one light of the key / fill highlight: depth x and AA width fw in pt, n the outward normal (y down), spread π/2
float lightTerm(float x, float fw, vec2 n, vec2 L) {
    float t = sat(x);
    float prof = mix(t < 1.0 ? 1.0 : 0.0, 1.0 - t, 0.7);
    float band = sat(x / fw + 0.5) * prof * sat((1.0 - x) / fw + 0.5);
    return x < -5.0 ? 0.0 : band * sat(dot(L, n));
}

void main() {
    float k = floor((vLocal.x + 1.5) / 4.0);
    vec2 local = vec2(vLocal.x - 4.0 * k, vLocal.y);
    float corner = clamp(k / 63.0, 0.0, 1.0);

    vec2 fw = fwidth(local);
    vec2 elemPx = 1.0 / max(fw, vec2(1e-5));
    vec2 halfPx = elemPx * 0.5;
    vec2 p = (local - 0.5) * elemPx;
    float radius = min(halfPx.x, halfPx.y) * corner;

    float d = cornerDist(abs(p), halfPx, radius);   // < 0 inside, framebuffer px
    float aa = max(fwidth(d), 1e-4);
    float cov = 1.0 - smoothstep(-aa, aa, d);
    if (cov <= 0.001) discard;

    // the outward normal in element space (y down), from the circular corner of the same radius: the light term is
    // smooth over the few degrees the supercircle's normal differs by
    vec2 s = vec2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
    vec2 w = abs(p) - (halfPx - vec2(radius));
    vec2 q = max(w, 0.0);
    vec2 n = (max(w.x, w.y) > 0.0) ? q / max(length(q), 1e-6) : ((w.x > w.y) ? vec2(1.0, 0.0) : vec2(0.0, 1.0));
    n *= s;

    float ppt = max(abs(GlobalLight.w), 1.0) * (9.0 / 14.0);   // framebuffer px per iOS pt (IosSpec.U GUI px per pt)
    float x = -d / ppt;
    float fwPt = max(aa / ppt, 1e-4);
    vec2 L = vec2(cos(GlobalLight.x), sin(GlobalLight.x));
    float lit = sat(lightTerm(x, fwPt, n, L) + lightTerm(x, fwPt, n, -L)) * sat(GlobalLight.y);

    vec3 c = mix(vColor.rgb, RIM, lit * RIM_AMOUNT);
    fragColor = vec4(c, vColor.a * cov) * ColorModulator;
}
