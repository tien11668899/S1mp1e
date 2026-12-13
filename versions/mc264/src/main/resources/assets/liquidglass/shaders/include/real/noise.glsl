// S1mp1e Real 渲染器 — 噪聲材質（和 Iris 版光影包同兩張，tools/gen_noise.c 產生）。
//   noise2d：256 x 256 RGBA8，重複鋪排
//   noise3d：64 x 64 x 64 RG8（R：Perlin-Worley，G：Worley 碎形）。RenderPearl 不支援 3D 貼圖，Java 端把 64 層排成
//            8 x 8 格的 2D 圖集，每格 66 x 66（四邊各多一圈從對邊繞回來的像素，雙線性取樣跨過邊界也正確），共 528 x 528；
//            取樣時自己在兩層之間內插。
#ifndef REAL_NOISE_GLSL
#define REAL_NOISE_GLSL

uniform sampler2D noise2d;
#ifdef REAL_NOISE3D
uniform sampler2D noise3d;

// 3D 噪聲：p 以重複週期為單位（每 1.0 重複一次），回傳 (R, G)
vec2 noise3dSample(vec3 p) {
    p = fract(p);
    float z = p.z * 64.0 - 0.5;
    float z0 = floor(z);
    float fz = z - z0;
    int s0 = int(mod(z0, 64.0)), s1 = int(mod(z0 + 1.0, 64.0));
    vec2 inTile = (p.xy * 64.0 + 1.0) / 528.0;
    vec2 t0 = vec2(float(s0 % 8), float(s0 / 8)) * (66.0 / 528.0);
    vec2 t1 = vec2(float(s1 % 8), float(s1 / 8)) * (66.0 / 528.0);
    return mix(textureLod(noise3d, t0 + inTile, 0.0).rg, textureLod(noise3d, t1 + inTile, 0.0).rg, fz);
}
#endif

const float CLOUD_BOTTOM = 280.0;   // 雲底與雲頂的世界高度
const float CLOUD_TOP = 570.0;
const float CIRRUS_ALT = 6000.0;   // 卷雲的高度
// 密度 1 時每格的消光係數（水滴幾乎只散射不吸收）
const float CLOUD_SIGMA = 0.095;

// 雲量：晴天零星的積雲，濕的生態域多一些（rf_climate.z：120 秒平滑的濕度，走進另一個生態域時天空慢慢變），下雨時佈滿天空
float cloudCover() { return mix(mix(0.30, 0.52, saturate(rf_climate.z)), 0.96, rainStrength); }
vec2 cloudWind() { return vec2(1.6, 0.5) * frameTimeCounter; }
// 同上，每幀算一次（大氣常數第 6 格的 z）；沒有大氣常數的著色器照算
#if defined REAL_ATMOSPHERE_GLSL && !defined REAL_NO_ATMO
float cloudCoverNow() { return atmoConst(6).z; }
#else
float cloudCoverNow() { return cloudCover(); }
#endif

