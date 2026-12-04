// S1mp1e Real — 不透明幾何的前向著色：地形、實體、方塊實體、手、自發光、線條。
// 每個片段在畫的當下就算完整光照，直接寫出 HDR 顏色（沒有 G-buffer：被擋住的片段在深度測試時就被丟掉）。
// 頂點負責低頻的東西：陰影座標、雲影、反彈光（色彩溢出）；片段負責陰影取樣與反射模型。
// 變體：TERRAIN（加 SOLID_TERRAIN = 不透明層，不做 alpha 測試）、ENTITIES、HAND、BLOCK_ENTITIES、
//       DAMAGED（破壞裂痕）、BASIC（無貼圖）、LINE（方塊外框）、EYES（蜘蛛眼、信標光柱）、LIGHTNING（閃電）

#include "/lib/settings.glsl"
#include "/lib/common.glsl"
#include "/lib/uniforms.glsl"
#include "/lib/buffers.glsl"
#include "/lib/water.glsl"
#include "/lib/clouds.glsl"
#ifndef NETHER
#include "/lib/shadowing.glsl"
#endif
#if !defined NETHER && !defined END
#include "/lib/atmosphere.glsl"
#endif
#include "/lib/lighting.glsl"
#include "/lib/wind.glsl"

#ifdef VERTEX
#ifdef TERRAIN
in vec4 mc_Entity;
in vec2 mc_midTexCoord;
#endif
#ifdef NORMAL_MAPPING
in vec4 at_tangent;
out vec4 tangentW;
#endif
out vec2 texcoord;
out vec2 lmcoord;
out vec4 glcolor;
out vec3 normalW;
out vec3 playerPos;
#ifndef NETHER
out vec4 shadowPos;        // 未扭曲、含法線偏移的陰影座標與距離
out vec3 vtxDirect;        // 方向光的照度（已乘雲影）
out vec3 vtxBounce;        // 反彈光的照度
flat out vec3 lightDirW;
#endif
flat out int blockId;

void main() {
    texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
    lmcoord = normalizeLightmap((gl_TextureMatrix[1] * gl_MultiTexCoord1).xy);
    glcolor = gl_Color;
    vec4 viewPos = gl_ModelViewMatrix * gl_Vertex;
    vec3 pp = (gbufferModelViewInverse * viewPos).xyz;
#ifdef TERRAIN
    blockId = int(mc_Entity.x);
#ifdef WAVING_PLANTS
    if (blockId == ID_LEAVES || blockId == ID_PLANTS || blockId == ID_PLANTS_TALL_TOP) {
        bool top = texcoord.y < mc_midTexCoord.y;
        float amp = blockId == ID_LEAVES ? 0.035 : (blockId == ID_PLANTS_TALL_TOP || top ? 0.075 : 0.0);
        pp += windOffset(pp + cameraPosition, amp);
        viewPos = gbufferModelView * vec4(pp, 1.0);
    }
#endif
#else
    blockId = 0;
#endif
    gl_Position = gl_ProjectionMatrix * viewPos;
#ifdef TAA
    gl_Position.xy += vec2(taaJitterX, taaJitterY) * gl_Position.w;   // TAA：每幀偏移不到一個像素
#endif
    playerPos = pp;
    vec3 nW = mat3(gbufferModelViewInverse) * normalize(gl_NormalMatrix * gl_Normal);
    normalW = nW;
#ifdef NORMAL_MAPPING
    tangentW = vec4(mat3(gbufferModelViewInverse) * normalize(gl_NormalMatrix * at_tangent.xyz), at_tangent.w);
#endif
#ifndef NETHER
    vec3 l = normalize(mat3(gbufferModelViewInverse) * shadowLightPosition);
    lightDirW = l;
    bool soft = blockId == ID_PLANTS || blockId == ID_PLANTS_TALL_TOP || blockId == ID_LEAVES;
#ifdef HAND
    shadowPos = shadowPrepare(l * 0.6, l, false);   // 手在玩家自己會投影的身體裡：改取頭部外側那一點的光
#else
    shadowPos = shadowPrepare(pp, soft ? l : nW, soft);
#endif
#ifdef END
    vtxDirect = END_LIGHT;
#else
    vtxDirect = directLightColor() * cloudShadow(pp + cameraPosition, l);
#endif
    vtxBounce = vec3(0.0);
#ifdef GI_BOUNCE
#ifdef TERRAIN
    // 反彈光是低頻的，一個方塊面四個頂點就夠；只算附近的（遠處交給天空光）
    float d = length(pp);
    if (d < 56.0) vtxBounce = bounceLight(pp, soft ? vec3(0.0, 1.0, 0.0) : nW, l) * vtxDirect * (1.0 - smoothstep(44.0, 56.0, d));
#endif
#endif
#endif
}
#endif

