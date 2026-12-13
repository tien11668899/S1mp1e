// ---- iOS 26 Liquid Glass body: glassBackground (glass_background_sdf_no_bleed_lph), as the launcher's glass.wgsl ----
// Injected by GlassPipeline into the glass shaders that call igBody(). Every length follows the element's height h (pt):
// inner refraction −0.8 h over h/4 (at most −60 over 20 pt), outer refraction 0.2 h over h/8 mixed in at 0.3 across the last pt, blur from the
// polyline (1 deep inside → 0.5 near the rim), blur radius 1.333 → 4 pt over 48 … 160 pt (a bar's 0.6667), shadow 8 pt
// down with an erfc edge over 24 pt at opacity (0.4 → 0.25) × SDR (0.08 → 0.24). The face is UIKit's luma-following
// dark look (rA1 / rA4, 2026-12-10): black max(0.1, m − 0.15), white min(0.9, 0.45 + m); a button / glass effect adds
// black at min(0.5, 0.25 + 5m/14) (saturation 1), a bar has saturation 1.3 and no fill. m = 30/31 of the luma behind
// the element (one value per element: the same nine texels for all its fragments). Light-look flips are not drawn here:
// the content on the glass is drawn by other code in fixed colours.

const vec3 IG_LW = vec3(0.2126, 0.7152, 0.0722);

float igBevel(float t) { return 1.0 - sqrt(max(t * (2.0 - t), 0.0)); }

float igRamp(float x, float a, float b) {
    float s = b - a;
    return s != 0.0 ? clamp((x - a) / s, 0.0, 1.0) : 0.0;
}

// the backdrop blurred by about r framebuffer px (a 3 × 3 gaussian; iOS's radii here are a few px)
vec3 igBlur(vec2 uv, float rPx) {
    if (rPx < 0.75) return texture(Sampler0, uv).rgb;
    vec2 t = vec2(rPx * 0.6) / ScreenSize;
    vec3 c = texture(Sampler0, uv).rgb * 4.0;
    c += (texture(Sampler0, uv + vec2(t.x, 0.0)).rgb + texture(Sampler0, uv - vec2(t.x, 0.0)).rgb
        + texture(Sampler0, uv + vec2(0.0, t.y)).rgb + texture(Sampler0, uv - vec2(0.0, t.y)).rgb) * 2.0;
    c += texture(Sampler0, uv + t).rgb + texture(Sampler0, uv - t).rgb
        + texture(Sampler0, uv + vec2(t.x, -t.y)).rgb + texture(Sampler0, uv + vec2(-t.x, t.y)).rgb;
    return c / 16.0;
}

// the luma behind the element: nine taps across it (centreUV / halfUV in screen uv)
float igLuma(vec2 centreUV, vec2 halfUV) {
    float s = 0.0;
    for (int j = -1; j <= 1; j++) {
        for (int i = -1; i <= 1; i++) {
            s += dot(texture(Sampler0, centreUV + vec2(float(i), float(j)) * halfUV * 0.66).rgb, IG_LW);
        }
    }
    return clamp(s / 9.0, 0.0, 1.0);
}

// UIGlassEffect's clear style (iOS lab rN2: a 48 pt glass button set to clearGlass, its glassBackground read live):
// inner refraction −48 over 17.28 at 48 pt (−h over 0.36 h), no outer refraction (its refractionOpacity is 0), blur 1 pt
// (1 deep inside → 0.5 at the rim, the polyline at −h/2 … −1 as the regular glass's), face 0.075 / 1.15 with saturation
// 1.06 and no fill, no shadow, clamp 1.375824: the backdrop itself, a little clearer, bent at the rim.
vec3 igClear(vec2 base, vec2 dirUV, float dPt, float hPt, float pxPerPt) {
    float inner = -hPt * igBevel(clamp(-dPt / max(0.36 * hPt, 1e-3), 0.0, 1.0));
    float x = dPt + inner;
    vec3 c = igBlur(base + dirUV * inner * pxPerPt, (1.0 - 0.5 * igRamp(x, -0.5 * hPt, -1.0)) * pxPerPt);
    vec3 sat = mix(vec3(dot(c, IG_LW)), c, 1.06);
    return 0.075 + (1.15 - 0.075) * sat;
}

