#version 460
// S1mp1e Real — 粒子（換掉原版 core/particle；RealPipelines.adapt）：煙、塵土、水花、火焰……在頂點照場景的光打光（太陽、陰影、天空光、
// 方塊光），影子裡的煙就是暗的。火焰、岩漿這些自己發光的粒子（原版給它們最亮的方塊光）是 HDR 的亮度，會有光暈。
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#define REAL_SHADOWS
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#define REAL_NO_SKY_LUT
#include <liquidglass:real/atmosphere.glsl>
#include <liquidglass:real/lighting.glsl>
#include <liquidglass:real/light_volume.glsl>
#include <liquidglass:real/shadows.glsl>
#include <liquidglass:real/cloud_shadow.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;
layout(location = 3) in ivec2 UV2;

layout(location = 0) out vec2 v_Uv;
layout(location = 1) out vec4 v_Color;
layout(location = 2) out vec3 v_Light;   // 每單位反照率的輻射亮度

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    v_Uv = UV0;
    v_Color = Color * ColorModulator;
    vec2 lm = clamp(vec2(UV2) / 240.0, 0.0, 1.0);
    if (lm.x > 0.985) {
        v_Light = vec3(7.0);   // 火焰、岩漿火星、終界燭的光點……
        return;
    }
    vec3 pos = Position;       // 粒子的頂點本來就以相機為原點
    if (lm.x > 0.07) g_blockLightColour = blockLightColourAt(pos, vec3(0.0));
    vec3 l = rf_lightDir.xyz;
    float vis = (rf_held.y > 0.5 ? shadowVisibilityFast(pos, vec3(0.0, 1.0, 0.0)) : smoothstep(0.80, 0.97, lm.y)) * cloudShadowAt(pos);
    // 一小片朝著鏡頭的東西，其實是一團：方向光收到一半左右，天空光取上下的平均
    vec3 E = (skyIrradianceUp() * 0.62 + (atmoConst(8) + atmoConst(13)) * 0.38) * skyLightCurve(lm.y) + directLightColor() * (0.45 * vis)
           + (lm.x > 0.07 ? blockLight(lm.x) : vec3(0.0)) + lightningLight(pos, vec3(0.0, 1.0, 0.0)) + nightVisionLight();
    v_Light = E / PI;
}
