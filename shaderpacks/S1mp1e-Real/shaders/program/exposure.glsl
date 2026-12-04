// S1mp1e Real — 眼睛的適應。取打光後畫面（中央加權）的對數平均亮度，像瞳孔一樣隨時間跟上：收縮比放大快。
// 只有一個像素，跨幀保留。

#include "/lib/settings.glsl"
#include "/lib/common.glsl"
#include "/lib/buffers.glsl"

#ifdef VERTEX
void main() { gl_Position = ftransform(); }
#endif

#ifdef FRAGMENT
uniform sampler2D colortex0;
uniform sampler2D colortex6;
uniform float frameTime;

/* RENDERTARGETS: 6 */
layout(location = 0) out vec4 outExposure;

void main() {
    float sumLog = 0.0, sumW = 0.0;
    for (int y = 0; y < 9; y++) {
        for (int x = 0; x < 16; x++) {
            vec2 uv = (vec2(x, y) + 0.5) / vec2(16.0, 9.0);
            vec2 c = uv - 0.5;
            float wgt = exp(-dot(c, c) * 3.5);
            float lum = luminance(textureLod(colortex0, uv, 0.0).rgb);
            // 還沒畫上東西的像素（末地的深空在 final 才畫）和壞掉的值不算
            if (lum > 2e-6 && lum < 1e5) { sumLog += log2(lum) * wgt; sumW += wgt; }
        }
    }
    float avg = sumW > 0.0 ? exp2(sumLog / sumW) : 1e-4;
    // 眼睛不會把夜晚調成白天：場景越暗，適應後的畫面也越暗（白天中灰偏亮 0.14，星光下只有 0.03）；
    // 適應的範圍兩端都有限
    float key = mix(0.03, 0.14, smoothstep(-10.0, -3.0, log2(avg)));
    float target = clamp(key / avg, 0.0025, 40.0 * NIGHT_VISIBILITY);
    float prev = texelFetch(colortex6, ivec2(0), 0).r;
    if (!(prev > 0.0) || isinf(prev)) prev = target;
    float speed = target < prev ? 2.2 : 0.9;
    float k = 1.0 - exp(-max(frameTime, 0.0) * speed);
    outExposure = vec4(exp2(mix(log2(prev), log2(target), k)), 0.0, 0.0, 1.0);
}
#endif
