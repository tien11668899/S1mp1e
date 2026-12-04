// S1mp1e Real — 陰影貼圖：從太陽、月亮（末地：吸積盤）的方向畫一次世界。
//   深度          → 誰擋住了光（shadowtex1 只有不透明物；shadowtex0 另外含玻璃與水面）
//   shadowcolor0  → 被光照到的表面是什麼顏色（反彈光：紅牆旁的地板會染紅）
//   shadowcolor1  → 光穿過的半透明層：染色玻璃的透光色；a = 0 表示水面（水下的吸收與焦散）
// 草和花不進陰影貼圖：細細的葉片讓大部分光透過，每叢草下一塊硬影子看起來像髒污，也省下草原大部分的幾何。

#include "/lib/settings.glsl"
#include "/lib/common.glsl"
#include "/lib/uniforms.glsl"
#include "/lib/water.glsl"
#include "/lib/shadowing.glsl"
#include "/lib/wind.glsl"

#ifdef VERTEX
in vec4 mc_Entity;
in vec2 mc_midTexCoord;
out vec2 texcoord;
out vec3 tint;
flat out int blockId;

void main() {
    texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
    tint = gl_Color.rgb;
    blockId = int(mc_Entity.x);
    if (blockId == ID_PLANTS || blockId == ID_PLANTS_TALL_TOP) { gl_Position = vec4(2.0, 2.0, 2.0, 1.0); return; }
    vec4 viewPos = gl_ModelViewMatrix * gl_Vertex;
#ifdef WAVING_PLANTS
    if (blockId == ID_LEAVES) {   // 樹葉的擺動和主畫面完全一樣，影子跟著動
        vec3 playerPos = (shadowModelViewInverse * viewPos).xyz;
        playerPos += windOffset(playerPos + cameraPosition, 0.035);
        viewPos = shadowModelView * vec4(playerPos, 1.0);
    }
#endif
    vec4 clip = gl_ProjectionMatrix * viewPos;
    gl_Position = vec4(distortShadow(clip.xyz), clip.w);
}
#endif

#ifdef FRAGMENT
uniform sampler2D gtexture;
in vec2 texcoord;
in vec3 tint;
flat in int blockId;

/* RENDERTARGETS: 0,1 */
layout(location = 0) out vec4 outFlux;
layout(location = 1) out vec4 outLayer;

void main() {
    if (blockId == ID_WATER) {
        // 水面：幾乎不漫反射；標記起來，讓水下的表面知道頭上有多深的水
        outFlux = vec4(0.10, 0.14, 0.16, 1.0);
        outLayer = vec4(1.0, 1.0, 1.0, 0.0);
        return;
    }
    vec4 tex = texture(gtexture, texcoord);
    if (tex.a < 0.1) discard;
    vec3 base = tex.rgb * tint;
    if (tex.a < 0.96) {
        // 半透明（染色玻璃、冰）：透過去的光帶上它的顏色，顏色越濃擋掉越多
        outFlux = vec4(base * 0.5, 1.0);
        outLayer = vec4(mix(vec3(1.0), base, saturate(tex.a * 1.4)) * (1.0 - 0.25 * tex.a), 1.0);
        return;
    }
    outFlux = vec4(base, 1.0);   // sRGB 值，讀的時候平方回線性
    outLayer = vec4(1.0);
}
#endif
