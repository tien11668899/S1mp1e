// S1mp1e Real — 體積雲與地面霧，在 1/4 解析度算（像素數是畫面的 1/16），再靠時間累積把雜訊抹平：
// 每幀每條視線只走少少幾步、起點隨機錯開，新的結果和上一幀同一個位置的結果混合（重投影），幾十幀後等於走了很多步。
//   colortex7  雲：rgb 散射光（已含大氣透視），a 不透明度
//   colortex8  霧：rgb 散射光（含穿過遮擋物的光束），a 不透明度

#include "/lib/settings.glsl"
#include "/lib/common.glsl"
#include "/lib/uniforms.glsl"
#include "/lib/buffers.glsl"
#include "/lib/water.glsl"
#include "/lib/clouds.glsl"
#include "/lib/shadowing.glsl"
#include "/lib/atmosphere.glsl"
#include "/lib/fog.glsl"

#ifdef VERTEX
out vec2 texcoord;
void main() {
    gl_Position = ftransform();
    texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
}
#endif

#ifdef FRAGMENT
uniform sampler2D depthtex0;
uniform sampler2D colortex7;
uniform sampler2D colortex8;
in vec2 texcoord;

/* RENDERTARGETS: 7,8 */
layout(location = 0) out vec4 outCloud;
layout(location = 1) out vec4 outFog;

// 這一幀的玩家空間位置，在上一幀畫面上的 uv（z < 0：當時不在畫面裡）
vec3 reproject(vec3 p) {
    vec3 prev = p + cameraPosition - previousCameraPosition;
    vec4 c = gbufferPreviousProjection * (gbufferPreviousModelView * vec4(prev, 1.0));
    if (c.w <= 0.0) return vec3(0.0, 0.0, -1.0);
    vec2 uv = c.xy / c.w * 0.5 + 0.5;
    bool inside = all(greaterThan(uv, vec2(0.0))) && all(lessThan(uv, vec2(1.0)));
    return vec3(uv, inside ? 1.0 : -1.0);
}

