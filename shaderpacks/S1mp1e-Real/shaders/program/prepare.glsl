// S1mp1e Real — prepare 階段：每幀在畫任何幾何之前算好的小查表，以及鋪滿畫面的天空底色。
//   SKY_LUT    → colortex4：天空視角查表（太陽＋月亮的散射、星光底），256 x 128
//   CONSTANTS  → colortex5：第 0 列是大氣常數，第 1 列是到大氣頂端的透射率，64 x 2
//   SKY_FILL   → colortex0：整個畫面先鋪上天空；之後的地形直接蓋掉它，雲、水、玻璃再疊在上面
//   BH_LUT     → colortex9 / 10：黑洞的光線追蹤結果，512 x 512（末地）

#include "/lib/settings.glsl"
#include "/lib/common.glsl"
#include "/lib/uniforms.glsl"
#include "/lib/buffers.glsl"
#include "/lib/atmosphere.glsl"
#include "/lib/clouds.glsl"
#include "/lib/sky.glsl"
#include "/lib/blackhole.glsl"

#ifdef VERTEX
out vec2 texcoord;
void main() {
    gl_Position = ftransform();
    texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
}
#endif

#ifdef FRAGMENT
in vec2 texcoord;

vec3 sunDirWorld() { return normalize(viewDirToWorld(sunPosition)); }

// 沒有體積雲時，下雨的陰天用灰化的天空代替
vec3 overcast(vec3 sky) {
#ifdef VOLUMETRIC_CLOUDS
    return sky;
#else
    return mix(sky, vec3(luminance(sky)) * vec3(0.92, 0.96, 1.0) * 0.42, rainStrength * 0.85);
#endif
}

#ifdef SKY_LUT
/* RENDERTARGETS: 4 */
layout(location = 0) out vec4 outSky;
void main() {
    vec2 uv = gl_FragCoord.xy / SKY_LUT_SIZE;
    float sunElev = asin(clamp(sunDirWorld().y, -1.0, 1.0));
    vec3 sunDir = vec3(cos(sunElev), sin(sunElev), 0.0);
    vec3 dir = skyLutDir(uv);
    vec3 p0 = vec3(0.0, R_GROUND + viewerAltitude(cameraPosition.y), 0.0);
    vec3 sky = integrateScattering(p0, dir, sunDir, vec3(SUN_ILLUMINANCE), 24);
    sky += integrateScattering(p0, dir, -sunDir, MOON_TINT * (MOON_FULL * moonPhaseLight(moonPhase)), 12);
    // 星光與氣輝：沒有月亮的夜空也不是全黑
    sky += vec3(0.55, 0.70, 1.0) * (STARLIGHT / PI);
    outSky = vec4(overcast(sky), 1.0);
}
#endif

