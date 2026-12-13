#version 460
// S1mp1e Real — 星星的光斑（stars.vsh）：和 sky.glsl 的 starLayer 同一個形狀（高斯核心 + 淡淡的光暈，30 σ² 的窗）。
// 只畫在天空上（場景的深度 = 0），乘上雲、霧、遠方的空氣讓天空透過來的比例（sky_medium.fsh 的 X，和最後合成的天空一樣），
// 照同一個曝光做 AgX，加到已經色調映射過的主畫面上（深色的夜空上一個小亮點：分開映射再相加和一起映射幾乎一樣）
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#include <liquidglass:real/tonemap.glsl>

layout(std140) uniform RealExposureUbo { vec4 rf_exposure; };
uniform sampler2D RealDepth;       // 場景的深度（內部解析度）
uniform sampler2D RealSkyMedium;   // 天空方向的介質（a = 天空透過來的比例）

layout(location = 0) flat in vec3 v_Col;
layout(location = 1) flat in vec4 v_Star;
layout(location = 2) flat in vec3 v_Bg;

layout(location = 0) out vec4 fragColor;

void main() {
    // perf.DirectPresent：翻轉的 pass（rf_dev.z）裡 gl_FragCoord 從頂端數——換回原本的方向（星星的位置、取樣座標都照那個方向）
    vec2 fc = rf_dev.z >= 0.5 ? vec2(gl_FragCoord.x, rf_output.y - gl_FragCoord.y) : gl_FragCoord.xy;
    vec2 d = fc - v_Star.xy;
    float r2 = dot(d, d);
    float win2 = 30.0 / v_Star.z;                         // 光斑的窗：30 σ²
    if (r2 >= v_Star.w || r2 >= win2) discard;
    float q = r2 * v_Star.z;
    float psf = (exp(-q) + 0.04 * exp(-q * (1.0 / 14.0))) * sqr(1.0 - r2 / win2);
    vec2 uv = fc * rf_output.zw;
    if (textureLod(RealDepth, uv, 0.0).r > 0.0) discard;   // 不是天空（反轉深度：天空 = 0）
    float X = textureLod(RealSkyMedium, uv, 0.0).a;
    vec3 hdr = v_Col * (psf * X);
    fragColor = vec4(max(agx(v_Bg + hdr) - agx(v_Bg), vec3(0.0)), 0.0);
}
