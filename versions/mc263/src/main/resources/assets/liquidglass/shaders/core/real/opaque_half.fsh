#version 460
// S1mp1e Real — 半透明的那一段開始前：把不透明的畫面縮成半解析度一張（rgb = 顏色，2x2 的平均；a = 深度，2x2 裡最近的那個），
// 水的折射、吸收（水深）和從水下往上看的斯涅爾窗讀它。以前是整張顏色加整張深度各複製一份（4K 下每幀搬 127 MB），
// 現在只讀一次、寫四分之一。折射本來就會把水底稍微糊開，半解析度看不出差別。
// OCCLUSION_MIN：同一次讀取順便輸出 2x2 裡最遠的深度（遮擋剔除用，見 hiz.fsh），不必再讀一次整張深度。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>

uniform sampler2D RealScene;   // 線性取樣：半解析度像素的中心剛好在 2x2 的正中間 → 四個的平均
uniform sampler2D RealDepth;

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outOpaque;
#ifdef SKY_MASK
layout(location = 1) out vec4 outMask;       // R8：1 = 這附近有東西、0 = 全是天空（著色率附件 rate.fsh 讀它：一個位元組，不必再讀一次整張深度）
#define FARTHEST_LOC 2
#else
#define FARTHEST_LOC 1
#endif
#ifdef OCCLUSION_MIN
layout(location = FARTHEST_LOC) out vec4 outFarthest;
#endif

void main() {
#ifdef AB_NOHALFREAD   // 效能探測：不讀場景與深度（量「讀 4K 的顏色與深度」這件事本身的成本，含驅動可能做的解壓縮）
    outOpaque = vec4(0.5, 0.5, 0.5, 0.5);
#ifdef OCCLUSION_MIN
    outFarthest = vec4(0.5, 0.0, 0.0, 1.0);
#endif
    return;
#endif
    vec3 c = textureLod(RealScene, texcoord, 0.0).rgb;
    vec4 d = textureGather(RealDepth, texcoord, 0);
    outOpaque = vec4(c, max(max(d.x, d.y), max(d.z, d.w)));   // 反轉深度：越大越近
#ifdef SKY_MASK
    outMask = vec4(outOpaque.a > 0.0 ? 1.0 : 0.0, 0.0, 0.0, 1.0);
#endif
#ifdef OCCLUSION_MIN
    outFarthest = vec4(min(min(d.x, d.y), min(d.z, d.w)), 0.0, 0.0, 1.0);
#endif
}
