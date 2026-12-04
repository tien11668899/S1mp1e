#version 460
// S1mp1e Real — 天空：在主 pass 裡、不透明的東西畫完之後畫，深度測試讓它只落在沒有東西的像素上。
// 主世界：大氣（查表）加上天體：太陽圓盤、月亮（月相、月海、地照）、星星、銀河——之後的水、玻璃、粒子疊在它上面。
// 末地：IterationT（作者 Tahnass）的末地天空——黑洞與吸積盤（方向快取見 bh_lut.fsh）、被彎曲的星空、帶環的行星。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#if !defined NETHER && !defined END
#include <liquidglass:real/atmosphere.glsl>
#include <liquidglass:real/noise.glsl>
#define STAR_SCREEN   // 星星的光斑照畫面上的距離（sky.glsl）
#define REAL_SKY_OBJECTS   // 夜空的天體（sky_objects.glsl：帶環的行星、黑洞、紅超巨星、藍巨星）
#include <liquidglass:real/sky.glsl>
#elif defined END
#include <liquidglass:real/end_iterationt.glsl>
#else
#include <liquidglass:real/nether.glsl>
#endif

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outColor;

void main() {
#if defined NETHER && defined AB_NONETHER
    outColor = vec4(srgbToLinear(fogColor) * 0.9, 1.0);   // 畫面 A/B：以前的一個顏色
#elif defined NETHER
    // 地獄沒有天空：載入範圍外是很遠的煙霧，往下看是遠方發光的岩漿海（nether.glsl 的 netherSky，和最後合成的霧同一個式子）
    vec3 dirW = normalize(viewDirToWorld(screenToView(texcoord, SKY_DEPTH)));
    outColor = vec4(sceneDither(netherSky(dirW), gl_FragCoord.xy), 1.0);
#elif defined END
    // 黑洞在東南東、仰角 16° 的低空（方向光的方向：吸積盤就是末地的光源）
    vec3 dirW = normalize(viewDirToWorld(screenToView(texcoord, SKY_DEPTH)));
    outColor = vec4(sceneDither(itEndSky(dirW), gl_FragCoord.xy), 1.0);
#elif defined AB_SKYFLAT   // 效能探測：天空只填一個顏色（量天空著色器本身的成本）
    outColor = vec4(1.0, 2.0, 4.0, 1.0);
#else
    vec3 dirW = normalize(viewDirToWorld(screenToView(texcoord, SKY_DEPTH)));
    vec3 sunW = rf_sunDir.xyz;
    vec3 col = skyLut(dirW, sunW);
    col += rainbow(dirW, sunW, col);
    // 下雨、雷雨時雲量到 0.96（noise.glsl 的 cloudCover）：厚雲後面看不到太陽圓盤、月亮、星星、銀河、夜空的天體——不算
    // （雷雨的夜裡這些要 0.2 ms：兩層星星、銀河、黑洞的透鏡查表）。雲量 0.86..0.95 之間慢慢淡掉，雲變薄時接回來
#ifdef AB_SKYBODIES
    float clearK = 1.0;
#else
    float clearK = 1.0 - smoothstep(0.86, 0.95, cloudCoverNow());
#endif
    if (clearK > 0.0) col += skyBodies(dirW, sunW, rf_moonDir.xyz, celestialFrameNow(), rf_sky0.x) * clearK;
    outColor = vec4(sceneDither(col, gl_FragCoord.xy), 1.0);
#endif
}