// kind 1: UIKit button glass / UIGlassEffect; 2: bar glass (tab bar, toolbar); 3: an alert (UIAlertController: its
// own face, black 0.2 / white 0.6 with a black fill 0.4, not following the luma); 4: the clear glass (igClear). dirUV:
// the outward normal per px in uv.
vec3 igBody(int kind, vec2 base, vec2 dirUV, float dPt, float hPt, float pxPerPt, float luma) {
    if (kind == 4) return igClear(base, dirUV, dPt, hPt, pxPerPt);
    float s = clamp((hPt - 48.0) / 112.0, 0.0, 1.0);
    float blurPt = kind == 2 ? 0.6667 : 1.333 + 2.667 * s;
    // inner refraction −0.8 h over h/4, capped at −60 over 20 pt (the alert platter's, read at 152 and 264 pt)
    float inner = -min(0.8 * hPt, 60.0) * igBevel(clamp(-dPt / max(min(0.25 * hPt, 20.0), 1e-3), 0.0, 1.0));
    float x = dPt + inner;
    vec3 c = igBlur(base + dirUV * inner * pxPerPt, blurPt * (1.0 - 0.5 * igRamp(x, -0.5 * hPt, -1.0)) * pxPerPt);
    float ro = 0.3 * igRamp(dPt, -1.0, -0.6667);
    if (ro > 0.0) {
        float outer = 0.2 * hPt * igBevel(clamp(-dPt / max(0.125 * hPt, 1e-3), 0.0, 1.0));
        float x2 = dPt + outer;
        vec3 c2 = igBlur(base + dirUV * outer * pxPerPt, blurPt * (1.0 - 0.5 * igRamp(x2, -0.5 * hPt, -1.0)) * pxPerPt);
        c = mix(c, c2, ro);
    }
    if (kind == 3) return 0.6 * (0.2 + 0.4 * c);
    float m = luma * 30.0 / 31.0;
    float B = max(0.1, m - 0.15);
    float W = min(0.9, 0.45 + m);
    if (kind == 2) {
        vec3 sat = mix(vec3(dot(c, IG_LW)), c, 1.3);
        return B + (W - B) * sat;
    }
    float fillA = min(0.5, 0.25 + m * 5.0 / 14.0);
    return (1.0 - fillA) * (B + (W - B) * c);
}

// igBody with UIKit's look flip: look 0 the dark look (igBody's faces), 1 the light look, which buttons and bars share
// (rA2, the launcher's adaptive_face): black max(0.1, m - 0.15), white min(1.03, 0.45 + m), then a white fill of
// min(0.6, 0.75 - m/2) over it
vec3 igBodyLook(int kind, vec2 base, vec2 dirUV, float dPt, float hPt, float pxPerPt, float luma, float look) {
    vec3 dark = igBody(kind, base, dirUV, dPt, hPt, pxPerPt, luma);
    if (look <= 0.0 || kind == 3) return dark;
    // the same backdrop sample igBody took, without its face: igBody's kind-2 face inverted (saturation 1.3) would not
    // give the plain colour back, so sample again
    float s = clamp((hPt - 48.0) / 112.0, 0.0, 1.0);
    float blurPt = kind == 2 ? 0.6667 : 1.333 + 2.667 * s;
    float inner = -min(0.8 * hPt, 60.0) * igBevel(clamp(-dPt / max(min(0.25 * hPt, 20.0), 1e-3), 0.0, 1.0));
    float x = dPt + inner;
    vec3 c = igBlur(base + dirUV * inner * pxPerPt, blurPt * (1.0 - 0.5 * igRamp(x, -0.5 * hPt, -1.0)) * pxPerPt);
    float ro = 0.3 * igRamp(dPt, -1.0, -0.6667);
    if (ro > 0.0) {
        float outer = 0.2 * hPt * igBevel(clamp(-dPt / max(0.125 * hPt, 1e-3), 0.0, 1.0));
        float x2 = dPt + outer;
        vec3 c2 = igBlur(base + dirUV * outer * pxPerPt, blurPt * (1.0 - 0.5 * igRamp(x2, -0.5 * hPt, -1.0)) * pxPerPt);
        c = mix(c, c2, ro);
    }
    float m = luma * 30.0 / 31.0;
    float B = max(0.1, m - 0.15);
    float Wl = min(1.03, 0.45 + m);
    float fillA = min(0.6, 0.75 - 0.5 * m);
    vec3 light = (1.0 - fillA) * (B + (Wl - B) * c) + fillA;
    return mix(dark, light, look);
}

