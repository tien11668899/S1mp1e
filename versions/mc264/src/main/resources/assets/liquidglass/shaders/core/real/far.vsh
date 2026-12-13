#version 460
#ifdef REAL_VRS
#extension GL_EXT_fragment_shading_rate : require
#endif
// S1mp1e Real — 遠景地形（RealFar）的頂點著色器：種子預測的高度圖。每個頂點帶這一級的高度、坡度，和粗一級的高度、坡度；
// 依離鏡頭的距離平滑變成粗一級的表面（CDLOD），換級時形狀剛好一樣，不會跳動。座標以相機為原點。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>

layout(push_constant) uniform FarPush {
    vec4 u_Tile;       // xyz 磚塊左上角（相對相機；y = -相機高度），w 1 = 近的兩級（高度貼圖的範圍裡，可以切成方塊）
    vec4 u_Morph;      // x 過渡開始的距離，y 1/過渡的長度（0 = 不過渡）
};

layout(location = 0) in ivec4 Position;    // x、y·8、z、粗一級的 y·8（方塊）
layout(location = 1) in vec4 Color;        // sRGB 顏色；a = 樹林、建築、水（FarMesher）
layout(location = 2) in vec4 Slope;        // 坡度 x、z（自己）、x、z（粗一級），範圍 ±4（SNORM8）

layout(location = 0) out vec3 v_Pos;       // 以相機為原點的世界座標
layout(location = 1) out vec4 v_Color;
layout(location = 2) out vec3 v_Normal;
layout(location = 3) out vec2 v_Voxel;     // x 切成方塊的份量（近 1、遠 0），y 這裡的表面往下沉了幾格

void main() {
    float y0 = float(Position.y) * 0.125, y1 = float(Position.w) * 0.125;
    vec3 p = vec3(float(Position.x), y0, float(Position.z)) + u_Tile.xyz;
    float dist = length(p);
    float k = 0.0;
    if (u_Morph.y > 0.0) k = clamp((dist - u_Morph.x) * u_Morph.y, 0.0, 1.0);
    p.y += (y1 - y0) * k;
    // 載入範圍的外圈：和真正的地形重疊的地方沉下去一點（最裡面 6 格），不會從真地形裡冒出來
    float ring = clamp((rf_far.z - length(p.xz)) / rf_far.w, 0.0, 1.0);
    p.y -= 6.0 * ring;
    v_Pos = p;
    vec2 g = mix(Slope.xy, Slope.zw, k) * 4.0;
    v_Normal = normalize(vec3(-g.x, 1.0, -g.y));
    v_Color = Color;
    float vox = u_Tile.w > 0.5 && rf_far2.z > 0.0 ? 1.0 - smoothstep(rf_far2.z * 0.66, rf_far2.z, dist) : 0.0;
    v_Voxel = vec2(vox, 6.0 * ring);
    vec4 clip = gbufferProjection * (gbufferModelView * vec4(p, 1.0));
    clip.xy += rf_jitter.xy * clip.w;      // 這一幀的 TAA 抖動（和主要地形一樣）
    gl_Position = clip;
#ifdef REAL_VRS
    // 遠景的顏色變化很慢：一次著色給 2x2 個像素（幾何邊緣照舊逐像素）。切成方塊的地方有一格一格的邊：最近的逐像素、中間左右兩個一組
    int full2 = gl_ShadingRateFlag2VerticalPixelsEXT | gl_ShadingRateFlag2HorizontalPixelsEXT;
    // 自適應著色率（rf_weather2.z）：顯示卡跟不上時粗著色的距離拉近（1 以上的超載段放寬得慢，和 terrain.vsh 一樣）
    float dq = dist / (1.0 - 0.45 * min(rf_weather2.z, 1.0) - 0.2 * max(rf_weather2.z - 1.0, 0.0));
    gl_PrimitiveShadingRateEXT = vox > 0.5 ? (dq < 300.0 ? 0 : dq < 560.0 ? gl_ShadingRateFlag2HorizontalPixelsEXT : full2)
                               : (dq > 450.0 ? full2 : gl_ShadingRateFlag2VerticalPixelsEXT);
#endif
}
