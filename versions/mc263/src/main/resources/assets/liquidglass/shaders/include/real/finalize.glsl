// S1mp1e Real — 最後合成的本體（final.fsh 與 TAA 合併版 taa.fsh 的 TAA_RESOLVE 共用）。光影包 final.glsl 的一部分：
//   1. 視線上的介質：空氣透視（遠方染上背後天空的顏色）、地面霧（閉式解）、體積雲與近處的霧、載入範圍的邊緣融入地平線；
//      水下、岩漿、細雪
//   2. 眼睛：曝光、夜視（浦肯野偏移）、AgX 色調映射、sRGB、抖動
// include 之前要宣告 RealExposure（曝光，1x1）。
#ifndef REAL_FINALIZE_GLSL
#define REAL_FINALIZE_GLSL
#if !defined NETHER && !defined END
#include <liquidglass:real/atmosphere.glsl>
#include <liquidglass:real/noise.glsl>
#include <liquidglass:real/fog.glsl>
#endif
#include <liquidglass:real/tonemap.glsl>
#ifdef END
#define IT_FOG_ONLY
#include <liquidglass:real/end_iterationt.glsl>
#endif
#ifdef NETHER
#include <liquidglass:real/nether.glsl>
#endif

#if !defined NETHER && !defined END
uniform sampler2D RealClouds;   // 雲（clouds.fsh，半解析度）
uniform sampler2D RealFog;
#ifdef SKY_MEDIUM
uniform sampler2D RealSkyMedium;   // 天空方向的視線介質（sky_medium.fsh：rgb = Y、a = X，天空 × X + Y）
#endif
#endif
#ifdef REAL_BLOOM
uniform sampler2D RealBloom;    // 泛光（1/4 解析度，四層加總）
#endif

// 曝光（exposure.fsh 算的 1x1）：Java 每次算完複製進 uniform buffer（RealExposureUbo）。從貼圖讀的話，整個畫面讀同一格，
// 每個像素還是佔一次取樣——這些全畫面 pass 卡在取樣單元
#ifdef EXPOSURE_TEX
float exposureNow() { return texelFetch(RealExposure, ivec2(0), 0).r; }
#else
layout(std140) uniform RealExposureUbo { vec4 rf_exposure; };
float exposureNow() { return rf_exposure.x; }
#endif

// 1/4 解析度的雲放大到畫面：三次 B 樣條（4 次雙線性取樣，權重都是正的、不會有振鈴）。雙線性會在雲的邊緣留下
// 4 x 4 一格的鋸齒、雲裡留下格紋（每幀只重算 2 x 2 裡的一格，相鄰的格子差一點點）
vec4 textureBSpline(sampler2D tex, vec2 uv, vec2 size) {
    vec2 p = uv * size - 0.5;
    vec2 i = floor(p), f = p - i;
    vec2 f2 = f * f, f3 = f2 * f;
    vec2 w0 = (1.0 - 3.0 * f + 3.0 * f2 - f3) / 6.0;
    vec2 w1 = (3.0 * f3 - 6.0 * f2 + 4.0) / 6.0;
    vec2 w2 = (-3.0 * f3 + 3.0 * f2 + 3.0 * f + 1.0) / 6.0;
    vec2 w3 = f3 / 6.0;
    vec2 g0 = w0 + w1, g1 = w2 + w3;
    vec2 h0 = (i - 0.5 + w1 / g0) / size, h1 = (i + 1.5 + w3 / g1) / size;
    return g0.y * (g0.x * textureLod(tex, vec2(h0.x, h0.y), 0.0) + g1.x * textureLod(tex, vec2(h1.x, h0.y), 0.0))
         + g1.y * (g0.x * textureLod(tex, vec2(h0.x, h1.y), 0.0) + g1.x * textureLod(tex, vec2(h1.x, h1.y), 0.0));
}

// 沿著穿透率為 T 的一段水路散射進眼睛的光；水被照度 light 照亮（等向相位函數）
vec3 waterInscatter(vec3 light, vec3 T) { return light * (0.25 / PI) * (WATER_SCATTER / WATER_EXT) * (1.0 - T); }

