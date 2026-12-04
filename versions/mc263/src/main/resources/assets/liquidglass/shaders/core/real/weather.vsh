#version 460
// S1mp1e Real — 雨和雪（換掉原版 pipeline/weather 的 core/particle；RealPipelines.adapt）。頂點格式和原版一樣：每一格一片面向鏡頭的
// 直條，u 橫跨一格、v 每格 0.25 往下增加（原版每幀把它往上推 = 往下落）。雨滴的形狀在片段著色器裡算（原版的貼圖是方方的像素塊）。
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#define REAL_NO_SKY_LUT
#include <liquidglass:real/atmosphere.glsl>
#include <liquidglass:real/lighting.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;
layout(location = 3) in ivec2 UV2;

layout(location = 0) out vec2 v_Uv;
layout(location = 1) out vec4 v_Light;      // rgb = 這一條的輻射亮度、a = 原版的透明度（越遠越淡 × 雨的強度）
layout(location = 2) out float v_Dist;
layout(location = 3) flat out int v_Rain;   // 1 = 雨、0 = 雪（原版的雨 u 剛好是 0 或 1，雪的 u 有隨機的偏移）

void main() {
    vec4 viewPos = ModelViewMat * vec4(Position, 1.0);
    gl_Position = ProjMat * viewPos;
    v_Uv = UV0;
    v_Rain = (UV0.x == 0.0 || UV0.x == 1.0) ? 1 : 0;
    vec2 lm = clamp(vec2(UV2) / 240.0, 0.0, 1.0);
    // 原版畫雪的時候把光照等級提亮成 (等級 × 3 + 15) / 4（WeatherEffectRenderer.createSnowColumnInstance，讓雪在暗處也看得到）：
    // 照原樣用的話，夜裡沒有燈的地方雪花也像被火光照到（等級 3 的暖色方塊光），一片橘色的點——反算回真的等級
    if (v_Rain == 0) lm = max((lm * 4.0 - 1.0) * (1.0 / 3.0), 0.0);
    float sky = skyLightCurve(lm.y);
    // 雨滴像一顆小小的廣角鏡：看到的是周圍一百多度的景象平均起來的亮度（多半是天空）；雪是白色的漫反射
    vec3 up = skyIrradianceUp() * sky;
    // 方塊光：等級 1 以上才算（和地形一樣；等級 0 的殘值在夜裡被曝光放大會變成一層暖色）
    vec3 block = (lm.x > 0.07 ? blockLight(lm.x) : vec3(0.0)) + nightVisionLight();   // 夜視藥水也照亮雨雪
    vec3 rain = up * (0.85 / PI) + block * (0.45 / PI) + lightningLight(Position, vec3(0.0, 1.0, 0.0)) * (0.6 / PI);
    vec3 snow = (up * 0.80 + directLightColor() * (0.22 * sky) + block * 0.8 + lightningLight(Position, vec3(0.0, 1.0, 0.0))) * (0.85 / PI);
    v_Light = vec4(v_Rain == 1 ? rain : snow, Color.a * ColorModulator.a);
    v_Dist = length(Position);
}
