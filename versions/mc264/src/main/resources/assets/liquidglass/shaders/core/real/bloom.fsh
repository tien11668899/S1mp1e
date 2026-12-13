#version 460
// S1mp1e Real — 泛光（Jimenez 2014，《決勝時刻：先進戰爭》的作法）：鏡頭和眼睛裡的散射讓很亮的東西周圍罩上一層柔光。
// 不設亮度門檻（物理上每個像素都會散射一點點），最後只混進 4%，所以只有比周圍亮得多的東西（太陽、反光、火把、岩漿）
// 看得出光暈。HDR 場景在內部解析度 → 1/4 → 1/8 → 1/16 → 1/32 一路縮小（每次 13 個取樣的濾波），再一路放大回 1/4
// （3x3 帳篷濾波），每一層加上同大小的縮小結果：不同大小的光暈疊在一起，近亮遠淡，沒有方塊感。
//   BLOOM_FIRST：場景 → 1/4（四個雙線性取樣蓋住 4x4 個像素，依亮度降權）
//   BLOOM_DOWN：縮小一半（13 個取樣）
//   BLOOM_UP：放大一倍（帳篷濾波）＋ 同大小的縮小結果
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>

uniform sampler2D RealBloomSrc;
#ifdef BLOOM_UP
uniform sampler2D RealBloomAdd;
#endif

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 fragColor;

vec3 tap(vec2 uv) { return textureLod(RealBloomSrc, uv, 0.0).rgb; }

void main() {
    vec2 ts = 1.0 / vec2(textureSize(RealBloomSrc, 0));
#if defined BLOOM_FIRST
    // 依亮度降權（Karis 平均）：單一個極亮的像素（太陽的反光、火把的亮點）不會在泛光裡變成閃爍的方塊
    vec3 a = tap(texcoord + ts * vec2(-1.0, -1.0));
    vec3 b = tap(texcoord + ts * vec2(1.0, -1.0));
    vec3 c = tap(texcoord + ts * vec2(-1.0, 1.0));
    vec3 d = tap(texcoord + ts * vec2(1.0, 1.0));
    float wa = 1.0 / (1.0 + luminance(a)), wb = 1.0 / (1.0 + luminance(b));
    float wc = 1.0 / (1.0 + luminance(c)), wd = 1.0 / (1.0 + luminance(d));
    vec3 col = (a * wa + b * wb + c * wc + d * wd) / (wa + wb + wc + wd);
#elif defined BLOOM_DOWN
    vec3 a = tap(texcoord + ts * vec2(-2.0, -2.0)), b = tap(texcoord + ts * vec2(0.0, -2.0)), c = tap(texcoord + ts * vec2(2.0, -2.0));
    vec3 d = tap(texcoord + ts * vec2(-1.0, -1.0)), e = tap(texcoord + ts * vec2(1.0, -1.0));
    vec3 f = tap(texcoord + ts * vec2(-2.0, 0.0)), g = tap(texcoord), h = tap(texcoord + ts * vec2(2.0, 0.0));
    vec3 i = tap(texcoord + ts * vec2(-1.0, 1.0)), j = tap(texcoord + ts * vec2(1.0, 1.0));
    vec3 k = tap(texcoord + ts * vec2(-2.0, 2.0)), l = tap(texcoord + ts * vec2(0.0, 2.0)), m = tap(texcoord + ts * vec2(2.0, 2.0));
    vec3 col = (d + e + i + j) * 0.125 + (a + b + f + g) * 0.03125 + (b + c + g + h) * 0.03125
             + (f + g + k + l) * 0.03125 + (g + h + l + m) * 0.03125;
#else
    vec3 col = tap(texcoord) * 4.0
             + (tap(texcoord + ts * vec2(-1.0, 0.0)) + tap(texcoord + ts * vec2(1.0, 0.0))
                + tap(texcoord + ts * vec2(0.0, -1.0)) + tap(texcoord + ts * vec2(0.0, 1.0))) * 2.0
             + (tap(texcoord + ts * vec2(-1.0, -1.0)) + tap(texcoord + ts * vec2(1.0, -1.0))
                + tap(texcoord + ts * vec2(-1.0, 1.0)) + tap(texcoord + ts * vec2(1.0, 1.0)));
    col = col / 16.0 + textureLod(RealBloomAdd, texcoord, 0.0).rgb;
#endif
    fragColor = vec4(max(col, vec3(0.0)), 1.0);
}