// 0.5 erfc(u) on [-2, 2]: the coverage of a shape blurred by a Gaussian at u = distance / (sigma sqrt 2)
float igSoft(float u0) {
    float u = clamp(u0, -2.0, 2.0);
    float u2 = u * u;
    return 0.5 + u * (-0.560546875 + u2 * (0.168212890625 + u2 * (-0.034454345703125 + u2 * 0.0029544830322265625)));
}

// The lens a UISlider knob lifts into (read from iOS's glass uniforms: the Brightness slider's 57.33 x 37 lens): inner
// refraction -h/2 over 0.18 h, no outer refraction, blur 9.6 pt clear in the middle (a quarter of it from 10 pt inside to
// the rim), face 0.9 * saturation 1.11 + 0.1. Sampler0 is the GUI drawn under it (a glass layer): the row and the track.
vec3 igSliderLens(vec2 base, vec2 dirUV, float dPt, float hPt, float pxPerPt) {
    float inner = -0.5 * hPt * igBevel(clamp(-dPt / max(0.18 * hPt, 1e-3), 0.0, 1.0));
    float x = dPt + inner;
    vec3 c = igBlur(base + dirUV * inner * pxPerPt, 2.4 * igRamp(x, -10.0, 0.0) * pxPerPt);
    vec3 s = mix(vec3(dot(c, IG_LW)), c, 1.11);
    return 0.9 * s + 0.1;
}

// The tab bar's lifted selection lens (Clock's, read rC2-rC4; the launcher's Material::lens / lens_gpu): inner refraction
// -17.5 p over 7 p, plus its BackdropView's displacement of +9 p over 36 pt, no blur, the backdrop's own colours.
// hL: the lens's height (pt) its inner refraction scales with — UIKit's control lens refracts −h/4 over its outer 0.1 h
// (iOS lab rL7: the segmented control's 44 pt lens −11 / 4.4; the tab bar's 70 → −17.5 / 7), plus the BackdropView's 9
vec3 igTabLens(vec2 base, vec2 dirUV, float dPt, float lift, float pxPerPt, float hL) {
    float shift = -0.25 * hL * lift * igBevel(clamp(-dPt / max(0.1 * hL * lift, 1e-3), 0.0, 1.0))
        + 9.0 * lift * igBevel(clamp(-dPt / 36.0, 0.0, 1.0));
    return texture(Sampler0, base + dirUV * shift * pxPerPt).rgb;
}

// the shadow's alpha at p (px, y down; the shape's half size less the radius bb, corner radius r)
float igShadow(vec2 p, vec2 bb, float r, float hPt, float pxPerPt) {
    float s = clamp((hPt - 48.0) / 112.0, 0.0, 1.0);
    vec2 ps = p - vec2(0.0, 8.0 * pxPerPt);
    vec2 ws = abs(ps) - bb;
    float gs = max(ws.x, ws.y);
    float ds = ((gs > 0.0) ? length(max(ws, 0.0)) - r : gs - r) / pxPerPt;
    float u = clamp(ds / 24.0, -2.0, 2.0);
    float u2 = u * u;
    float mask = 0.5 + u * (-0.560546875 + u2 * (0.168212890625 + u2 * (-0.034454345703125 + u2 * 0.0029544830322265625)));
    return mask * (0.4 - 0.15 * s) * (0.08 + 0.16 * s);
}

