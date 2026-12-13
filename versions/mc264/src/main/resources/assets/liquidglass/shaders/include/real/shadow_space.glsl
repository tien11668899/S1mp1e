// S1mp1e Real 渲染器 — 陰影貼圖的座標：以相機為原點的世界座標 → 光源空間（RealShadows 算好的矩陣）→ 徑向扭曲。
// 扭曲和光影包一樣：玩家附近的像素多、遠處少（貼圖中心一個像素約 0.014 格，邊緣約 0.094 格）。
// 深度：靠近光源 = 0；正交投影涵蓋光源方向前後各 256 格。RenderPearl 沒有硬體比較取樣，查表時自己比較深度。
#ifndef REAL_SHADOW_SPACE_GLSL
#define REAL_SHADOW_SPACE_GLSL

const int shadowMapResolution = 2048;
const float SHADOW_DEPTH_BLOCKS = 512.0;   // 深度 0..1 對應的格數（2 x 256）
const float SHADOW_DISTORT = 0.85;

float shadowDistortFactor(vec2 p) { return length(p) * SHADOW_DISTORT + (1.0 - SHADOW_DISTORT); }
vec2 distortShadow(vec2 p) { return p / shadowDistortFactor(p); }

// 以相機為原點的位置 → 陰影的（未扭曲）裁切座標；正交投影，w = 1
vec3 shadowClipPos(vec3 playerPos) { return (rf_shadowMVP * vec4(playerPos, 1.0)).xyz; }
// 位置沿某個方向推一點後的陰影裁切座標（矩陣是仿射的：推的那段只要乘線性部分）
vec3 shadowClipOffset(vec3 clip, vec3 offset) { return clip + mat3(rf_shadowMVP) * offset; }

// 裁切座標的 z → 存在深度貼圖裡的值（和光柵化時的規則一致）
float shadowDepthOf(float clipZ) {
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    return clipZ;
#else
    return clipZ * 0.5 + 0.5;
#endif
}

#endif
