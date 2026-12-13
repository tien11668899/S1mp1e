#version 330
#extension GL_ARB_separate_shader_objects : require

// MorphGlass: the iOS 26 button -> menu glass, two rounded boxes merged into one piece of glass, read from the user's
// iOS 26.6.2 (ios26rt) on 2026-11-09 / 11-15, see C:\ios26pm\logs\glass-live-values.md, liquid-glass-components.md and
// liquid-glass-highlight.glsl. Every length below is in iOS points unless it says px; Corner.w converts.
//
//  * Shape: the menu box and the trigger box, merged with the polynomial smooth union (the measured morph blurs the
//    shape field with CASDFLayer.gaussianRadius 0 -> 20 -> 0 pt; the smooth union with that radius is its stand-in).
//  * Body (glass_background_sdf_no_bleed): the backdrop sampled along the outward normal through a quarter-circle bevel
//    (inner refraction, negative = toward the inside), blurred by an amount that falls toward the rim (blur radius x
//    the BlurOpacity polyline over the SDF value of the sampled point), the face colour matrix k * saturate(s) + offset,
//    clamped. Two backdrop textures stand in for iOS's blur mip chain: Sampler0 sharp, Sampler1 at the menu's blur.
//  * Shadow: the shape moved down by the shadow offset, an erfc edge (0.5 erfc(d / radius), u clamped to +-2), a fixed
//    black at the shadow face opacity.
//  * Highlight (UberShader sdf_key_fill_highlight + vibrantColorMatrix): a 1 pt band inside the edge, lit by a key and a
//    fill light by the angle between the edge normal and each light (spread pi/2), mixing the glass colour toward the
//    vibrant matrix a * c + b * lum + offset by that strength. The trigger capsule uses local light (key top-left, fill
//    bottom-right), the menu global light (key / fill along the global light angle); the morph blends them with p.
// Screen space is OpenGL's (gl_FragCoord y up, GlassPipeline.screenY); iOS's light directions are y down, so normals
// flip y for the highlight.

layout(std140) uniform Globals {
    ivec3 CameraBlockPos;
    float GlintAlpha;
    vec3 CameraOffset;
    float GameTime;
    vec2 ScreenSize;
    int MenuBlurRadius;
    int UseRgss;
};

layout(std140) uniform GlassMorph {
    vec4 Quad;      // x0, y0, x1, y1 (framebuffer px, y up)
    vec4 ShapeA;    // the menu: centre x, centre y, half width, half height (px)
    vec4 ShapeB;    // the trigger
    vec4 Corner;    // x: menu corner (px), y: trigger corner (px), z: merge radius (px), w: px per pt
    vec4 Refr;      // x: inner refraction amount (pt), y: inner refraction height (pt), z: blur mix, w: blur edge drop
    vec4 BlurDist;  // x: blur distance 0 (pt), y: blur distance 1 (pt), z: clamp, w: unused
    vec4 Face;      // x: a = k s, y: b = k (1 - s), z: offset, w: face opacity
    vec4 Shadow;    // x: offset down (pt), y: 1 / softness radius (1 / pt), z: shadow alpha, w: unused
    vec4 Light;     // x: material p (0 trigger look .. 1 menu look), y: curvature, z: band height (pt), w: global light angle
    vec4 Vib;       // x: a, y: b, z: offset, w: clamp
    vec4 Misc;      // x: opacity, y: highlight strength, z: global light opacity, w: cos(global light spread)
};

uniform sampler2D Sampler0;   // backdrop, sharp
uniform sampler2D Sampler1;   // backdrop at the menu's blur

layout(location = 0) out vec4 fragColor;

const vec3 LUMA = vec3(0.2125, 0.7154, 0.0721);   // the luminance weights in iOS's saturate matrices
const float PI = 3.14159265358979;

// signed distance to a rounded box (px, < 0 inside) and its outward unit normal; p relative to the box centre
vec3 roundBox(vec2 p, vec2 h, float r) {
    r = clamp(r, 0.0, min(h.x, h.y));
    vec2 q = abs(p) - h + r;
    vec2 s = vec2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
    float outer = length(max(q, 0.0));
    float d = outer + min(max(q.x, q.y), 0.0) - r;
    vec2 n = (q.x > 0.0 && q.y > 0.0) ? q / max(outer, 1e-6) : (q.x > q.y ? vec2(1.0, 0.0) : vec2(0.0, 1.0));
    return vec3(d, n * s);
}

// the two shapes merged: (d px, normal)
vec3 merged(vec2 p) {
    vec3 a = roundBox(p - ShapeA.xy, ShapeA.zw, Corner.x);
    vec3 b = roundBox(p - ShapeB.xy, ShapeB.zw, Corner.y);
    float k = Corner.z;
    if (k < 0.01) return a.x < b.x ? a : b;
    float h = clamp(0.5 + 0.5 * (b.x - a.x) / k, 0.0, 1.0);
    float d = mix(b.x, a.x, h) - k * h * (1.0 - h);
    vec2 n = mix(b.yz, a.yz, h);
    float nl = length(n);
    return vec3(d, nl > 1e-5 ? n / nl : a.yz);
}

// iOS light direction (y down): where the light comes from, theta from straight up, clockwise
vec2 lightDir(float theta) { return vec2(sin(theta), -cos(theta)); }

