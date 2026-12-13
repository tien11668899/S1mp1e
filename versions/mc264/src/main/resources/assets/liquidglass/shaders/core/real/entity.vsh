#version 460
#if defined ENTITY_EQ && defined REAL_VRS
#extension GL_EXT_fragment_shading_rate : require
#endif
// S1mp1e Real — 實體（生物、玩家、盔甲架、大部分方塊實體）的頂點著色器。只用在渲染器接手時的 HDR 管線複本
// （RealPipelines.adapt 把原版 core/entity 換成這個）；輸入、uniform 和原版的實體著色器一樣，各種 #define 也照原版的意思。
// 原版在頂點算的兩盞固定方向光不要了：光照在片段裡用我們的太陽、天空光、方塊光和陰影貼圖算。
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
// 生物的深度預先 pass（RealPipelines.entityPrepass）：只寫深度的那一遍（ENTITY_PREPASS）和打光的那一遍（ENTITY_EQ，深度 EQUAL）
// 用同一個頂點著色器，但片段用到的輸出不同，驅動程式可能把兩邊的頂點程式最佳化成不一樣——位置要算得一模一樣，不然相等比較會漏
invariant gl_Position;
#ifdef HAND_VERTEX
// 第一人稱的手（鏡頭不在水裡）：整個漫射的光在頂點算好（手只有幾百個頂點；手在 4K 畫面上佔一大片，逐像素打光要 0.05 ms）。
// 正面、背面各一份（薄片兩面都看得到），片段照 gl_FrontFacing 挑
#include <liquidglass:real/common.glsl>
#if !defined NETHER && !defined END
#define REAL_NO_SKY_LUT
#include <liquidglass:real/atmosphere.glsl>
#endif
#include <liquidglass:real/lighting.glsl>
#include <liquidglass:real/light_volume.glsl>
#ifndef NETHER
#include <liquidglass:real/shadows.glsl>
#endif
#include <liquidglass:real/cloud_shadow.glsl>
layout(location = 7) out vec4 v_HandFront;   // 每單位反照率的輻射亮度；w = 其中天然的光（日月、天空、反彈）佔的比例（夜裡褪色那份）
layout(location = 8) out vec4 v_HandBack;
#elif defined HAND_LDR && !defined NETHER
// 第一人稱的手：陰影、雲影、反彈光在頂點算（手只有幾百個頂點；手在 4K 畫面上佔一大片，每個像素算的話要 0.12 ms）
#include <liquidglass:real/common.glsl>
#include <liquidglass:real/shadows.glsl>
#include <liquidglass:real/cloud_shadow.glsl>
layout(location = 7) out vec4 v_HandLight;   // xyz 反彈光的照度係數、w 方向光的可見度（陰影 × 雲影）
#endif

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV1;
layout(location = 4) in ivec2 UV2;
layout(location = 5) in vec3 Normal;
#ifdef GLINT_SPECIAL
layout(location = 6) in vec2 UV3;   // 物品的特殊附魔光澤
#endif

#ifndef NO_OVERLAY
uniform sampler2D Sampler1;   // 受傷閃紅、苦力怕閃白的覆蓋色
#endif

layout(location = 0) out vec4 v_Color;
layout(location = 1) out vec2 v_Uv;
layout(location = 2) out vec2 v_Light;      // 方塊光、天空光 0..1
layout(location = 3) out vec3 v_Pos;        // 以相機為原點的世界座標
layout(location = 4) out vec3 v_Normal;     // 世界方向（原版的實體法線就是世界空間）
#ifndef NO_OVERLAY
layout(location = 5) out vec4 v_Overlay;
#endif
#ifdef GLINT
layout(location = 6) out vec2 v_GlintUv;
#endif

