// S1mp1e Real 渲染器 — 查陰影：依光源角大小的接觸硬化軟陰影（PCSS），和光影包 shadowing.glsl 的 shadowLight 同一套作法。
// RenderPearl 的取樣器沒有深度比較模式，所以每個取樣點用 textureGather 拿 2x2 個深度、自己比較、再雙線性內插
// （效果等於硬體 PCF）。沒有任何遮擋物的像素（陽光下的大部分畫面）只花四次 gather 就結束。
#ifndef REAL_SHADOWS_GLSL
#define REAL_SHADOWS_GLSL

#include <liquidglass:real/shadow_space.glsl>

uniform sampler2D shadowtex1;   // 不透明物的深度

// 取樣圖樣每個像素、每一幀隨機旋轉（shadowRotation），雜訊交給 TAA 平均：每幀 2 次、TAA 累積十幾幀就有平滑的半影
// （太陽的半影本來就很窄，大部分只有一兩個陰影像素寬）。2026-11-30 同一場 A/B：3 → 2 次（加上 GI 4 → 2）快 1.7%，
// 靜止畫面看不出差別
const int SHADOW_TAPS = 2;

// 每個像素、每一幀不同的旋轉角（交錯梯度雜訊加上黃金比例的時間位移；時間位移 Java 算好放在 rf_noise.x）
float shadowRotation(vec2 fragCoord) {
    return fract(ign(fragCoord) + rf_noise.x) * TAU;
}
// 同上，直接給 (cos, sin)：一個像素算一次（sin、cos 是特殊函數），反彈光要的另一個角度用固定的旋轉從它轉過去（rotateCS）
vec2 shadowRotationCS(vec2 fragCoord) {
    float a = shadowRotation(fragCoord);
    return vec2(cos(a), sin(a));
}
vec2 rotateCS(vec2 cs, float c, float s) { return vec2(cs.x * c - cs.y * s, cs.y * c + cs.x * s); }
// 反彈光的取樣圖樣比陰影的多轉 1.7 弧度（兩者的雜訊才不會疊在一起）
vec2 bounceRotationCS(vec2 cs) { return rotateCS(cs, -0.12884449, 0.99166481); }
#ifdef END
const float LIGHT_ANGULAR_RADIUS = 0.07;   // 吸積盤是一大片面光源：影子很柔
const float PENUMBRA_MAX = 22.0;
#else
const float LIGHT_ANGULAR_RADIUS = SUN_ANGULAR_RADIUS;
const float PENUMBRA_MAX = 9.0;
#endif

// 一個取樣點的雙線性 PCF：2x2 個深度各自比較（比接收點更靠近光源 = 被擋住），再照位置內插
float shadowPcf(vec2 uv, float zr) {
    vec2 st = uv * float(shadowMapResolution) - 0.5;
    vec2 f = fract(st);
    vec4 d = textureGather(shadowtex1, (floor(st) + 1.0) / float(shadowMapResolution), 0);
    vec4 lit = step(vec4(zr), d);
    // textureGather 的順序：x (i0,j1)、y (i1,j1)、z (i1,j0)、w (i0,j0)
    return mix(mix(lit.w, lit.z, f.x), mix(lit.x, lit.y, f.x), f.y);
}

// 兩點的 Vogel 圓盤（vogelDisk(0, 2)、vogelDisk(1, 2)）寫成常數：迴圈萬一沒被展開，每個像素就要多做好幾個 sqrt、sin、cos
const vec2 VOGEL2_0 = vec2(0.5, 0.0), VOGEL2_1 = vec2(-0.63858, 0.58499);

// 一個點在陰影貼圖上的位置（沿法線推出約一個半陰影像素——加上一點隨距離增加的量——表面才不會擋到自己）、比較用的深度、
// 那裡一個陰影像素有幾格寬。回傳 false = 在陰影距離或貼圖之外（照得到）
bool shadowLookup(vec3 playerPos, vec3 n, float dist, out vec2 uv, out float zr, out float worldTexel) {
    uv = vec2(0.0);
    zr = 0.0;
    worldTexel = 1.0;
    if (dist > shadowDistance) return false;
    vec3 sc0 = shadowClipPos(playerPos);
    worldTexel = 2.0 * shadowDistance / float(shadowMapResolution) * shadowDistortFactor(sc0.xy);
    vec3 sc = shadowClipOffset(sc0, n * (worldTexel * 1.6 + 0.004 * dist));
    uv = distortShadow(sc.xy) * 0.5 + 0.5;
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) return false;
    zr = shadowDepthOf(sc.z) - 0.00002;
    return true;
}

