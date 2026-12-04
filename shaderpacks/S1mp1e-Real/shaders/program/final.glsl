// S1mp1e Real — final：把所有東西合成一張畫面。HDR 場景只在這裡讀一次。
//   1. 天體：太陽、月亮、星星、銀河（末地：黑洞與被它彎曲的星空）——只畫在後面是天空的像素
//   2. 水的光學：折射、Beer-Lambert 吸收與散射、菲涅耳反射（可選螢幕空間反射）、太陽的閃光、從水下看的斯涅爾窗
//   3. 體積雲、空氣透視、地面霧與光束、載入範圍邊緣的淡出
//   4. 眼睛：曝光、夜視、AgX 色調映射、sRGB、抖動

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
#include "/lib/fog.glsl"
#include "/lib/sky.glsl"
#ifdef END
#include "/lib/blackhole.glsl"
#endif
#include "/lib/tonemap.glsl"

#ifdef VERTEX
out vec2 texcoord;
flat out vec3 sunW;
flat out mat3 celestial;
void main() {
    gl_Position = ftransform();
    texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
    sunW = normalize(viewDirToWorld(sunPosition));
    celestial = celestialFrame(sunW);
}
#endif

#ifdef FRAGMENT
uniform sampler2D colortex0;
uniform sampler2D colortex3;
uniform sampler2D colortex6;
uniform sampler2D colortex7;
uniform sampler2D colortex8;
uniform sampler2D colortex11;
uniform sampler2D depthtex0;
uniform sampler2D depthtex1;
in vec2 texcoord;
flat in vec3 sunW;
flat in mat3 celestial;

layout(location = 0) out vec4 fragColor;

// 場景：開 TAA 時讀它的結果
#ifdef TAA
#define SCENE colortex11
#else
#define SCENE colortex0
#endif

// TAA 之後的銳化：和上下左右的差加回一點，但不超出鄰居的範圍（不會產生白邊）
vec3 sceneSharpened(vec2 uv) {
    vec3 c = texture(SCENE, uv).rgb;
#ifdef TAA
    vec2 px = 1.0 / vec2(viewWidth, viewHeight);
    vec3 n = texture(SCENE, uv + vec2(0.0, px.y)).rgb, s = texture(SCENE, uv - vec2(0.0, px.y)).rgb;
    vec3 e = texture(SCENE, uv + vec2(px.x, 0.0)).rgb, w = texture(SCENE, uv - vec2(px.x, 0.0)).rgb;
    vec3 lo = min(c, min(min(n, s), min(e, w))), hi = max(c, max(max(n, s), max(e, w)));   // SHARPEN 為 0 時編譯器會把整段消掉
    c = clamp(c + (4.0 * c - n - s - e - w) * (SHARPEN * 0.25), lo, hi);
#endif
    return c;
}

// 某個方向的環境（反射與霧用）
vec3 skyRadiance(vec3 dir) {
#if defined NETHER
    return srgbToLinear(fogColor) * 0.9;
#elif defined END
    return skyReflection(dir);
#else
    return skyLut(dir, sunW);
#endif
}

// 沿著穿透率為 T 的一段水路散射進眼睛的光；水被照度 light 照亮（等向相位函數）
vec3 waterInscatter(vec3 light, vec3 T) { return light * (0.25 / PI) * (WATER_SCATTER / WATER_EXT) * (1.0 - T); }

#if WATER_REFLECTIONS == 1
// 螢幕空間反射：在視角空間裡步長漸增地前進，命中後做一小段二分搜尋
bool traceReflection(vec3 viewPos, vec3 viewDir, out vec2 hitUv) {
    hitUv = vec2(0.0);
    vec3 p = viewPos;
    vec3 stepV = viewDir * (0.3 + length(viewPos) * 0.025);
    for (int i = 0; i < 16; i++) {
        vec3 prev = p;
        p += stepV;
        stepV *= 1.35;
        if (p.z > -near) return false;
        vec3 sp = viewToScreen(p);
        if (sp.x < 0.0 || sp.y < 0.0 || sp.x > 1.0 || sp.y > 1.0 || sp.z >= 1.0) return false;
        float sceneDepth = textureLod(depthtex1, sp.xy, 0.0).r;
        if (sceneDepth >= 1.0) continue;
        float behind = screenToView(sp.xy, sceneDepth).z - p.z;   // > 0：光線跑到某個表面後面了
        if (behind > 0.0 && behind < length(p - prev) * 2.0 + 0.25) {
            vec3 lo = prev, hi = p;
            for (int j = 0; j < 4; j++) {
                vec3 mid = (lo + hi) * 0.5;
                vec3 ms = viewToScreen(mid);
                if (screenToView(ms.xy, textureLod(depthtex1, ms.xy, 0.0).r).z > mid.z) hi = mid; else lo = mid;
            }
            hitUv = viewToScreen(hi).xy;
            return true;
        }
    }
    return false;
}
#endif