#if !defined NETHER && !defined END
// 載入範圍外、地平線以下：遠方的海面（鏡頭在海平面上方時）。和近處的水同一套：深水的顏色和天空的倒影依菲涅耳混合
// （越接近地平線越像鏡子），再加上太陽的倒影——遠方細碎的波浪把它拉成一條往太陽延伸的光帶（粗糙度 0.06 的 GGX）。
// 近處的水在載入範圍邊緣淡入的就是這個顏色，水面一路接到真正的地平線，不會在載入範圍停成一條線。
vec3 distantSea(vec3 dirW, vec3 sunW, vec3 l, float skyLit) {
    float cosV = clamp(-dirW.y, 0.0, 1.0);
    float F = fresnelSchlick(max(cosV, 0.02), 0.02);
#ifdef AB_NOSKYENV
    vec3 refl = skyLut(normalize(vec3(dirW.x, max(-dirW.y, 0.01), dirW.z)), sunW);
#else
    vec3 refl = skyEnv(vec3(dirW.x, -dirW.y, dirW.z));   // 含雲的天空（sky_env.fsh）：遠方的海面也倒映著雲
#endif
    vec3 inLight = skyIrradianceUp() + directLightColor() * clamp(l.y, 0.0, 1.0);
    vec3 col = mix(waterInscatter(inLight, vec3(0.0)), refl, F);
    vec3 v = -dirW, n = vec3(0.0, 1.0, 0.0), h = normalize(v + l);
    float NdotL = clamp(l.y, 0.0, 1.0);
    // 暴風雨時遠方海面的反光被風浪吹散（和 water_far.glsl 的 stormSlopeVar 同一個式子：GGX 的 α² ≈ 2 × 單軸坡度變異數）
#ifdef AB_CALMSTORM
    const float aSea = 0.06;
#else
    float aSea = sqrt(0.0036 + 0.00512 * rf_climate.x * (8.0 + 7.0 * clamp(rf_weather.z, 0.0, 1.0)));
#endif
    float spec = fresnelSchlick(clamp(dot(v, h), 0.0, 1.0), 0.02) * ggxDV(clamp(h.y, 0.0, 1.0), max(cosV, 0.02), max(NdotL, 0.001), aSea) * NdotL;
#if defined NETHER || defined END || defined AB_NOWHITECAP
    const float wc = 0.0;
#else
    // 暴風雨的白浪：平均覆蓋率（和 water_far.glsl 的 whitecapCover 同一個式子；這個檔案沒有 include 它）
    float windU = rf_climate.x * (8.0 + 8.0 * clamp(rf_weather.z, 0.0, 1.0));
    float wc = windU > 5.0 ? min(3.84e-6 * pow(windU, 3.41), 0.12) * 0.85 : 0.0;
    col = mix(col, inLight * (0.8 / PI), wc);
#endif
    col += directLightColor() * (min(spec, 60.0) * (1.0 - wc));
    return col * skyLit;
}

