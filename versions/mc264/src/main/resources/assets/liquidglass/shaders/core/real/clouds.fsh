#version 460
// S1mp1e Real — 體積雲的步進（雲緩衝的 1/4：畫面的 1/8 解析度）：每個像素算雲緩衝（半解析度）裡 4 x 4 一塊中這次輪到的那一格
// （Bayer 的順序，16 次輪完一遍），cloud_resolve.fsh 再把它放進半解析度的歷史。集中在一張小圖上步進：在半解析度的 pass 裡
// 「每 16 個像素有一個要步進」的話，GPU 一次處理的 32 個像素裡只有兩個在算、其餘 30 個陪著等（實測 0.2 ms）。
//   輸出 0：rgb 散射光（已含大氣透視），a 不透明度；輸出 1：雲有多遠（格；重投影用）
#define REAL_NOISE3D
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#include <liquidglass:real/atmosphere.glsl>
#include <liquidglass:real/noise.glsl>
#include <liquidglass:real/clouds.glsl>
#include <liquidglass:real/aurora.glsl>

uniform sampler2D RealCloudHistory;   // 只用它的大小

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outCloud;
layout(location = 1) out float outDist;

ivec2 bayerInv2(int v) { return ivec2(int(v == 1 || v == 2), v & 1); }
// 這一次輪到 4 x 4 裡的哪一格（和 cloud_resolve.fsh 一樣）
ivec2 cloudSlot(int run) { return bayerInv2((run >> 2) & 3) + 2 * bayerInv2(run & 3); }

