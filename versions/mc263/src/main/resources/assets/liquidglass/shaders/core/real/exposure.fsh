#version 460
// S1mp1e Real — 眼睛的適應（1 x 1，跨幀）：打光後畫面（中央加權）的對數平均亮度，像瞳孔一樣隨時間跟上，收縮比放大快。
// 光影包的 exposure.glsl；上一幀的值從另一張 1 x 1 讀（不能同時讀寫同一張）。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#ifdef END
#define IT_FOG_ONLY
#include <liquidglass:real/end_iterationt.glsl>
#elif !defined NETHER
#define REAL_NO_SKY_LUT
#include <liquidglass:real/atmosphere.glsl>
#endif

uniform sampler2D RealScene;
uniform sampler2D RealPrevExposure;
uniform sampler2D RealClouds;

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outExposure;

void main() {
#ifdef END
    // 末地（IterationT 的自動曝光）：整個畫面亮度的算術平均（每處一樣重），只部分適應——
    // 曝光 = 7 / (35 x 平均)^c，c = 0.7（暗的畫面）到 0.35（亮的畫面）：暗的地方適應後還是暗；
    // 黑洞的吸積盤很亮，看著它的時候整個畫面跟著暗下來。亮度先換回原作的單位（除以 IT_K）
    float sum = 0.0;
    for (int y = 0; y < 9; y++) {
        for (int x = 0; x < 16; x++) {
            float lum = luminance(textureLod(RealScene, (vec2(x, y) + 0.5) / vec2(16.0, 9.0), 0.0).rgb);
            sum += lum < 1e5 ? lum : 0.0;
        }
    }
    float ae = max(sum / 144.0 / IT_K * 35.0, 1e-5);
    float curve = 0.7 * (saturate(2.0 - ae) * 0.5 + 0.5);
    float target = 7.0 * pow(ae, -curve) / IT_K;
#else
    float sumLog = 0.0, sumW = 0.0;
    for (int y = 0; y < 9; y++) {
        for (int x = 0; x < 16; x++) {
            vec2 uv = (vec2(x, y) + 0.5) / vec2(16.0, 9.0);
            vec2 c = uv - 0.5;
            float wgt = exp(-dot(c, c) * 3.5);
            float lum = luminance(textureLod(RealScene, uv, 0.0).rgb);
            if (lum > 2e-6 && lum < 1e5) { sumLog += log2(lum) * wgt; sumW += wgt; }
        }
    }
    float avg = sumW > 0.0 ? exp2(sumLog / sumW) : 1e-4;
    // 眼睛不會把夜晚調成白天：場景越暗，適應後的畫面也越暗；適應的範圍兩端都有限
    float key = mix(0.03, 0.14, smoothstep(-10.0, -3.0, log2(avg)));
    float target = clamp(key / avg, 0.0025, 40.0 * NIGHT_VISIBILITY);
#if !defined NETHER && !defined AB_NOPARTIAL   // 畫面 A/B：完全適應
    // 樹林裡、屋裡：眼睛只適應一部分——比外面暗的地方看起來還是比外面暗一點（完全適應的話樹林裡和外面一樣亮，
    // 地上的光斑又白又淡）。和此刻戶外地面的亮度（反照率 0.12）比，最多暗三分之一級
    float outside = luminance(directLightColor() * max(rf_lightDir.y, 0.0) + skyIrradianceUp()) * (0.12 / PI);
    target *= pow(clamp(outside / max(avg, 1e-6), 1.0, 8.0), -0.12);
#endif
#endif
    float prev = texelFetch(RealPrevExposure, ivec2(0), 0).r;
    if (!(prev > 0.0) || isinf(prev)) prev = target;
    float speed = target < prev ? 2.2 : 0.9;
    float dt = max(rf_sched.z, 0.0);   // 上次更新曝光到現在（輪替時是兩、三幀）
    float k = 1.0 - exp(-dt * speed);
    float expNow = exp2(mix(log2(prev), log2(target), k));
#ifdef END
    float adaptedSqrt = 0.0;   // 末地不做局部曝光（IterationT 的 ACES 那條路）
#else
    // g = √(眼睛目前適應的亮度)：這個曝光會把多亮的場景調成中灰（key）。最後合成的局部曝光拿它和局部亮度比（finalize.glsl）
    float adaptedSqrt = sqrt(key / max(expNow, 1e-6));
#endif
    // b = 看得到多少太陽（沒被地形擋住的圓盤比例 × 雲的透射率，慢慢跟上）：最後合成的眩光用（finalize.glsl）
    float glare = 0.0;
#if !defined NETHER && !defined END
    vec4 sc = gbufferProjection * vec4(mat3(gbufferModelView) * rf_sunDir.xyz, 0.0);
    if (sc.w > 0.0 && rf_sunDir.y > -0.02) {
        vec2 suv = sc.xy / sc.w * 0.5 + 0.5;
        if (all(greaterThan(suv, vec2(0.0))) && all(lessThan(suv, vec2(1.0)))) {
            vec2 r = SUN_ANGULAR_RADIUS * 0.5 * vec2(gbufferProjection[0][0], abs(gbufferProjection[1][1])) / max(sc.w * sc.w, 0.1);
            for (int i = 0; i < 12; i++) {
                float a = float(i) * 2.39996, q = sqrt((float(i) + 0.5) / 12.0) * 0.8;
                glare += luminance(textureLod(RealScene, suv + vec2(cos(a), sin(a)) * q * r, 0.0).rgb) > 2000.0 ? 1.0 / 12.0 : 0.0;
            }
            if (glare > 0.0) glare *= 1.0 - textureLod(RealClouds, suv, 0.0).a;
        }
    }
    float prevGlare = texelFetch(RealPrevExposure, ivec2(0), 0).b;
    glare = mix(prevGlare >= 0.0 && prevGlare <= 1.0 ? prevGlare : glare, glare, 1.0 - exp(-dt * 12.0));
#endif
    outExposure = vec4(expNow, adaptedSqrt, glare, 1.0);
}
