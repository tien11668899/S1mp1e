#version 460
// S1mp1e Real — 實體的陰影貼圖（Real.drawEntityShadows）：原版的實體管線（core/entity）換成這個（RealPipelines.entityShadow），
// 從光源方向把生物、玩家、盔甲架、掉落物、箱子這些再畫一次，只寫深度。鏡頭附近 ±32 格、1024²，每幀重畫（會動的東西）。
// 不是實體著色器的（光束、終界門、線條…）用 SHADOW_SKIP：什麼都不畫——頂點丟到裁切範圍外，也不讀任何頂點屬性，
// 哪種頂點格式都能套。
#ifndef SHADOW_SKIP
#include <minecraft:dynamictransforms.glsl>
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>

layout(location = 0) in vec3 Position;
layout(location = 2) in vec2 UV0;
#ifdef ALPHA_CUTOUT
layout(location = 0) out vec2 v_Uv;
#endif
#endif

void main() {
#ifdef SHADOW_SKIP
    gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
#else
    // 實體的頂點經過模型視圖矩陣到視角空間；換回以相機為原點的世界座標，再用實體陰影的矩陣（frame.glsl 的 rf_entShadow）
    vec3 p = viewToPlayer((ModelViewMat * vec4(Position, 1.0)).xyz);
    gl_Position = rf_entShadow * vec4(p, 1.0);
#ifdef ALPHA_CUTOUT
#ifdef APPLY_TEXTURE_MATRIX
    v_Uv = (TextureMat * vec4(UV0, 0.0, 1.0)).xy;
#else
    v_Uv = UV0;
#endif
#endif
#endif
}
