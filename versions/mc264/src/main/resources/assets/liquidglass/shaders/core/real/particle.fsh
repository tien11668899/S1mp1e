#version 460
// S1mp1e Real — 粒子的片段著色器：貼圖 × 頂點色當反照率，乘上頂點算好的光（particle.vsh），寫出 HDR 輻射亮度。
// 認得出來的粒子（ParticleKinds：圖集上每個像素是哪一種粒子的貼圖）換成程序化的形狀，不再是原版 8 x 8 的像素畫：
//   火焰：下面圓、上面尖的火舌，邊緣隨時間抖動；中間下方最熱（黃白）、往外往上變橘再變暗紅（黑體的顏色），自己發光
//   靈魂火焰：同樣的火舌，青藍色；岩漿火星：發光的小圓點，中間最熱
//   煙：柔邊、一團團的煙（噪聲讓邊緣不規則），照場景的光打光
//   氣泡：透明的球，邊緣反光、一個小高光；氣泡破掉：一圈往外散開、變淡的環
//   水花、水滴：帶高光的小水滴；火星、終界燭的閃光：柔和的光點加四道細芒
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>

uniform sampler2D Sampler0;
uniform sampler2D RealParticleKind;   // ParticleKinds：r 種類、gb 這個像素在小貼圖裡的位置、a 動畫格 + 32 × log2(邊長 / 8)
uniform sampler2D noise2d;
layout(std140) uniform RealExposureUbo { vec4 rf_exposure; };   // x = 目前的曝光（exposure.fsh）

// 小小的火焰、火星不會讓眼睛的適應改變（整個畫面的平均拉不動），照物理的亮度在夜裡（曝光很高）會整片過曝成白點：
// 把它們最亮的地方壓在曝光後約 4（色調映射後是飽和的黃橘色），白天反過來最多加亮三倍
float emissiveScale(float peakLum) {
    return clamp(4.0 / max(rf_exposure.x * peakLum, 1e-4), 0.003, 3.0);
}

layout(location = 0) in vec2 v_Uv;
layout(location = 1) in vec4 v_Color;
layout(location = 2) in vec3 v_Light;

layout(location = 0) out vec4 fragColor;

const int K_FLAME = 1, K_SOUL = 2, K_LAVA = 3, K_SMOKE = 4, K_BUBBLE = 5, K_POP = 6, K_WATER = 7, K_SPARK = 8;

// 火舌：q 小貼圖上的位置（0..1，上 0）；回傳 (形狀的不透明度, 溫度 0..1)
vec2 flameShape(vec2 q, float seed) {
    vec2 p = vec2(q.x - 0.5, 1.0 - q.y);   // p.y：0 底 → 1 頂
    float t = frameTimeCounter;
    // 花紋往上走（火往上竄）：座標隨時間增加 = 花紋往 q.y 小（上）的方向移
    float n1 = textureLod(noise2d, vec2(q.x * 0.11 + seed, q.y * 0.07 + t * 0.31), 0.0).a;
    float n2 = textureLod(noise2d, vec2(q.x * 0.05 + seed * 1.7, q.y * 0.04 + t * 0.17), 0.0).g;
    float x = p.x + ((n1 - 0.5) * 0.30 + (n2 - 0.5) * 0.18) * p.y;
    // 寬度：底部約 0.32，往上變窄，尖端在 0.88–0.95 之間跳動
    float top = 0.88 + 0.07 * n2;
    float halfW = 0.32 * sqrt(max(1.0 - p.y / top, 0.0)) * smoothstep(-0.05, 0.25, p.y);
    float d = abs(x) / max(halfW, 1e-3);
    float shape = (1.0 - smoothstep(0.45, 1.0, d)) * smoothstep(0.0, 0.10, p.y);
    float heat = saturate((1.0 - d * d) * (1.05 - 0.75 * p.y) + (n1 - 0.5) * 0.25);
    return vec2(shape, heat);
}

vec3 flameColour(float h, bool soul) {
    if (soul) {
        vec3 c = mix(vec3(0.03, 0.30, 0.55), vec3(0.20, 0.78, 1.0), smoothstep(0.0, 0.5, h));
        return mix(c, vec3(0.80, 1.0, 1.0), smoothstep(0.55, 1.0, h)) * (1.5 + 9.0 * h * h);
    }
    vec3 c = mix(vec3(0.80, 0.12, 0.015), vec3(1.0, 0.42, 0.08), smoothstep(0.0, 0.5, h));
    return mix(c, vec3(1.0, 0.80, 0.46), smoothstep(0.55, 1.0, h)) * (1.5 + 10.0 * h * h);
}

