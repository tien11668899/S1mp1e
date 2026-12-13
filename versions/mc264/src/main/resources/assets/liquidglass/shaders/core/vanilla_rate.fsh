#version 460
// S1mp1e 原版的著色率附件（real.VanillaRate）：一個片段 = 主畫面的一格 16x16 像素。這一幀畫好的世界（手、介面之前）→ 下一幀
// Sodium 地形照的著色率（VK 的編碼：log2 寬 << 2 | log2 高；0 = 1x1、1 = 1x2、4 = 2x1、5 = 2x2）。
// 對比照光影的 rate.fsh：每次輪到格子的四分之一（4 次 gather 綠色 = 亮度的近似），水平、垂直相鄰像素差的 RMS ÷ 平均亮度；
// 上升全收、下降每次收四分之一（統計存在另一張圖，兩張輪流）。整格都是天空（深度 0，反向深度）：2x2。

uniform sampler2D VrColor;
uniform sampler2D VrDepth;
uniform sampler2D VrPrev;

layout(std140) uniform VanillaRate {
    vec4 u_Screen;   // xy 主畫面大小、zw 1 / 大小
    vec4 u_Param;    // x 第幾次（0..3：輪到哪個四分之一）、y 門檻、z 1 = 剛開始（不用舊的統計）
};

layout(location = 0) out uint outRate;
layout(location = 1) out vec4 outStats;

void main() {
    vec2 cell = floor(gl_FragCoord.xy);
    vec2 tile = cell * 16.0;
    vec2 inv = u_Screen.zw;
    vec2 lim = u_Screen.xy - 0.5;
    // 整格是天空？3x3 個點的深度都是 0
    float dmax = 0.0;
    for (int j = 0; j < 3; j++)
        for (int i = 0; i < 3; i++) dmax = max(dmax, textureLod(VrDepth, min(tile + vec2(float(i), float(j)) * 7.5 + 0.5, lim) * inv, 0.0).r);
    bool sky = dmax <= 0.0;
    int q = (int(u_Param.x + 0.5) + int(cell.x) + int(cell.y) * 3) & 3;
    vec2 base = tile + vec2(float(q & 1), float(q >> 1)) * 8.0 + 2.0;
    float sum = 0.0, dh = 0.0, dv = 0.0;
    for (int i = 0; i < 4; i++) {
        vec2 c = min(base + vec2(float(i & 1), float(i >> 1)) * 4.0, lim);   // 2x2 取樣跨過著色塊的邊界（塊對齊偶數像素）
        vec4 g = textureGather(VrColor, c * inv, 1);                            // w z / x y
        sum += g.x + g.y + g.z + g.w;
        float a = g.w - g.z, b = g.x - g.y, e = g.w - g.x, f = g.z - g.y;
        dh += a * a + b * b;
        dv += e * e + f * f;
    }
    float mean = sum * (1.0 / 16.0);
    float k = 0.5 / (mean + 0.02);
    vec2 now = sqrt(vec2(dh, dv) * (1.0 / 8.0)) * k;
    vec2 prev = texelFetch(VrPrev, ivec2(cell), 0).rg;
    prev = prev * prev * 0.25;
    vec2 e = u_Param.z > 0.5 ? now : mix(prev, now, step(prev, now) * 0.75 + 0.25);
    uint rate = 0u;
    if (sky) {
        rate = 5u;
    } else {
        if (e.x < u_Param.y) rate |= 4u;
        if (e.y < u_Param.y) rate |= 1u;
    }
    outRate = rate;
    outStats = vec4(sqrt(min(e * 4.0, vec2(1.0))), 0.0, 1.0);
}