void main() {
    vec4 viewPos = ModelViewMat * vec4(Position, 1.0);
    gl_Position = ProjMat * viewPos;
#if defined ENTITY_EQ && defined REAL_VRS
    // 生物深度預先 pass 的打光那一遍（RealVrs kind 1）：遠一點的生物一次著色給 2x2 / 1x2 個像素——生物的貼圖約 45 個貼圖像素一格，
    // 16 格外一個貼圖像素已經不到一個螢幕像素（內部解析度、110° 視野），10 格外不到一個半；輪廓和透明度在第一遍逐像素決定好了
    {
        // 自適應著色率的壓力（rf_weather2.z，最多 1.5）：顯示卡跟不上時距離拉近（16 / 10 格 → 9 / 6 格）
        float dEnt = length(viewPos.xyz) / (1.0 - 0.3 * clamp(rf_weather2.z, 0.0, 1.5));
        gl_PrimitiveShadingRateEXT = dEnt > 16.0 ? (gl_ShadingRateFlag2VerticalPixelsEXT | gl_ShadingRateFlag2HorizontalPixelsEXT)
                                   : dEnt > 10.0 ? gl_ShadingRateFlag2VerticalPixelsEXT : 0;
    }
#endif
    v_Pos = viewToPlayer(viewPos.xyz);
    v_Normal = Normal;
    v_Color = Color;
    v_Uv = UV0;
#ifdef APPLY_TEXTURE_MATRIX
    v_Uv = (TextureMat * vec4(UV0, 0.0, 1.0)).xy;
#endif
#ifdef GLINT_SPECIAL
    v_GlintUv = (TextureMat * vec4(UV3, 0.0, 1.0)).xy;
#elif defined GLINT
    v_GlintUv = (TextureMat * vec4(UV0, 0.0, 1.0)).xy;
#endif
    v_Light = clamp(vec2(UV2) / 240.0, 0.0, 1.0);
#ifndef NO_OVERLAY
    v_Overlay = texelFetch(Sampler1, UV1, 0);
#endif
#ifdef HAND_VERTEX
    vec3 hn = normalize(v_Normal);
    if (v_Light.x > 0.07) g_blockLightColour = blockLightColourAt(v_Pos, hn);
    vec3 hb = (v_Light.x > 0.07 ? blockLight(v_Light.x) : vec3(0.0)) + nightVisionLight();
#ifdef NETHER
    v_HandFront = vec4((dimensionAmbientAt(v_Pos.y + cameraPosition.y, hn, v_Light.x) * PI + hb) / PI, 0.0);
    v_HandBack = vec4((dimensionAmbientAt(v_Pos.y + cameraPosition.y, -hn, v_Light.x) * PI + hb) / PI, 0.0);
#else
    bool hs = rf_held.y > 0.5;
    vec3 hl = rf_lightDir.xyz, hd = directLightColor();
    float hnl = dot(hn, hl);
    // 陰影、雲影：朝光的那一面照得到多少（兩面用同一個值：手很薄）
    float hv = (hs ? shadowVisibilityFast(v_Pos, hnl >= 0.0 ? hn : -hn) : smoothstep(0.80, 0.97, v_Light.y)) * cloudShadowAt(v_Pos);
    vec3 hbF = vec3(0.0), hbB = vec3(0.0);
    if (hs) {
        hbF = bounceLight(v_Pos, hn, hl, vec2(1.0, 0.0)) * hd;
        hbB = bounceLight(v_Pos, -hn, hl, vec2(1.0, 0.0)) * hd;
    }
    vec3 hc = hb + lightningLight(v_Pos, hn);
    float hw = 1.0 - 0.3 * wetness * smoothstep(0.85, 0.97, v_Light.y);   // 淋雨：吸水變暗一點
    vec3 natF = hd * (max(hnl, 0.0) * hv) + skyAmbient(hn, v_Light.y) + hbF;
    vec3 natB = hd * (max(-hnl, 0.0) * hv) + skyAmbient(-hn, v_Light.y) + hbB;
    float lumC = luminance(hc);
    v_HandFront = vec4((natF + hc) * (hw / PI), luminance(natF) / max(luminance(natF) + lumC, 1e-9));
    v_HandBack = vec4((natB + hc) * (hw / PI), luminance(natB) / max(luminance(natB) + lumC, 1e-9));
#endif
#elif defined HAND_LDR && !defined NETHER
    bool shadows = rf_held.y > 0.5;
    float sunVis = shadows ? shadowVisibilityFast(v_Pos, v_Normal) : smoothstep(0.80, 0.97, v_Light.y);
    vec3 b = shadows ? bounceLight(v_Pos, v_Normal, rf_lightDir.xyz, vec2(1.0, 0.0)) : vec3(0.0);
    v_HandLight = vec4(b, sunVis * cloudShadowAt(v_Pos));
#endif
}
