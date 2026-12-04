#version 460
// S1mp1e Real — 輸出解析度的著色率附件（渲染比例小於 1 時 TAA 在輸出解析度畫，格子和內部解析度的對不上）：
// 這一格（16 x 16 個輸出像素）蓋到的內部解析度的格子裡最細的那一級（rate.fsh 統計的 a = 合成、TAA 的著色率 / 16）：
// 水平、垂直各自取最細的（寬 = 2^((值 / 4) & 3)、高 = 2^(值 & 3)）
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>

uniform sampler2D RealBloomSrc;   // rate.fsh 的統計（最近點取樣）

layout(location = 0) in vec2 texcoord;
layout(location = 0) out uint outPost;

uvec2 rateLog(ivec2 p) {
    uint v = uint(texelFetch(RealBloomSrc, p, 0).a * 16.0 + 0.5);
    return uvec2((v >> 2u) & 3u, v & 3u);
}

void main() {
    vec2 k = rf_screen.xy * rf_output.zw * (1.0 / 16.0);              // 輸出像素 → 內部解析度的格子
    vec2 cell = floor(gl_FragCoord.xy);
    vec2 a = cell * 16.0 * k, b = a + 16.0 * k;
    if (rf_dev.z >= 0.5) {
        // perf.DirectPresent：這一幀的 TAA 由上往下存（附件照它的記憶體列套用）——這一格蓋的是從頂端數的那 16 列
        float top = rf_output.y - cell.y * 16.0;
        a.y = max(top - 16.0, 0.0) * k.y;
        b.y = top * k.y;
    }
    ivec2 lim = textureSize(RealBloomSrc, 0) - 1;
    ivec2 p0 = clamp(ivec2(floor(a)), ivec2(0), lim), p1 = clamp(ivec2(floor(b - 1e-3)), ivec2(0), lim);
    uvec2 m = min(min(rateLog(p0), rateLog(p1)), min(rateLog(ivec2(p1.x, p0.y)), rateLog(ivec2(p0.x, p1.y))));
    outPost = (m.x << 2u) | m.y;
}
