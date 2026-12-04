#version 460
// S1mp1e Real — 大氣常數（64 x 2，隔幀算一次）。光影包 prepare.glsl 的 CONSTANTS，加上渲染器版每幀不變的量：
//   第 0 列：0 地面的太陽光、1 月光、2 朝上表面的天空照度、3 地平線一圈的平均輻射亮度、4 / 5 雲層高度的太陽光 / 月光、
//            6 (地面霧濃度, 空氣霧霾, 雲量)、7 空氣加霧霾的消光、8 地面反彈上來的照度（照到朝下、側面的表面）、
//            9 / 10 天空照度的水平方向性（一階球諧的 x / z 分量）、11 (1 / 太陽光的和, 1 / 月光的和)
//   第 1 列：到大氣頂端的透射率（依仰角，平方映射）
// 這些對整個畫面都一樣：在這裡算一次，地形、合成、體積霧直接讀，不必每個像素重算（以前每個像素都在算）。
#define REAL_NO_ATMO
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#include <liquidglass:real/atmosphere.glsl>
#include <liquidglass:real/noise.glsl>
#include <liquidglass:real/fog.glsl>

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outConst;

// 地面的反照率：照周圍的雪、沙（frame.glsl 的 rf_weather2.w；以前一律 0.2）
#define GROUND_ALBEDO (rf_weather2.w > 0.0 ? rf_weather2.w : 0.2)

// 太陽 / 月亮照到地面或雲層高度的光。高空看得到更低的太陽：地面日落後雲還亮著
vec3 bodyLight(bool moon, bool atClouds, vec3 p0) {
    vec3 l = moon ? rf_moonDir.xyz : rf_sunDir.xyz;
    float elev = asin(clamp(l.y, -1.0, 1.0)) + (atClouds ? 0.025 : 0.0);
    // 圓盤沉到地平線下要花上自己的直徑，不是一瞬間消失
    float horizon = smoothstep(-SUN_ANGULAR_RADIUS * 2.0, SUN_ANGULAR_RADIUS * 2.0, elev);
    float e = max(elev, 0.003);
    vec3 pp = atClouds ? vec3(0.0, R_GROUND + 2.0, 0.0) : p0;
    // 月亮的直射光在黃昏照太陽沉下去的深度慢慢加上（atmosphere.glsl 的 moonBoost）
    vec3 E = moon ? MOON_TINT * (MOON_FULL * moonPhaseLight(moonPhase) * moonBoost()) : vec3(SUN_ILLUMINANCE);
    vec3 result = E * transmittanceToTop(pp, vec3(cos(e), sin(e), 0.0)) * horizon;
#ifdef AB_RAINBEAM   // 畫面 A/B：以前（寫在體積雲之前：下雨時直射光照樣透過 12%，陰影貼圖照樣有影子）
    if (!atClouds) result *= 1.0 - rainStrength * 0.88;
#else
    // 下雨的雲層（覆蓋 96%、光學厚度 τ 約 15，雷雨約 100）：直射光 exp(−τ/μ) ≈ 0，太陽、月亮的圓盤早就看不見了，地面只剩雲層
    // 漫射下來的光（clouds.glsl 的 stormDiffuseT），沒有影子。雨下到七成直射光就沒了（Real 那時也停掉陰影貼圖）
    if (!atClouds) result *= 1.0 - smoothstep(0.0, 0.7, rainStrength);
#endif
    return result;
}

// 某個方向的天空（含雲）：天空環境圖（sky_env.fsh，沒有太陽的圓盤）。以前只積分晴空的查表：三、四成的白雲會讓天空光亮一些、
// 白得多（影子裡的藍紅比從 3 降到 2），陰天的天空光也和看到的天空一致。還沒有環境圖的前幾幀照舊用查表
vec3 skyWithClouds(vec3 d, vec3 sunW) {
#if !defined NETHER && !defined END && !defined AB_NOENVIRR
    if (rf_sched2.y > 0.5) return skyEnv(d);
#endif
    return skyLut(d, sunW);
}

// 朝上表面的天空照度：天穹的餘弦加權積分（半球均勻取 64 個方向）；閃電時加上被照亮的雲層
vec3 skyIrradiance(vec3 sunW) {
    vec3 clear = vec3(0.0);
    const int N = 64;
    for (int k = 0; k < N; k++) {
        float z = (float(k) + 0.5) / float(N);
        float r = sqrt(max(0.0, 1.0 - z * z));
        float a = float(k) * 2.39996323;
        clear += skyWithClouds(vec3(r * cos(a), z, r * sin(a)), sunW) * z;
    }
    // 閃電：被照亮的雲層（雲量那麼大的一片天）照到地面——雲底被照亮的部分（不是整片天同樣亮）
    return clear * (2.0 * PI / float(N)) + lightningCloudGlow() * (0.35 * PI * smoothstep(0.2, 0.9, cloudCover()));
}

