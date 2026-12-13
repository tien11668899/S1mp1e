#version 330
#extension GL_ARB_separate_shader_objects : require

// Liquid Glass for MC 26.2 — per-quad port of reglass (restudio) liquid_glass_gui.fsh,
// which itself implements the iyinchao/liquid-glass-studio model. Uses reglass's
// SHIPPED TUNED DEFAULTS (ReGlassSettingsIO): refThickness 13.15px, IOR 1.4,
// dispersion 7.0, fresnel range 39.71 / hardness .2 / factor .2, offset 0.08,
// Gaussian frost r=8, tint ZERO. No colour grading of any kind.

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};
layout(std140) uniform Globals {
    ivec3 CameraBlockPos;
    float GlintAlpha;
    vec3 CameraOffset;
    float GameTime;
    vec2 ScreenSize;
    int MenuBlurRadius;
    int UseRgss;
};

uniform sampler2D Sampler0;   // grabbed scene backdrop

#if defined(LG_GLOBAL_LIGHT) || defined(LG_LIGHT_UBO)
// iOS 26's global light (GlobalLight.java: LightSourceSupport read from the iOS 26.6.2 dyld cache, 2026-12-10), turned by
// the camera in game and by the cursor on screens. x: globalLightAngle (rad, y down), y: opacity, z: cos(spread),
// w: framebuffer px per GUI px (one iOS pt).
layout(std140) uniform LiquidLight {
    vec4 GlobalLight;
};
#else
const vec4 GlobalLight = vec4(0.0, 0.0, 1.0, 2.0);
#endif
#ifdef LG_GLOBAL_LIGHT

// one light of iOS's sdf_key_fill_highlight: depth x and AA width fw in pt, n the outward normal (y down), height 1 pt,
// curvature 0.7 (the Dock's values); the angle term (dot(L, n) - cos spread) / (1 - cos spread)
float lgLightTerm(float x, float fw, vec2 n, vec2 L, float cosS) {
    const float H = 1.0;
    const float CURV = 0.7;
    float t = clamp(x / H, 0.0, 1.0);
    float prof = mix(t < 1.0 ? 1.0 : 0.0, 1.0 - t, CURV);
    float band = clamp(x / fw + 0.5, 0.0, 1.0) * prof * clamp((H - x) / fw + 0.5, 0.0, 1.0);
    float ang = clamp((dot(L, n) - cosS) / max(1.0 - cosS, 1e-4), 0.0, 1.0);
    return x < -5.0 ? 0.0 : band * ang;
}
#endif

//@include ios_glass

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

// reglass shipped defaults (physical px where noted)
const float CORNER_FRAC   = 0.5;     // rounded rectangle (their default = 0.5*min(w,h) too)
const float REF_THICKNESS = 13.15;   // refraction band, px
const float REF_FACTOR    = 1.4;     // IOR
const float REF_DISP      = 7.0;     // dispersion knob
const float OFFSET_SCALE  = 0.08;    // refraction offset as fraction of screen height
const float FRES_RANGE    = 39.71;
const float FRES_HARD     = 0.2;     // 20/100
const float FRES_FAC      = 0.2;     // 20/100
// drop shadow: exp falloff around the silhouette, offset down. Kept LIGHT.
const float SHADOW_EXPAND = 18.2;    // px
const float SHADOW_FACTOR = 0.11;
const vec2  SHADOW_OFFSET = vec2(0.0, 2.0); // px, +y = down in GUI space

