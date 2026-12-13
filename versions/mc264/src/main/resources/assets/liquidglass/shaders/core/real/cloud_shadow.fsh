#version 460
// S1mp1e Real — 地面的雲影圖：光從這一格（雲層中間高度 rf_cloudSh1.z 上的一點）沿著光線穿過整層雲（CLOUD_BOTTOM..CLOUD_TOP）
// 的透光率。512 x 512 涵蓋 ±1024 格（每格 4 格見方），中心是相機沿著光線投到雲層中間的位置（Java 對齊到整格）。每 100 ms 重算一張，分成 8 條、一條約 12 ms 畫一條到另一張上，畫完才換上（一次畫完要 0.5 ms，那一幀會特別慢）。
// 地形、水、實體每個像素只要一次雙線性取樣（cloud_shadow.glsl）。g = 遠的一張（±8192 格，每格 32 格見方）：遠山、海面上的雲影。
// 以前雲影只在體積霧裡算（光柱），地面一直是全日照。
// 沿光線在雲層裡取 4 點（Photon 的雲影圖也是這樣）：只在中間高度取一點的話，雲頂比那裡低的小積雲完全不投影。
// 消光和體積雲同一個係數（CLOUD_SIGMA，密度 1 時每格 0.095）；強度（rf_cloudSh1.w：太陽低、下雨時淡掉）直接乘進去。
#define REAL_NOISE3D
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#include <liquidglass:real/atmosphere.glsl>
#include <liquidglass:real/noise.glsl>

const float CLOUD_SHADOW_RANGE = 1024.0;   // 和 Real.CLOUD_SH_RANGE 一致

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outT;

void main() {
    float strength = rf_cloudSh1.w;
    if (strength <= 0.0) {
        outT = vec4(1.0, 1.0, 0.0, 1.0);
        return;
    }
    vec3 l = rf_lightDir.xyz;
    float invLy = 1.0 / max(l.y, 0.12);
    vec2 mid = rf_cloudSh1.xy + (texcoord - 0.5) * (2.0 * CLOUD_SHADOW_RANGE);   // 這一格在雲層中間高度的世界 xz
    float cover = cloudCoverNow();
    float od = 0.0;
    for (int i = 0; i < 4; i++) {
        float h = CLOUD_BOTTOM + 190.0 * (float(i) + 0.5) * 0.25;   // 大部分的積雲在雲底上方 190 格以內
        vec2 xz = mid + l.xz * ((h - rf_cloudSh1.z) * invLy);
        od += cloudShape(vec3(xz.x, h, xz.y), cover);
    }
    od *= 47.5 * invLy;   // 每一段的斜向長度（格）
    float T = exp(-CLOUD_SIGMA * od);
    // 遠的一張：整根柱子有幾格厚的雲（一格 32 格寬，雲的邊緣本來就糊，不取 3D 噪聲）
    vec2 midF = rf_cloudSh2.zw + (texcoord - 0.5) * (2.0 * 8192.0);
    float TF = exp(-CLOUD_SIGMA * 0.75 * cloudThickness(midF + l.xz * ((CLOUD_BOTTOM + 60.0 - rf_cloudSh1.z) * invLy), cover) * invLy);
    outT = vec4(mix(1.0, T, strength), mix(1.0, TF, strength), 0.0, 1.0);
}
