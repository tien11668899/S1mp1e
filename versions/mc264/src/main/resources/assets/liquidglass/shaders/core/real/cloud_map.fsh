#version 460
// S1mp1e Real — 雲的 2D 覆蓋圖（noise.glsl 的 cloudCover2D：三次噪聲取樣），烘成 2048 x 2048、±8192 格的一張（每格 8 格見方）。
// 座標跟著風走（世界 xz 加上風），雲飄動時圖不必重算；中心偏出 256 格（走路、飛行、風）才重烘一次。
// 雲的步進、雲影、天空環境圖每走一步只要取一次（以前三次）。RGB10A2：x 是覆蓋值（0.1..0.9 拉到 0..1）
#define REAL_NOISE3D
#define REAL_CLOUD_MAP_BAKE
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#define REAL_NO_ATMO
#include <liquidglass:real/noise.glsl>

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outMap;

void main() {
    // 這一格的「世界 xz 加上風」：cloudMapAt 的反運算
    vec2 xz = (texcoord - 0.5) / rf_cloudMap.z - rf_cloudMap.xy + cloudWind();
    vec3 m = cloudCover2D(xz);
    outMap = vec4((m.x - 0.1) * 1.25, m.yz, 1.0);
}
