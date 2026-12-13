#version 460
// S1mp1e Real — 天空環境圖（含雲）：上半球的八面體映射（hemi-oct）128 x 128，每個方向是「從這裡看出去的天空」——
// 晴空（skyLut）被體積雲擋住，加上雲本身被照亮的光、遠方的雲層、雲量很大時地平線那一圈的雲靄（和 volumetric.fsh 同一套）。
// 水面、玻璃、積水、光滑方塊的倒影從這裡查（terrain.fsh 的 skyRadiance、finalize.glsl 的遠方海面）：以前查的是沒有雲的晴空，
// 陰天時海面還倒映著藍天、天上的積雲也不會出現在水裡。Photon 的 sky map（d0_sky_map.fsh）是同一個作法。
// 每 33 ms 整張重算一次，以 0.3 的權重平均進舊值（混合模式，和黑洞快取一樣；雲的步進起點每次錯開，雜訊被平均掉）。
// SKY_ENV_FIRST：剛建好的第一幀整張直接寫（權重 1）。這個 pass 自己不能讀 RealSkyEnv。
#define REAL_NOISE3D
#define REAL_NO_SKY_ENV
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#include <liquidglass:real/atmosphere.glsl>
#include <liquidglass:real/noise.glsl>
#include <liquidglass:real/clouds.glsl>
#include <liquidglass:real/aurora.glsl>

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outEnv;

void main() {
    vec3 dir = hemiOctDir(texcoord);
    dir = normalize(vec3(dir.x, max(dir.y, 0.012), dir.z));
    vec3 sunW = rf_sunDir.xyz;
    vec3 sky = skyLut(dir, sunW);

    // 雲（和 volumetric.fsh 一樣的光源與環境光）
    vec3 sunC = sunLightAtClouds(), moonC = moonLightAtClouds();
    bool bySun = luminance(sunC) >= luminance(moonC);
    vec3 ambient = skyIrradianceClear() * (0.65 / PI) + lightningCloudGlow();
    float dither = fract(ign(gl_FragCoord.xy) + rf_noise.x);
    float cloudDist;
    vec4 m = marchClouds(cameraPosition, dir, dither, bySun ? sunW : rf_moonDir.xyz, bySun ? sunC : moonC, ambient, cloudDist);
    float opacity = 1.0 - m.a;
    vec3 H = horizonRadiance();
#ifdef AB_CLOUDHAZEAVG
    float hazeT = exp(-cloudDist * 0.00016 * FOG_DENSITY);
    vec4 cloud = vec4(m.rgb * hazeT + H * (opacity * (1.0 - hazeT)), opacity);
#else
    // 大氣透視（clouds.fsh 同一套：RGB 的消光、融進那個方向的天空顏色）
    vec3 hazeT = exp(-atmoConst(7) * (cloudDist * 0.85));
    vec3 hazeC = mix(sky, H, smoothstep(0.55, 0.95, cloudCoverNow()));
    vec4 cloud = vec4(m.rgb * hazeT + hazeC * (opacity * (1.0 - hazeT)), opacity);
#endif
    if (cameraPosition.y < ALTO_ALT && cloud.a < 0.99) {   // 中層雲（倒影裡也有）
        float ta;
        vec4 al = altoLayer(cameraPosition, dir, bySun ? sunW : rf_moonDir.xyz, bySun ? sunC : moonC, ta);
        cloud = vec4(cloud.rgb + (1.0 - cloud.a) * al.rgb, cloud.a + (1.0 - cloud.a) * al.a);
    }
    if (cameraPosition.y < CIRRUS_ALT && cloud.a < 0.99) {   // 卷雲（倒影裡也有）
        float tc;
        vec4 ci = cirrusLayer(cameraPosition, dir, bySun ? sunW : rf_moonDir.xyz, bySun ? sunC : moonC, tc);
        cloud = vec4(cloud.rgb + (1.0 - cloud.a) * ci.rgb, cloud.a + (1.0 - cloud.a) * ci.a);
    }
    if (rf_climate.w > 0.001) cloud.rgb += aurora(dir, dither) * (1.0 - cloud.a);   // 極光（倒影裡也有）
    // 地平線附近：步進只到 14000 格，再遠的雲用雲量估計（顏色是地平線的霧霾色）；雲層蓋滿天時地平線一圈也是雲
    float cover = cloudCoverNow();
    if (cameraPosition.y < CLOUD_BOTTOM) {
        float tIn = (CLOUD_BOTTOM - cameraPosition.y) / dir.y;
        float farW = smoothstep(9000.0, 14000.0, tIn);
        float farA = smoothstep(0.2, 0.6, cover);
        cloud = mix(cloud, vec4(H * farA, farA), farW);
    }
    float fill = smoothstep(0.07, 0.0, dir.y) * smoothstep(0.55, 0.95, cover);
    cloud = mix(cloud, vec4(H, 1.0), fill);

    vec3 col = sky * (1.0 - cloud.a) + cloud.rgb;
#ifdef SKY_ENV_FIRST
    outEnv = vec4(col, 1.0);
#else
    outEnv = vec4(col, 0.3);
#endif
}
