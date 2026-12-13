#version 460
// S1mp1e Real — 實體的片段著色器：貼圖 × 頂點色 × ColorModulator（含受傷的覆蓋色）當成表面顏色，
// 用和地形同一套光照（lighting.glsl 的 shadeSurface、陰影貼圖）打光，寫出 HDR 輻射亮度。
// EMISSIVE（蜘蛛眼、終界使者眼、發光的皮膚層）自己發光；GLINT（附魔光澤）疊在上面。
#include <minecraft:dynamictransforms.glsl>
#ifdef GLINT
#include <minecraft:globals.glsl>
#endif
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#if !defined NETHER && !defined END
#define REAL_NO_SKY_LUT
#include <liquidglass:real/atmosphere.glsl>
#endif
#include <liquidglass:real/lighting.glsl>
#ifndef HAND_VERTEX
#include <liquidglass:real/light_volume.glsl>
#ifndef NETHER
#include <liquidglass:real/shadows.glsl>
#ifndef HAND_LDR
#include <liquidglass:real/entity_shadow.glsl>
#endif
#endif
#include <liquidglass:real/cloud_shadow.glsl>
#if !defined NETHER && !defined END
#include <liquidglass:real/water.glsl>
#endif
#endif
#ifdef HAND_LDR
// 第一人稱的手（RealPipelines.adaptHand）：畫在色調映射之後的 8 位元主畫面上，曝光（RealExposureUbo）與 AgX 自己做
#include <liquidglass:real/tonemap.glsl>
layout(std140) uniform RealExposureUbo { vec4 rf_exposure; };
#endif

uniform sampler2D Sampler0;
#ifdef DISSOLVE
uniform sampler2D DissolveMaskSampler;
#endif
#ifdef GLINT
uniform sampler2D GlintSampler;
uniform sampler2D RealExposure;
#endif

layout(location = 0) in vec4 v_Color;
layout(location = 1) in vec2 v_Uv;
layout(location = 2) in vec2 v_Light;
layout(location = 3) in vec3 v_Pos;
layout(location = 4) in vec3 v_Normal;
#ifndef NO_OVERLAY
layout(location = 5) in vec4 v_Overlay;
#endif
#ifdef GLINT
layout(location = 6) in vec2 v_GlintUv;
#endif
#ifdef HAND_VERTEX
layout(location = 7) in vec4 v_HandFront;   // 頂點算好的漫射光（每單位反照率的輻射亮度；entity.vsh）
layout(location = 8) in vec4 v_HandBack;
#elif defined HAND_LDR && !defined NETHER
layout(location = 7) in vec4 v_HandLight;   // 手：頂點算好的反彈光（xyz）與方向光的可見度（w）
#endif

layout(location = 0) out vec4 fragColor;
#ifdef ENTITY_EQ
// 生物深度預先 pass 的打光那一遍：深度已經寫好（比較 EQUAL、不寫深度），先測深度再跑片段——被擋住的、外套底下的身體、
// 羊毛裡面、後排的生物都不打光
layout(early_fragment_tests) in;
#endif

#if !defined HAND_LDR && !defined EMISSIVE
// 上一幀的畫面光照緩衝（gtao.fsh，半解析度；r 環境光遮蔽、g 當時的距離、b 雲影 × 遠景陰影、a 世界尺度的天空可見度）。
// 生物也畫進了那張半解析度的不透明畫面，所以有自己的環境光遮蔽；天空可見度是牠站的地方頭上被樹冠、屋頂擋掉多少——以前生物
// 不讀它，站在樹下、屋簷下的牛和玩家照樣收到整片天空的光，比周圍的地面亮，像貼上去的。和地形同一套檢查（距離對得上才算）
uniform sampler2D RealAO;
uniform sampler2D RealGI;   // a：方塊光陰影 × 圓形衰減（gtao.fsh）
// x 環境光遮蔽、y 天空可見度、z 1 = 有效（同一個表面）、w 雲影 × 遠景的螢幕空間陰影（有效時；無效 = -1：自己查雲影圖）
vec4 entityScreenLight(float d) {
    if (rf_noise.z < 0.5) return vec4(1.0, 1.0, 0.0, -1.0);
    vec4 a = textureLod(RealAO, gl_FragCoord.xy * rf_screen.zw, 0.0);
    float diff = abs(a.g - d);
    bool sameSurf = diff < 0.06 * d + 0.25;
#ifdef AB_NOENTSL   // 畫面 A/B：生物不讀畫面光照緩衝（以前）
    return vec4(1.0, 1.0, 0.0, -1.0);
#endif
    return vec4(sameSurf ? mix(1.0, a.r, rf_jitter.z) : 1.0, diff < 0.25 * d + 1.0 ? a.a : 1.0, sameSurf ? 1.0 : 0.0, sameSurf ? a.b : -1.0);
}
#endif

