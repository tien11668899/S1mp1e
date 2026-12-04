#version 120

// Liquid Glass — LENS variant of glass.fsh (GLSL 120) for the switch knob / slider thumb.
// Direct port of LiquidGlass26/mc1211's glass_lens.fsh; the MODEL is unchanged (same reglass /
// iyinchao liquid-glass model as glass.fsh). Two differences from glass.fsh:
//   * CORNER_FRAC = 1.0 so the vertex-RED corner can reach a full capsule (glass.fsh caps at 0.5·min,
//     which cannot make the near-capsule pill the reference lens actually is);
//   * the refraction band is scaled to the element (min(half)·0.9, capped at 13.15px) so a tiny thumb
//     keeps a clear magnifying centre with the bending concentrated at its rim.
// There is no ShadowScale uniform here (the LENS program never suppresses its shadow), so the lens keeps
// its own faint drop shadow. Pass lift = 0 (G = 255) to keep the Fresnel rim subtle.
//
// Differences from the 26.2/1.21 source are plumbing only:
//   - in/out     -> varying / gl_FragColor
//   - texture()  -> texture2D()

uniform sampler2D Sampler0;        // grabbed scene backdrop
uniform vec2      ScreenSize;      // physical framebuffer px
uniform vec4      ColorModulator;  // global tint/alpha (usually 1,1,1,1)

varying vec2 vLocal;
varying vec4 vColor;

// reglass shipped defaults (physical px where noted)
const float CORNER_FRAC   = 1.0;     // LENS: allow the vertex-RED corner to reach a full capsule
const float REF_THICKNESS_MAX = 13.15;   // refraction band cap, px (scaled to the element below)
const float REF_FACTOR    = 1.4;     // IOR
const float REF_DISP      = 7.0;     // dispersion knob
const float OFFSET_SCALE  = 0.08;
const float FRES_RANGE    = 39.71;
const float FRES_HARD     = 0.2;
const float FRES_FAC      = 0.2;
const float SHADOW_EXPAND = 18.2;    // px
const float SHADOW_FACTOR = 0.11;
const vec2  SHADOW_OFFSET = vec2(0.0, 2.0); // px, +y = down in GUI space