// 天空像素（深度 = 最遠）的視線介質：只和方向有關——遠方的海面（地平線以下、載入範圍外）、雲、空氣透視（只有海面那段）、
// 往天空方向的地面霧、近處的霧。sky_medium.fsh 在 1/4 解析度先算好，最後合成的天空像素只要「天空 × X + Y」一次取樣
// （以前每個天空像素：雲的 B 樣條 4 次、近處的霧 1 次、地面霧的指數與相位函數）。和 finalize 的天空那條路一模一樣的順序。
// cl：這個方向的雲（散射光、不透明度）；fg：近處的霧（體積 pass 步進到 FOG_RANGE）。回傳 (Y, X)
vec4 skyMedium(vec3 dirW, vec4 cl, vec4 fg) {
    vec3 sunW = rf_sunDir.xyz, l = rf_lightDir.xyz;
    float skyLit = smoothstep(0.0, 1.0, rf_weather.w);
    float cloudy = smoothstep(0.55, 0.95, cloudCoverNow());
#ifdef AB_NOSEA
    bool seaBelow = false;
#else
    bool seaBelow = dirW.y < -1e-4 && cameraPosition.y > 62.5;
#endif
    vec3 Y = vec3(0.0);
    float X = 1.0;
    if (seaBelow) { Y = distantSea(dirW, sunW, l, skyLit); X = 0.0; }
    Y = Y * (1.0 - cl.a) + cl.rgb;
    X *= 1.0 - cl.a;
    float from = FOG_RANGE;
    if (seaBelow) {
        float seaDist = max(cameraPosition.y - 62.0, 0.5) / -dirW.y;
        if (seaDist > from) {
            vec3 airDir = normalize(vec3(dirW.x, max(dirW.y, 0.02), dirW.z));
            vec3 air = mix(skyLut(airDir, sunW), horizonRadiance(), cloudy) * skyLit;
            vec3 T = exp(-airExtinctionNow() * (seaDist - from));
            Y = Y * T + air * (1.0 - T);
        }
    }
    float base = groundFogNow();
    if (base > 2e-5 || rf_invFog.y > 0.0) {   // 地面霧或清晨的霧海（fog.glsl invFogDepth）
        float toSky = dirW.y < -1e-4 ? min(6000.0, max(cameraPosition.y - 62.0, 1.0) / -dirW.y) : 6000.0;
        if (toSky > from) {
            float tau = fogOpticalDepth(cameraPosition.y + dirW.y * from, dirW.y, toSky - from, base);
            if (tau > 1e-4) {
                float Tf = exp(-tau);
                vec3 fogLight = directLightColor() * mix(phaseHG(dot(dirW, l), 0.72), 1.0 / (4.0 * PI), 0.35)
                              + skyIrradianceUp() * (0.8 / (4.0 * PI));
                Y = Y * Tf + fogLight * skyLit * (1.0 - Tf);
                X *= Tf;
            }
        }
    }
    vec3 Yf = Y * (1.0 - fg.a);
    X *= 1.0 - fg.a;
    Y = Yf + fg.rgb;
#ifdef AB_FARSHAFTS
    // 雲隙光（volumetric.fsh 的 farShafts）在近處霧的散射光裡是負的：最多扣掉後面（天空、雲、海面）六成的光，不會變黑
    Y = max(Y, 0.4 * Yf - 0.6 * skyLut(dirW, sunW) * (skyLit * X));
#endif
    return vec4(Y, X);
}
#endif

// uv：輸出畫面的位置；color：這個像素的場景（HDR，TAA 之後）；d：它的深度（反轉深度）。回傳寫進主畫面的顏色
#if !defined NETHER && !defined END && !defined AB_NOHEAT
// 熱浪：沙漠、惡地晴天的白天，曬燙的地面讓上方空氣的折射率隨高度變——遠處的景物跟著上升的熱空氣微微抖動（熱霾），視線貼著
// 地平線往下一點點時光線被往上彎，地上出現一條閃動的天空（下蜃景，看起來像一灘水）。強度 0..1（生態域的溫度、乾燥、太陽高度、
// 沒下雨、雲少）
float heatHaze() {
    if (rf_biome.x < 0.5 || isEyeInWater != 0) return 0.0;
    float dune = clamp(rf_biome.z - 1.0, 0.0, 1.0) * (1.0 - rf_biome.y);
    return dune * smoothstep(0.25, 0.65, rf_sunDir.y) * (1.0 - rainStrength) * (1.0 - smoothstep(0.3, 0.8, cloudCoverNow()));
}
#endif


#if defined LAVA_HEAT && defined FINAL_RESAMPLE && !defined AB_NOLAVAHEAT
// 熔岩、火的熱浪：每個像素的視線穿過多少熱空氣，先由 heat_mask.fsh 在 1/4 解析度算好（RealCloudSrc 這個位置在最後合成用不到，
// 熱浪版借來放它）；這裡只讀一次，有熱空氣的地方照往上翻的雜訊錯開重讀場景。熱場的取樣放在這個 pass 裡時，就算畫面上
// 沒有熱空氣整個 pass 也慢 0.02–0.03 ms（熱源散在各處時包圍盒大到包住相機，每個像素都在取樣）
uniform sampler2D RealCloudSrc;
#if defined NETHER || defined END
uniform sampler2D noise2d;   // 主世界版由 noise.glsl 宣告
#endif
vec3 applyLavaHeat(vec2 uv, vec3 color, float d) {
    float hb = textureLod(RealCloudSrc, uv, 0.0).r;
    if (hb <= 0.02 || isSkyDepth(d)) return color;
    // 往上翻的熱流：雜訊往上捲、上下比左右細碎（熱柱一條一條往上）；最多約 2.6 個內部像素
    vec2 hn = textureLod(noise2d, uv * vec2(9.0, 5.5) + vec2(0.0, -frameTimeCounter * 1.3), 0.0).rg - 0.5;
    vec2 huv = uv + hn * (hb * 2.6) * rf_screen.zw;
    return isSkyDepth(textureLod(RealDepth, huv, 0.0).r) ? color : textureLod(RealScene, huv, 0.0).rgb;
}
#endif