void main() {
    vec4 color = texture(Sampler0, v_Uv);
#ifdef ALPHA_CUTOUT
    if (color.a < ALPHA_CUTOUT) discard;
#endif
    vec4 vc = v_Color;
#ifdef DISSOLVE
    if (vc.a < texture(DissolveMaskSampler, v_Uv).a) discard;
    vc.a = 1.0;
#endif
#ifdef ENTITY_PREPASS
    // 只寫深度的那一遍：和上面一樣的 alpha 測試就夠了（顏色的寫入遮罩是 0）
    fragColor = vec4(0.0);
    return;
#endif
    color *= vc * ColorModulator;
#ifndef NO_OVERLAY
    color.rgb = mix(v_Overlay.rgb, color.rgb, v_Overlay.a);
#endif
    vec3 albedo = srgbToLinear(clamp(color.rgb, 0.0, 1.0));

#if defined EMISSIVE || (defined AB_ENTFLAT && !defined HAND_LDR)   // AB_ENTFLAT：效能探測，生物不打光（這個 pass 的底線）
    vec3 radiance = albedo * 6.0;
#elif defined HAND_VERTEX
    vec4 handE = gl_FrontFacing ? v_HandFront : v_HandBack;
    vec3 radiance = albedo * handE.rgb;
#if !defined NETHER && !defined END && !defined AB_OLDPURKINJE
    // 天然的光照到的那一份（handE.w）夜裡褪色，和地形、生物一樣（lighting.glsl 的 nightRod）
    radiance = mix(radiance, nightRod(radiance), handE.w);
#endif
    if (rf_heldLight.w >= 0.5) radiance += heldLightAt(v_Pos, gl_FrontFacing ? v_Normal : -v_Normal, vec3(0.0), albedo, 0.0, vec3(0.04));
#else
    vec3 n = normalize(v_Normal);
    if (!gl_FrontFacing) n = -n;
    vec2 lm = v_Light;
    // 彩色的方塊光（light_volume.glsl）：靈魂火把旁的生物照得青藍、紅石旁的照得紅
    if (lm.x > 0.07) g_blockLightColour = blockLightColourAt(v_Pos, n);   // 光照等級至少 1
#ifndef HAND_LDR
    vec4 slE = entityScreenLight(length(v_Pos));
    // 反彈光緩衝（gtao.fsh 的輸出 1，半解析度；生物也畫進了那張不透明畫面）：rgb = 反彈光、a = 方塊光陰影 × 圓形衰減。
    // 同一個表面時讀一次，方塊光陰影和反彈光共用
    vec4 giE = slE.z > 0.5 ? textureLod(RealGI, gl_FragCoord.xy * rf_screen.zw, 0.0) : vec4(-1.0);
    // 躲在柱子後面的生物不被火把照亮
    if (lm.x > 0.07 && slE.z > 0.5 && rf_camFrac.w > 0.5) g_blockShadow = giE.a;
#else
    vec4 slE = vec4(1.0, 1.0, 0.0, -1.0);   // 手不在那張不透明畫面裡（畫在世界之後）
#endif
#ifdef NETHER
    vec3 radiance = albedo / PI * (dimensionAmbientAt(v_Pos.y + cameraPosition.y, n, lm.x) * PI * slE.x + blockLight(lm.x) * (mix(1.0, slE.x, 0.7) * g_blockShadow)
                                   + nightVisionLight() * slE.x)
                  + heldLightAt(v_Pos, n, -normalize(v_Pos), albedo, 0.0, vec3(0.04));
#else
    vec3 l = rf_lightDir.xyz;
    vec3 v = -normalize(v_Pos);
    vec3 direct = vec3(0.0);
#ifdef HAND_LDR
    // 手：陰影、雲影、反彈光在頂點算好了（entity.vsh）
    if (dot(n, l) > 0.0) direct = directLightColor() * v_HandLight.w;
    vec3 bounce = v_HandLight.rgb * directLightColor();
#else
    bool shadows = rf_held.y > 0.5;
    vec2 rotCS = shadowRotationCS(gl_FragCoord.xy);
    // 雲影：畫面光照緩衝裡已經有這一點的（gtao.fsh 的 b：雲影 × 遠景的螢幕空間陰影，和地形一樣），同一個表面時直接用；
    // 對不上（剛露出來、跑得快）才自己查雲影圖（cloud_shadow.glsl）
    float cloudT = slE.w >= 0.0 ? slE.w : cloudShadowAt(v_Pos);
    if (dot(n, l) > 0.0) {
#ifdef AB_ENTNOSHADOW   // 效能探測：生物不查陰影貼圖
        vec3 vis = vec3(1.0);
#else
        vec3 vis = shadows ? shadowVisibilityTinted(v_Pos, n, rotCS) : vec3(smoothstep(0.80, 0.97, lm.y));
#endif
        // 別的生物（和自己身上突出的部分）投過來的影子（entity_shadow.glsl）；沿法線推一點避免自己擋自己
#ifdef AB_ENTNOES   // 效能探測：生物不查實體的影子圖
        float es = 1.0;
#else
        float es = entityShadow(v_Pos + n * 0.06, length(v_Pos));
#endif
        direct = directLightColor() * vis * (cloudT * es);   // 雲影、實體的影子
    }
    // 反彈光：和地形一樣，被直射光照到五成五以上的地方看不出來、不算；其餘讀 gtao.fsh 在半解析度算好的（同一個表面才用），
    // 對不上的才自己算（反射陰影圖兩次取樣）。AB_ENTBOUNCE = 以前每個像素都自己算
    vec3 bounce = vec3(0.0);
    if (shadows) {
#ifdef AB_ENTBOUNCE
        bounce = bounceLight(v_Pos, n, l, bounceRotationCS(rotCS)) * directLightColor() * cloudT;
#else
        float lit = dot(direct, vec3(1.0)) * directLightInvSum() * max(dot(n, l), 0.0);
        float giWeight = 1.0 - smoothstep(0.25, 0.55, lit);
        if (giWeight > 0.0) {
            vec3 b = giE.a >= 0.0 ? giE.rgb : bounceLight(v_Pos, n, l, bounceRotationCS(rotCS));
            bounce = b * directLightColor() * (cloudT * giWeight);
        }
#endif
    }
#endif
    // 鏡頭在水裡：水裡的魚、溺屍、自己的手照到的陽光穿過上方的水、帶著焦散，天空光換成水裡的散射光（water.glsl）
    float skyVisE = slE.y;   // 頭上被樹冠、屋頂擋掉多少天空（畫面光照緩衝）
#ifndef END
    if (isEyeInWater == 1) {
        vec3 waterAmb, leafNone = vec3(0.0);
        if (underwaterLight(v_Pos, n, lm.y, length(v_Pos) * rf_sky0.x, direct, bounce, leafNone, waterAmb)) {
            bounce += waterAmb;
            skyVisE = 0.0;
        }
    }
#endif
    // 淋雨的生物、玩家（Lagarde〈Water drop 3b〉）：毛皮、衣服吸水變暗一點，表面一層水膜（粗糙，用那個方向的天空照度平均）。
    // 晴天 wetness 是 0，整段不做
    float wetE = wetness * smoothstep(0.85, 0.97, lm.y);
    float smoothE = 0.0;
    vec3 skyReflE = vec3(0.0);
#ifndef END
    if (wetE > 0.01) {
        albedo *= 1.0 - 0.3 * wetE;
        smoothE = 0.5 * wetE;
        skyReflE = skyAmbient(reflect(-v, n), 1.0) / PI;
    }
#endif
    vec3 radiance = shadeSurface(albedo, n, v, l, direct, bounce, skyReflE, lm, slE.x, smoothE, vec3(0.04), false, v_Pos, skyVisE)
                  + heldLightAt(v_Pos, n, v, albedo, 0.0, vec3(0.04));
#if !defined AB_NOSHEEN && !defined HAND_LDR && !defined END
    // 毛皮、羊毛、布料的光澤（Charlie sheen：Estevez & Kulla 2017，α 0.5；Neubelt 的可見度項）：纖維在掠射角把光往前散，
    // 側光、逆光時生物的輪廓亮起一圈（黃昏逆光的羊、牛）。以前生物像一層霧面的紙（光滑度 0）。顏色 = 反照率的平方根 × 0.25。AB_NOSHEEN = 以前
    {
        float nlS = saturate(dot(n, l));
        if (nlS > 0.0 && max(direct.r, max(direct.g, direct.b)) > 0.0) {
            vec3 hS = normalize(v + l);
            float nhS = saturate(dot(n, hS)), nvS = max(dot(n, v), 1e-3);
            float dS = 4.0 * max(1.0 - nhS * nhS, 1e-4) * (0.5 / PI);   // (2 + 1/α) sin^(1/α)θh / 2π，α = 0.5
            float vS = 1.0 / (4.0 * (nlS + nvS - nlS * nvS));
            radiance += direct * (sqrt(albedo) * 0.25) * (dS * vS * nlS);
        }
    }
#endif
#endif
#endif

#ifdef GLINT
    // 附魔光澤：原版是加在螢幕上的顏色，換算成場景亮度（除以目前的曝光）再加
    vec4 g = GlintAlpha * texture(GlintSampler, v_GlintUv);
    float exposure = max(texelFetch(RealExposure, ivec2(0), 0).r, 1e-6);
    radiance += srgbToLinear(clamp(g.rgb * g.rgb, 0.0, 1.0)) / exposure;
    color.a = max(color.a, GlintAlpha);
#endif
#ifdef HAND_LDR
    // 手：和最後合成同一套——曝光、夜視（很暗時）、AgX（末地是 IterationT 的 ACES），8 位元的抖動
    vec3 c = max(radiance, vec3(0.0));
#ifdef END
    c = itAces(c * rf_exposure.x);
#else
    if (luminance(c) < PURKINJE_MAX_LUM) c = purkinje(c);
    c = agx(c * (rf_exposure.x * exp2(EXPOSURE_BIAS)));
#endif
    fragColor = vec4(c + (ign(gl_FragCoord.xy) - 0.5) / 255.0, color.a);
#else
    fragColor = vec4(radiance, color.a);
#endif
}