// 接觸硬化的軟陰影：先找遮擋物（兩次 gather，接收點和光源之間那些東西的平均深度），沒有就是照得到；
// 半影寬度 = 遮擋物到接收面的距離 × 光源的張角（平均深度、換成陰影像素合成一個除法），再做兩點 PCF
float shadowSoft(vec2 uv, float zr, float worldTexel, vec2 cs) {
    const float texel = 1.0 / float(shadowMapResolution);
    mat2 R = mat2(cs.x, cs.y, -cs.y, cs.x);
#ifndef AB_SHADOWPCSS   // AB_SHADOWPCSS：效能 / 畫面 A/B，以前兩次 + 兩次的版本
    // 每幀各一次：找遮擋物一次 gather（每幀旋轉的位置，半徑 3 個陰影像素）、有遮擋物時 PCF 一次 gather；
    // 圓盤上的其他位置交給 TAA 累積（原生 4K 下兩次 + 兩次的版本，地形光是查陰影就 0.225 ms；這樣省 0.048 ms，
    // 日落的長影子同一場 A/B 看不出差別）
    vec4 db = textureGather(shadowtex1, uv + R * VOGEL2_0 * (texel * 3.0), 0);
    vec4 hb = step(db, vec4(zr - 1e-6));
    float hits1 = dot(hb, vec4(1.0));
    if (hits1 < 0.5) return 1.0;
    float radius1 = clamp((zr * hits1 - dot(db, hb)) * (SHADOW_DEPTH_BLOCKS * 2.0 * LIGHT_ANGULAR_RADIUS) / (hits1 * worldTexel), 0.75, PENUMBRA_MAX) * texel;
    return shadowPcf(uv + R * VOGEL2_1 * radius1, zr);
#endif
    vec4 d0 = textureGather(shadowtex1, uv + R * VOGEL2_0 * (texel * 4.0), 0);
    vec4 d1 = textureGather(shadowtex1, uv + R * VOGEL2_1 * (texel * 4.0), 0);
    vec4 h0 = step(d0, vec4(zr - 1e-6)), h1 = step(d1, vec4(zr - 1e-6));
    float hits = dot(h0 + h1, vec4(1.0));
    if (hits < 0.5) return 1.0;
    float bsum = dot(d0, h0) + dot(d1, h1);
    float radius = clamp((zr * hits - bsum) * (SHADOW_DEPTH_BLOCKS * 2.0 * LIGHT_ANGULAR_RADIUS) / (hits * worldTexel), 0.75, PENUMBRA_MAX) * texel;
    return 0.5 * (shadowPcf(uv + R * VOGEL2_0 * radius, zr) + shadowPcf(uv + R * VOGEL2_1 * radius, zr));
}

// 方向光的可見度 0..1。playerPos：以相機為原點；n：幾何法線（世界）；cs：取樣圖樣旋轉角的 (cos, sin)（沒有 TAA 時 (1, 0)）
float shadowVisibility(vec3 playerPos, vec3 n, vec2 cs) {
    float dist = length(playerPos);
    vec2 uv;
    float zr, worldTexel;
    if (!shadowLookup(playerPos, n, dist, uv, zr, worldTexel)) return 1.0;
    // 接近陰影距離邊緣時淡出，不留一條硬線
    return mix(shadowSoft(uv, zr, worldTexel, cs), 1.0, smoothstep(shadowDistance * 0.8, shadowDistance, dist));
}
float shadowVisibility(vec3 playerPos, vec3 n, float rot) { return shadowVisibility(playerPos, n, vec2(cos(rot), sin(rot))); }

// 便宜的版本（水面用）：中心一點的雙線性比較，沒有軟陰影
float shadowVisibilityFast(vec3 playerPos, vec3 n) {
    float dist = length(playerPos);
    if (dist > shadowDistance) return 1.0;
    vec3 sc0 = shadowClipPos(playerPos);
    float worldTexel = 2.0 * shadowDistance / float(shadowMapResolution) * shadowDistortFactor(sc0.xy);
    vec3 sc = shadowClipOffset(sc0, n * (worldTexel * 1.6 + 0.004 * dist));
    vec2 uv = distortShadow(sc.xy) * 0.5 + 0.5;
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) return 1.0;
    return mix(shadowPcf(uv, shadowDepthOf(sc.z) - 0.00002), 1.0, smoothstep(shadowDistance * 0.8, shadowDistance, dist));
}