// iOS's local key / fill highlight (buttons, capsules: key −π/4, fill 3π/4, spread π/2), one light (x, fw in pt)
float igLightTerm(float x, float fw, vec2 n, vec2 L, float cosS) {
    float t = clamp(x, 0.0, 1.0);
    float prof = mix(t < 1.0 ? 1.0 : 0.0, 1.0 - t, 0.7);
    float band = clamp(x / fw + 0.5, 0.0, 1.0) * prof * clamp((1.0 - x) / fw + 0.5, 0.0, 1.0);
    float ang = clamp((dot(L, n) - cosS) / max(1.0 - cosS, 1e-4), 0.0, 1.0);
    return x < -5.0 ? 0.0 : band * ang;
}

float igLocalBand(float dPt, float fwPt, vec2 n) {
    // L(θ) = (sin θ, −cos θ): key −π/4, fill 3π/4
    vec2 key = vec2(-0.70710678, -0.70710678);
    vec2 fill = vec2(0.70710678, 0.70710678);
    return clamp(igLightTerm(-dPt, fwPt, n, key, 0.0) + igLightTerm(-dPt, fwPt, n, fill, 0.0), 0.0, 1.0);
}

// the highlight band's colour: vibrantColorMatrix 3c − 1.65 luma + 0.15, clamp 1.2
vec3 igVibrant(vec3 c) {
    return clamp(3.0 * c - 1.65 * dot(c, vec3(0.2125, 0.7154, 0.0721)) + 0.15, vec3(-0.75), vec3(1.2));
}
// UITabSelectionView, the tab bar's resting selection (read 2026-12-04; the launcher's overlay.wgsl fs_pill): the bar's
// glass under it (background + platter), captured at 1/4 scale with a gaussian of 2, then the colour matrix
// a·c + b·luma + offset (dark look: a 1.116, b −0.158, offset 0.135) — a lighter, milky capsule. The glass backdrop is
// grabbed before the GUI, so the platter is rebuilt here: a capsule whose centre lies dxPt right of the selection's, half
// size (hwPt, hhPt), its face from the same nine luma taps across it. p: the fragment relative to the selection's centre
// (GUI-space px, y down). The blur: a 3 × 3 binomial 2 pt apart (sigma 1.4 pt; the launcher samples a mip of the same
// width).
vec3 igTabSelectionLook(vec2 p, float dxPt, float hwPt, float hhPt, float ppt, float look);

vec3 igTabSelection(vec2 p, float dxPt, float hwPt, float hhPt, float ppt) {
    return igTabSelectionLook(p, dxPt, hwPt, hhPt, ppt, 0.0);
}