void main() {
    ivec2 px = ivec2(texcoord * vec2(64.0, 2.0));
    vec3 sunW = rf_sunDir.xyz;
    vec3 p0 = vec3(0.0, R_GROUND + viewerAltitude(cameraPosition.y), 0.0);
    vec3 result = vec3(0.0);
    if (px.y == 1) {
        float t = float(px.x) / 63.0;
        float elev = max(t * t * 0.5 * PI, 0.003);
        result = transmittanceToTop(p0, vec3(cos(elev), sin(elev), 0.0));
    } else if (px.x == 0 || px.x == 1 || px.x == 4 || px.x == 5) {
        result = bodyLight(px.x == 1 || px.x == 5, px.x >= 4, p0);
    } else if (px.x == 2) {
        result = skyIrradiance(sunW);
    } else if (px.x == 3) {
        // 地平線上方幾度一整圈的平均輻射亮度（遠方霧霾散射進來的光）
        vec3 clear = vec3(0.0);
        for (int k = 0; k < 16; k++) {
            float a = float(k) / 16.0 * TAU;
            clear += skyLut(normalize(vec3(cos(a), 0.05, sin(a))), sunW);
        }
        result = clear / 16.0;
        // 閃電：地平線上遠方的雲也被照亮（遠一點、隔著較多空氣，打個折）
        result += lightningCloudGlow() * (0.25 * smoothstep(0.2, 0.9, cloudCover()));
    } else if (px.x == 6) {
        result = vec3(groundFog(), airHaze(), cloudCover());
    } else if (px.x == 7) {
        result = airExtinction();
    } else if (px.x == 8) {
        // 地面（反照率約 0.2）收到的天空光與日月光，朗伯反射後照到朝下或側面的表面
#ifdef AB_OPENBOUNCE   // 畫面 A/B：以前（日月光照到的地面也在這一格：樹冠下、屋簷下照樣有一整片曬到太陽的草地反上來的光）
        vec3 onGround = skyIrradiance(sunW) + bodyLight(false, false, p0) * max(sunW.y, 0.0)
                      + bodyLight(true, false, p0) * max(rf_moonDir.y, 0.0);
#else
        // 只有天空光那一半；日月光照到的地面反上來的那一半在第 13 格（lighting.glsl 的 skyAmbient 照地面曬不曬得到再乘）
        vec3 onGround = skyIrradiance(sunW);
#endif
        result = onGround * GROUND_ALBEDO;
    } else if (px.x == 9 || px.x == 10) {
        // 天空光的水平方向性（照度的一階球諧：E(n) ≈ E0 + ½ n·∫L(ω) ω dω；這兩格是 x、z 分量 ½∫L ω.x dω、½∫L ω.z dω）。
        // 黃昏時太陽那一側的天空亮得多、偏橘，朝太陽的牆比背對的牆多收到暖色的天光（lighting.glsl 的 skyAmbient）。
        // 上半球 8 圈 x 16 個方位（每圈錯開半格），每個方向的立體角 2π / 128
        vec3 sum = vec3(0.0);
        for (int i = 0; i < 8; i++) {
            float z = (float(i) + 0.5) / 8.0;
            float r = sqrt(max(0.0, 1.0 - z * z));
            for (int j = 0; j < 16; j++) {
                float a = (float(j) + 0.5 * float(i & 1)) * (TAU / 16.0);
                vec3 d = vec3(r * cos(a), z, r * sin(a));
                sum += skyWithClouds(d, sunW) * (px.x == 9 ? d.x : d.z);
            }
        }
        result = sum * (PI / 128.0);
    } else if (px.x == 11) {
        // 1 / (太陽光、月光三個通道的和)：地形判斷「這裡被直射光照到幾成」要除以它（terrain.fsh），每個片段省一個除法
        result = vec3(1.0 / max(dot(bodyLight(false, false, p0), vec3(1.0)), 1e-6),
                      1.0 / max(dot(bodyLight(true, false, p0), vec3(1.0)), 1e-6), 0.0);
    }
    else if (px.x == 12) {
        // 晴空（沒有雲）的照度：雲自己從上面收到的天空光（第 2 格含雲，是雲下面的地面收到的）。單次散射的晴空被雲層上方的
        // 空氣散射掉的藍光，加上陽光就接近中性：陰天的雲底是灰白的，不會偏褐
        vec3 clear = vec3(0.0);
        for (int k = 0; k < 32; k++) {
            float z = (float(k) + 0.5) / 32.0;
            float r = sqrt(max(0.0, 1.0 - z * z));
            float a = float(k) * 2.39996323;
            clear += skyLut(vec3(r * cos(a), z, r * sin(a)), sunW) * z;
        }
        result = clear * (2.0 * PI / 32.0);
    }
    else if (px.x == 13) {
#ifndef AB_OPENBOUNCE
        // 地面反彈光的日月光那一半（第 8 格是天空光那一半）
        result = (bodyLight(false, false, p0) * max(sunW.y, 0.0) + bodyLight(true, false, p0) * max(rf_moonDir.y, 0.0)) * GROUND_ALBEDO;
#endif
    }
    outConst = vec4(result, 1.0);
}