// 葉子、草用的版本：同上，再加上光穿過了多厚的東西才到這裡（擋住它的那幾個陰影深度的平均 → 遮擋物到這一點的距離，格）。
// 逆光的樹冠裡，背光那一面被同一塊葉子的正面「擋住」，陰影貼圖說看不到太陽——但葉子本來就透光（terrain.fsh 照厚度衰減）
float shadowVisibilityLeaf(vec3 playerPos, vec3 n, out float thick) {
    thick = 0.0;
    float dist = length(playerPos);
    if (dist > shadowDistance) return 1.0;
    vec3 sc0 = shadowClipPos(playerPos);
    float worldTexel = 2.0 * shadowDistance / float(shadowMapResolution) * shadowDistortFactor(sc0.xy);
    vec3 sc = shadowClipOffset(sc0, n * (worldTexel * 1.6 + 0.004 * dist));
    vec2 uv = distortShadow(sc.xy) * 0.5 + 0.5;
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) return 1.0;
    float zr = shadowDepthOf(sc.z) - 0.00002;
    vec2 st = uv * float(shadowMapResolution) - 0.5;
    vec2 f = fract(st);
    vec4 d = textureGather(shadowtex1, (floor(st) + 1.0) / float(shadowMapResolution), 0);
    vec4 lit = step(vec4(zr), d);
    float vis = mix(mix(lit.w, lit.z, f.x), mix(lit.x, lit.y, f.x), f.y);
    float hits = 4.0 - dot(lit, vec4(1.0));
    if (hits > 0.5) thick = max(zr - dot(d, 1.0 - lit) / hits, 0.0) * SHADOW_DEPTH_BLOCKS;
    return mix(vis, 1.0, smoothstep(shadowDistance * 0.8, shadowDistance, dist));
}

uniform sampler2D shadowcolor0;   // 從光源看到的表面顏色（sRGB；a = 1 不透明，a = 0.5 半透明、rgb 是透光色）
uniform sampler2D RealRsm;        // 反射陰影圖 128²（不扭曲，每格 1.5 格見方）：rgb 平均反照率（線性），a 平均深度（1 = 沒有東西）

// 染色玻璃：光路上最前面的東西是半透明的時候，被它「擋住」的那部分光其實透了過去，帶著它的顏色。
// vis：shadowVisibility 的結果。只看取樣中心那個陰影像素（半影裡的顏色交給 TAA 平均）
vec3 shadowTint(vec3 playerPos, vec3 n, float vis) {
    if (vis > 0.999) return vec3(1.0);
    float dist = length(playerPos);
    vec3 sc0 = shadowClipPos(playerPos);
    float worldTexel = 2.0 * shadowDistance / float(shadowMapResolution) * shadowDistortFactor(sc0.xy);
    vec3 sc = shadowClipOffset(sc0, n * (worldTexel * 1.6 + 0.004 * dist));
    vec4 f = textureLod(shadowcolor0, distortShadow(sc.xy) * 0.5 + 0.5, 0.0);
    if (f.a < 0.25 || f.a > 0.75) return vec3(vis);
    return vec3(vis) + (1.0 - vis) * srgbToLinear(f.rgb);
}

// 可見度與染色玻璃的顏色一起算（shadowVisibility + shadowTint 的合併版）：用同一個陰影貼圖位置，
// 不必把距離、位置、扭曲整個再算一次
vec3 shadowVisibilityTinted(vec3 playerPos, vec3 n, vec2 cs) {
    float dist = length(playerPos);
    vec2 uv;
    float zr, worldTexel;
    if (!shadowLookup(playerPos, n, dist, uv, zr, worldTexel)) return vec3(1.0);
    float vis = mix(shadowSoft(uv, zr, worldTexel, cs), 1.0, smoothstep(shadowDistance * 0.8, shadowDistance, dist));
    if (vis > 0.999) return vec3(1.0);
    vec4 f = textureLod(shadowcolor0, uv, 0.0);
    if (f.a < 0.25 || f.a > 0.75) return vec3(vis);
    return vec3(vis) + (1.0 - vis) * srgbToLinear(f.rgb);
}

// 陰影的裁切座標（未扭曲）→ 以相機為原點的世界座標：Java 算好的反矩陣（以前每次三個除法）
vec3 shadowClipToPlayer(vec3 clip) { return (rf_shadowInv * vec4(clip, 1.0)).xyz; }
float shadowClipZOf(float depth) {
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    return depth;
#else
    return depth * 2.0 - 1.0;
#endif
}