#ifdef REAL_NOISE3D
// 積雲：離雲表面還有多深（格；負 = 在外面、大約還有多遠：步進用它決定跨多大步）。覆蓋圖超過門檻的地方有雲：從邊緣往裡照圓弧長高（圓頂），越大片的雲越高、
// 再由 2D 的 Worley 分成一座座，3D 的 Perlin-Worley 把頂端和側面推進推出；雲底是平的。
// 用「距離」而不是密度：細節（cloudDensity 的花椰菜小泡）直接把表面推進去幾十格，雲的邊緣清楚又是圓的；以前的密度在幾十格裡
// 慢慢變濃，侵蝕只吃得到一點點邊緣，雲看起來像一團霧。Nubis³（Schneider 2023）的作法：距離場當形狀、細節噪聲位移。
// 2026-12-02 在 CPU 上離線調過（scratchpad cloudprev/CloudPreview11）
//
// 2D 的覆蓋圖（x 覆蓋值、y 這一帶的雲有多高、z 一座座的起伏；三次噪聲取樣）：cloud_map.fsh 烘成一張跟著風走、±8192 格的貼圖，
// 每走一步只要取一次。xz：世界座標加上風
vec3 cloudCover2D(vec2 xz) {
    float covA = textureLod(noise2d, xz / 5200.0, 0.0).r;
    return vec3(covA * 0.65 + textureLod(noise2d, xz / 1700.0 + 0.3, 0.0).g * 0.35, smoothstep(0.48, 0.74, covA), textureLod(noise2d, xz / 2400.0, 0.0).b);
}
#ifndef REAL_CLOUD_MAP_BAKE
uniform sampler2D RealCloudMap;
vec3 cloudMapAt(vec2 xz) {
    vec2 u = (xz + rf_cloudMap.xy) * rf_cloudMap.z, e = abs(u);
    if (rf_cloudMap.w < 0.5 || max(e.x, e.y) > 0.4995) return cloudCover2D(xz + cloudWind());
    vec3 m = textureLod(RealCloudMap, u + 0.5, 0.0).rgb;
    return vec3(m.x * 0.8 + 0.1, m.yz);
}
// 這一帶的雲頂有多高（雲底以上幾格）。c0：覆蓋值超過門檻多少
float cloudTop(vec3 m, float c0) {
    float q = min(c0 * (1.0 / 0.16), 1.0), q2 = q * (2.0 - q);
    float dome = 0.5 * (q2 + sqrt(q2));
    return (40.0 + (64.0 + 72.0 * m.y + 56.0 * smoothstep(0.04, 0.15, c0) * (0.4 + 0.6 * m.y)) * dome) * (0.85 + 0.25 * m.z);
}
float cloudNeed(float cover) { return mix(0.58, 0.30, smoothstep(0.2, 1.0, cover)); }
float cloudSdf(vec3 p, float cover) {
    float h = p.y - CLOUD_BOTTOM;
    if (h <= -6.0 || p.y >= CLOUD_TOP) return -99.0;
    vec3 m = cloudMapAt(p.xz);
    float c0 = m.x - cloudNeed(cover);
    if (c0 <= 0.0) return max(c0 * 900.0, -400.0);
    float topH = cloudTop(m, c0);
    if (h > topH * 1.06) return (topH * 1.06 - h) * 0.7;         // 比最高的可能還高：不必取 3D 噪聲
    vec2 xz = p.xz + cloudWind();
    float pw = saturate((noise3dSample(vec3(xz.x, p.y * 1.2, xz.y) / 480.0).r - 0.34) * (1.0 / 0.38));
    float sd = min(topH * (0.76 + 0.30 * pw) - h, c0 * 1187.5 + (pw - 0.5) * 40.0);
    return min(sd, h + 6.0);
}
// 這一根柱子裡有幾格厚的雲（不取 3D 噪聲；遠的雲影用）
float cloudThickness(vec2 xz, float cover) {
    vec3 m = cloudMapAt(xz);
    float c0 = m.x - cloudNeed(cover);
    if (c0 <= 0.0) return 0.0;
    return max(cloudTop(m, c0) * 0.91 - 30.0, 0.0) * saturate((c0 * 1187.5 - 19.0) * (1.0 / 34.0));
}
// 雲的形狀（不含細節，0..1）：給雲內的光線步進和地面雲影用（細節平均吃掉 19 格左右）
float cloudShape(vec3 p, float cover) { return saturate((cloudSdf(p, cover) - 19.0) * (1.0 / 34.0)); }

// 地面上某一點被雲擋掉多少方向光（1 = 沒被擋）
float cloudShadow(vec3 worldPos, vec3 l) {
    float mid = CLOUD_BOTTOM + 75.0;   // 小積雲很矮：取雲底上方一點才照得到
    vec3 p = worldPos + l * ((mid - worldPos.y) / max(l.y, 0.12));
    return exp(-cloudShape(vec3(p.x, mid, p.z), cloudCoverNow()) * 4.5);
}
#endif
#else
float cloudShadow(vec3 worldPos, vec3 l) { return 1.0; }
#endif

#endif
