// S1mp1e Real — 看不清的細浪（Bruneton、Neyret、Holzschuch 2010「Real-time Realistic Ocean Lighting」的想法）：遠處一個像素蓋住好幾個
// 波長，那些波不能就這樣消失（水面變成一面完美的鏡子，雲的倒影清清楚楚），而是變成「坡度的分布」：
//   反射看到的是朝自己這一側的坡（平均可見坡度）→ 倒影往上偏、菲涅耳變小、天空的倒影上下抹開；太陽的光帶變寬。
// 近處的水（terrain.fsh 的 shadeWater）與遠景的水（far.fsh）用同一套，交界看不出來。
// 用之前要先 include atmosphere.glsl（skyEnv）、lighting.glsl、cloud_shadow.glsl、noise.glsl、water_medium.glsl（farWater 才要）。
#ifndef REAL_WATER_FAR_GLSL
#define REAL_WATER_FAR_GLSL

// 水面八道波（water.glsl 的 WAVE_LEN / WAVE_AMP 兩組）各自的坡度變異數：(振幅 x 波數)² / 2
const vec4 WAVE_VAR = vec4(0.000528, 0.000553, 0.000493, 0.000462), WAVE_VAR2 = vec4(0.00045);

// 平均可見坡度：坡度是高斯分布（單軸變異數 s2）、從掠射角 mu（視線與水平面夾角的正弦）看過去，每個小面照它露出來的面積加權。
// 精確值 sigma Φ(v) / (φ(v) + v Φ(v))，v = mu / sigma；這個近似式誤差不到百分之五
float waterTilt(float s2, float mu) { return s2 * inversesqrt(0.637 * s2 + mu * mu + 1e-7); }

// 暴風雨時的風浪（Cox & Munk 1954：風速 U m/s 的細浪坡度變異數，兩軸合計 0.003 + 0.00512 U；這裡是單軸，取一半）：下雨約 8 m/s、
// 雷雨約 15 m/s，水面的倒影、太陽的反光被吹散成一片灰白；晴天、下雪是 0（晴天的水照舊平靜）。AB_CALMSTORM = 以前
float stormSlopeVar() {
#ifdef AB_CALMSTORM
    return 0.0;
#else
    return 0.00256 * rf_climate.x * (8.0 + 7.0 * clamp(rf_weather.z, 0.0, 1.0));
#endif
}

// 白浪的平均覆蓋率（Monahan & O'Muircheartaigh 1980：W = 3.84e-6 · U^3.41；風速照天氣估，見 terrain.fsh 的 whitecap）：
// 遠處一團團白沫小於一個像素，合成一層淡淡的白
float whitecapCover() {
#if defined NETHER || defined END || defined AB_NOWHITECAP
    return 0.0;
#else
    float windU = rf_climate.x * (8.0 + 8.0 * clamp(rf_weather.z, 0.0, 1.0));
    return windU > 5.0 ? min(3.84e-6 * pow(windU, 3.41), 0.12) : 0.0;
#endif
}

// 水面某處的細浪有多粗（風吹過的地方粗、平靜的地方滑：海面上一片一片深淺不同的「風紋」），乘在坡度變異數上
float waterPatch(vec2 wp) {
    float m = textureLod(noise2d, wp * (1.0 / 310.0) + frameTimeCounter * vec2(0.0011, 0.0007), 0.0).r * 0.65
            + textureLod(noise2d, wp * (1.0 / 83.0) - frameTimeCounter * vec2(0.0023, 0.0031), 0.0).g * 0.35;
    return clamp(0.30 + 1.5 * (m - 0.10), 0.25, 1.7);
}

#if !defined NETHER && !defined END
// 天空的倒影：坡度分布上下抹開（沿著視線方位的兩個坡度取樣平均）。n = 反射用的法線（已經加上平均可見坡度）
vec3 waterSky(vec3 v, vec3 n, vec2 vh, float s2) {
    float s = sqrt(s2);
    vec3 a = reflect(-v, normalize(n + vec3(vh.x, 0.0, vh.y) * (0.85 * s)));
    vec3 b = reflect(-v, normalize(n - vec3(vh.x, 0.0, vh.y) * (0.50 * s)));
    return 0.5 * (skyEnv(a) + skyEnv(b));
}

