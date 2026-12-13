// ---- iOS system materials (CoreMaterial recipes, iOS 26.6.2) — ids and order match IosMaterial.java ----
// Injected by GlassPipeline into every glass shader that calls iosMaterialId(). The element's vertex-colour alpha
// carries the id (1..63; 0x40 and up keeps the old frost meaning). Sampler0 is then the material's pre-blurred
// backdrop (IosBlur: 1/4 scale + Gaussian of the recipe's blurRadius); here the recipe's colour work is applied:
// colorSaturate, colorBrightness, then the 4-value luminance curve (cubic Bezier over luminance, mixed by its amount),
// or the colour matrix / tint of the glass and preview recipes.
const int IOS_N = 24;
const float IOS_SAT[IOS_N] = float[](1.0,
    1.1, 1.1, 1.35, 1.35, 1.5, 1.5, 1.5, 1.5, 2.0, 1.1, 2.4, 1.4, 1.1, 1.6, 1.6, 1.8, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0);
const float IOS_BRIGHT[IOS_N] = float[](0.0,
    0.0, 0.12, 0.0, 0.12, 0.0, 0.1, 0.0, 0.045, -0.1, 0.1, 0.0, -0.03, 0.0, 0.0, 0.0, 0.08, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
const float IOS_LUMAMT[IOS_N] = float[](0.0,
    0.5, 0.5, 0.6, 0.6, 0.75, 0.75, 0.88, 0.88, 0.75, 0.75, 0.6, 0.4, 0.5, 0.4, 0.5, 0.5, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
const vec4 IOS_LUM[IOS_N] = vec4[](vec4(0.0),
    vec4(0.24, 0.24, 0.30, 0.39),     //  1 ultraThin dark
    vec4(0.45, 0.55, 0.65, 0.68),     //  2 ultraThin light
    vec4(0.20, 0.21, 0.10, 0.15),     //  3 thin dark
    vec4(0.725, 0.825, 0.76, 0.73),   //  4 thin light
    vec4(0.16, 0.26, 0.10, 0.10),     //  5 regular dark
    vec4(0.90, 0.83, 0.925, 0.815),   //  6 regular light
    vec4(0.14, 0.16, 0.10, 0.03),     //  7 thick dark
    vec4(0.99, 0.95, 0.98, 0.905),    //  8 thick light
    vec4(0.23, 0.52, 0.27, 0.255),    //  9 chrome dark
    vec4(0.80, 0.90, 1.10, 0.825),    // 10 chrome light
    vec4(0.775, 0.85, 1.05, 0.94),    // 11 platters light
    vec4(0.41, -0.40, 0.30, 0.0),     // 12 platters dark
    vec4(0.24, 0.24, 0.30, 0.39),     // 13 toolbar button background
    vec4(0.38, 0.0, 1.0, 0.76),       // 14 Control Center modules background
    vec4(0.29, -0.2, 0.375, 0.65),    // 15 dock dark
    vec4(0.30, 0.50, 1.0, 0.77),      // 16 dock light
    vec4(0.0),                        // 17 content glass / selected (matrix)
    vec4(0.0),                        // 18 preview background (tint)
    vec4(0.0),                        // 19 tab bar selection (ios_glass.glsl igTabSelection)
    vec4(0.0),                        // 20 glass group member (GlassGroups.java, glass_capsule.fsh)
    vec4(0.0),                        // 21 slider lens (ios_glass.glsl igSliderLens)
    vec4(0.0),                        // 22 tab bar lens (ios_glass.glsl igTabLens)
    vec4(0.0));                       // 23 clear glass (ios_glass.glsl igClear)

int iosMaterialId(float a) {
    float r = a * 255.0;
    return r < 63.5 ? int(r + 0.5) : 0;
}

// User, 2026-11-09: every element stays real glass that renders the background as before (sharp refraction, true
// colours), only its parameters follow iOS — 「都是玻璃 都是渲染背景 就像原本那樣 只是條一些參數」. So the material
// sets the element's frost only: iOS's blur hierarchy (blurRadius 15 .. 45 pt) mapped onto the glass's own light frost
// range (4 px at 45 pt), the selected pill at the resting liquid lens' 6 pt (unliftedBlurRadius). No colour work.
const float IOS_FROST[IOS_N] = float[](0.0,
    2.0, 2.0,        //  1-2 ultraThin (22.5 pt)
    2.7, 2.7,        //  3-4 thin (30)
    2.7, 2.7,        //  5-6 regular (30)
    4.0, 4.0,        //  7-8 thick (45)
    2.0, 2.0,        //  9-10 chrome (22.5)
    2.7, 2.7,        // 11-12 platters (30)
    1.3,             // 13 toolbar button (15)
    2.2,             // 14 Control Center modules (25)
    2.7, 2.7,        // 15-16 dock (30)
    0.53,            // 17 selected: the resting liquid lens, 6 pt
    1.0,             // 18 preview (11.2)
    0.0,             // 19 tab bar selection (drawn by ios_glass.glsl)
    0.0,             // 20 glass group member (drawn by ios_glass.glsl)
    0.0,             // 21 slider lens (drawn by ios_glass.glsl)
    0.0,             // 22 tab bar lens (drawn by ios_glass.glsl)
    0.0);            // 23 clear glass (drawn by ios_glass.glsl)

vec3 iosMaterial(int id, vec3 c) {
    return c;   // no colour processing: the glass shows the background's own colours
}

// (kept for reference: the recipes' colour work, unused since 2026-11-09)
vec3 iosMaterialColour(int id, vec3 c) {
    if (id <= 0 || id >= IOS_N) return c;
    const vec3 LW = vec3(0.2126, 0.7152, 0.0722);
    if (id == 17) {
        // platformContentGlass / platformSelected colour matrix (rows m11..m15, m21..m25, m31..m35), as grey
        vec3 m = vec3(dot(c, vec3(0.921, -0.265, -0.027)),
                      dot(c, vec3(-0.079, 0.735, -0.027)),
                      dot(c, vec3(-0.079, -0.265, 0.973))) + 0.235;
        return vec3(clamp(dot(m, LW), 0.0, 1.0));
    }
    if (id == 18) {
        return vec3(dot(c, LW) * (1.0 - 0.088));   // previewBackground: black tint 0.088, as grey
    }
    float L = dot(c, LW);
    c = vec3(L);
    c += IOS_BRIGHT[id];
    float t = clamp(dot(c, LW), 0.0, 1.0);
    float u = 1.0 - t;
    vec4 v = IOS_LUM[id];
    float lc = u * u * u * v.x + 3.0 * u * u * t * v.y + 3.0 * u * t * t * v.z + t * t * t * v.w;
    // set the luminance to the curve's: darkening scales the colour (so a dark material really goes dark instead of
    // keeping its chroma at a lower level), lightening adds white
    vec3 mapped = lc < t ? c * (max(lc, 0.0) / max(t, 1e-3)) : c + (lc - t);
    c = mix(c, mapped, IOS_LUMAMT[id]);
    return clamp(c, 0.0, 1.0);
}
// ---- end iOS materials ----