#ifdef CONSTANTS
/* RENDERTARGETS: 5 */
layout(location = 0) out vec4 outConst;
void main() {
    ivec2 px = ivec2(gl_FragCoord.xy);
    vec3 sunW = sunDirWorld();
    vec3 p0 = vec3(0.0, R_GROUND + viewerAltitude(cameraPosition.y), 0.0);
    vec3 result = vec3(0.0);
    if (px.y == 1) {
        // 透射率：仰角 0..90 度（平方映射，地平線附近取得密）
        float t = float(px.x) / 63.0;
        float elev = max(t * t * 0.5 * PI, 0.003);
        result = transmittanceToTop(p0, vec3(cos(elev), sin(elev), 0.0));
    } else if (px.x == 0 || px.x == 1 || px.x == 4 || px.x == 5) {
        // 太陽 / 月亮照到地面（0、1）和雲層高度（4、5）的光。高空看得到更低的太陽：地面日落後雲還亮著
        bool moon = px.x == 1 || px.x == 5;
        bool atClouds = px.x >= 4;
        vec3 l = moon ? -sunW : sunW;
        float elev = asin(clamp(l.y, -1.0, 1.0)) + (atClouds ? 0.025 : 0.0);
        // 圓盤沉到地平線下要花上自己的直徑，不是一瞬間消失
        float horizon = smoothstep(-SUN_ANGULAR_RADIUS * 2.0, SUN_ANGULAR_RADIUS * 2.0, elev);
        float e = max(elev, 0.003);
        vec3 pp = atClouds ? vec3(0.0, R_GROUND + 2.0, 0.0) : p0;
        vec3 E = moon ? MOON_TINT * (MOON_FULL * moonPhaseLight(moonPhase)) : vec3(SUN_ILLUMINANCE);
        result = E * transmittanceToTop(pp, vec3(cos(e), sin(e), 0.0)) * horizon;
#ifndef VOLUMETRIC_CLOUDS
        if (!atClouds) result *= 1.0 - rainStrength * 0.88;
#endif
    } else if (px.x == 2 || px.x == 3) {
        vec3 clear = vec3(0.0);
        if (px.x == 2) {
            // 朝上表面的天空照度：天穹的餘弦加權積分（半球均勻取 64 個方向）
            const int N = 64;
            for (int k = 0; k < N; k++) {
                float z = (float(k) + 0.5) / float(N);
                float r = sqrt(max(0.0, 1.0 - z * z));
                float a = float(k) * 2.39996323;
                clear += skyLut(vec3(r * cos(a), z, r * sin(a)), sunW) * z;
            }
            clear *= 2.0 * PI / float(N);
        } else {
            // 地平線上方幾度一整圈的平均輻射亮度（遠方霧霾散射進來的光）
            for (int k = 0; k < 16; k++) {
                float a = float(k) / 16.0 * TAU;
                clear += skyLut(normalize(vec3(cos(a), 0.05, sin(a))), sunW);
            }
            clear /= 16.0;
        }
#ifdef VOLUMETRIC_CLOUDS
        // 雲層蓋滿天時：直射光被擋住，但雲把陽光擴散成均勻的天光（陰天地面約有晴天總照度的兩成）
        float elev = max(asin(clamp(sunW.y, -1.0, 1.0)), 0.003);
        vec3 sunE = vec3(SUN_ILLUMINANCE) * transmittanceToTop(p0, vec3(cos(elev), sin(elev), 0.0)) * max(sunW.y, 0.0);
        vec3 cloudy = px.x == 2 ? 0.22 * (sunE + clear) : 0.22 * (sunE + clear * PI) / PI;
        result = mix(clear, cloudy, smoothstep(0.55, 0.95, cloudCover()));
#else
        result = clear;
#endif
    }
    outConst = vec4(result, 1.0);
}
#endif

#ifdef SKY_FILL
/* RENDERTARGETS: 0 */
layout(location = 0) out vec4 outColor;
void main() {
#if defined NETHER
    outColor = vec4(srgbToLinear(fogColor) * 0.9, 1.0);   // 地獄沒有天空：遠處是熔岩照亮的霧
#elif defined END
    outColor = vec4(0.0, 0.0, 0.0, 1.0);                  // 末地：深空（星星與黑洞在 final 畫）
#else
    vec3 dirW = normalize(viewDirToWorld(screenToView(texcoord, 1.0)));
    outColor = vec4(skyLut(dirW, sunDirWorld()), 1.0);
#endif
}
#endif

#ifdef BH_LUT
/* RENDERTARGETS: 9,10 */
layout(location = 0) out vec4 outHits;
layout(location = 1) out vec4 outEscape;
void main() {
    // 光線路徑不隨時間變：每幀只重算 4x4 方格裡輪到的那一格，其餘照抄上一幀，十六幀就整張更新一次
    ivec2 px = ivec2(gl_FragCoord.xy);
    if ((px.x & 3) + (px.y & 3) * 4 != frameCounter % 16) {
        outHits = texelFetch(colortex9, px, 0);
        outEscape = texelFetch(colortex10, px, 0);
        return;
    }
    // 查表的座標：以黑洞為中心的方位等距投影（離中心的距離 = 視線與黑洞方向的夾角）
    vec2 q = (gl_FragCoord.xy / BH_LUT_SIZE) * 2.0 - 1.0;
    float len = max(length(q), 1e-5);
    float th = len * BH_THETA_MAX;
    bhTrace(vec3(q / len * sin(th), cos(th)), outHits, outEscape);
}
#endif
#endif