void main() {
    vec2 size = vec2(textureSize(RealCloudHistory, 0));
    int run = int(rf_sched.x + 0.5);          // 這個 pass 跑過幾次
    ivec2 cpx = ivec2(gl_FragCoord.xy) * 4 + cloudSlot(run);
    // 每次錯開：視線在這一格裡的位置（R2 序列：累積起來就是反鋸齒）、步進的起點（黃金比例），都照「這個像素第幾次重算」往前走
    float turn = float((run >> 4) & 63);
    vec2 sub = fract(vec2(0.75487767, 0.56984029) * turn + 0.5);
    vec3 dirW = normalize(viewDirToWorld(screenToView((vec2(cpx) + sub) / size, SKY_DEPTH)));
    float ditherC = fract(ign(vec2(cpx)) + turn * 0.61803399);
    vec3 sunW = rf_sunDir.xyz;
    vec4 cloud = vec4(0.0);
    float cloudDist = 2000.0;
    // 光源：太陽和月亮裡照到雲層比較亮的那個（暮光時太陽已在地平線下，仍從下方把雲底照紅）
    vec3 sunC = sunLightAtClouds(), moonC = moonLightAtClouds();
    bool bySun = luminance(sunC) >= luminance(moonC);
    // 雲裡的閃光（rf_lightning.w ≥ 2）不放進雲的步進：這張緩衝是好幾幀累積的，會把幾十毫秒的閃光拖成好幾秒（最後合成每幀加）
    vec3 ambient = skyIrradianceClear() * (0.65 / PI) + (lightningBoltPosition.w < 1.5 ? lightningCloudGlow() : vec3(0.0));
    vec4 m = marchClouds(cameraPosition, dirW, ditherC, bySun ? sunW : rf_moonDir.xyz, bySun ? sunC : moonC, ambient, cloudDist);
    float opacity = 1.0 - m.a;
#ifdef AB_CLOUDHAZEAVG   // 畫面 A/B：以前（灰色的消光、融進地平線一圈的平均顏色）
    float hazeT = exp(-cloudDist * 0.00016 * FOG_DENSITY);
    cloud = vec4(m.rgb * hazeT + horizonRadiance() * (opacity * (1.0 - hazeT)), opacity);
#else
    // 大氣透視，和地面同一套（finalize.glsl）：RGB 的消光（空氣加霧霾，大氣常數第 7 格：藍光散得多，遠雲偏暖、潮濕或下雨時更朦朧），
    // 融進它背後那個方向的天空顏色（太陽那一側亮、偏橘）。以前灰色的 0.00016、融進一圈的平均：黃昏時太陽旁邊的遠雲發灰、
    // 對面的偏橘，霧霾裡的山脊後面的雲反而比山脊清楚。雲在空氣比較稀的高處：消光 × 0.85（Photon、Hillaire 2020 的作法）
    vec3 hazeT = exp(-atmoConst(7) * (cloudDist * 0.85));
    vec3 hazeC = mix(skyLut(normalize(vec3(dirW.x, max(dirW.y, 0.035), dirW.z)), sunW), horizonRadiance(), smoothstep(0.55, 0.95, cloudCoverNow()));
    cloud = vec4(m.rgb * hazeT + hazeC * (opacity * (1.0 - hazeT)), opacity);
#endif
    // 中層雲（clouds.glsl altoLayer）：積雲之後、卷雲之前
    bool altoDist = false;
    if (dirW.y > 0.02 && cameraPosition.y < ALTO_ALT && cloud.a < 0.99) {
        float ta;
        vec4 al = altoLayer(cameraPosition, dirW, bySun ? sunW : rf_moonDir.xyz, bySun ? sunC : moonC, ta);
        if (al.a > 0.0) {
            cloud = vec4(cloud.rgb + (1.0 - cloud.a) * al.rgb, cloud.a + (1.0 - cloud.a) * al.a);
            if (opacity < 0.05 && al.a > 0.3) { cloudDist = ta; altoDist = true; }
        }
    }
    // 卷雲（clouds.glsl）：在積雲後面
    if (dirW.y > 0.015 && cameraPosition.y < CIRRUS_ALT && cloud.a < 0.99) {
        float tc;
        vec4 ci = cirrusLayer(cameraPosition, dirW, bySun ? sunW : rf_moonDir.xyz, bySun ? sunC : moonC, tc);
        if (ci.a > 0.0) {
            cloud = vec4(cloud.rgb + (1.0 - cloud.a) * ci.rgb, cloud.a + (1.0 - cloud.a) * ci.a);
            if (opacity < 0.05 && !altoDist) cloudDist = tc;
        }
    }
    // 極光在雲與卷雲後面
    if (rf_climate.w > 0.001) cloud.rgb += aurora(dirW, ditherC) * (1.0 - cloud.a);
    // 地平線附近：視線要走上萬格才進雲層，步進只做到 14000 格，再遠就沒有雲——天空在那裡會被切出一條
    // 沒有雲的暗帶。透視下遠方的雲會疊成一片，所以那裡改用雲量估計被雲遮住的比例，顏色是被大氣透視
    // 融成的地平線色；從 9000 格開始平滑地接過去（步進出來的雲在那裡也已經九成是地平線色）
    float cover = cloudCoverNow();
    vec3 H = horizonRadiance();
    if (cameraPosition.y < CLOUD_BOTTOM) {
        float tIn = dirW.y > 1e-4 ? (CLOUD_BOTTOM - cameraPosition.y) / dirW.y : 1e9;
        float farW = smoothstep(9000.0, 14000.0, tIn);
        float farA = smoothstep(0.2, 0.6, cover);
        cloud = mix(cloud, vec4(H * farA, farA), farW);
    }
    // 雲層蓋滿天的時候，地平線附近看到的也是遠方的雲和霧，不是晴空
    float fill = smoothstep(0.07, 0.0, dirW.y) * smoothstep(0.55, 0.95, cover);
    cloud = mix(cloud, vec4(H, 1.0), fill);

    // 沒有雲的方向：視線碰到雲層的距離
    float est = cameraPosition.y < CLOUD_BOTTOM ? (CLOUD_BOTTOM + 40.0 - cameraPosition.y) / max(dirW.y, 0.02)
              : cameraPosition.y > CLOUD_TOP ? (cameraPosition.y - CLOUD_BOTTOM - 80.0) / max(-dirW.y, 0.02) : 500.0;
    outDist = clamp(cloud.a > 0.02 ? cloudDist : est, 150.0, 6000.0);
    outCloud = cloud;
}
