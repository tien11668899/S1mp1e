#version 460
#extension GL_EXT_mesh_shader : require
#ifndef REAL_MESH_NOBALLOT
#extension GL_KHR_shader_subgroup_ballot : require
#endif
#if defined REAL_VRS && defined REAL_MESH_RATE
#extension GL_EXT_fragment_shading_rate : require
#endif
// S1mp1e Real — 實心地形的網格著色器（RealMesh；換掉 terrain.vsh 那一側，片段著色器照舊是 terrain.fsh）。
// 檔名是 .vsh 是因為 RenderPearl 只認頂點、片段兩種；Java 那邊（RealMeshCompilerMixin）把這個檔案編成網格著色器。
//
// 一個工作群組 32 個執行緒、一個執行緒一個四邊形：讀 6 個索引找出四個角（IndexedOpaque 的 0,1,2,0,2,3 或一般的 0,1,2,2,3,0：
// 第一個三角形是 a,b,c，第二個三角形裡不是 a、c 的那個是 d），讀四個角的頂點、轉到裁切空間；整個在畫面外的四邊形丟掉
// （不寫輸出、不進光柵化），留下的照順序擠在一起輸出（subgroup ballot：前面留下幾個，自己就排第幾），每個四邊形 4 個頂點、
// 兩個三角形 a,b,c / a,c,d（帶頭頂點都是 a，和 IndexedOpaque 一樣：flat 的類別、貼圖中央從 a 拿）。
//
// Sodium 的繪製指令（每個區塊連續的一段索引）在 RealMeshDraws（Java 的 RealMesh.draw）：第 0 格 x = 指令數，第 i 格（i ≥ 1）
// = (firstIndex, 四邊形數, vertexOffset, 這條指令的第一個工作群組)；工作群組二分搜尋自己屬於哪一條。
#include <sodium:globals.glsl>
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/wind.glsl>

layout(local_size_x = 32) in;
layout(triangles, max_vertices = 128, max_primitives = 64) out;

layout(push_constant) uniform RealSodiumPush {
    vec3 u_RegionOffset;
    int u_CurrentTime;
    uint u_RegionID;
};

uniform usamplerBuffer RealMeshVerts;   // 區域的頂點緩衝：CompactChunkVertex，一個頂點 5 個 uint
uniform usamplerBuffer RealMeshIdx;     // 區域的索引緩衝（u32，以區塊第一個頂點為 0）
uniform usamplerBuffer RealMeshDraws;   // 這個區域的繪製指令（見上）

layout(location = 0) out vec4 v_Color[];
layout(location = 1) out vec2 v_TexCoord[];
layout(location = 2) out vec2 v_Light[];
layout(location = 3) out vec3 v_Pos[];
layout(location = 4) flat out int v_Class[];
layout(location = 5) flat out vec2 v_TexFlat[];

// 一個角：頂點的 5 個 uint（位置的高 10 位 ×3、低 10 位 ×3、顏色 RGBA8、貼圖座標 2 × u16、方塊光 / 天空光 / 材質 / 區塊編號）
struct Corner {
    vec3 pos;      // 以相機為原點的世界座標
    vec4 clip;
    uint color, tex, light;
};

Corner corner(uint v) {
    int b = int(v * 5u);
    uint hi = texelFetch(RealMeshVerts, b).x, lo = texelFetch(RealMeshVerts, b + 1).x;
    Corner c;
    c.color = texelFetch(RealMeshVerts, b + 2).x;
    c.tex = texelFetch(RealMeshVerts, b + 3).x;
    c.light = texelFetch(RealMeshVerts, b + 4).x;
    // Sodium 的 _deinterleave_u20x3：每軸 20 位元定點，1/32768 格（32 格 / 2^20），0 = -8 格
    uvec3 p = (((uvec3(hi) >> uvec3(0u, 10u, 20u)) & 0x3FFu) << 10u) | ((uvec3(lo) >> uvec3(0u, 10u, 20u)) & 0x3FFu);
    // 區域裡的第幾個區塊（打包方式見 Sodium 的 LocalSectionIndex）
    uvec3 rel = (uvec3(c.light >> 24u) >> uvec3(5u, 0u, 2u)) & uvec3(7u, 3u, 7u);
    c.pos = vec3(p) * (32.0 / 1048576.0) - 8.0 + u_RegionOffset + vec3(rel) * 16.0;
#ifdef SODIUM_CAMERA_OFFSET
    c.pos -= u_CameraOffset;   // Sodium 0.9.3：相機的小數位移另外放（見 terrain.vsh）
#endif
    return c;
}

vec2 texCoord(uint t) {
    uvec2 a = uvec2(t & 0xFFFFu, t >> 16u);
    vec2 bias = mix(vec2(-1.0), vec2(1.0), bvec2(a >> 15u));
    return bias * u_TexCoordShrink + vec2(a & 0x7FFFu) * (1.0 / 32768.0);
}

