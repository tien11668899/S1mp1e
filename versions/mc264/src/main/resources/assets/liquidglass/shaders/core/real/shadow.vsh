#version 460
// S1mp1e Real — 陰影貼圖：從光源方向再畫一次 Sodium 的地形網格（頂點解碼和地形著色器一樣）。
// 寫深度與「從光源看到的表面顏色」（反彈光用；半透明的染色玻璃、冰寫它的透光色，讓穿過去的陽光染上顏色）。
// 草和花不進陰影貼圖（細細的葉片讓大部分光透過，每叢草下一塊硬影子看起來像髒污，也省下草原大部分的幾何）；
// 樹葉的擺動和主畫面完全一樣，影子跟著動。水面不進（水下的光在水的著色裡處理）。
#include <sodium:chunk_vertex.glsl>
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/shadow_space.glsl>
#include <liquidglass:real/wind.glsl>

layout(push_constant) uniform RealSodiumPush {
    vec3 u_RegionOffset;
    int u_CurrentTime;
    uint u_RegionID;
};

layout(location = 0) out vec2 v_TexCoord;
layout(location = 1) out vec3 v_Color;
layout(location = 2) flat out float v_Lod;   // 取樣的 mip 層：合併過的面（TerrainMerge）取整張貼圖的平均（第 4 層 = 1x1）
layout(location = 3) flat out vec2 v_TexFlat; // 合併過的面：貼圖中央從帶頭頂點拿（共用頂點時其他角是別的面的）

void main() {
    _vert_init();
    int blockClass = int(_material_params >> 3u);
    v_TexCoord = _vert_tex_diffuse_coord;   // 不需要 Sodium 的貼圖邊界內縮
    v_TexFlat = v_TexCoord;
    v_Color = _vert_color.rgb;
#if !defined REAL_SHADOW_CUTOUT && !defined REAL_SHADOW_TRANSLUCENT
    // 合併過的實心面的貼圖座標是貼圖正中央的常數（terrain.fsh 照世界座標鋪）：陰影貼圖的表面顏色（反彈光用）取整張的平均
    v_Lod = (_material_params & 7u) != 1u ? 4.0 : 0.0;
#else
    v_Lod = 0.0;
#endif
    if (blockClass == CLASS_PLANTS || blockClass == CLASS_TALL_TOP || blockClass == CLASS_WATER || blockClass >= CLASS_WATER_FLOW) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);   // 丟到裁切範圍外
        return;
    }
    uvec3 rel = (uvec3(_draw_id) >> uvec3(5u, 0u, 2u)) & uvec3(7u, 3u, 7u);
    vec3 position = _vert_position + u_RegionOffset + vec3(rel) * 16.0;
    if (blockClass == CLASS_LEAVES) position += windOffset(position + cameraPosition, 0.035);
    vec3 sc = shadowClipPos(position);
    gl_Position = vec4(distortShadow(sc.xy), sc.z, 1.0);
}
