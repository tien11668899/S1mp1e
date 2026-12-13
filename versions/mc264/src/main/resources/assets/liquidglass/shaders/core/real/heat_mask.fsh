#version 460
// S1mp1e Real — 熱浪的遮罩（1/4 解析度，Vulkan）：每個像素的視線（相機 → 場景的這一點）穿過多少熔岩、火上方的熱空氣（0..1）。
// 最後合成的熱浪版（finalize.glsl 的 LAVA_HEAT）讀它，有熱空氣的地方才錯開重讀場景。附近看得到熱空氣時（Real.heatVisible）才畫
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>

uniform sampler2D RealDepth;        // 場景的深度（內部解析度）
#include <liquidglass:real/heat.glsl>   // RealLightRound 的 g = 熱場

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outHeat;

void main() {
    float d = textureLod(RealDepth, texcoord, 0.0).r;
    if (isSkyDepth(d) || rf_invFog.w < 0.5 || isEyeInWater != 0
            || any(lessThan(texcoord, rf_heatRect.xy)) || any(greaterThan(texcoord, rf_heatRect.zw))) {
        outHeat = vec4(0.0);
        return;
    }
    vec3 view = screenToView(texcoord, d);
    float dist = length(view);
    float hb = lavaHeatAlong(viewDirToWorld(view / max(dist, 1e-5)), dist, fract(ign(gl_FragCoord.xy) + rf_time.z * 0.618034));
    outHeat = vec4(clamp(hb, 0.0, 1.0), 0.0, 0.0, 0.0);
}