vec2 texBias(uint t) {
    return mix(vec2(-1.0), vec2(1.0), bvec2(uvec2(t & 0xFFFFu, t >> 16u) >> 15u));
}

// 擺動（同 terrain.vsh）：每個角照自己的距離，64 到 96 格之間淡掉，之外不算
void windMove(inout vec3 p, float amp) {
    if (amp <= 0.0) return;
    float d2 = dot(p, p);
    if (d2 < 96.0 * 96.0) p += windOffset(p + cameraPosition, amp * (1.0 - smoothstep(64.0, 96.0, sqrt(d2))));
}

void main() {
    uint wg = gl_WorkGroupID.x, lane = gl_LocalInvocationIndex;
    // 最後一條「第一個工作群組 ≤ wg」的指令（四邊形數是 0 的指令和下一條同一個起點，會被跳過）
    int lo = 1, hi = int(texelFetch(RealMeshDraws, 0).x);
    while (lo < hi) {
        int mid = (lo + hi + 1) >> 1;
        if (texelFetch(RealMeshDraws, mid).w <= wg) lo = mid; else hi = mid - 1;
    }
    uvec4 cmd = texelFetch(RealMeshDraws, lo);
    uint quad = (wg - cmd.w) * 32u + lane;
    bool live = quad < cmd.y;

    Corner c0, c1, c2, c3;
    int cls = 0;
    if (live) {
        int f = int(cmd.x + quad * 6u);
        uint i0 = texelFetch(RealMeshIdx, f).x, i1 = texelFetch(RealMeshIdx, f + 1).x, i2 = texelFetch(RealMeshIdx, f + 2).x;
        uint i3 = texelFetch(RealMeshIdx, f + 3).x, i4 = texelFetch(RealMeshIdx, f + 4).x, i5 = texelFetch(RealMeshIdx, f + 5).x;
        uint i6 = (i3 != i0 && i3 != i2) ? i3 : (i4 != i0 && i4 != i2) ? i4 : i5;
        c0 = corner(cmd.z + i0);
        c1 = corner(cmd.z + i1);
        c2 = corner(cmd.z + i2);
        c3 = corner(cmd.z + i6);
        // 方塊類別從帶頭頂點（a）拿；擺動照每個角自己的貼圖偏移（植物上面那兩個角才動）。實心 pass 只有「快速」樹葉會擺
        uint mat = (c0.light >> 16u) & 0xFFu;
        cls = int(mat >> 3u);
        if (cls == CLASS_LEAVES || cls == CLASS_PLANTS || cls == CLASS_TALL_TOP) {
            windMove(c0.pos, windAmplitude(cls, texBias(c0.tex)));
            windMove(c1.pos, windAmplitude(cls, texBias(c1.tex)));
            windMove(c2.pos, windAmplitude(cls, texBias(c2.tex)));
            windMove(c3.pos, windAmplitude(cls, texBias(c3.tex)));
        }
        // 先乘模型視圖再乘投影（和 terrain.vsh 同一個算式，深度一模一樣）
        c0.clip = u_ProjectionMatrix * (u_ModelViewMatrix * vec4(c0.pos, 1.0));
        c1.clip = u_ProjectionMatrix * (u_ModelViewMatrix * vec4(c1.pos, 1.0));
        c2.clip = u_ProjectionMatrix * (u_ModelViewMatrix * vec4(c2.pos, 1.0));
        c3.clip = u_ProjectionMatrix * (u_ModelViewMatrix * vec4(c3.pos, 1.0));
#ifndef AB_MESHNOCULL
        // 視錐剔除：四個角都在同一個裁切平面外（齊次座標裡的半空間，相機後面的點也成立）。Sodium 只照整個區塊剔除，
        // 畫面邊上的區塊有一大半在外面
        vec4 xs = vec4(c0.clip.x, c1.clip.x, c2.clip.x, c3.clip.x), ys = vec4(c0.clip.y, c1.clip.y, c2.clip.y, c3.clip.y);
        vec4 ws = vec4(c0.clip.w, c1.clip.w, c2.clip.w, c3.clip.w);
        if (all(lessThan(xs, -ws)) || all(greaterThan(xs, ws)) || all(lessThan(ys, -ws)) || all(greaterThan(ys, ws))
                || all(lessThanEqual(ws, vec4(0.0)))) live = false;
#endif
    }

#ifdef REAL_MESH_NOBALLOT
    // 顯示卡的網格著色器不支援 subgroup ballot：不擠，每個執行緒固定兩個三角形，丟掉的標成剔除
    uint slot = lane;
    SetMeshOutputsEXT(128u, 64u);
    if (!live) {
        gl_PrimitiveTriangleIndicesEXT[lane * 2u] = uvec3(0u);
        gl_PrimitiveTriangleIndicesEXT[lane * 2u + 1u] = uvec3(0u);
        gl_MeshPrimitivesEXT[lane * 2u].gl_CullPrimitiveEXT = true;
        gl_MeshPrimitivesEXT[lane * 2u + 1u].gl_CullPrimitiveEXT = true;
        return;
    }
    gl_MeshPrimitivesEXT[lane * 2u].gl_CullPrimitiveEXT = false;
    gl_MeshPrimitivesEXT[lane * 2u + 1u].gl_CullPrimitiveEXT = false;
#else
    uvec4 keep = subgroupBallot(live);
    uint kept = subgroupBallotBitCount(keep);
    uint slot = subgroupBallotExclusiveBitCount(keep);
    SetMeshOutputsEXT(kept * 4u, kept * 2u);
    if (!live) return;
#endif

    uint v0 = slot * 4u, p0 = slot * 2u;
    gl_MeshVerticesEXT[v0].gl_Position = c0.clip;
    gl_MeshVerticesEXT[v0 + 1u].gl_Position = c1.clip;
    gl_MeshVerticesEXT[v0 + 2u].gl_Position = c2.clip;
    gl_MeshVerticesEXT[v0 + 3u].gl_Position = c3.clip;
    v_Pos[v0] = c0.pos;
    v_Pos[v0 + 1u] = c1.pos;
    v_Pos[v0 + 2u] = c2.pos;
    v_Pos[v0 + 3u] = c3.pos;
    v_Color[v0] = unpackUnorm4x8(c0.color);
    v_Color[v0 + 1u] = unpackUnorm4x8(c1.color);
    v_Color[v0 + 2u] = unpackUnorm4x8(c2.color);
    v_Color[v0 + 3u] = unpackUnorm4x8(c3.color);
    vec2 t0 = texCoord(c0.tex);
    v_TexCoord[v0] = t0;
    v_TexCoord[v0 + 1u] = texCoord(c1.tex);
    v_TexCoord[v0 + 2u] = texCoord(c2.tex);
    v_TexCoord[v0 + 3u] = texCoord(c3.tex);
    v_Light[v0] = vec2(c0.light & 0xFFu, (c0.light >> 8u) & 0xFFu) * (1.0 / 256.0);
    v_Light[v0 + 1u] = vec2(c1.light & 0xFFu, (c1.light >> 8u) & 0xFFu) * (1.0 / 256.0);
    v_Light[v0 + 2u] = vec2(c2.light & 0xFFu, (c2.light >> 8u) & 0xFFu) * (1.0 / 256.0);
    v_Light[v0 + 3u] = vec2(c3.light & 0xFFu, (c3.light >> 8u) & 0xFFu) * (1.0 / 256.0);
    // flat：類別（第 5..7 位放合併過的面的鋪法，見 terrain.vsh）、貼圖中央，只有帶頭頂點 a 的會被用到；四個角寫一樣的
    uint mlo = (c0.light >> 16u) & 7u;
    int vc = cls | (mlo != 1u ? int(mlo == 0u ? 1u : mlo) << 5 : 0);
    v_Class[v0] = vc;
    v_Class[v0 + 1u] = vc;
    v_Class[v0 + 2u] = vc;
    v_Class[v0 + 3u] = vc;
    v_TexFlat[v0] = t0;
    v_TexFlat[v0 + 1u] = t0;
    v_TexFlat[v0 + 2u] = t0;
    v_TexFlat[v0 + 3u] = t0;
    gl_PrimitiveTriangleIndicesEXT[p0] = uvec3(v0, v0 + 1u, v0 + 2u);
    gl_PrimitiveTriangleIndicesEXT[p0 + 1u] = uvec3(v0, v0 + 2u, v0 + 3u);
#if defined REAL_VRS && defined REAL_MESH_RATE
    // 可變著色率（同 terrain.vsh 的實心那一支）：照帶頭頂點的距離，遠處一次著色 2x1 / 2x2
    {
        float focal = abs(gbufferProjection[1][1]) * rf_screen.y * 0.5 * (1.0 / 16.0);
        focal *= 1.0 - 0.45 * min(rf_weather2.z, 1.0) - 0.2 * max(rf_weather2.z - 1.0, 0.0);
        float dv = sqrt(dot(c0.pos, c0.pos));
        int rate = dv * 0.45 > focal ? (gl_ShadingRateFlag2VerticalPixelsEXT | gl_ShadingRateFlag2HorizontalPixelsEXT)
                 : dv * 0.65 > focal ? gl_ShadingRateFlag2VerticalPixelsEXT : 0;
        gl_MeshPrimitivesEXT[p0].gl_PrimitiveShadingRateEXT = rate;
        gl_MeshPrimitivesEXT[p0 + 1u].gl_PrimitiveShadingRateEXT = rate;
    }
#endif
}