#ifdef FRAGMENT
uniform sampler2D gtexture;
#ifdef NORMAL_MAPPING
uniform sampler2D normals;
in vec4 tangentW;
#endif
#ifdef SPECULAR_MAPPING
uniform sampler2D specular;
#endif
in vec2 texcoord;
in vec2 lmcoord;
in vec4 glcolor;
in vec3 normalW;
in vec3 playerPos;
#ifndef NETHER
in vec4 shadowPos;
in vec3 vtxDirect;
in vec3 vtxBounce;
flat in vec3 lightDirW;
#endif
flat in int blockId;

#ifdef HAND
/* RENDERTARGETS: 0,3 */
layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outMark;
#else
/* RENDERTARGETS: 0 */
layout(location = 0) out vec4 outColor;
#endif

void main() {
#ifdef HAND
    outMark = vec4(0.0, 0.0, 0.125, 1.0);   // 手持物件的標記（TAA 用）
#endif
#if defined BASIC || defined LINE || defined LIGHTNING
    vec4 tex = vec4(1.0);
#else
    vec4 tex = texture(gtexture, texcoord);
#endif
#ifdef DAMAGED
    outColor = tex;   // 破壞裂痕：原版的乘法混合，不另外打光
    return;
#endif
#ifdef TERRAIN
    float alpha = tex.a;              // separateAo：glcolor.a 是頂點 AO，rgb 是生態域色調
    float ao = glcolor.a;
#else
    float alpha = tex.a * glcolor.a;
    float ao = 1.0;
#endif
#ifndef SOLID_TERRAIN
    if (alpha < 0.1) discard;
#endif
#ifdef LINE
    outColor = vec4(0.0, 0.0, 0.0, alpha);   // 方塊外框：黑色，照原版的透明度
    return;
#endif
    vec3 albedo = srgbToLinear(tex.rgb * glcolor.rgb);
#ifdef ENTITIES
    albedo = mix(albedo, srgbToLinear(entityColor.rgb), entityColor.a);   // 受傷閃紅、苦力怕閃白
#endif
#ifdef EYES
#ifdef LIGHTNING
    outColor = vec4(vec3(0.80, 0.86, 1.0) * 60.0, alpha);   // 閃電：極亮的放電通道
#else
    outColor = vec4(albedo * 6.0, alpha);                   // 蜘蛛眼、終界使者眼、信標光柱：自己發光
#endif
    return;
#endif
#ifdef PROF_UNLIT   // 只在效能剖析版
    outColor = vec4(albedo, alpha);
    return;
#endif

    // ---- 法線
    vec3 n = normalize(normalW);
    if (!gl_FrontFacing) n = -n;
    bool foliage = false;
#ifdef TERRAIN
    if (blockId == ID_LEAVES) foliage = true;
    if (blockId == ID_PLANTS || blockId == ID_PLANTS_TALL_TOP) { foliage = true; n = vec3(0.0, 1.0, 0.0); }   // 交叉面片：照地面的方式打光
#endif
#ifdef NORMAL_MAPPING
#if defined TERRAIN || defined ENTITIES || defined BLOCK_ENTITIES || defined HAND
    if (!foliage || blockId == ID_LEAVES) {
        vec4 nm = texture(normals, texcoord);
        if (nm.x + nm.y > 0.001) {
            vec2 xy = nm.xy * 2.0 - 1.0;
            vec3 tn = vec3(xy, sqrt(max(0.0, 1.0 - dot(xy, xy))));
            vec3 t = normalize(tangentW.xyz - n * dot(n, tangentW.xyz));
            vec3 b = cross(n, t) * (tangentW.w < 0.0 ? -1.0 : 1.0);
            n = normalize(mat3(t, b, n) * tn);
            ao *= mix(1.0, nm.z, 0.6);   // labPBR 材質 AO
        }
    }
#endif
#endif

    // ---- 材質
    float smoothness = 0.0, f0 = 0.04, emission = 0.0, emissionGain = 14.0;
#ifdef SPECULAR_MAPPING
#if defined TERRAIN || defined ENTITIES || defined BLOCK_ENTITIES || defined HAND
    vec4 sp = texture(specular, texcoord);
    smoothness = sp.r;
    if (sp.g > 0.0) f0 = sp.g < 229.5 / 255.0 ? sp.g : 0.9;   // 230..255 = 金屬（以高 F0 處理）
    if (sp.a > 0.0 && sp.a < 254.5 / 255.0) emission = sp.a * 255.0 / 254.0;
#endif
#endif
#ifdef TERRAIN
    if (blockId == ID_EMISSIVE || blockId == ID_LAVA) { emission = 1.0; emissionGain = 9.0; }
    if (blockId == ID_EMISSIVE_PART || blockId == ID_EMISSIVE_RED) {
        // 火把火焰、燈籠玻璃、熔爐的火：只有亮的像素發光（依亮度，所以南瓜燈的橘色外皮不會亮）；
        // 紅石和岩漿塊的發光部位是飽和色，改看最亮的色版
        float e = blockId == ID_EMISSIVE_PART ? smoothstep(0.5, 0.85, luminance(tex.rgb))
                                              : smoothstep(0.62, 0.92, max(tex.r, max(tex.g, tex.b)));
        emission = max(emission, e);
    }
#ifndef NETHER
    // 下雨：露天、朝上的面變濕——水膜讓表面變暗、變光滑；地面低窪處（由噪聲決定）積成水坑，雨滴在上面打出漣漪
    float wet = wetness * smoothstep(0.85, 0.97, lmcoord.y) * saturate(n.y);
    if (wet > 0.001 && emission < 0.001) {
        vec2 wp = playerPos.xz + cameraPosition.xz;
        float puddle = smoothstep(0.66, 0.80, textureLod(noise2d, wp / 23.0, 0.0).r + 0.28 * wet) * wet;
        albedo *= mix(1.0, 0.60, wet);
        smoothness = max(smoothness, mix(0.60, 1.0, puddle) * wet);
        f0 = max(f0, 0.02);
        if (puddle > 0.4) {
            vec2 rip = rainRipple(wp, frameTimeCounter) * rainStrength;
            n = normalize(mix(n, vec3(rip.x, 1.0, rip.y), puddle));
        }
    }
#endif
#endif

    // ---- 光照
    vec2 lm = lmcoord;
    // 手上拿著光源時，照亮周圍的方式和放在地上一樣（每格少一級）
    float held = float(max(heldBlockLightValue, heldBlockLightValue2));
    if (held > 0.0) lm.x = max(lm.x, saturate((held - length(playerPos) - 0.5) / 15.0));
#ifdef NETHER
    vec3 color = albedo / PI * (dimensionAmbient() * PI * ao + blockLight(lm.x) * mix(1.0, ao, 0.7));
#else
    vec3 l = lightDirW;
    vec3 v = -normalize(playerPos);
    vec3 direct = vec3(0.0);
    if (dot(n, l) > 0.0 || foliage) direct = vtxDirect * shadowLight(shadowPos, playerPos + cameraPosition, shadowRotation());
    vec3 skyRefl = vec3(0.0);
    if (smoothness > 0.3) {
#ifdef END
        skyRefl = skyReflection(reflect(-v, n));
#else
        skyRefl = skyLut(reflect(-v, n), normalize(mat3(gbufferModelViewInverse) * sunPosition));
#endif
    }
    vec3 color = shadeSurface(albedo, n, v, l, direct, vtxBounce, skyRefl, lm, ao, smoothness, f0, foliage, playerPos);
#endif
    // 光源本身：依貼圖亮度發光（螢石、岩漿、火把亮的部分）
    color += albedo * emission * emissionGain;
#if DEBUG_VIEW == 1
#ifndef NETHER
    color = vtxBounce * ao / PI;   // 開發用：只看反彈光（不乘表面顏色）
#endif
#endif
    outColor = vec4(color, alpha);
}
#endif