void main() {
    vec2 uv = texcoord;
    vec3 color = sceneSharpened(uv);
    float d0 = texture(depthtex0, uv).r;
    float d1 = texture(depthtex1, uv).r;
    vec3 view0 = screenToView(uv, d0);
    float dist = length(view0);
    vec3 dirW = viewDirToWorld(view0 / max(dist, 1e-5));
    vec3 player0 = viewToPlayer(view0);
    float eyeSky = saturate(float(eyeBrightnessSmooth.y) / 240.0);
#ifndef NETHER
    vec3 l = normalize(viewDirToWorld(shadowLightPosition));
    vec3 lightCol = directLightColor();
#endif

#ifndef PROF_FINAL_MIN   //（只在效能剖析版：只做色調映射）
    // ---------------------------------------------------------------- 天體
#ifndef NETHER
    if (d1 >= 1.0) {
#ifdef END
        vec3 bodies = blackHoleSky(dirW, l, pixelAngle());
#else
        vec3 bodies = skyBodies(dirW, sunW, -sunW, celestial, pixelAngle());
#endif
        color += bodies * (d0 < 1.0 ? 0.6 : 1.0);   // 隔著玻璃看會暗一點
    }
#endif

    // ---------------------------------------------------------------- 場景前方的水面
    if (d0 < d1) {
        vec4 w = texture(colortex3, uv);
        if (w.b > 0.25) {
            vec3 n = decodeNormal(w.rg);
            vec3 v = -dirW;
            float skyLm = saturate(w.b * 2.0 - 1.0);
            float skyVis = pow(skyLm, 2.6);
#ifdef NETHER
            vec3 inLight = vec3(0.08);
            float sunVis = 0.0;
#else
            float sunVis = shadowLight(shadowPrepare(player0, n, false), player0 + cameraPosition, shadowRotation()).g
                         * mix(1.0, smoothstep(0.55, 0.92, skyLm), smoothstep(shadowDistance * 0.8, shadowDistance, dist));
#ifdef END
            vec3 inLight = skyAmbient(vec3(0.0, 1.0, 0.0), 1.0) + lightCol * saturate(l.y) * sunVis;
#else
            sunVis *= cloudShadow(player0 + cameraPosition, l);
            vec3 inLight = skyIrradianceUp() * skyVis + lightCol * saturate(l.y) * sunVis;
#endif
#endif
            float cosV = saturate(dot(n, v));
            if (isEyeInWater == 0) {
                // 折射：透過水面看到的水底隨水面斜率偏移（水面前方的東西不偏）
                vec2 ruv = clamp(uv + n.xz * 0.03 / (1.0 + dist * 0.06), vec2(0.001), vec2(0.999));
                float rd = texture(depthtex1, ruv).r;
                if (rd < d0) { ruv = uv; rd = d1; }
                vec3 behind = texture(SCENE, ruv).rgb;
                float path = rd >= 1.0 ? 64.0 : length(screenToView(ruv, rd) - view0);
                vec3 T = exp(-WATER_EXT * path);
                vec3 under = behind * T + waterInscatter(inLight, T);

                float F = fresnelSchlick(cosV, 0.02);
                vec3 r = reflect(-v, n);
                vec3 refl = skyRadiance(normalize(vec3(r.x, max(r.y, 0.01), r.z))) * skyVis;
#if WATER_REFLECTIONS == 1
                if (F > 0.03) {
                    vec2 hitUv;
                    if (traceReflection(view0, normalize(mat3(gbufferModelView) * r), hitUv)) {
                        vec2 e = smoothstep(vec2(0.0), vec2(0.06), hitUv) * smoothstep(vec2(0.0), vec2(0.06), 1.0 - hitUv);
                        refl = mix(refl, texture(SCENE, hitUv).rgb, e.x * e.y);
                    }
                }
#endif
                color = mix(under, refl, F);
#ifndef NETHER
                // 太陽（月亮）的閃光：近乎鏡面的 GGX
                vec3 h = normalize(v + l);
                float NdotL = saturate(dot(n, l));
                float spec = fresnelSchlick(saturate(dot(v, h)), 0.02)
                           * ggxDV(saturate(dot(n, h)), max(cosV, 0.001), max(NdotL, 0.001), 0.012) * NdotL;
                color += lightCol * sunVis * min(spec, 600.0);
#endif
            } else if (isEyeInWater == 1) {
                // 從水下往上看：斯涅爾窗。超過臨界角時水面像鏡子一樣反射下方的水
                float sinT2 = 1.7689 * (1.0 - cosV * cosV);
                vec3 deep = waterInscatter(inLight, vec3(0.0));
                color = sinT2 >= 1.0 ? deep : mix(color, deep, fresnelSchlick(sqrt(1.0 - sinT2), 0.02));
            }
        }
    }

    // ---------------------------------------------------------------- 視線上的介質
    if (isEyeInWater == 1) {
        // 在水裡：整段視線都有吸收與散射，亮度取決於照到眼睛所在深度的光
        vec3 T = exp(-WATER_EXT * (d0 >= 1.0 ? 96.0 : dist));
#if defined NETHER
        vec3 inLight = vec3(0.08);
#elif defined END
        vec3 inLight = skyAmbient(vec3(0.0, 1.0, 0.0), 1.0) + lightCol * 0.6;
#else
        float depthBelow = (1.0 - eyeSky) * 15.0;   // 天空光每穿過一格水降一級
        vec3 inLight = (skyIrradianceUp() + lightCol * 0.6) * exp(-WATER_EXT * depthBelow) * smoothstep(0.0, 0.2, eyeSky);
#endif
        color = color * T + waterInscatter(inLight, T);
    } else if (isEyeInWater == 2) {
        color = mix(color, vec3(1.6, 0.45, 0.06), 1.0 - exp(-dist * 1.2));   // 岩漿
    } else if (isEyeInWater == 3) {
        color = mix(color, vec3(0.33, 0.37, 0.42), 1.0 - exp(-dist * 0.9));   // 細雪
    } else {
#if defined NETHER
        if (d0 < 1.0) color = mix(color, srgbToLinear(fogColor) * 0.9, 1.0 - exp(-dist * 0.012 * FOG_DENSITY));
#elif defined END
        if (d0 < 1.0) color = mix(color, vec3(0.006, 0.005, 0.011), 1.0 - exp(-dist * 0.0015 * FOG_DENSITY));
#else
        float skyLit = smoothstep(0.0, 1.0, eyeSky);   // 洞穴裡的空氣沒有被天空照亮
        float cloudy = smoothstep(0.55, 0.95, cloudCover());
        bool sky = d0 >= 1.0;
#ifdef VOLUMETRIC_CLOUDS
        // 雲：在雲層入口之後的東西（天空、遠山）才會被雲遮住
        vec4 cl = texture(colortex7, uv);
        float entry = cameraPosition.y < CLOUD_BOTTOM ? (dirW.y > 0.005 ? (CLOUD_BOTTOM - cameraPosition.y) / dirW.y : 1e9)
                    : (cameraPosition.y > CLOUD_TOP ? (dirW.y < -0.005 ? (CLOUD_TOP - cameraPosition.y) / dirW.y : 1e9) : 0.0);
        if (cl.a > 0.001 && (sky || dist > entry)) color = color * (1.0 - cl.a) + cl.rgb;
#endif
        // 近處（FOG_RANGE 以內）由體積 pass 步進（含光束）；這裡先處理更遠的部分，再把近處疊在最前面
#ifdef VOLUMETRIC_FOG
        float from = FOG_RANGE;
#else
        float from = 0.0;
#endif
        // 空氣透視：霧霾散射的是天空自己的光，所以遠方的陸地會染上它背後天空的顏色
        vec3 airDir = normalize(vec3(dirW.x, max(dirW.y, 0.02), dirW.z));
        vec3 air = mix(skyRadiance(airDir), horizonRadiance(), cloudy) * skyLit;
        if (!sky && dist > from) {
            vec3 T = exp(-airExtinction() * (dist - from));
            color = color * T + air * (1.0 - T);
        }
        // 地面霧（閉式解）
        float base = groundFog();
        if (base > 2e-5) {
            float to = sky ? 6000.0 : dist;
            if (to > from) {
                float tau = fogOpticalDepth(cameraPosition.y + dirW.y * from, dirW.y, to - from, base);
                float Tf = exp(-tau);
                vec3 fogLight = lightCol * cloudShadow(cameraPosition, l) * mix(phaseHG(dot(dirW, l), 0.72), 1.0 / (4.0 * PI), 0.35)
                              + skyIrradianceUp() * (0.8 / (4.0 * PI));
                color = color * Tf + fogLight * skyLit * (1.0 - Tf);
            }
        }
#ifdef VOLUMETRIC_FOG
        vec4 fg = texture(colortex8, uv);
        color = color * (1.0 - fg.a) + fg.rgb;
#endif
        // 載入範圍的邊緣融入地平線（開闊天空前的雲不算）
        if (d1 < 1.0) color = mix(color, mix(skyRadiance(dirW), horizonRadiance(), cloudy) * skyLit, smoothstep(far * 0.8, far, dist));
#endif
    }
    // 失明和黑暗效果讓視野收窄
    float closeIn = max(blindness, darknessFactor);
    if (closeIn > 0.0) color *= mix(1.0, exp(-min(dist, 64.0) * 0.35), closeIn);
#endif

    // ---------------------------------------------------------------- 眼睛
    float exposure = texelFetch(colortex6, ivec2(0), 0).r * exp2(EXPOSURE_BIAS);
    color = agx(purkinje(color) * exposure);
    color += (ign(gl_FragCoord.xy) - 0.5) / 255.0;
    fragColor = vec4(color, 1.0);
}
#endif
