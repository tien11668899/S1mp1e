// S1mp1e Real — 在不透明幾何之後畫、前向打光進 HDR 場景的小東西：
//   WEATHER     雨和雪：被天空（和閃電）照亮的半透明條紋
//   GLINT       附魔光澤：加法的光澤
//   （預設）    粒子（含世界邊界）：天空光、方塊光和沒有陰影的方向光

#include "/lib/settings.glsl"
#include "/lib/common.glsl"
#include "/lib/uniforms.glsl"
#include "/lib/water.glsl"
#include "/lib/clouds.glsl"
#ifndef NETHER
#include "/lib/shadowing.glsl"
#endif
#include "/lib/atmosphere.glsl"
#include "/lib/lighting.glsl"

#ifdef VERTEX
out vec2 texcoord;
out vec2 lmcoord;
out vec4 glcolor;
out vec3 playerPos;
out vec3 vtxDirect;
void main() {
    vec4 viewPos = gl_ModelViewMatrix * gl_Vertex;
    gl_Position = gl_ProjectionMatrix * viewPos;
#ifdef TAA
    gl_Position.xy += vec2(taaJitterX, taaJitterY) * gl_Position.w;   // TAA：每幀偏移不到一個像素
#endif
    texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
    lmcoord = normalizeLightmap((gl_TextureMatrix[1] * gl_MultiTexCoord1).xy);
    glcolor = gl_Color;
    playerPos = (gbufferModelViewInverse * viewPos).xyz;
#if defined NETHER
    vtxDirect = vec3(0.0);
#elif defined END
    vtxDirect = END_LIGHT;
#else
    vtxDirect = directLightColor() * cloudShadow(playerPos + cameraPosition, normalize(mat3(gbufferModelViewInverse) * shadowLightPosition));
#endif
}
#endif

#ifdef FRAGMENT
uniform sampler2D gtexture;
in vec2 texcoord;
in vec2 lmcoord;
in vec4 glcolor;
in vec3 playerPos;
in vec3 vtxDirect;

/* RENDERTARGETS: 0 */
layout(location = 0) out vec4 outColor;

void main() {
    vec4 tex = texture(gtexture, texcoord) * glcolor;
    vec3 albedo = srgbToLinear(tex.rgb);
    const vec3 up = vec3(0.0, 1.0, 0.0);
#ifdef NETHER
    vec3 ambient = dimensionAmbient() * PI;
#else
    vec3 ambient = skyAmbient(up, lmcoord.y);
#endif
#if defined WEATHER
    if (tex.a < 0.01) discard;
    // 雨絲和雪花只是把周圍的光散射過來：用貼圖的亮度當反照率（雨是透明的水，不是藍色的）
    vec3 c = vec3(luminance(tex.rgb)) / PI * (ambient * 0.9 + blockLight(lmcoord.x) * 0.6 + lightningLight(playerPos, up));
    outColor = vec4(c, tex.a * 0.5);
#elif defined GLINT
    outColor = vec4(albedo * 0.6, tex.a);
#else
    if (tex.a < 0.02) discard;
    vec3 c = albedo / PI * (vtxDirect * 0.6 * smoothstep(0.55, 0.92, lmcoord.y) + ambient + blockLight(lmcoord.x) + lightningLight(playerPos, up));
    outColor = vec4(c, tex.a);
#endif
}
#endif
