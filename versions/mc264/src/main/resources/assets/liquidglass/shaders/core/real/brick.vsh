#version 460
#ifdef REAL_VRS
#extension GL_EXT_fragment_shading_rate : require
#endif
// S1mp1e Real 體素磚（bricks.Bricks）：沒有頂點緩衝。第 i 個磚畫 36 個頂點（六個面），磚的起點從這一幀的清單（RealBrickList）讀，
// 包圍盒與區塊原點從磚的資料（RealBrickPool，BrickBuilder 的版面）讀。片段著色器（terrain.fsh 的 REAL_BRICK）在盒子裡走格子。
#include <sodium:globals.glsl>
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>

uniform usamplerBuffer RealBrickPool;
uniform usamplerBuffer RealBrickList;

layout(location = 0) out vec3 b_Pos;
layout(location = 1) flat out uint b_Addr;
layout(location = 2) flat out vec3 b_Origin;

// 角的編號 x | y << 1 | z << 2；每個面兩個三角形，從外面看逆時針（和 Sodium 的方塊面同一個方向）
const int CUBE[36] = int[36](0, 4, 6, 0, 6, 2,   1, 3, 7, 1, 7, 5,   0, 1, 5, 0, 5, 4,
                             2, 6, 7, 2, 7, 3,   0, 2, 3, 0, 3, 1,   4, 5, 7, 4, 7, 6);

void main() {
    int i = gl_VertexIndex / 36, c = CUBE[gl_VertexIndex % 36];
    uint addr = texelFetch(RealBrickList, i).r;
    int base = int(addr);
    uint bb = texelFetch(RealBrickPool, base).r;
    ivec3 o = ivec3(int(texelFetch(RealBrickPool, base + 2).r), int(texelFetch(RealBrickPool, base + 3).r), int(texelFetch(RealBrickPool, base + 4).r));
    vec3 lo = vec3(float(bb & 15u), float((bb >> 4u) & 15u), float((bb >> 8u) & 15u));
    vec3 hi = vec3(float((bb >> 12u) & 15u), float((bb >> 16u) & 15u), float((bb >> 20u) & 15u)) + 1.0;
    vec3 corner = mix(lo, hi, vec3(float(c & 1), float((c >> 1) & 1), float((c >> 2) & 1)));
    // 以相機為原點：整數部分先相減（不失精度），再減相機的小數部分
    ivec3 camInt = ivec3(round(cameraPosition - rf_camFrac.xyz));
    vec3 org = vec3(o - camInt) - rf_camFrac.xyz;
    b_Origin = org;
    b_Addr = addr;
    b_Pos = org + corner;
    gl_Position = u_ProjectionMatrix * (u_ModelViewMatrix * vec4(b_Pos, 1.0));
#ifdef REAL_VRS
    // 和實心地形（terrain.vsh）同一個距離規則：遠處一次著色給 2x2 個像素（磚都在 R 格外，幾乎全是 2x2）。
    // 走格子也是一次給 2x2：打到哪一格、深度是那 2x2 共用的，TAA 的抖動把輪廓補回來
    {
        float focal = abs(gbufferProjection[1][1]) * rf_screen.y * 0.5 * (1.0 / 16.0);
        focal *= 1.0 - 0.45 * min(rf_weather2.z, 1.0) - 0.2 * max(rf_weather2.z - 1.0, 0.0);
        float dv = length(b_Pos);
#ifdef AB_BRICKFULL
        gl_PrimitiveShadingRateEXT = 0;
#else
        gl_PrimitiveShadingRateEXT = dv * 0.45 > focal ? (gl_ShadingRateFlag2VerticalPixelsEXT | gl_ShadingRateFlag2HorizontalPixelsEXT)
                                   : dv * 0.65 > focal ? gl_ShadingRateFlag2VerticalPixelsEXT : 0;
#endif
    }
#endif
}
