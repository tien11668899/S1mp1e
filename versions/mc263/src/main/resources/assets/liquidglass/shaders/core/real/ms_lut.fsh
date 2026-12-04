#version 460
// S1mp1e Real — 大氣的多次散射查表（32 x 32，載入時算一次）。Hillaire 2020「A Scalable and Production Ready Sky and Atmosphere
// Rendering Technique」（EGSR 2020）的作法：對每個高度與太陽天頂角，往 64 個方向積分「被照亮一次、再散射一次」的光，
// 加上所有更高次的散射（級數和 = L2 / (1 - F)），乘上大氣的散射係數就是那個點多出來的光。
// 以前多次散射只是「單次散射再乘 0.35 當成各向同性」：暮光時頭頂的天空、地平線上的紫紅帶都是真正散射出來的，不再是假的補光。
// x：太陽天頂角的餘弦（-1..1），y：高度（0..100 公里，線性）。
#define REAL_NO_SKY_LUT
#define REAL_NO_ATMO
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#include <liquidglass:real/atmosphere.glsl>

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outMs;

const int SQ = 8;                         // 8 x 8 個方向
const int STEPS = 20;
const float GROUND_REFL = 0.2;            // 地面反照率

void main() {
    vec2 uv = (texcoord * 32.0 - 0.5) / 31.0;                  // 像素中心 → 0..1（兩端都取得到）
    float muS = uv.x * 2.0 - 1.0;
    float h0 = clamp(uv.y, 0.0, 1.0) * (R_TOP - R_GROUND);
    vec3 p0 = vec3(0.0, R_GROUND + h0 + 0.005, 0.0);
    vec3 sunDir = vec3(sqrt(max(0.0, 1.0 - muS * muS)), muS, 0.0);
    const float ISO = 1.0 / (4.0 * PI);
    vec3 L = vec3(0.0), F = vec3(0.0);
    for (int i = 0; i < SQ; i++) {
        for (int j = 0; j < SQ; j++) {
            float theta = TAU * (float(i) + 0.5) / float(SQ);
            float c = 1.0 - 2.0 * (float(j) + 0.5) / float(SQ);
            float s = sqrt(max(0.0, 1.0 - c * c));
            vec3 dir = vec3(cos(theta) * s, c, sin(theta) * s);
            float tTop = raySphere(p0, dir, R_TOP).y;
            vec2 gnd = raySphere(p0, dir, R_GROUND);
            bool hitGround = gnd.x > 0.0;
            float tMax = hitGround ? min(tTop, gnd.x) : tTop;
            if (tMax <= 0.0) continue;
            float dt = tMax / float(STEPS);
            vec3 T = vec3(1.0);
            for (int k = 0; k < STEPS; k++) {
                vec3 p = p0 + dir * ((float(k) + 0.3) * dt);
                float h = length(p) - R_GROUND;
                vec3 ext = extinctionAt(h);
                vec3 scat = RAYLEIGH_SCATTER * densityRayleigh(h) + MIE_SCATTER * densityMie(h);
                vec3 lightT = transmittanceToTop(p, sunDir);
                vec3 stepT = exp(-ext * dt);
                vec3 S = scat * lightT * ISO;
                vec3 norm = T / max(ext, vec3(1e-7));
                L += (S - S * stepT) * norm;
                F += (scat - scat * stepT) * norm;
                T *= stepT;
            }
            if (hitGround) {
                vec3 pg = p0 + dir * gnd.x;
                vec3 up = normalize(pg);
                float muG = max(dot(up, sunDir), 0.0);
                L += T * transmittanceToTop(pg + up * 0.01, sunDir) * (muG * GROUND_REFL / PI);
            }
        }
    }
    const float INV = 1.0 / float(SQ * SQ);
    L *= INV;
    F *= INV;
    outMs = vec4(L / max(1.0 - F, vec3(0.05)), 1.0);
}