vec4 finalize(vec2 uv, vec3 color, float d) {
#ifdef AB_FINALFLOOR   // 效能探測：什麼都不做（這個 pass 的底線）
    return vec4(color * 0.06, 1.0);
#endif
#if defined FINAL_MIN || defined AB_FINALMIN   // 效能剖析：只做曝光與色調映射（AB_FINALMIN：同一場 A/B）
    return vec4(agx(max(color, vec3(0.0)) * exposureNow()), 1.0);
#endif
#if defined LAVA_HEAT && defined FINAL_RESAMPLE && !defined AB_NOLAVAHEAT
    color = applyLavaHeat(uv, color, d);
#endif
    bool sky = isSkyDepth(d);
    vec3 view = screenToView(uv, d);
    float dist = length(view);
    vec3 dirW = viewDirToWorld(view / max(dist, 1e-5));
#if !defined NETHER && !defined END && !defined AB_NOHEAT
    float heat = sky ? 0.0 : heatHaze();
    if (heat > 0.001) {
#ifdef FINAL_RESAMPLE
        // 熱霾：遠處的景物隨上升的熱空氣抖動（25 格外漸強，最多約一個半像素；之後 TAA 把它抹成一層微微的閃動）
        vec2 hn = textureLod(noise2d, uv * vec2(7.0, 4.0) + vec2(0.0, -frameTimeCounter * 0.8), 0.0).rg - 0.5;
        vec2 huv = uv + hn * (heat * smoothstep(25.0, 140.0, dist) * 3.0) * rf_screen.zw;
        if (!isSkyDepth(textureLod(RealDepth, huv, 0.0).r)) color = textureLod(RealScene, huv, 0.0).rgb;
#endif
        // 下蜃景：視線往下 0 到 1.15 度、120 格外——那個方向的光線其實是從天空彎下來的（貼著地面的那一條，遠方的山只有底部）
        float down = -dirW.y;
        if (down > 0.0 && down < 0.02 && dist > 120.0) {
            float band = (1.0 - smoothstep(0.003, 0.02, down)) * smoothstep(120.0, 300.0, dist);
            float flick = 0.65 + 0.35 * sin(frameTimeCounter * 5.0 + dot(dirW.xz, vec2(173.0, 211.0)) + down * 900.0);
            color = mix(color, skyEnv(vec3(dirW.x, down, dirW.z)), heat * band * flick * 0.6);
        }
    }
#endif
    float eyeSky = rf_weather.w;
    // 低頻 pass 輪替（rf_biome.w：1 = 這一幀沒算雲霧、2 = 沒算泛光）：照這個點的深度投到它們上一次算的那一幀去讀，
    // 轉頭時雲、霧和光暈才會跟著地形，不會慢一兩幀
    int stale = int(rf_biome.w + 0.5);
    vec2 volUv = uv, bloomUv = uv, fogUv = uv;   // fogUv：霧與天空介質（和雲分開輪替，rf_biome.w 的 8）
    if (stale != 0) {
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
        vec4 ndc = vec4(uv * 2.0 - 1.0, d, 1.0);
#else
        vec4 ndc = vec4(uv * 2.0 - 1.0, d * 2.0 - 1.0, 1.0);
#endif
        if ((stale & 1) != 0) {
            vec4 rc = rf_volReproject * ndc;
            if (rc.w > 1e-7) volUv = rc.xy / rc.w * 0.5 + 0.5;
        }
        if ((stale & 2) != 0) {
            vec4 rc = rf_bloomReproject * ndc;
            if (rc.w > 1e-7) bloomUv = rc.xy / rc.w * 0.5 + 0.5;
        }
        if ((stale & 8) != 0) {
            vec4 rc = rf_fogReproject * ndc;
            if (rc.w > 1e-7) fogUv = rc.xy / rc.w * 0.5 + 0.5;
        }
    }
#ifndef AB_FOGNOJIT
    // 近處的霧在 1/4 解析度（每軸）：每一格是自己那幾次取樣的平均，各格的雜訊互不相關，放大後是一格格的馬賽克（雨夜燈旁最明顯）。
    // 每幀把取樣點錯開半格以內（R2 序列），TAA 累積幾幀就等於在相鄰的格子間再平均一次：不多取樣，馬賽克變成平滑的漸層。AB_FOGNOJIT = 以前
    // 天空的像素不錯開（2026-12-04「天空真的還是會抖」）：天空介質（sky_medium.fsh）裡含雲，每幀錯開最多兩個內部像素，雲的邊緣
    // 跑出 TAA 的鄰域夾取範圍，TAA 跟著這一幀走——240 Hz 的螢幕上整片天空在抖。天空改用 B 樣條放大（下面），不馬賽克也不抖。
    // AB_SKYJIT = 以前（天空也錯開）
#ifdef AB_SKYJIT
    fogUv += (rf_noise.xy - 0.5) / rf_world.zw;
#else
    if (!sky) fogUv += (rf_noise.xy - 0.5) / rf_world.zw;
#endif
#endif

    if (isEyeInWater == 1) {
        // 在水裡：整段視線都有吸收與散射
#if defined NETHER || defined END
        vec3 T = exp(-WATER_EXT * (sky ? 96.0 : dist));
        color = color * T + waterInscatter(vec3(0.08), T);
#elif defined AB_NOUW   // 效能 / 畫面 A/B：以前的水下（眼睛所在深度的光，均勻的水）
        vec3 T = exp(-WATER_EXT * (sky ? 96.0 : dist));
        float depthBelow = (1.0 - eyeSky) * 15.0;
        vec3 inLight = (skyIrradianceUp() + directLightColor() * 0.6) * exp(-WATER_EXT * depthBelow) * smoothstep(0.0, 0.2, eyeSky);
        color = color * T + waterInscatter(inLight, T);
#else
        // 這片水自己的介質（生態域的水色：沼澤的水濁而綠、暖洋偏青；Real.waterAtCamera）。散射進視線的光是體積 pass
        // 沿視線步進好的（含穿過陰影、被水面聚起來的光柱；volumetric.fsh 的 marchWater：每單位不透明度的光，a = 2）。
        // 體積 pass 還沒輪到水的模式（剛下水那一幀、沒開體積 pass）時，用眼睛所在深度的光估一個均勻的
        vec3 ext = rf_water.xyz;
        vec3 T = exp(-ext * (sky ? 96.0 : dist));
        vec4 wv = textureLod(RealFog, fogUv, 0.0);
        vec3 inL = wv.rgb;
        if (wv.a < 1.5) {
            float depthEye = max(rf_water.w - cameraPosition.y, 0.0);
            vec3 E = (skyIrradianceUp() + directLightColor() * 0.6) * rf_waterScat.w;
            inL = E * exp(-ext * depthEye) * (0.25 / PI) * (rf_waterScat.xyz / ext);
        }
        color = color * T + inL * (1.0 - T);
#endif
    } else if (isEyeInWater == 2) {
        color = mix(color, vec3(1.6, 0.45, 0.06), 1.0 - exp(-dist * 1.2));   // 岩漿
    } else if (isEyeInWater == 3) {
        color = mix(color, vec3(0.33, 0.37, 0.42), 1.0 - exp(-dist * 0.9));   // 細雪
    } else {
#if defined NETHER && defined AB_NONETHER
        if (!sky) color = mix(color, srgbToLinear(fogColor) * 0.9, 1.0 - exp(-dist * 0.012 * FOG_DENSITY));   // 畫面 A/B：以前的均勻霧
#elif defined NETHER
        // 貼著岩漿海最濃、被岩漿照成橘紅色的煙霧（nether.glsl）；天空像素（虛空）的顏色天空 pass 已經用同一個式子算好
        if (!sky) {
            vec4 nf = netherFog(cameraPosition.y, dirW.y, dist);
            color = color * nf.a + nf.rgb;
        }
#elif defined END
        // IterationT 的末地霧：只加不減，沿著行星環的平面最濃、迎著黑洞更亮；天空也加（當成 512 格遠）
        color += itEndFog(sky ? 512.0 : dist, dirW, rf_lightDir.xyz) * (IT_K * FOG_DENSITY);
#else
#ifdef SKY_MEDIUM
        // 天空像素：視線上的介質只和方向有關，sky_medium.fsh 已經在 1/4 解析度算好（skyMedium：天空 × X + Y），一次取樣
        if (sky) {
            vec2 medUv = fogUv;   // 天空介質和霧同一幀算
#ifdef AB_SKYJIT
#ifdef REAL_RATE
            // （以前）一次著色 2x2 個像素的天空：取樣點正好落在雲緩衝的格子中心，雲的輪廓會變成一格一格的。高幀率時每幀錯開半格左右，
            // 想靠時間累積（taa_ldr.fsh）與 240 Hz 的螢幕平均成柔的邊——實際上雲的邊緣每幀跳，整片天空在抖
            if (gl_ShadingRateEXT != 0 && frameTime < 0.006) medUv += (rf_noise.xy - 0.5) * rf_screen.zw * 2.0;
#endif
            vec4 med = textureLod(RealSkyMedium, medUv, 0.0);
#else
            // 1/4 解析度的天空介質用三次 B 樣條放大（4 次雙線性）：雲的輪廓是柔的、不是一格一格，取樣點固定，每幀一樣
            vec4 med = textureBSpline(RealSkyMedium, medUv, vec2(textureSize(RealSkyMedium, 0)));
#endif
            color = color * med.a + med.rgb;
            // 雲裡的閃光（每幀加，不進雲的時間累積）：雲越厚越亮（med.a 是雲與空氣讓背後天空透過來的比例）
            if (lightningBoltPosition.w > 1.5) color += lightningFlashSky(dirW) * (1.0 - med.a);
        } else {
#endif
        vec3 sunW = rf_sunDir.xyz;
        vec3 l = rf_lightDir.xyz;
        float skyLit = smoothstep(0.0, 1.0, eyeSky);   // 洞穴裡的空氣沒有被天空照亮
        float cloudy = smoothstep(0.55, 0.95, cloudCoverNow());
        // 鏡頭在海平面上方、往地平線以下看出載入範圍：那是遠方的海面（見 distantSea），在 seaDist 格外
#ifdef AB_NOSEA   // 效能 A/B：關掉遠方的海面
        bool seaBelow = false;
#else
        bool seaBelow = dirW.y < -1e-4 && cameraPosition.y > 62.5;
#endif
        float seaDist = seaBelow ? max(cameraPosition.y - 62.0, 0.5) / -dirW.y : 0.0;
        if (sky && seaBelow) color = distantSea(dirW, sunW, l, skyLit);
        float entry = cameraPosition.y < CLOUD_BOTTOM ? (dirW.y > 0.005 ? (CLOUD_BOTTOM - cameraPosition.y) / dirW.y : 1e9)
                    : (cameraPosition.y > CLOUD_TOP ? (dirW.y < -0.005 ? (CLOUD_TOP - cameraPosition.y) / dirW.y : 1e9) : 0.0);
        // 雲（1/4 解析度、時間累積過）：在雲層入口之後的東西（天空、遠山）才會被雲遮住；載入範圍邊緣融進背後的天空時也要。
        // 其餘的像素（雲層前面的地形，畫面上大半）不必取樣（B 樣條放大要 4 次）
#if defined AB_CLOUDBIL || defined SKY_MEDIUM   // AB_CLOUDBIL：效能 A/B，只取一次雙線性；SKY_MEDIUM：雲已經平滑過，一次雙線性
        vec4 cl = sky || dist > entry || dist > farVisible * 0.8 ? textureLod(RealClouds, volUv, 0.0) : vec4(0.0);
#elif defined AB_NOCLOUDTAP   // 效能探測：不取雲
        vec4 cl = vec4(0.0);
#else
        vec4 cl = sky || dist > entry || dist > farVisible * 0.8
                ? textureBSpline(RealClouds, volUv, vec2(textureSize(RealClouds, 0))) : vec4(0.0);
#endif
        if (cl.a > 0.001 && (sky || dist > entry)) {
            color = color * (1.0 - cl.a) + cl.rgb;
            if (lightningBoltPosition.w > 1.5) color += lightningFlashSky(dirW) * cl.a;   // 雲裡的閃光（每幀加）
        }
        // 近處（FOG_RANGE 以內）由體積 pass 步進（含光束）；這裡先處理更遠的部分，再把近處疊在最前面
        float from = FOG_RANGE;
        // 空氣透視：霧霾散射的是天空自己的光，所以遠方的陸地（和遠方的海面）會染上它背後天空的顏色。
        // 背後天空的顏色（查表）只在真的用得到的像素才算：近處的地面和天空本身都不需要
        float airDist = sky ? seaDist : dist;
#ifdef AB_NOAIR   // 效能探測：沒有空氣透視
        airDist = 0.0;
#endif
        vec3 air = vec3(0.0);
        if (airDist > from || (seaBelow && !sky && dist > farVisible * 0.8)) {
            vec3 airDir = normalize(vec3(dirW.x, max(dirW.y, 0.02), dirW.z));
            air = mix(skyLut(airDir, sunW), horizonRadiance(), cloudy) * skyLit;
        }
        if (airDist > from) {
            vec3 T = exp(-airExtinctionNow() * (airDist - from));
            color = color * T + air * (1.0 - T);
        }
        // 載入範圍的邊緣：陸地淡入「它背後的東西」——天空（和緊鄰的天空像素一樣的查表、遠方的雲與雲靄），或地平線
        // 以下的遠方海面（也過同樣距離的空氣透視）；之後兩者一起過地面霧（邊緣的陸地當成和背後一樣遠）和近處的霧，
        // 地平線上的陸地與天空、近處的水與遠方的海都接得起來，沒有接縫。只有最外圈兩成的距離要算
        float edge = sky ? 1.0 : smoothstep(farVisible * 0.8, farVisible, dist);
#ifdef AB_NOEDGE   // 效能探測：載入範圍的邊緣不淡入
        if (!sky) edge = 0.0;
#endif
        if (!sky && edge > 0.0) {
            vec3 behind;
            if (seaBelow) {
                behind = distantSea(dirW, sunW, l, skyLit);
                float ad = max(seaDist, dist);
                if (ad > from) {
                    vec3 T = exp(-airExtinctionNow() * (ad - from));
                    behind = behind * T + air * (1.0 - T);
                }
            } else {
                behind = mix(skyLut(dirW, sunW), horizonRadiance(), cloudy) * skyLit;
            }
            behind = behind * (1.0 - cl.a) + cl.rgb;
            color = mix(color, behind, edge);
        }
        // 地面霧（閉式解）。天空的霧算到 6000 格；地平線以下（載入範圍外看到的「虛空」）其實是遠方的海面，
        // 算到視線碰到海平面為止——不然視線會往地底一路穿過最濃的霧，地平線下方被塗成一條平的霧色帶
        float base = groundFogNow();
#ifdef AB_NOGFOG   // 效能探測：沒有地面霧
        base = 0.0;
#endif
        if (base > 2e-5 || rf_invFog.y > 0.0) {   // 地面霧或清晨的霧海（fog.glsl invFogDepth）
            float toSky = dirW.y < -1e-4 ? min(6000.0, max(cameraPosition.y - 62.0, 1.0) / -dirW.y) : 6000.0;
            float to = mix(dist, toSky, edge);
            if (to > from) {
                float tau = fogOpticalDepth(cameraPosition.y + dirW.y * from, dirW.y, to - from, base);
                // 視線往上很快就離開地面霧：幾乎沒有霧的像素（大部分的天空）不必再算霧的亮度
                if (tau > 1e-4) {
                    float Tf = exp(-tau);
                    vec3 fogLight = directLightColor() * mix(phaseHG(dot(dirW, l), 0.72), 1.0 / (4.0 * PI), 0.35)
                                  + skyIrradianceUp() * (0.8 / (4.0 * PI));
                    color = color * Tf + fogLight * skyLit * (1.0 - Tf);
                }
            }
        }
        // 近處的霧（含光束）在最前面
#ifndef AB_NOFOGTAP   // 效能探測：不取近處的霧
        vec4 fg = textureLod(RealFog, fogUv, 0.0);
#ifdef AB_FARSHAFTS
        vec3 behindF = color * (1.0 - fg.a);
        // 雲隙光讓散射光是負的（被雲擋掉的那份陽光散射）：最多扣掉後面六成的光
        color = max(behindF + fg.rgb, 0.4 * behindF);
#else
        color = color * (1.0 - fg.a) + fg.rgb;
#endif
#endif
#ifdef SKY_MEDIUM
        }
#endif
#endif
    }

    // ---------------------------------------------------------------- 眼睛
#if !defined NETHER && !defined END && !defined EXPOSURE_TEX && !defined AB_NOGLARE
    // 太陽的眩光（CIE 的失能眩光：遮幕亮度 = 10 × 照度 / 角度²）：光在眼睛、鏡頭裡散射，太陽周圍罩上一層光——泛光緩衝的太陽
    // 被 R11G11B10F 截在 60000（真正的二十五分之一），而且只有幾十像素寬。強度取眼睛的一成多（相機的程度），被擋住就沒有
    if (rf_exposure.z > 0.002) {
        float th2 = max(2.0 - 2.0 * dot(dirW, rf_sunDir.xyz), 0.0);
        color += sunLightAtViewer() * (rf_exposure.z * 1.2 / (th2 * 3283.0 + 0.35));
    }
#endif
#if defined REAL_BLOOM && !defined AB_NOBLOOMFX   // AB_NOBLOOMFX：效能探測，不取泛光、不做局部曝光
    // 泛光（bloom.fsh）：四層光暈加總 → 平均後混進一小部分（rf_held.w；0 = 關）
    if (rf_held.w > 0.0) {
        vec3 blm = textureLod(RealBloom, bloomUv, 0.0).rgb * 0.25;
#if !defined END && !defined AB_NOLOCALEXP
        // 局部曝光（Wronski 2022 的 exposure fusion 最便宜的版本）：眼睛是局部適應的——白天從洞口、窗內往外看，外面不會
        // 白成一片、屋裡也不會黑成一片。泛光的四層模糊正好是「這附近有多亮」：和眼睛整體適應的亮度比，暗的地方提亮、
        // 亮的地方壓暗，最多 ±1 EV、只做一部分（LOCAL_EXPOSURE）。和周圍差很多的像素（物體邊緣、小亮點）退回整體曝光，
        // 不會在交界處出現光暈
        float adaptedSqrt = rf_exposure.y;
        if (adaptedSqrt > 0.0) {
            float q = inversesqrt(luminance(blm) + 1e-6);
            float m = clamp(adaptedSqrt * q, 0.5, 2.0);              // √(適應亮度 / 局部亮度)
            float lc = luminance(color);
            float pr = lc * q * q;                                    // 像素 / 局部
            float guide = saturate(1.0 - 0.25 * sqr(pr - 1.0));
            // 壓暗只給自己也亮的像素：星星、月亮、火把旁邊的夜空本來就暗，跟著壓暗會在亮點外面留一圈黑暈
            if (m < 1.0) guide *= smoothstep(0.10, 0.80, lc / sqr(adaptedSqrt));
            color *= mix(1.0, m, LOCAL_EXPOSURE * guide);
        }
#endif
        color = mix(color, blm, rf_held.w);
    }
#endif
    float exposure = exposureNow() * exp2(EXPOSURE_BIAS);
    color = max(color, vec3(0.0));
#ifdef END
    color = itAces(color * exposure);   // 末地：IterationT 的曝光（exposure.fsh）與 ACES，沒有夜視
#else
    // 夜視只在很暗的時候有作用（亮度低於 PURKINJE_MAX_LUM）：亮的像素直接跳過，省下對數與分支
    if (luminance(color) < PURKINJE_MAX_LUM) color = purkinje(color);
    color = agx(color * exposure);
#endif
#ifndef FINAL_NO_DITHER   // 寫進 10 位元的中間畫面（之後還要 TAA 放大）時不抖動，最後輸出才抖動
    color += (ign(gl_FragCoord.xy) - 0.5) / 255.0;
#endif
    return vec4(color, 1.0);
}

#endif
