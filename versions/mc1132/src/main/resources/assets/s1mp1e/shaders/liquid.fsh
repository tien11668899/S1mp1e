#version 120

// The liquid loader (LiquidLoader): two discs joined by a polynomial smooth-min, so they read as one drop that
// splits, spins and pulls a neck between its halves. Flat fill colour (vColor), no backdrop sampler, SDF
// anti-aliased like round.fsh. The quad is a square around the drop; vLocal runs 0..1 across it.
// Liquid = (bx, by, r, k) in half-quad units: disc A at -(bx, by), disc B at +(bx, by), radius r, neck width k.
//
// GLSL 120 port of 1.18.2's liquid.fsh; the differences are plumbing only (in/out -> varying / gl_FragColor).

varying vec2 vLocal;
varying vec4 vColor;

uniform vec4 Liquid;

float smin(float a, float b, float k) {
    float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
    return mix(b, a, h) - k * h * (1.0 - h);
}

void main() {
    vec2  fw     = fwidth(vLocal);
    float halfPx = 0.5 / max(max(fw.x, fw.y), 1e-5);          // half the quad in framebuffer px
    vec2  p      = (vLocal - 0.5) * 2.0;                       // -1..1 across the quad
    float da     = length(p + Liquid.xy) - Liquid.z;
    float db     = length(p - Liquid.xy) - Liquid.z;
    float d      = smin(da, db, max(Liquid.w, 1e-4)) * halfPx; // signed distance in px
    float cov    = clamp(0.5 - d, 0.0, 1.0);                   // one-pixel box filter across the edge
    if (cov <= 0.001) discard;
    gl_FragColor = vec4(vColor.rgb, vColor.a * cov);
}