void main() {
    vec4 tex = texture(Sampler0, v_Uv);
#ifndef AB_OLDPARTICLES
    ivec2 ks = textureSize(RealParticleKind, 0);
    // 只有粒子圖集才查（方塊碎屑、物品的粒子用的是別的圖集：大小不一樣）
    if (ks.x > 4 && ks == textureSize(Sampler0, 0)) {
        vec2 texel = v_Uv * vec2(ks);
        vec4 k = texelFetch(RealParticleKind, clamp(ivec2(texel), ivec2(0), ks - 1), 0);
        int kind = int(k.r * 255.0 + 0.5);
        if (kind != 0) {
            float ka = floor(k.a * 255.0 + 0.5);
            float size = exp2(3.0 + floor(ka / 32.0));
            float frame = mod(ka, 32.0);
            vec2 q = (texel - (floor(texel) - floor(k.gb * 255.0 + 0.5))) / size;   // 小貼圖上的位置 0..1
            // 每顆粒子不一樣的花紋：頂點色（煙的灰階是隨機的）、動畫格，加上它在畫面上的位置（連續的：同一顆粒子裡幾乎不變，
            // 不同位置的火焰不會整齊劃一地一起晃）
            float seed = fract(dot(v_Color.rgb, vec3(12.9898, 78.233, 37.719)) + frame * 0.137) + dot(gl_FragCoord.xy, vec2(0.00031, 0.00023));
            float d = length(q - 0.5) * 2.0;
            vec3 col;
            float a;
            if (kind == K_FLAME || kind == K_SOUL) {
                vec2 f = flameShape(q, seed);
                col = flameColour(f.y, kind == K_SOUL) * emissiveScale(9.3);
                a = f.x * v_Color.a;
            } else if (kind == K_LAVA) {
                float h = saturate(1.0 - d * 0.9);
                col = flameColour(h, false) * (1.2 * emissiveScale(11.0));
                a = (1.0 - smoothstep(0.45, 1.0, d)) * v_Color.a;
            } else if (kind == K_SMOKE) {
                // 煙：半透明、邊緣被噪聲撕得不規則（不是一顆顆實心的球）；越淡的地方越透
                float n = textureLod(noise2d, q * 0.13 + seed * 0.71 + vec2(0.0, frameTimeCounter * 0.004), 0.0).r;
                float n2 = textureLod(noise2d, q * 0.31 + seed * 0.37, 0.0).g;
                float n3 = textureLod(noise2d, q * 0.05 + seed * 0.53, 0.0).a;
                float puff = 1.0 - smoothstep(0.0, 1.0, d + (n - 0.5) * 0.9 + (n2 - 0.5) * 0.45);
                puff *= 0.55 + 0.9 * n3;
                // 原版的煙多半是很深的灰（0–0.3）：照那個顏色畫成實心會像一顆顆黑球，真的煙是灰的、被光照亮
                vec3 smokeAlb = mix(srgbToLinear(clamp(v_Color.rgb, 0.0, 1.0)), vec3(0.12), 0.45);
                col = smokeAlb * v_Light;
                a = saturate(puff * puff) * v_Color.a * 0.55;
            } else if (kind == K_BUBBLE) {
                // 邊緣反光（水裡的氣泡邊緣全反射、映著亮的水面，銀白色，比中間亮得多）、一個小高光、中間幾乎透明
                float rim = smoothstep(0.55, 0.92, d) * (1.0 - smoothstep(0.92, 1.0, d));
                vec2 hq = q - vec2(0.36, 0.31);
                float hl = exp(-dot(hq, hq) * 140.0);
                float body = (1.0 - smoothstep(0.88, 1.0, d)) * 0.08;
                col = mix(v_Light, vec3(luminance(v_Light)), 0.6) * (1.4 + 3.0 * hl);
                a = saturate(max(rim * 0.7, body) + hl) * v_Color.a;
            } else if (kind == K_POP) {
                float r0 = 0.35 + 0.14 * frame;
                float ring = exp(-sqr((d - r0) / 0.09));
                col = v_Light * vec3(0.90, 0.97, 1.0) * 1.4;
                a = ring * (1.0 - frame / 5.0) * v_Color.a;
            } else if (kind == K_WATER) {
                vec2 dq = (q - 0.5) * vec2(1.0, 0.85) * 2.0;
                float dd = length(dq);
                vec2 hq = q - vec2(0.40, 0.36);
                float hl = exp(-dot(hq, hq) * 160.0);
                col = srgbToLinear(clamp(v_Color.rgb, 0.0, 1.0)) * v_Light * (0.8 + 3.0 * hl);
                a = (1.0 - smoothstep(0.50, 1.0, dd)) * 0.8 * v_Color.a;
            } else {
                // 火星、閃光：柔和的核心加四道細芒（顏色照原版的貼圖與頂點色）
                vec2 c = abs(q - 0.5);
                float core = exp(-d * d * 14.0);
                float spikes = exp(-c.x * 45.0) * exp(-c.y * 7.0) + exp(-c.y * 45.0) * exp(-c.x * 7.0);
                vec3 base = srgbToLinear(clamp(v_Color.rgb * max(tex.rgb, vec3(0.6)), 0.0, 1.0));
                col = base * v_Light * (core * 1.6 + spikes * 0.7);
                a = saturate(core + spikes * 0.5) * v_Color.a;
            }
            if (a < 0.02) discard;
            fragColor = vec4(sceneDither(col, gl_FragCoord.xy), a);
            return;
        }
    }
#endif
    vec4 c = tex * v_Color;
    if (c.a < 0.1) discard;
    fragColor = vec4(sceneDither(srgbToLinear(clamp(c.rgb, 0.0, 1.0)) * v_Light, gl_FragCoord.xy), c.a);
}
