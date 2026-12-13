#version 460
// S1mp1e Real — 天空視角查表（256 x 128，每幀）：太陽與月亮的大氣散射、星光與氣輝的底。光影包 prepare.glsl 的 SKY_LUT。
#define REAL_NO_SKY_LUT
#define REAL_NO_ATMO
#ifndef AB_NOMS   // 畫面 A/B：以前的各向同性近似
#define REAL_MS_LUT
#endif
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#include <liquidglass:real/atmosphere.glsl>

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outSky;

// 沒有體積雲時，下雨的陰天用灰化的天空代替
vec3 overcast(vec3 sky) { return mix(sky, vec3(luminance(sky)) * vec3(0.92, 0.96, 1.0) * 0.42, rainStrength * 0.85); }

void main() {
    vec2 uv = texcoord;
    float sunElev = asin(clamp(rf_sunDir.y, -1.0, 1.0));
    vec3 sunDir = vec3(cos(sunElev), sin(sunElev), 0.0);
    vec3 dir = skyLutDir(uv);
    vec3 p0 = vec3(0.0, R_GROUND + viewerAltitude(cameraPosition.y), 0.0);
    vec3 sky = integrateScattering(p0, dir, sunDir, vec3(SUN_ILLUMINANCE), 24);
    sky += integrateScattering(p0, dir, -sunDir, MOON_TINT * (MOON_FULL * moonPhaseLight(moonPhase)), 12);
    // 星光與氣輝：沒有月亮的夜空也不是全黑
    sky += vec3(0.55, 0.70, 1.0) * (STARLIGHT / PI);
    outSky = vec4(overcast(sky), 1.0);
}
