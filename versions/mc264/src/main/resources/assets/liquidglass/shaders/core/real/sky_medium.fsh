#version 460
// S1mp1e Real — 雲與霧的 pass 之後（半解析度，和雲同一個大小；輪替時只在算雲霧的那幀做）：
//   天空方向的視線介質（finalize.glsl 的 skyMedium：遠方的海面、雲、地面霧、近處的霧都只和方向有關）：rgb = Y、a = X，
//   最後合成的天空像素只要「天空 × X + Y」一次取樣。雲讀四個錯開四分之一格的雙線性取樣（[1, 6, 1] / 8）：抹掉每格輪流重算
//   留下的格紋，輪廓幾乎不會變糊
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>

uniform sampler2D RealExposure;
#include <liquidglass:real/finalize.glsl>

uniform sampler2D RealCloudSrc;   // 這一次的雲（clouds.fsh：rgb 散射光、a 不透明度）

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outMedium;

void main() {
    vec2 o = 0.25 / vec2(textureSize(RealCloudSrc, 0));
    // 雲和霧分開輪替時（rf_biome.w 的 1：這一幀沒算雲），雲是兩幀前那一幀的畫面：照天空的方向投過去讀
    vec2 cuv = texcoord;
    if ((int(rf_biome.w + 0.5) & 1) != 0) {
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
        vec4 rc = rf_volReproject * vec4(texcoord * 2.0 - 1.0, SKY_DEPTH, 1.0);
#else
        vec4 rc = rf_volReproject * vec4(texcoord * 2.0 - 1.0, SKY_DEPTH * 2.0 - 1.0, 1.0);
#endif
        if (rc.w > 1e-7) cuv = rc.xy / rc.w * 0.5 + 0.5;
    }
    vec4 cl = 0.25 * (textureLod(RealCloudSrc, cuv + vec2(-o.x, -o.y), 0.0) + textureLod(RealCloudSrc, cuv + vec2(o.x, -o.y), 0.0)
                    + textureLod(RealCloudSrc, cuv + vec2(-o.x, o.y), 0.0) + textureLod(RealCloudSrc, cuv + vec2(o.x, o.y), 0.0));
    vec3 dirW = normalize(viewDirToWorld(screenToView(texcoord, SKY_DEPTH)));
    outMedium = skyMedium(dirW, cl, textureLod(RealFog, texcoord, 0.0));
}