// igTabSelection in the bar's look (0 dark ... 1 light): the platter rebuilt in that look, then the look's matrix — dark
// (Clock rC2) a 1.116, b -0.158, offset 0.135; light (Phone rLt2) a 1.2, b -0.07, offset -0.2 (the launcher's bar.rs)
vec3 igTabSelectionLook(vec2 p, float dxPt, float hwPt, float hhPt, float ppt, float look) {
    vec2 q0 = p - vec2(dxPt * ppt, 0.0);
    vec2 hPx = vec2(max(hwPt, hhPt), hhPt) * ppt;
    float rPx = hPx.y;
    vec2 bb = hPx - vec2(rPx);
    float L = igLuma((gl_FragCoord.xy - vec2(q0.x, -LG_Y * q0.y)) / ScreenSize, hPx / ScreenSize);
    vec3 acc = vec3(0.0);
    for (int j = -1; j <= 1; j++) {
        for (int i = -1; i <= 1; i++) {
            vec2 o = vec2(float(i), float(j)) * 2.0 * ppt;
            vec2 q = q0 + o;
            vec2 w = abs(q) - bb;
            float g = max(w.x, w.y);
            vec2 qq = max(w, 0.0);
            float l = length(qq);
            float d = g > 0.0 ? l - rPx : g - rPx;
            vec2 n = g > 0.0 ? qq / max(l, 1e-6) : (w.x > w.y ? vec2(1.0, 0.0) : vec2(0.0, 1.0));
            n *= vec2(q.x < 0.0 ? -1.0 : 1.0, q.y < 0.0 ? -1.0 : 1.0);
            vec2 uv = (gl_FragCoord.xy + vec2(o.x, -LG_Y * o.y)) / ScreenSize;
            vec2 dirUV = vec2(n.x, -LG_Y * n.y) / ScreenSize;
            float wt = (i == 0 ? 2.0 : 1.0) * (j == 0 ? 2.0 : 1.0);
            acc += wt * igBodyLook(2, uv, dirUV, min(d / ppt, -1.0), 2.0 * hhPt, ppt, L, look);
        }
    }
    vec3 c = acc / 16.0;
    float lc = dot(c, vec3(0.2125, 0.7154, 0.0721));
    vec3 dark = 1.116 * c - 0.158 * lc + 0.135;
    vec3 light = 1.2 * c - 0.07 * lc - 0.2;
    return clamp(mix(dark, light, look), 0.0, 1.0);
}
// ---- glass groups (iOS glass containers: UIKit's _GlassGroupView, SwiftUI's GlassEffectContainer) ----
// iOS draws a container's glass as ONE CASDFLayer: every element is a CASDFElementLayer ("union") in a single distance
// field, so glass that comes close grows a liquid bridge and merges, under one material. The union is QuartzCore's
// ShaderUtils::sdf_union (printed from default.metallib's AIR 2026-12-11): a polynomial smooth minimum whose radius is the
// layer's smoothness k scaled by saturate(0.5 - 0.5 dot(grad a, grad b)) - full across a gap the shapes face each other
// over, none where their fields point the same way, so only the gap fills in and the outer sides never swell. Smoothness
// read live: the tab bar's container 6 pt, navigation bars and floating toolbars 12 pt (GlassGroups.java).

// a capsule (half size hh, px) at q (px from its centre, y down): (distance px, outward normal)
vec3 igCapsuleField(vec2 q, vec2 hh) {
    float r = min(hh.x, hh.y);
    vec2 bb = hh - vec2(r);
    vec2 w = abs(q) - bb;
    float g = max(w.x, w.y);
    vec2 qq = max(w, 0.0);
    float l = length(qq);
    float d = g > 0.0 ? l - r : g - r;
    vec2 n = g > 0.0 ? qq / max(l, 1e-6) : (w.x > w.y ? vec2(1.0, 0.0) : vec2(0.0, 1.0));
    n *= vec2(q.x < 0.0 ? -1.0 : 1.0, q.y < 0.0 ? -1.0 : 1.0);
    return vec3(d, n);
}

// sdf_union: a = the element added, b = the field so far (distance, gradient), k = the smoothness; the gradient is
// blended with the same weight and, like iOS's, not renormalised
vec3 igUnion(vec3 a, vec3 b, float k) {
    float kk = clamp(0.5 - 0.5 * dot(a.yz, b.yz), 0.0, 1.0) * k;
    float h = clamp(0.5 * (b.x - a.x) / max(kk, 1e-4) + 0.5, 0.0, 1.0);
    return vec3(mix(b.x, a.x, h) - kk * h * (1.0 - h), mix(b.yz, a.yz, h));
}

// igShadow's falloff for a shape whose distance 8 pt above this fragment is dsPx
float igShadowAt(float dsPx, float hPt, float pxPerPt) {
    float s = clamp((hPt - 48.0) / 112.0, 0.0, 1.0);
    float u = clamp(dsPx / pxPerPt / 24.0, -2.0, 2.0);
    float u2 = u * u;
    float mask = 0.5 + u * (-0.560546875 + u2 * (0.168212890625 + u2 * (-0.034454345703125 + u2 * 0.0029544830322265625)));
    return mask * (0.4 - 0.15 * s) * (0.08 + 0.16 * s);
}
// ---- end iOS glass ----
