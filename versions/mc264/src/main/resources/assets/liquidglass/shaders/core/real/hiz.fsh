#version 460
// S1mp1e Real — 遮擋剔除用的深度（見 Real 的 Occlusion）：輸出的每一格 = 內部解析度 16x16 像素裡最遠的深度
// （反轉深度：最遠 = 最小；天空是 0，表示那裡沒有遮擋物），複製回主記憶體給 CPU 測區塊。
// 讀的是水的折射副本那一趟順便算好的半解析度「2x2 裡最遠的深度」（opaque_half.fsh 的 OCCLUSION_MIN），
// 所以這裡每格只要 8x8 個半解析度像素 = 16 次 gather。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>

uniform sampler2D RealDepth;   // 半解析度、2x2 裡最遠的深度（R32F）

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outHiz;

#ifdef HIZ_TILE8   // 一格 8 個內部像素 = 4x4 個半解析度像素（Occlusion.captureTile）
const int HALF = 4;
#else
const int HALF = 8;
#endif

void main() {
    vec2 texel = 1.0 / vec2(textureSize(RealDepth, 0));
    vec2 base = floor(gl_FragCoord.xy) * float(HALF);
    float m = 1.0;
    // 取樣器夾在邊緣：超出畫面的格子重複邊上的像素（只會更保守）
    for (int y = 0; y < HALF; y += 2) {
        for (int x = 0; x < HALF; x += 2) {
            vec4 d = textureGather(RealDepth, (base + vec2(float(x), float(y)) + 1.0) * texel, 0);
            m = min(m, min(min(d.x, d.y), min(d.z, d.w)));
        }
    }
    outHiz = vec4(m, 0.0, 0.0, 1.0);
}