void main() {
    // reconstruct the quad rect in physical px from the 0..1 local coord
    vec2 fw     = fwidth(vLocal);
    vec2 elemPx = 1.0 / max(fw, vec2(1e-5));
    vec2 halfPx = elemPx * 0.5;
    // LENS: refraction band proportional to the element so a small thumb keeps a clear centre
    float REF_THICKNESS = max(min(min(halfPx.x, halfPx.y) * 0.9, REF_THICKNESS_MAX), 0.5);
    vec2 p      = (vLocal - 0.5) * elemPx;
    // vertex RED scales the corner radius
    float radius = min(halfPx.x, halfPx.y) * CORNER_FRAC * vColor.r;

    // sdgBox: distance + analytic gradient
    vec2  bb = halfPx - vec2(radius);
    vec2  w  = abs(p) - bb;
    vec2  s  = vec2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
    float g  = max(w.x, w.y);
    vec2  q  = max(w, 0.0);
    float l  = length(q);
    float d  = (g > 0.0) ? l - radius : g - radius;   // <0 inside, px
    vec2  n  = (g > 0.0) ? (q / max(l, 1e-6))
                         : ((w.x > w.y) ? vec2(1.0, 0.0) : vec2(0.0, 1.0));
    n *= s;

    float aa  = max(fwidth(d), 1e-4);
    float cov = 1.0 - smoothstep(-aa, aa, d);

    // drop shadow: SDF shifted by the offset, exp falloff, drawn outside the glass
    vec2  ps = p - SHADOW_OFFSET;
    vec2  ws = abs(ps) - bb;
    float gs = max(ws.x, ws.y);
    float ds = (gs > 0.0) ? length(max(ws, 0.0)) - radius : gs - radius;
    float shadow = exp(-abs(ds) / SHADOW_EXPAND) * 0.6 * SHADOW_FACTOR;

    if (cov <= 0.001 && shadow <= 0.004) discard;
    // Outside the glass (coverage exactly 0) only the drop shadow shows: mix(shadow, glass, 0.0) is the shadow alone, so
    // skip the refraction and the frost taps (up to 27 per pixel). Same pixels as before; the pad around a panel is most
    // of its quad (2026-11-07 FPS work).
    if (cov == 0.0) {
        gl_FragColor = vec4(0.0, 0.0, 0.0, shadow) * ColorModulator;
        gl_FragColor.a *= vColor.b;
        return;
    }

    // Snell edge factor
    float nmerged = max(-d, 0.0);
    float xR      = 1.0 - nmerged / REF_THICKNESS;
    float thetaI  = asin(pow(clamp(xR, 0.0, 1.0), 2.0));
    float thetaT  = asin(clamp(sin(thetaI) / REF_FACTOR, -1.0, 1.0));
    float edgeFactor = -tan(thetaT - thetaI);
    if (nmerged >= REF_THICKNESS) edgeFactor = 0.0;

    // SDF normal is GUI space (+y down); screen UV is GL space (+y up) -> flip y
    vec2 nUV        = vec2(n.x, -n.y);
    vec2 refrOffset = -nUV * edgeFactor * OFFSET_SCALE
                      * vec2(ScreenSize.y / ScreenSize.x, 1.0);
    vec2 base       = gl_FragCoord.xy / ScreenSize;

    // per-channel dispersion
    const float NR = 0.985;
    const float NG = 1.000;
    const float NB = 1.015;
    vec2 offR = refrOffset * (1.0 - (NR - 1.0) * REF_DISP);
    vec2 offG = refrOffset * (1.0 - (NG - 1.0) * REF_DISP);
    vec2 offB = refrOffset * (1.0 - (NB - 1.0) * REF_DISP);

    // per-element frost from vertex ALPHA: a=1 sharp, a<1 gaussian
    float frostPx = (1.0 - vColor.a) * 4.0;
    vec3  col;
    if (edgeFactor == 0.0) {
        // No refraction at this pixel (deeper inside than the refraction band): the three channels read the same
        // spot, so one tap per position gives all of them. Same result, a third of the texture reads (2026-11-07).
        if (frostPx > 0.1) {
            vec2 texel = 1.0 / ScreenSize;
            col = vec3(0.0);
            float wsum = 0.0;
            for (int j = -1; j <= 1; j++) {
                for (int i = -1; i <= 1; i++) {
                    float wg = (i == 0 && j == 0) ? 4.0 : ((i == 0 || j == 0) ? 2.0 : 1.0);
                    vec2  o  = vec2(float(i), float(j)) * frostPx * texel;
                    col  += texture2D(Sampler0, base + o).rgb * wg;
                    wsum += wg;
                }
            }
            col /= wsum;
        } else {
            col = texture2D(Sampler0, base).rgb;
        }
    } else if (frostPx > 0.1) {
        vec2 texel = 1.0 / ScreenSize;
        col = vec3(0.0);
        float wsum = 0.0;
        for (int j = -1; j <= 1; j++) {
            for (int i = -1; i <= 1; i++) {
                float wg = (i == 0 && j == 0) ? 4.0 : ((i == 0 || j == 0) ? 2.0 : 1.0);
                vec2  o  = vec2(float(i), float(j)) * frostPx * texel;
                col.r += texture2D(Sampler0, base + offR + o).r * wg;
                col.g += texture2D(Sampler0, base + offG + o).g * wg;
                col.b += texture2D(Sampler0, base + offB + o).b * wg;
                wsum  += wg;
            }
        }
        col /= wsum;
    } else {
        col.r = texture2D(Sampler0, base + offR).r;
        col.g = texture2D(Sampler0, base + offG).g;
        col.b = texture2D(Sampler0, base + offB).b;
    }

    // neutral luminance lift from vertex GREEN (lift = 1-g). NOT a tint.
    float lift = 1.0 - vColor.g;
    col = mix(col, vec3(1.0), lift);

    // Fresnel white rim
    float fres = clamp(pow(1.0 + d / 1500.0 * pow(500.0 / FRES_RANGE, 2.0) + FRES_HARD, 5.0), 0.0, 1.0);
    col = mix(col, vec3(1.0), fres * FRES_FAC * 0.7 * (1.0 + lift * 8.0));

    // blur + refraction + shadow + edge light. NO tint of any kind.
    gl_FragColor = mix(vec4(0.0, 0.0, 0.0, shadow), vec4(col, 1.0), cov) * ColorModulator;
    // vertex BLUE = whole-element opacity (screen fade in/out)
    gl_FragColor.a *= vColor.b;
}