// 一次反彈（反射陰影圖，Dachsbacher 2005；光影包 shadowing.glsl 的 bounceLight）：陰影貼圖裡的每一格都是一小片被光照亮的
// 表面，當成小面光源，加總它們照到 playerPos（法線 n）的光：紅牆邊的地板泛紅、陽光照亮的地面把屋簷下打亮。
// 每個取樣讀反射陰影圖（雙線性：好幾格見方的一塊表面的平均），取樣圖樣每個像素、每幀旋轉，剩下的雜訊交給 TAA。
// 回傳值乘上方向光的照度就是反彈來的照度。只在陰影距離內（貼圖之外沒有資料），在距離的六到八成五之間淡出。
const int GI_SAMPLES = 2;   // 反彈光本來就很柔：每幀 2 個、旋轉後交給 TAA 累積

// 反彈光的一個取樣：反射陰影圖上 sxy 那一小塊被照亮的表面照到 playerPos（法線 n）的光（還沒乘面積權重）
vec3 bounceSample(vec2 sxy, vec3 playerPos, vec3 n, vec3 l) {
    vec2 uv = sxy * 0.5 + 0.5;   // 反射陰影圖沒有扭曲
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) return vec3(0.0);
    vec4 rsm = textureLod(RealRsm, uv, 0.0);
    if (rsm.a > 0.9999) return vec3(0.0);
    vec3 v = shadowClipToPlayer(vec3(sxy, shadowClipZOf(rsm.a))) - playerPos;
    float id = inversesqrt(dot(v, v) + 1e-4);
    vec3 dir = v * id;
    // 接收面的餘弦 × 發光面的餘弦（發光面朝著光源，取它對接收方向的投影）／距離平方。一個取樣代表半徑五格的一片（圓盤對一點的形狀因子
    // r² / (d² + r²)）：很近的取樣最多蓋滿半個天空，不會一個樣本就是周圍的十幾倍（背光的牆上一粒粒亮點）
    return rsm.rgb * (max(dot(n, dir), 0.0) * max(dot(l, -dir) * 0.6 + 0.4, 0.0) * (1.3 / (dot(v, v) + 12.0)));
}

vec3 bounceLight(vec3 playerPos, vec3 n, vec3 l, vec2 cs) {
    float dist = length(playerPos);
    if (dist > shadowDistance * 0.85) return vec3(0.0);
    const float R = 7.0;   // 取樣半徑（格，在垂直光線的平面上）
    vec3 c = shadowClipPos(playerPos + n * 0.3);
    float reach = R * shadowProjection[0][0];
    mat2 Rm = mat2(cs.x, cs.y, -cs.y, cs.x);
    vec3 sum = bounceSample(c.xy + Rm * VOGEL2_0 * reach, playerPos, n, l) + bounceSample(c.xy + Rm * VOGEL2_1 * reach, playerPos, n, l);
    // π R² / N 的面積權重 × 1/π（朗伯）
    return sum * (R * R / float(GI_SAMPLES)) * (1.0 - smoothstep(shadowDistance * 0.6, shadowDistance * 0.85, dist));
}
// 同上，兩個取樣的半徑也錯開（圓盤上均勻）：rj 每個像素、每幀不同的 0..1。固定在兩圈上取樣的話，取樣圈和亮暗交界對上時
// 會排成一條條斜紋（gtao.fsh 用這個）
vec3 bounceLightJ(vec3 playerPos, vec3 n, vec3 l, vec2 cs, float rj) {
    float dist = length(playerPos);
    if (dist > shadowDistance * 0.85) return vec3(0.0);
    const float R = 7.0;
    vec3 c = shadowClipPos(playerPos + n * 0.3);
    float reach = R * shadowProjection[0][0];
    vec2 a = cs * (sqrt(rj * 0.5) * reach);
    vec2 b = vec2(-cs.y, cs.x) * (-sqrt(0.5 + rj * 0.5) * reach);
    vec3 sum = bounceSample(c.xy + a, playerPos, n, l) + bounceSample(c.xy + vec2(b.x * 0.737 - b.y * 0.676, b.x * 0.676 + b.y * 0.737), playerPos, n, l);
    return sum * (R * R / float(GI_SAMPLES)) * (1.0 - smoothstep(shadowDistance * 0.6, shadowDistance * 0.85, dist));
}
vec3 bounceLight(vec3 playerPos, vec3 n, vec3 l, float rot) { return bounceLight(playerPos, n, l, vec2(cos(rot), sin(rot))); }

#endif