#ifdef REAL_WATER_FAR_SHADE
// 遠方的水：照這片水的生態域水色的吸收與散射（近處的水同一套 waterMedium 與前向散射的相位函數），天空的倒影依菲涅耳混合，
// 加上太陽的反光。depth：水深（格；水底的沙透過水看起來偏青綠）、tint：水色（sRGB）、sunVis：雲影、山的影子
// bedAlb：水底的反照率（線性、乾的；體素遠景照視線打到的那一格海床，2026-12-13）——泡在水裡變暗約四成
vec3 farWaterBed(vec3 pos, vec3 dirW, float depth, vec3 tint, float sunVis, vec3 bedAlb) {
    vec3 l = rf_lightDir.xyz;
    vec3 v = -dirW;
    vec2 wp = pos.xz + cameraPosition.xz;
    vec2 vh = v.xz * inversesqrt(max(dot(v.xz, v.xz), 1e-6));
    float s2 = (dot(WAVE_VAR + WAVE_VAR2, vec4(1.0)) + stormSlopeVar()) * waterPatch(wp);
    float mu = clamp(v.y, 0.0, 1.0);
    vec3 n = normalize(vec3(vh.x, 0.0, vh.y) * waterTilt(s2, mu) + vec3(0.0, 1.0, 0.0));
    float cosV = clamp(dot(n, v), 0.0, 1.0);
    float F = fresnelSchlick(cosV, 0.02);
    vec3 refl = waterSky(v, n, vh, s2);
    vec3 inSky = skyIrradianceUp();
    vec3 inSun = directLightColor() * (clamp(l.y, 0.0, 1.0) * sunVis);
    vec3 ext, scat;
    waterMedium(tint, ext, scat);
    vec3 rdW = refract(-v, vec3(0.0, 1.0, 0.0), 0.75);
    float ph = phaseHG(-dot(rdW, rf_waterSun.xyz), 0.5) * (4.0 * PI);
    vec3 inScat = inSky + inSun * ph;
    vec3 under = inScat * (0.25 / PI) * (scat / ext);
    depth = max(depth, 0.0);
    if (depth < 14.0) {
        // 看得到的水底（泡在水裡的沙、礫石，比乾的暗）：陽光斜著下去、視線斜著上來都被吸收（和近處的水同樣的路徑）
        vec3 T = exp(-ext * (depth / max(v.y, 0.04)));
        vec3 bed = bedAlb * 0.37 / PI * (inSky * exp(-ext * depth) + inSun * exp(-ext * (depth * rf_waterSun.w)));
        under = under * (1.0 - T) + bed * T;
    }
    vec3 col = mix(under, refl, F);
    vec3 h = normalize(v + l);
    float NdotL = clamp(l.y, 0.0, 1.0);
    float alpha = sqrt(0.000144 + 2.0 * s2);
    float spec = fresnelSchlick(clamp(dot(v, h), 0.0, 1.0), 0.02) * ggxDV(clamp(h.y, 0.0, 1.0), max(mu, 0.001), max(NdotL, 0.001), alpha) * NdotL;
    // 暴風雨的白浪（平均覆蓋率；近處的水是一團團的，terrain.fsh）：白沫幾乎是朗伯的（反照率 0.8），蓋住的地方沒有反光
    float wc = whitecapCover() * 0.85;
    col = mix(col, (inSky * 0.75 + inSun) * (0.8 / PI), wc);
    return col + directLightColor() * (min(spec, 600.0) * sunVis * (1.0 - wc));
}
// 不知道水底是什麼的時候（舊的遠景、粗略合成）：沙（乾的反照率；泡水後 ≈ 0.26, 0.225, 0.17）
vec3 farWater(vec3 pos, vec3 dirW, float depth, vec3 tint, float sunVis) {
    return farWaterBed(pos, dirW, depth, tint, sunVis, vec3(0.70, 0.61, 0.46));
}
#endif
#endif

#endif
