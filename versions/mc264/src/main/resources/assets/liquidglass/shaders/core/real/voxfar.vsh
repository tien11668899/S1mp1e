#version 460
#ifdef REAL_VRS
#extension GL_EXT_fragment_shading_rate : require
#endif
// S1mp1e Real 的體素遠景（real.vox.VoxFar）：沒有頂點緩衝。第 i 個磚畫 36 個頂點（盒子的六個面），磚的起點從這一幀的清單
// （RealVoxList）讀，包圍盒、區段原點、級數從磚的資料（RealVoxPool，VoxBrick 的版面）讀。一格 = 2^級 方塊。
// 片段著色器（voxfar.fsh）在盒子裡一格一格走。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>

layout(push_constant) uniform VoxPush {
    ivec4 u_CutCam;    // Sodium 找可見區段時的鏡頭（整數格）
    vec4 u_CutFrac;    // xyz 小數部分、w 搜尋半徑（Sodium 畫的圓柱）
    vec4 u_Far;        // x 看多遠
};

uniform usamplerBuffer RealVoxPool;
uniform usamplerBuffer RealVoxList;

layout(location = 0) out vec3 b_Pos;
layout(location = 1) flat out uint b_Addr;
layout(location = 2) flat out vec3 b_Origin;
layout(location = 3) flat out float b_Cut;

// 角的編號 x | y << 1 | z << 2；每個面兩個三角形，從外面看逆時針（和近處的體素磚 brick.vsh 一樣）
const int CUBE[36] = int[36](0, 4, 6, 0, 6, 2,   1, 3, 7, 1, 7, 5,   0, 1, 5, 0, 5, 4,
                             2, 6, 7, 2, 7, 3,   0, 2, 3, 0, 3, 1,   4, 5, 7, 4, 7, 6);

void main() {
    int i = gl_VertexIndex / 36, c = CUBE[gl_VertexIndex % 36];
    uint addr = texelFetch(RealVoxList, i).r;
    int base = int(addr);
    uint bb = texelFetch(RealVoxPool, base).r;
    ivec3 o = ivec3(int(texelFetch(RealVoxPool, base + 2).r), int(texelFetch(RealVoxPool, base + 3).r), int(texelFetch(RealVoxPool, base + 4).r));
    float vs = float(1u << (texelFetch(RealVoxPool, base + 7).r & 15u));
    vec3 lo = vec3(float(bb & 15u), float((bb >> 4u) & 15u), float((bb >> 8u) & 15u));
    vec3 hi = vec3(float((bb >> 12u) & 15u), float((bb >> 16u) & 15u), float((bb >> 20u) & 15u)) + 1.0;
    vec3 corner = mix(lo, hi, vec3(float(c & 1), float((c >> 1) & 1), float((c >> 2) & 1))) * vs;
    // 以相機為原點：整數部分先相減（不失精度），再減相機的小數部分
    ivec3 camInt = ivec3(round(cameraPosition - rf_camFrac.xyz));
    vec3 org = vec3(o - camInt) - rf_camFrac.xyz;
    b_Origin = org;
    b_Addr = addr;
    b_Pos = org + corner;
    // 這個磚會不會碰到 Sodium 畫的圓柱（包圍盒離 Sodium 的鏡頭最近的點，外擴一格 + 一個區段的餘量）：會的話片段著色器每格都要檢查
    vec3 cutCam = vec3(u_CutCam.xyz - camInt) + u_CutFrac.xyz - rf_camFrac.xyz;
    vec3 bmin = org + lo * vs - cutCam, bmax = org + hi * vs - cutCam;
    vec3 nr = clamp(vec3(0.0), bmin, bmax);   // （near、far 是 frame.glsl 的巨集）
    float R = u_CutFrac.w + 18.0;
    b_Cut = u_CutFrac.w > 0.0 && dot(nr.xz, nr.xz) < R * R && abs(nr.y) < R ? 1.0 : 0.0;
    vec4 clip = gbufferProjection * (gbufferModelView * vec4(b_Pos, 1.0));
    clip.xy += rf_jitter.xy * clip.w;      // 這一幀的 TAA 抖動（和主要地形一樣）
    gl_Position = clip;
#ifdef REAL_VRS
    // 遠處一次著色給 2x2 個像素（和近處的體素磚同一個規則），自適應著色率超載時拉近
    {
        float focal = abs(gbufferProjection[1][1]) * rf_screen.y * 0.5 * (1.0 / 16.0);
        focal *= 1.0 - 0.45 * min(rf_weather2.z, 1.0) - 0.2 * max(rf_weather2.z - 1.0, 0.0);
        float dv = length(b_Pos);
        gl_PrimitiveShadingRateEXT = dv * 0.45 > focal ? (gl_ShadingRateFlag2VerticalPixelsEXT | gl_ShadingRateFlag2HorizontalPixelsEXT)
                                   : dv * 0.65 > focal ? gl_ShadingRateFlag2VerticalPixelsEXT : 0;
    }
#endif
}
