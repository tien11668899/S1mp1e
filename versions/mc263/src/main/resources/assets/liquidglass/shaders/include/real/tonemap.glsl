// S1mp1e Real — 眼睛：夜視（浦肯野偏移）與 AgX 色調映射。
#ifndef REAL_TONEMAP_GLSL
#define REAL_TONEMAP_GLSL

// 夜視只在多暗以下才有作用（呼叫的一方先比這個，亮的像素跳過對數與分支）：窗口的上端
#define PURKINJE_MAX_LUM 0.125
// 光線暗時視桿細胞接手：顏色褪去、偏向藍綠（浦肯野效應），火光和日光照到的部分保留視錐的顏色。
// 線性 sRGB 的暗視覺靈敏度取自 Larson 的 V'(λ) 擬合。
vec3 purkinje(vec3 c) {
    float photopic = luminance(c);
    // （月光照到的顏色另外在打光時褪色：lighting.glsl 的 nightRod）
    float k = PURKINJE * (1.0 - smoothstep(-10.0, -3.0, log2(max(photopic, 1e-9))));
    if (k <= 0.001) return c;
    float rod = max(dot(c, vec3(-0.0602, 0.5437, 0.3599)), 0.0) / 0.8434;
    return mix(c, rod * vec3(0.80, 0.90, 1.0) / 0.886, k);
}

// AgX（Troy Sobotka），Benjamin Wrensch 的精簡擬合：像底片的曲線，亮部像過曝那樣逐漸褪色，而不是被截成死板的原色
vec3 agxContrast(vec3 x) {
    vec3 x2 = x * x;
    vec3 x4 = x2 * x2;
    return 15.5 * x4 * x2 - 40.14 * x4 * x + 31.96 * x4 - 6.868 * x2 * x + 0.4298 * x2 + 0.1191 * x - 0.00232;
}
// LOOK_CONTRAST（1.05）次方接在對比曲線後面：兩者合成一條六次多項式（最小平方擬合，誤差 < 5.3e-4，不到 10 位元的半格），
// 省掉三個 pow。改了 LOOK_CONTRAST 就要重新擬合（scratchpad 的 agxfit.py），否則走 AB_OLDTONEMAP 的原式
vec3 agxContrastLook(vec3 x) {
    return (((((17.5981 * x - 47.0412) * x + 40.2521) * x - 11.2207) * x + 1.3957) * x + 0.0145371) * x - 0.000159227;
}
// AgX 的輸出（gamma 2.2 的顯示編碼）→ 線性 → sRGB 編碼，合成一個函數：sRGB 的直線段以下（c < 0.0727）是 12.92·c^2.2、
// 以上是 1.055·c^(2.2/2.4) - 0.055，兩段各用多項式（誤差 5e-5 / 2.8e-4），省掉六個 pow
vec3 agxToSrgb(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    vec3 lo = c * c * ((-251.11329 * c + 54.797513) * c + 4.9824248);
    vec3 hi = ((((0.13767697 * c - 0.46282424) * c + 0.64052247) * c - 0.51968912) * c + 1.2522395) * c - 0.047817582;
    return mix(lo, hi, step(0.07272128, c));
}

// 色調映射的特殊函數（log、pow）在這張卡上每個 SM 每時脈只有 16 個：原式每個像素 21 個（三個 log2、九個 pow），
// 現在只剩三個 log2（效能 A/B 的 AB_OLDTONEMAP 換回原式）
vec3 agx(vec3 c) {
    const mat3 agxIn = mat3(0.842479062253094, 0.0423282422610123, 0.0423756549057051,
                            0.0784335999999992, 0.878468636469772, 0.0784336,
                            0.0792237451477643, 0.0791661274605434, 0.879142973793104);
    const mat3 agxOut = mat3(1.19687900512017, -0.0528968517574562, -0.0529716355144438,
                             -0.0980208811401368, 1.15190312990417, -0.0980434501171241,
                             -0.0990297440797205, -0.0989611768448433, 1.15107367264116);
    const float minEv = -12.47393, maxEv = 4.026069;
    c = agxIn * max(c, vec3(1e-10));
    c = clamp(log2(c), minEv, maxEv);
    vec3 x = (c - minEv) / (maxEv - minEv);
#ifdef AB_OLDTONEMAP
    c = agxContrast(x);
    // 安靜的調子：一點點對比與飽和度（ASC CDL 的 power，以亮度為中心的飽和度）
    float luma = luminance(c);
    c = pow(max(c, vec3(0.0)), vec3(LOOK_CONTRAST));
    c = luma + LOOK_SATURATION * (c - luma);
    c = agxOut * c;
#else
    // 安靜的調子：對比（併在 agxContrastLook 裡）與以亮度為中心的飽和度。飽和度是線性的——
    // luma + S·(c − luma) = (S·I + (1 − S)·1·lumaWᵀ)·c——直接併進輸出矩陣。亮度改取套過對比之後的值：
    // 不必只為了一個亮度再算一次三條六次多項式（agxContrast）；差最多 0.0014（10 位元的 1.4 格，整個畫面一致）
    const vec3 LUMA_W = vec3(0.2126, 0.7152, 0.0722);
    const mat3 sat = mat3(LOOK_SATURATION) + (1.0 - LOOK_SATURATION) * mat3(LUMA_W.xxx, LUMA_W.yyy, LUMA_W.zzz);
    c = (agxOut * sat) * agxContrastLook(x);
#endif
    // AgX 的輸出接近 gamma 2.2 的顯示編碼：先線性化，再為 sRGB 螢幕編碼
#ifdef AB_OLDTONEMAP
    return linearToSrgb(pow(max(c, vec3(0.0)), vec3(2.2)));
#else
    return agxToSrgb(c);
#endif
}

// IterationT（作者 Tahnass）在末地用的色調映射 ACESTonemap2：視錐重疊矩陣裡做 ACES 的 RRT+ODT 擬合，再 gamma 2.2。
// 暗部壓得比 AgX 深（末地的太空接近全黑），亮部收得比較快
vec3 itAces(vec3 color) {
    const float rg = 0.1 * 0.2, rb = 0.01 * 0.2, gb = 0.04 * 0.2;
    const mat3 overlap = mat3(1.0, rg, rb, rg, 1.0, gb, rb, rg, 1.0);
    const mat3 overlapInv = mat3(1.0 + (rg + rb), -rg, -rb, -rg, 1.0 + (rg + gb), -gb, -rb, -rg, 1.0 + (rb + rg));
    color = max(color, vec3(0.0)) * 1.4;
    color = color * overlap;
    vec3 a = color * (color + 0.0245786) - 0.000090537;
    vec3 b = color * (color + 0.4329510) + 0.238081;
    color = (a / b) * overlapInv;
    return pow(max(color, vec3(0.0)), vec3(1.0 / 2.2));
}

#endif
