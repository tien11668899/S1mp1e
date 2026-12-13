// S1mp1e Real — 極光：寒冷的生態域、晴朗的夜裡（強度 rf_climate.w，Java 算好：夜多深、多冷、有沒有雨、這一夜有沒有）。
// 高層大氣（約 100–250 公里）的氧、氮被帶電粒子激發發光：一道道順著磁力線的簾幕，底緣清楚（綠，氧 557.7 nm），
// 往上慢慢變淡、轉成紫紅（氧 630 nm、氮）。沿視線穿過這一層走幾步，每一步看簾幕的位置（彎彎曲曲的亮線 = 噪聲的等高線）。
// 只在體積雲那張四分之一解析度的緩衝裡算（volumetric.fsh），四分之一的像素輪流更新、時間累積：幾乎不花時間；
// 天空環境圖（sky_env.fsh）也加上：水面、光滑的方塊倒映得到。要先 include noise.glsl、common.glsl
#ifndef REAL_AURORA_GLSL
#define REAL_AURORA_GLSL

// d：視線方向（世界）；dither：步進的起點（0..1）
vec3 aurora(vec3 d, float dither) {
    float k = rf_climate.w;
    if (k <= 0.001 || d.y < 0.02) return vec3(0.0);
    const int N = 16;
    float t = frameTimeCounter;
    vec3 sum = vec3(0.0);
    vec2 dir = d.xz / (d.y + 0.08);
    for (int i = 0; i < N; i++) {
        float f = (float(i) + dither) / float(N);
        float h = 1.0 + 1.5 * f * f;                                    // 高度（1 = 100 公里左右）：底下的步子密
        vec2 p = dir * h;
        vec2 w = textureLod(noise2d, p * 0.021 + t * vec2(0.00035, 0.00022), 0.0).rg - 0.5;
        p += w * 3.2;
        // 簾幕：一條條東西向（x）彎曲的帶子；細的摺子隨時間快速流動
        float n = textureLod(noise2d, vec2(p.x * 0.016, p.y * 0.052) + vec2(t * 0.0006, -t * 0.0004), 0.0).r;
        float band = 1.0 - abs(n - 0.5) * 7.0;
        if (band <= 0.0) continue;
        band = band * band * band;
        float fold = textureLod(noise2d, vec2(p.x * 0.21 + w.x * 2.0, p.y * 0.05) + vec2(t * 0.006, 0.0), 0.0).g;
        float prof = smoothstep(1.0, 1.035, h) * exp(-(h - 1.0) * (2.6 + 2.0 * (1.0 - fold)));
        vec3 c = mix(vec3(0.07, 1.0, 0.38), vec3(0.55, 0.12, 0.62), smoothstep(1.12, 1.75, h));
        c = mix(c, vec3(0.85, 0.12, 0.30), smoothstep(1.7, 2.3, h) * 0.6);
        sum += c * (band * (0.35 + 1.3 * fold * fold) * prof * f);
    }
    // 北邊（-z）最常見；快到地平線時穿過的大氣厚，淡掉
    float az = 0.35 + 0.65 * smoothstep(-0.6, 0.5, -d.z * inversesqrt(max(dot(d.xz, d.xz), 1e-5)));
    return sum * (k * az * smoothstep(0.02, 0.22, d.y) * 0.035 * NIGHT_VISIBILITY);
}

#endif
