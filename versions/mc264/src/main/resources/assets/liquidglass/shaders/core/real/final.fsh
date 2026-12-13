#version 460
#ifdef REAL_RATE
#extension GL_EXT_fragment_shading_rate : require
#endif
// S1mp1e Real — 最後合成（沒有 TAA 時用；有 TAA 時合併在 taa.fsh 的 TAA_RESOLVE 裡，省一次全畫面的讀寫）：
// HDR 場景只在這裡讀一次，寫進原本的（8 位元）主畫面。內容見 finalize.glsl。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>

uniform sampler2D RealScene;
uniform sampler2D RealDepth;
uniform sampler2D RealExposure;
#define FINAL_RESAMPLE   // 熱霾可以重讀場景（TAA 之前；taa.fsh 的合併版不行：那裡的顏色已經混過歷史）
#include <liquidglass:real/finalize.glsl>

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 fragColor;

void main() {
    fragColor = finalize(texcoord, textureLod(RealScene, texcoord, 0.0).rgb, textureLod(RealDepth, texcoord, 0.0).r);
}
