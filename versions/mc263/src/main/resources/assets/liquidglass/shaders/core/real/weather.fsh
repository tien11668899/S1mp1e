#version 460
// S1mp1e Real — 雨和雪。雨：一道道細長、兩端淡出的水線（直徑約 2 公釐的水滴在一次視覺暫留裡落下的軌跡；遠處細過一個像素的照覆蓋率變淡）。
// 雪：大小不一的柔邊圓片，邊落邊左右搖。都不取原版的貼圖。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>

layout(location = 0) in vec2 v_Uv;
layout(location = 1) in vec4 v_Light;
layout(location = 2) in float v_Dist;
layout(location = 3) flat in int v_Rain;

layout(location = 0) out vec4 fragColor;

vec4 hash42(vec2 p) {
    vec4 q = fract(vec4(p.xyxy) * vec4(0.1031, 0.1030, 0.0973, 0.1099));
    q += dot(q, q.wzxy + 33.33);
    return fract((q.xxyz + q.yzzw) * q.zywx);
}

// 一層雨：寬一格裡 lanes 條，上下每 gap 格一滴
float rainLayer(float u, float y, float lanes, float gap, float seed, float px) {
    float xs = u * lanes + seed;
    float id = floor(xs), fx = fract(xs);
    float c = y / gap + hash12(vec2(id, seed)) * 9.0;
    float cell = floor(c), fy = c - cell;
    vec4 h = hash42(vec2(id + seed * 31.0, cell));
    if (h.x < 0.30) return 0.0;
    float len = mix(0.16, 0.40, h.y);                    // 佔 gap 的幾成
    float dx = abs(fx - (0.25 + 0.5 * h.z)) / lanes;     // 格
    float w0 = mix(0.0009, 0.0016, h.w), w = max(w0, px * 0.6);
    float q = dx / w;
    return exp(-q * q) * (w0 / w) * smoothstep(0.0, 0.45 * len, fy) * smoothstep(len, 0.72 * len, fy);
}

// 一層雪：每格 n 個格子，每個格子最多一片
float snowLayer(vec2 p, float n, float seed, float px, float t) {
    vec2 q = p * n + seed * 3.7;
    vec2 id = floor(q), f = fract(q);
    vec4 h = hash42(id + seed * 17.0);
    if (h.x < 0.25) return 0.0;
    vec2 ctr = 0.5 + (h.yz - 0.5) * 0.5;
    ctr.x += sin(t * (0.8 + h.w) + h.x * 40.0) * 0.14;
    float r0 = mix(0.006, 0.017, h.w), r = max(r0, px * 0.8);
    float d = length(f - ctr) / n;
    return (1.0 - smoothstep(0.35, 1.0, d / r)) * sqr(r0 / r);
}

void main() {
    float px = max(length(vec2(dFdx(v_Uv.x), dFdy(v_Uv.x))), 1e-5);   // 一個像素幾格（橫向）
    float y = v_Uv.y * 4.0;                                           // 往下的格數（隨時間往下捲）
    float a;
    if (v_Rain == 1) {
        a = rainLayer(v_Uv.x, y, 5.0, 1.9, 0.0, px) + rainLayer(v_Uv.x, y, 8.0, 1.35, 5.0, px) * 0.8;
#ifndef AB_THINRAIN
        // 第三層：更細、更多、更淡的雨絲（大雨時一片一片的雨幕；雨越大越多：原版的透明度 = 雨量 × 距離淡出）
        a += rainLayer(v_Uv.x, y, 13.0, 0.95, 9.0, px) * 0.45 * smoothstep(0.2, 0.8, v_Light.a);
#endif
        a = min(a * 0.55, 0.6);
    } else {
        vec2 p = vec2(v_Uv.x, y - frameTimeCounter * 0.55);
        float t = frameTimeCounter;
        a = snowLayer(p, 2.2, 1.0, px, t) + snowLayer(p, 3.4, 2.0, px, t) + snowLayer(p, 5.0, 3.0, px, t) * 0.8;
        a = min(a, 0.9);
    }
    a *= v_Light.a * smoothstep(0.8, 2.6, v_Dist);   // 貼著鏡頭的不畫（一條橫過半個畫面的線）
    if (a < 0.003) discard;
    fragColor = vec4(sceneDither(v_Light.rgb, gl_FragCoord.xy), a);
}