// one light of sdf_key_fill_highlight: depth x and AA width fw in pt, n the outward normal (y down)
float lightTerm(float x, float fw, vec2 n, float height, vec2 L, float curvature) {
    float t = clamp(x / height, 0.0, 1.0);
    float prof = mix(t < 1.0 ? 1.0 : 0.0, 1.0 - t, curvature);
    float band = clamp(x / fw + 0.5, 0.0, 1.0) * prof * clamp((height - x) / fw + 0.5, 0.0, 1.0);
    float ang = clamp(dot(L, n), 0.0, 1.0);   // spread pi/2: (dot - cos spread) / (1 - cos spread) = dot
    return x < -5.0 ? 0.0 : band * ang;
}

// the same light with the global light's spread: (dot - cos spread) / (1 - cos spread)
float lightTermS(float x, float fw, vec2 n, float height, vec2 L, float curvature, float cosS) {
    float t = clamp(x / height, 0.0, 1.0);
    float prof = mix(t < 1.0 ? 1.0 : 0.0, 1.0 - t, curvature);
    float band = clamp(x / fw + 0.5, 0.0, 1.0) * prof * clamp((height - x) / fw + 0.5, 0.0, 1.0);
    float ang = clamp((dot(L, n) - cosS) / max(1.0 - cosS, 1e-4), 0.0, 1.0);
    return x < -5.0 ? 0.0 : band * ang;
}

void main() {
    vec2 fc = gl_FragCoord.xy;
    float ppt = max(Corner.w, 1e-3);
    vec3 m = merged(fc);
    float d = m.x;                       // px
    vec2 n = m.yz;                       // outward, y up
    float dPt = d / ppt;
    float xPt = -dPt;                    // depth inside the edge (pt)
    float fwPt = max(fwidth(xPt), 1e-4); // taken before any branch
    float cov = clamp(0.5 - d, 0.0, 1.0);

    // shadow: the shape moved down by the offset, soft erfc edge, fixed black
    vec3 ms = merged(fc + vec2(0.0, Shadow.x * ppt));
    float u = clamp(ms.x / ppt * Shadow.y, -2.0, 2.0);
    float u2 = u * u;
    float fall = 0.5 + u * (-0.560546875 + u2 * (0.168212890625 + u2 * (-0.034454345703125 + u2 * 0.0029544830322265625)));
    float shadowA = fall * Shadow.z;
    if (cov <= 0.0 && shadowA < 0.002) discard;

    vec3 c = vec3(0.0);
    if (cov > 0.0) {
        // inner refraction through the quarter-circle bevel, then the blur polyline at the sampled point's SDF value
        float t = clamp(max(xPt, 0.0) / max(Refr.y, 1e-3), 0.0, 1.0);
        float bevel = 1.0 - sqrt(max(t * (2.0 - t), 0.0));
        float shiftPt = Refr.x * bevel;
        vec2 uv = clamp((fc + n * (shiftPt * ppt)) / ScreenSize, vec2(0.0005), vec2(0.9995));
        float span = BlurDist.y - BlurDist.x;
        float ramp = abs(span) > 1e-4 ? clamp((dPt + shiftPt - BlurDist.x) / span, 0.0, 1.0) : 0.0;
        float blurK = clamp(Refr.z * (1.0 - Refr.w * ramp), 0.0, 1.0);
        c = mix(texture(Sampler0, uv).rgb, texture(Sampler1, uv).rgb, blurK);
        // face colour matrix k * saturate(s) + offset, applied by the face opacity, then the clamp
        vec3 tinted = Face.x * c + Face.y * dot(c, LUMA) + Face.z;
        c = clamp(mix(c, tinted, Face.w), vec3(-0.75), vec3(BlurDist.z));

        // highlight: local light on the trigger, global light on the menu, blended by the morph's material p
        vec2 nd = vec2(n.x, -n.y);
        float h = Light.z, curv = Light.y, p = clamp(Light.x, 0.0, 1.0);
        float g = Light.w + 0.5 * PI;    // global: key / fill angles 0 / pi plus global angle + pi/2
        float lk = lightTerm(xPt, fwPt, nd, h, lightDir(-0.25 * PI), curv);
        float lf = lightTerm(xPt, fwPt, nd, h, lightDir(0.75 * PI), curv);
        // global = YES: the global light's spread replaces the effect's, its opacity scales the colour (SDFNode::apply)
        float gk = lightTermS(xPt, fwPt, nd, h, lightDir(g), curv, Misc.w);
        float gf = lightTermS(xPt, fwPt, nd, h, lightDir(PI + g), curv, Misc.w);
        float I = clamp(mix(lk + lf, (gk + gf) * clamp(Misc.z, 0.0, 1.0), p), 0.0, 1.0) * Misc.y;
        vec3 vib = clamp(Vib.x * c + Vib.y * dot(c, LUMA) + Vib.z, vec3(-0.75), vec3(Vib.w));
        c = mix(c, vib, I);
    }

    // body over its shadow (premultiplied), back to straight alpha for the translucent blend
    vec4 pm = mix(vec4(0.0, 0.0, 0.0, shadowA), vec4(c, 1.0), cov);
    float a = pm.a * Misc.x;
    if (a < 0.002) discard;
    fragColor = vec4(pm.rgb / max(pm.a, 1e-4), a);
}