void main() {
    float depth = textureLod(depthtex0, texcoord, 0.0).r;
    vec3 viewPos = screenToView(texcoord, depth);
    float sceneDist = depth >= 1.0 ? 1e6 : length(viewPos);
    vec3 dirW = normalize(viewDirToWorld(viewPos));
    float dither = fract(ign(gl_FragCoord.xy) + float(frameCounter % 64) * 0.61803399);
    vec3 sunW = normalize(viewDirToWorld(sunPosition));

    // ---- 雲：每幀只重算 1/4 的像素（2x2 方格輪流），其餘沿用重投影過來的歷史；240fps 下四幀只有 17 ms。
    // 雲很遠，重投影時當成在 2000 格外（主要是鏡頭轉動）；歷史拿不到的地方（畫面邊緣）一律重算
    vec4 cloud = vec4(0.0);
    float cloudDist = 2000.0;
    ivec2 cpx = ivec2(gl_FragCoord.xy);
    vec3 rcOld = reproject(dirW * 2000.0);
    vec4 histOld = textureLod(colortex7, rcOld.xy, 0.0);
    bool cloudUpdate = ((cpx.x & 1) + (cpx.y & 1) * 2) == (frameCounter & 3) || rcOld.z < 0.0;
#ifdef VOLUMETRIC_CLOUDS
    if (cloudUpdate) {
        // 光源：太陽和月亮裡照到雲層比較亮的那個（暮光時太陽已在地平線下，仍從下方把雲底照紅）
        vec3 sunC = sunLightAtClouds(), moonC = moonLightAtClouds();
        bool bySun = luminance(sunC) >= luminance(moonC);
        vec3 ambient = skyIrradianceUp() * (0.65 / PI);
        // 閃電把附近的雲從裡面照亮
        if (lightningBoltPosition.w > 0.5)
            ambient += vec3(0.72, 0.80, 1.0) * (6.0e4 / (dot(lightningBoltPosition.xz, lightningBoltPosition.xz) + 2.0e5));
        vec4 m = marchClouds(cameraPosition, dirW, dither, bySun ? sunW : -sunW, bySun ? sunC : moonC, ambient, cloudDist);
        float opacity = 1.0 - m.a;
        // 大氣透視：遠處的雲融進地平線的顏色
        float hazeT = exp(-cloudDist * 0.00016 * FOG_DENSITY);
        cloud = vec4(m.rgb * hazeT + horizonRadiance() * (opacity * (1.0 - hazeT)), opacity);
#ifdef CIRRUS
        // 卷雲：約 6000 格高的薄冰晶層，順著高空的風拉成絲狀；冰晶強烈向前散射，在積雲後面
        if (dirW.y > 0.015 && cameraPosition.y < CIRRUS_ALT) {
            float tc = (CIRRUS_ALT - cameraPosition.y) / dirW.y;
            vec2 cp = (cameraPosition.xz + dirW.xz * tc + cloudWind() * 4.0) / 11000.0;
            vec2 q = vec2(cp.x * 0.8 + cp.y * 0.6, (cp.y * 0.8 - cp.x * 0.6) * 3.5);   // 沿風向拉長
            float n = textureLod(noise2d, q, 0.0).r * 0.55 + textureLod(noise2d, q * 3.3 + 0.27, 0.0).a * 0.30
                    + textureLod(noise2d, q * 9.0 + 0.61, 0.0).b * 0.15;
            float amount = mix(0.35, 0.75, humidity()) * (1.0 - rainStrength);
            float tau = smoothstep(1.0 - amount * 0.55, 1.05 - amount * 0.25, n) * 0.55;
            if (tau > 0.001) {
                vec3 Li = sunC * (mix(phaseHG(dot(dirW, sunW), 0.75), 1.0 / (4.0 * PI), 0.5) * 4.0) + skyIrradianceUp() * 0.28;
                float a = 1.0 - exp(-tau);
                float hz = exp(-tc * 0.00006 * FOG_DENSITY);   // 遠的卷雲融進地平線
                vec4 ci = vec4(Li * a * hz + horizonRadiance() * (a * (1.0 - hz)), a);
                cloud = vec4(cloud.rgb + (1.0 - cloud.a) * ci.rgb, cloud.a + (1.0 - cloud.a) * ci.a);
                if (opacity < 0.05) cloudDist = tc;
            }
        }
#endif
        // 雲層蓋滿天的時候，地平線附近看到的也是遠方的雲和霧，不是晴空
        float fill = smoothstep(0.07, 0.0, dirW.y) * smoothstep(0.55, 0.95, cloudCover());
        cloud = mix(cloud, vec4(horizonRadiance(), 1.0), fill);
    }
#endif

    // ---- 霧
    vec4 fog = vec4(0.0);
#ifdef VOLUMETRIC_FOG
    {
        // 雲影在步進裡逐點算（雲的縫隙也會在空氣裡投出光柱）；洞穴裡的空氣沒有天光
        vec3 l = normalize(viewDirToWorld(shadowLightPosition));
        float eyeSky = saturate(float(eyeBrightnessSmooth.y) / 240.0);
        fog = marchFog(dirW, sceneDist, dither, l, directLightColor(), skyIrradianceUp() * smoothstep(0.0, 1.0, eyeSky));
    }
#endif

    // ---- 時間累積：雲用它自己的距離重投影，霧用近處的位置
    if (cloudUpdate) {
        vec3 rc = reproject(dirW * max(cloudDist, 300.0));
        vec4 histC = textureLod(colortex7, rc.xy, 0.0);
        outCloud = (rc.z > 0.0 && histC.a >= 0.0) ? mix(histC, cloud, 0.3) : cloud;
    } else {
        outCloud = histOld;
    }
    vec3 rf = reproject(dirW * min(sceneDist, 48.0));
    vec4 histF = textureLod(colortex8, rf.xy, 0.0);
    outFog = (rf.z > 0.0 && histF.a >= 0.0) ? mix(histF, fog, 0.15) : fog;
}
#endif