void main() {
    // reconstruct the quad rect in physical px from the 0..1 local coord
    vec2 fw = fwidth(vLocal);
    vec2 elemPx = 1.0 / max(fw, vec2(1e-5));
    vec2 halfPx = elemPx * 0.5;
    vec2 p = (vLocal - 0.5) * elemPx;
    // vertex RED channel scales the corner radius (r=1 -> the default rounded
    // rect; smaller r -> tighter corners for big panels like the inventory)
    float radius = min(halfPx.x, halfPx.y) * CORNER_FRAC * vColor.r;

    // sdgBox (reglass): distance + analytic gradient
    vec2 bb = halfPx - vec2(radius);
    vec2 w = abs(p) - bb;
    vec2 s = vec2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
    float g = max(w.x, w.y);
    vec2 q = max(w, 0.0);
    float l = length(q);
    float d = (g > 0.0) ? l - radius : g - radius;    // <0 inside, px
    vec2 n = (g > 0.0) ? (q / max(l, 1e-6)) : ((w.x > w.y) ? vec2(1.0, 0.0) : vec2(0.0, 1.0));
    n *= s;

    float aa = max(fwidth(d), 1e-4);
    float cov = 1.0 - smoothstep(-aa, aa, d);

    // iOS 26 Liquid Glass (include/ios_glass.glsl) for the UIKit-kind materials: toolbar buttons and the dark panels draw
    // UIKit's button glass, the chrome its bar glass; the selected pill and the old frost path stay as they were
    int igId = iosMaterialId(vColor.a);
    if (igId == 22) {
        // the tab bar's lifted selection lens (glass_capsule.fsh's, ios_glass.glsl igTabLens) in this shader's rounded
        // rectangle (vertex red = the corner knob, as for every glass here): vertex green = its lift; its inner refraction
        // follows its own height (UIKit's control lens: −h/4 over the outer 0.1 h, plus the BackdropView's 9 pt). A black
        // shadow 7 pt down over 8 p at 0.1 p (SDR 0.1114 p), and the innerShadowView (0.12 p, 7 p down, 3 p) inside.
        float ppt = max(abs(GlobalLight.w), 1.0) * (9.0 / 14.0);
        float lift = clamp(vColor.g, 0.0, 1.0);
        vec2 ws = abs(p - vec2(0.0, 7.0 * ppt)) - bb;
        float gs = max(ws.x, ws.y);
        float dsPt = ((gs > 0.0) ? length(max(ws, 0.0)) - radius : gs - radius) / ppt;
        float shA = igSoft(dsPt / max(8.0 * lift, 0.05)) * 0.1 * lift * (1.0 + 0.1114 * lift) * lgPadFade(vPad, elemPx, halfPx, p);
        if (cov <= 0.001 && shA <= 0.002) discard;
        if (cov <= 0.0) {
            fragColor = vec4(0.0, 0.0, 0.0, shA) * ColorModulator;
            fragColor.a *= vColor.b;
            return;
        }
        vec2 baseUV = gl_FragCoord.xy / ScreenSize;
        vec2 dirUV = vec2(n.x, -LG_Y * n.y) / ScreenSize;
        float dPt = d / ppt;
        vec3 ic = igTabLens(baseUV, dirUV, dPt, lift, ppt, 2.0 * halfPx.y / ppt);
        vec2 wi = abs(p - vec2(0.0, 7.0 * lift * ppt)) - bb;
        float gi = max(wi.x, wi.y);
        float diPt = ((gi > 0.0) ? length(max(wi, 0.0)) - radius : gi - radius) / ppt;
        ic *= 1.0 - 0.12 * lift * igSoft(-diPt / (max(3.0 * lift, 0.05) * 1.41421356));
        float fwPt = max(aa / ppt, 1e-4);
        float igI;
#ifdef LG_GLOBAL_LIGHT
        vec2 igG = vec2(cos(GlobalLight.x), sin(GlobalLight.x));
        igI = clamp(igLightTerm(-dPt, fwPt, n, igG, GlobalLight.z) + igLightTerm(-dPt, fwPt, n, -igG, GlobalLight.z), 0.0, 1.0)
            * clamp(GlobalLight.y, 0.0, 1.0);
#else
        igI = igLocalBand(dPt, fwPt, n);
#endif
        ic = mix(ic, igVibrant(ic), igI * lift);
        ic = clamp(ic, vec3(-0.75), vec3(1.0));
        fragColor = mix(vec4(0.0, 0.0, 0.0, shA), vec4(ic, 1.0), cov) * ColorModulator;
        fragColor.a *= vColor.b;
        return;
    }
    int igKind = (igId == 13 || igId == 1 || igId == 3 || igId == 5 || igId == 7) ? 1 : (igId == 9 ? 2 : (igId == 12 ? 3 : (igId == 23 ? 4 : 0)));
    if (igKind > 0) {
        float ppt = max(abs(GlobalLight.w), 1.0) * (9.0 / 14.0);   // framebuffer px per iOS pt (IosSpec.U GUI px per pt)
        float hPt = 2.0 * halfPx.y / ppt;
        // the clear glass casts no shadow (its shadow opacity read 0)
        float igShadowA = igKind == 4 ? 0.0 : igShadow(p, bb, radius, hPt, ppt) * lgPadFade(vPad, elemPx, halfPx, p);
        if (cov <= 0.001 && igShadowA <= 0.002) discard;
        if (cov <= 0.0) {
            fragColor = vec4(0.0, 0.0, 0.0, igShadowA) * ColorModulator;
            fragColor.a *= vColor.b;
            return;
        }
        vec2 baseUV = gl_FragCoord.xy / ScreenSize;
        vec2 dirUV = vec2(n.x, -LG_Y * n.y) / ScreenSize;
        vec2 centreUV = (gl_FragCoord.xy - vec2(p.x, -LG_Y * p.y)) / ScreenSize;
        float igL = igKind == 4 ? 0.0 : igLuma(centreUV, halfPx / ScreenSize);   // (the clear face does not follow it)
        float dPt = d / ppt;
        vec3 ic = igBody(igKind, baseUV, dirUV, dPt, hPt, ppt, igL);
        ic = mix(ic, vec3(1.0), 1.0 - vColor.g);   // the selection / hover lift, as before
        float fwPt = max(aa / ppt, 1e-4);
        float igI;
#ifdef LG_GLOBAL_LIGHT
        vec2 igG = vec2(cos(GlobalLight.x), sin(GlobalLight.x));
        igI = clamp(igLightTerm(-dPt, fwPt, n, igG, GlobalLight.z) + igLightTerm(-dPt, fwPt, n, -igG, GlobalLight.z), 0.0, 1.0)
            * clamp(GlobalLight.y, 0.0, 1.0);
#else
        igI = igLocalBand(dPt, fwPt, n);
#endif
        ic = mix(ic, igVibrant(ic), igI);
        ic = clamp(ic, vec3(-0.75), vec3(igKind == 4 ? 1.375824 : 1.0));
        fragColor = mix(vec4(0.0, 0.0, 0.0, igShadowA), vec4(ic, 1.0), cov) * ColorModulator;
        fragColor.a *= vColor.b;
        return;
    }


    // drop shadow: evaluate the SDF shifted by the shadow offset; exp falloff.
    // Drawn where the glass doesn't cover (the padded zone around the shape).
    vec2 ps = p - SHADOW_OFFSET;
    vec2 ws = abs(ps) - bb;
    float gs = max(ws.x, ws.y);
    float ds = (gs > 0.0) ? length(max(ws, 0.0)) - radius : gs - radius;
    float shadow = exp(-abs(ds) / SHADOW_EXPAND) * 0.6 * SHADOW_FACTOR * lgPadFade(vPad, elemPx, halfPx, p);

    if (cov <= 0.001 && shadow <= 0.004) discard;
    // 玻璃外面的陰影墊邊（cov = 0：下面 mix 的結果就是陰影那一項，結果逐位元相同）：不必算折射、色散、磨砂的取樣——
    // HUD 玻璃的片段七成是這種（墊邊比玻璃本體大）。背景沒有 mip，後面的 texture() 在分歧的流程裡也一樣
    if (cov <= 0.0) {
        fragColor = vec4(0.0, 0.0, 0.0, shadow) * ColorModulator;
        fragColor.a *= vColor.b;
        return;
    }

    // Snell edge factor (identical math to reglass/iyinchao)
    float nmerged = max(-d, 0.0);                      // px inside
    float xR = 1.0 - nmerged / REF_THICKNESS;
    float thetaI = asin(pow(clamp(xR, 0.0, 1.0), 2.0));
    float thetaT = asin(clamp(sin(thetaI) / REF_FACTOR, -1.0, 1.0));
    float edgeFactor = -tan(thetaT - thetaI);
    if (nmerged >= REF_THICKNESS) edgeFactor = 0.0;

    // refraction offset in UV (reglass: -normal * edge * 0.08 * vec2(H/W, 1)).
    // The SDF normal lives in GUI space (+y = down) but screen UV is GL space
    // (+y = up) -> flip the normal's y or the vertical refraction inverts and the
    // bottom edge samples past the screen boundary (CLAMP_TO_EDGE streaks).
    vec2 nUV = vec2(n.x, -LG_Y * n.y);   // LG_Y (GlassPipeline): +1 OpenGL screen y up, -1 Vulkan y down
    vec2 refrOffset = -nUV * edgeFactor * OFFSET_SCALE * vec2(ScreenSize.y / ScreenSize.x, 1.0);
    vec2 base = gl_FragCoord.xy / ScreenSize;

    // per-channel dispersion of the refraction offset (reglass: NR .985 / NG 1 / NB 1.015)
    const float NR = 0.985;
    const float NG = 1.000;
    const float NB = 1.015;
    vec2 offR = refrOffset * (1.0 - (NR - 1.0) * REF_DISP);
    vec2 offG = refrOffset * (1.0 - (NG - 1.0) * REF_DISP);
    vec2 offB = refrOffset * (1.0 - (NB - 1.0) * REF_DISP);

    // Per-element frost, carried in the vertex-colour ALPHA (not a tint):
    // a=1.0 -> pure sharp refraction (selector); a<1 -> slight Gaussian frost
    // (the base strip). frostPx = (1-a)*4 -> strip a=0.5 gives ~2px.
    int iosId = iosMaterialId(vColor.a);
    // an iOS material sets the frost (IOS_FROST: iOS blur levels on the glass's own light-frost scale)
    float frostPx = iosId > 0 ? IOS_FROST[iosId] : (1.0 - vColor.a) * 4.0;
    vec3 col;
    if (frostPx > 0.1) {
        vec2 texel = 1.0 / ScreenSize;
        col = vec3(0.0);
        float wsum = 0.0;
        for (int j = -1; j <= 1; j++) {
            for (int i = -1; i <= 1; i++) {
                float wg = (i == 0 && j == 0) ? 4.0 : ((i == 0 || j == 0) ? 2.0 : 1.0);
                vec2 o = vec2(float(i), float(j)) * frostPx * texel;
                col.r += texture(Sampler0, base + offR + o).r * wg;
                col.g += texture(Sampler0, base + offG + o).g * wg;
                col.b += texture(Sampler0, base + offB + o).b * wg;
                wsum += wg;
            }
        }
        col /= wsum;
    } else {
        col.r = texture(Sampler0, base + offR).r;
        col.g = texture(Sampler0, base + offG).g;
        col.b = texture(Sampler0, base + offB).b;
    }
    col = iosMaterial(iosId, col);   // the recipe's saturation, brightness, luminance curve (ios_material.glsl)

    // Neutral luminance lift, carried in the vertex-colour GREEN channel
    // (lift = 1-g). NOT a tint — a pure white brighten, exactly how Apple's
    // selected pill separates from its bar (App Store pill = brighter overlay).
    // Guarantees the selector reads on uniform/dark backdrops where pure
    // refraction has nothing to bend.
    float lift = 1.0 - vColor.g;
    col = mix(col, vec3(1.0), lift);

#ifdef LG_GLOBAL_LIGHT
    // iOS's global key / fill highlight (global = YES): key angle 0 and fill pi, each + globalLightAngle + pi/2, so the key
    // light is (cos, sin) of the angle and the fill the opposite; the band mixes the glass toward the vibrant colour
    // matrix (3, -1.65, +0.15 on r g b, clamp 1.2) by its strength times the light's opacity
    {
        float ppt = max(abs(GlobalLight.w), 1.0);
        float xPt = -d / ppt;
        float fwPt = max(aa / ppt, 1e-4);   // the derivative taken before the branches
        vec2 L = vec2(cos(GlobalLight.x), sin(GlobalLight.x));
        float I = clamp(lgLightTerm(xPt, fwPt, n, L, GlobalLight.z) + lgLightTerm(xPt, fwPt, n, -L, GlobalLight.z), 0.0, 1.0)
                * clamp(GlobalLight.y, 0.0, 1.0);
        vec3 vib = clamp(3.0 * col - 1.65 * dot(col, vec3(0.2125, 0.7154, 0.0721)) + 0.15, vec3(-0.75), vec3(1.2));
        if (GlobalLight.w < 0.0) vib = vec3(1.0, 0.1, 0.1);   // S1MP1E_LIGHT_DEBUG: the band in red
        col = mix(col, vib, I);
    }
#endif

    // Fresnel white rim (reglass formula; d in px == their merged*inSize.y).
    // The lifted element (selector) also gets a stronger rim so its outline
    // stays visible everywhere.
    float fres = clamp(pow(1.0 + d / 1500.0 * pow(500.0 / FRES_RANGE, 2.0) + FRES_HARD, 5.0), 0.0, 1.0);
    col = mix(col, vec3(1.0), fres * FRES_FAC * 0.7 * (1.0 + lift * 8.0));

    // blur + refraction + shadow + edge light. Nothing else — NO tint of any kind.
    fragColor = mix(vec4(0.0, 0.0, 0.0, shadow), vec4(col, 1.0), cov) * ColorModulator;
    // vertex BLUE channel = whole-element opacity (screen fade in/out); 1 = solid
    fragColor.a *= vColor.b;
}
