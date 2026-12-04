// S1mp1e Real — 半透明方塊（gbuffers_water、gbuffers_hand_water）。
// 水只把水面資料（法線、旗標＋天空光）寫進 colortex3：折射、吸收、菲涅耳反射和太陽閃光由 final 逐像素算。
// 玻璃、冰、史萊姆塊等在這裡前向打光（柔和陰影、天空光、方塊光、天空的菲涅耳反射）。

#include "/lib/settings.glsl"
#include "/lib/common.glsl"
#include "/lib/uniforms.glsl"
#include "/lib/buffers.glsl"
#include "/lib/water.glsl"
#include "/lib/clouds.glsl"
#ifndef NETHER
#include "/lib/shadowing.glsl"
#endif
#include "/lib/atmosphere.glsl"
#include "/lib/lighting.glsl"

#ifdef VERTEX
in vec4 mc_Entity;
out vec2 texcoord;
out vec2 lmcoord;
out vec4 glcolor;
out vec3 normalW;
out vec3 playerPos;
#ifndef NETHER
out vec4 shadowPos;
out vec3 vtxDirect;
flat out vec3 lightDirW;
#endif
flat out int blockId;

void main() {
    vec4 viewPos = gl_ModelViewMatrix * gl_Vertex;
    gl_Position = gl_ProjectionMatrix * viewPos;
#ifdef TAA
    gl_Position.xy += vec2(taaJitterX, taaJitterY) * gl_Position.w;   // TAA：每幀偏移不到一個像素
#endif
    texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
    lmcoord = normalizeLightmap((gl_TextureMatrix[1] * gl_MultiTexCoord1).xy);
    glcolor = gl_Color;
    vec3 nW = mat3(gbufferModelViewInverse) * normalize(gl_NormalMatrix * gl_Normal);
    normalW = nW;
    vec3 pp = (gbufferModelViewInverse * viewPos).xyz;
    playerPos = pp;
    blockId = int(mc_Entity.x);
#ifndef NETHER
    vec3 l = normalize(mat3(gbufferModelViewInverse) * shadowLightPosition);
    lightDirW = l;
    shadowPos = shadowPrepare(pp, nW, false);
#ifdef END
    vtxDirect = END_LIGHT;
#else
    vtxDirect = directLightColor() * cloudShadow(pp + cameraPosition, l);
#endif
#endif
}
#endif

#ifdef FRAGMENT
uniform sampler2D gtexture;
in vec2 texcoord;
in vec2 lmcoord;
in vec4 glcolor;
in vec3 normalW;
in vec3 playerPos;
#ifndef NETHER
in vec4 shadowPos;
in vec3 vtxDirect;
flat in vec3 lightDirW;
#endif
flat in int blockId;

/* RENDERTARGETS: 0,3 */
layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outWater;

void main() {
    vec3 n = normalize(normalW);
    if (!gl_FrontFacing) n = -n;
    if (blockId == ID_WATER) {
        vec3 wn = n;
#ifdef WATER_WAVES
        if (abs(n.y) > 0.5) {
            vec2 wp = playerPos.xz + cameraPosition.xz;
            // 一個像素涵蓋多寬的水面：比波長的幾分之一還寬時，那道波就淡掉
            float foot = length(playerPos) * pixelAngle() / max(abs(normalize(playerPos).y), 0.04);
            wn = waterNormal(wp, frameTimeCounter, saturate(WAVE_LEN / (foot * 5.0) - 0.25));
            vec2 rip = rainRipple(wp, frameTimeCounter) * (rainStrength * smoothstep(0.85, 0.97, lmcoord.y));
            wn = normalize(wn + vec3(rip.x, 0.0, rip.y));
            if (n.y < 0.0) wn = -wn;   // 從下面看的同一個水面
        }
#endif
        // 顏色寫 alpha 0：保留後面的場景（光學由 final 做）；水面資料用 alpha 1 寫入，蓋掉原本的內容，
        // 而玻璃（下面寫 alpha 0）不會動到它
        outColor = vec4(0.0);
        outWater = vec4(encodeNormal(wn), 0.5 + 0.5 * lmcoord.y, 1.0);
        return;
    }

    vec4 tex = texture(gtexture, texcoord) * glcolor;
    if (tex.a < 0.01) discard;
    vec3 albedo = srgbToLinear(tex.rgb);
    outWater = vec4(0.0);
    if (blockId == ID_EMISSIVE) {   // 地獄傳送門：自己發光
        outColor = vec4(albedo * 6.0, tex.a);
        return;
    }
#ifdef NETHER
    outColor = vec4(albedo / PI * (dimensionAmbient() * PI + blockLight(lmcoord.x)), tex.a);
#else
    vec3 l = lightDirW;
    vec3 v = -normalize(playerPos);
    vec3 direct = dot(n, l) > 0.0 ? vtxDirect * shadowLight(shadowPos, playerPos + cameraPosition, shadowRotation()) : vec3(0.0);
    vec3 c = shadeSurface(albedo, n, v, l, direct, vec3(0.0), vec3(0.0), lmcoord, 1.0, 0.9, 0.04, false, playerPos);
    // 玻璃依菲涅耳反射天空（F0 = 0.04）；斜看時反射讓玻璃更不透明
    vec3 r = reflect(-v, n);
    r = normalize(vec3(r.x, max(r.y, 0.02), r.z));
#ifdef END
    vec3 refl = skyReflection(r);
#else
    vec3 refl = skyLut(r, normalize(mat3(gbufferModelViewInverse) * sunPosition)) * pow(lmcoord.y, 2.6);
#endif
    float F = fresnelSchlick(saturate(dot(n, v)), 0.04);
    float a = mix(tex.a, 1.0, F);
    outColor = vec4((c * tex.a * (1.0 - F) + refl * F) / max(a, 0.001), a);
#endif
}
#endif
