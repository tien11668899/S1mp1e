// S1mp1e Real — 空氣裡的介質：
//   空氣（Rayleigh）與懸浮微粒（霧霾）：一直都在，遠方的陸地因此泛藍變淡；被陽光照到的微粒向前散射，
//     被樹、山、建築擋住的地方沒有，於是陽光的方向出現一道道光束（地景散射）
//   地面霧：貼著地面、隨高度變稀的水氣。清晨凝結、下雨時瀰漫，濕的生態域更濃
// 近處（FOG_RANGE 以內）沿視線步進、每一步查陰影貼圖和雲影；更遠的用閉式解接下去。要先 include shadowing.glsl、clouds.glsl。
// 渲染器版：沿視線步進要用陰影貼圖，接上陰影之前（沒有 REAL_SHADOWS）只有閉式解的部分。
#ifndef REAL_FOG_GLSL
#define REAL_FOG_GLSL

const float FOG_HEIGHT = 28.0;    // 地面霧的密度每升高這麼多格降到 1/e
const float FOG_RANGE = 224.0;    // 步進的最遠距離

// 懸浮微粒的消光係數（每格）：晴天能見度約 15 公里；濕的生態域與雨天更濃，又乾又熱的地方帶塵土。
// 降水照生態域（rf_climate）：沙漠下雨時那裡沒有雨（原版看不到），下雪的能見度比下雨更低
float airHaze() {
    float hum = humidity();
    float dust = saturate(temperature() - 1.0) * (1.0 - hum);
    return (0.00024 + 0.00022 * hum + 0.00035 * dust + (rf_climate.x + rf_climate.y * 2.5) * 0.0012) * FOG_DENSITY * LAND_SCATTERING;
}
// 空氣（Rayleigh）加懸浮微粒的消光，三個波長；塵土讓藍光多散掉一點，遠方偏黃
vec3 airExtinction() {
    float dust = saturate(temperature() - 1.0) * (1.0 - humidity());
    return vec3(airHaze()) * mix(vec3(1.0), vec3(0.85, 1.0, 1.35), dust) + RAYLEIGH_SCATTER * 0.0015;
}

// 地面霧在海平面處的消光係數（每格）
float groundFog() {
    float t = float(worldTime % 24000);
    // 遊戲刻 0 = 早上六點：日出前兩小時到日出後兩個多小時有晨霧
    float dawn = saturate(smoothstep(21500.0, 23500.0, t) + (1.0 - smoothstep(600.0, 2900.0, t)) * step(t, 3000.0));
    float h = humidity();
    return (0.0045 * dawn * (0.25 + h) + 0.0055 * (rf_climate.x + rf_climate.y * 1.5) + 0.0008 * h * h) * FOG_DENSITY;
}
// 每幀不變的量：大氣常數 pass（atmo_const，第 6、7 格）算好，各著色器直接讀，不必每個像素重算一次
#ifndef REAL_NO_ATMO
float groundFogNow() { return atmoConst(6).x; }
float airHazeNow() { return atmoConst(6).y; }
vec3 airExtinctionNow() { return atmoConst(7); }
#else
float groundFogNow() { return groundFog(); }
float airHazeNow() { return airHaze(); }
vec3 airExtinctionNow() { return airExtinction(); }
#endif
// 逆溫層霧海（2026-12-04）：晴朗無風的清晨，夜裡變冷的空氣往低處流、在谷底凝成一層平頂的霧（輻射霧），山脊、山頂露在霧上面；
// 日出後從上面慢慢被曬散。Java（Real.updateFogSea）決定哪天早上有（越濕的生態域、剛下過雨越常有）、霧頂多高（周圍地形高度的
// 第 35 百分位 + 4 格：谷底、河道、海面上有霧，山丘露出來）、多濃、什麼時候散；rf_invFog.y = 0 時不算（大部分的時候）
float invFogAt(float worldY) {
    return rf_invFog.y * FOG_DENSITY * (1.0 - smoothstep(rf_invFog.x - rf_invFog.z, rf_invFog.x + rf_invFog.z, worldY));
}
// 霧層密度（霧頂附近線性過渡）對高度的積分（差值才有意義）
float invFogF(float y) {
    float a = rf_invFog.x - rf_invFog.z, b = rf_invFog.x + rf_invFog.z;
    float c = b - min(y, b);
    return y <= a ? y - a : 0.5 * (b - a) - 0.5 * c * c / (b - a);
}
// 從高度 y0 朝 dirY 走 dist 格，穿過霧層的光學深度（閉式解：步進的每一段都用它，薄薄的霧層不會被一大步跳過）
float invFogDepth(float y0, float dirY, float dist) {
    if (rf_invFog.y <= 0.0) return 0.0;
    if (abs(dirY) * dist < 1e-3) return invFogAt(y0) * dist;
    return rf_invFog.y * FOG_DENSITY * (invFogF(y0 + dirY * dist) - invFogF(y0)) / dirY;
}
float fogDensityAt(float worldY, float base) { return base * exp(-max(worldY - 62.0, 0.0) / FOG_HEIGHT) + invFogAt(worldY); }

// 從高度 y0 朝 dirY 方向走 dist 格，穿過的地面霧的光學深度（指數高度霧的閉式解）
float fogOpticalDepth(float y0, float dirY, float dist, float base) {
    float k = max(dirY * dist / FOG_HEIGHT, -30.0);
    float f = abs(k) > 1e-3 ? (1.0 - exp(-k)) / k : 1.0;
    return base * exp(-max(y0 - 62.0, 0.0) / FOG_HEIGHT) * dist * f + invFogDepth(y0, dirY, dist);
}

#ifdef REAL_FOG_BLOCK
// 霧裡的方塊光（volumetric.fsh）：火把、燈籠照亮周圍的霧——雨夜、霧裡的燈有一圈光暈，洞穴裡的岩漿把霧染紅。
// 這一點的光照等級從 RealLightVolume 的方向貼圖讀（a 的高 4 位），顏色照彩色方塊光（light_volume.glsl）。
// 要先 include light_volume.glsl；rf_camFrac.w = 1 才有貼圖
uniform sampler2D RealLightDir;
vec3 fogBlockLight(vec3 p) {
    ivec3 c = ivec3(floor(p + rf_lightVol.xyz));
    if (any(lessThan(c, ivec3(0))) || any(greaterThanEqual(c, ivec3(96, 64, 96)))) return vec3(0.0);
    int lvl = int(texelFetch(RealLightDir, ivec2((c.y & 7) * 96 + c.x, (c.y >> 3) * 96 + c.z), 0).a * 255.0 + 0.5) >> 4;
    if (lvl < 1) return vec3(0.0);
    float l = float(lvl) * (1.0 / 15.0), d = 15.0 - float(lvl);
    float k = 12.0 * max(1.0 / ((d + 1.0) * (d + 1.0)) - 1.0 / 256.0, 0.0) + 0.15 * l * l;   // lighting.glsl 的 blockLightK
    return blockLightColourAt(p, vec3(0.0)) * k;
}
#endif

#ifdef REAL_FOG_MIST
// 雨霧：雨滴打在地上濺起的細水霧、雨裡蒸起的水氣——貼著地形（不是貼著海平面：山上下雨一樣白濛濛），
// 離地越高越淡（約 6 格降到 1/e）。地形高度從頂面高度圖讀（RealHeightMap：7 x 7 格平均，世界座標 & 255 環狀排列）
uniform sampler2D RealHeight;
float groundMistAt(vec3 pW) {
    float hG = textureLod(RealHeight, (pW.xz + 0.5) * (1.0 / 256.0), 0.0).r;
    return exp(-max(pW.y - hG, 0.0) * (1.0 / 6.0));
}
#endif

#if !defined NETHER && !defined END && defined REAL_SHADOWS
const int FOG_STEPS = 6;
// 沿視線步進近處的空氣與地面霧。l / lightCol：方向光；ambientUp：天空照度（已乘上眼睛處的天空可見度）。
// 回傳 rgb = 散射進視線的光，a = 不透明度
vec4 marchFog(vec3 dirW, float maxDist, float dither, vec3 l, vec3 lightCol, vec3 ambientUp) {
    float base = groundFogNow();
    float haze = airHazeNow();
    float range = min(maxDist, FOG_RANGE);
    float dt = range / float(FOG_STEPS);
    float cosT = dot(dirW, l);
    // 相位：水滴與微粒強烈向前散射（朝光源看最亮），空氣分子是 Rayleigh
    float phaseFog = mix(phaseHG(cosT, 0.72), 1.0 / (4.0 * PI), 0.35);
    float phaseHaze = mix(phaseHG(cosT, 0.76), 1.0 / (4.0 * PI), 0.2);
    vec3 ray = RAYLEIGH_SCATTER * 0.0015;
    float phaseRay = 3.0 / (16.0 * PI) * (1.0 + cosT * cosT);
    vec3 amb = ambientUp / (4.0 * PI);
    vec3 scat = vec3(0.0);
    float T = 1.0;
    // 沿視線不變或線性變化的量在迴圈外算好（渲染器版的優化，結果和逐步算一樣）：
    //   陰影裁切座標是視線距離的一次函數；地面霧的密度每一步乘上同一個比例（指數高度霧）；
    //   雲影變化很慢（雲有幾百格大）：只在步進範圍的兩端各查一次，中間線性內插（以前每一步三次噪聲取樣）
    float t0 = dither * dt;
    vec3 sc0 = shadowClipPos(dirW * t0);
    vec3 scStep = mat3(rf_shadowMVP) * (dirW * dt);
    float y0 = cameraPosition.y + dirW.y * t0;
    float fogNow = fogDensityAt(y0, base);
    float fogStep = exp(-dirW.y * dt / FOG_HEIGHT);
    float cloudA = cloudShadow(cameraPosition + dirW * t0, l);
    float cloudB = cloudShadow(cameraPosition + dirW * (t0 + dt * float(FOG_STEPS - 1)), l);
#if defined REAL_FOG_MIST && !defined AB_NORAINMIST
    // 雨、雪越大，貼地的水霧越濃（大雨時離地幾格內的能見度一兩百格）；頂面高度圖還沒填好時不算
    float mistK = rf_world.x > 0.5 ? (rf_climate.x * 0.010 + rf_climate.y * 0.012) * FOG_DENSITY : 0.0;
#endif
    for (int i = 0; i < FOG_STEPS; i++) {
        float t = t0 + float(i) * dt;
        // 海平面以下的霧不再變濃（和 fogDensityAt 一樣在海平面截住）
        float fog = min(fogNow, base);
        fogNow *= fogStep;
        // 逆溫層的霧：這一段的平均密度（閉式解；霧頂那一兩格的過渡也照實算）
        float inv = invFogDepth(cameraPosition.y + dirW.y * t, dirW.y, dt) * (1.0 / dt);
#if defined REAL_FOG_MIST && !defined AB_NORAINMIST
        if (mistK > 0.0) fog += mistK * groundMistAt(cameraPosition + dirW * t);
#endif
#ifndef AB_NOMIST   // 效能 / 畫面 A/B：均勻的霧
        // 晨霧、雨霧不是一片均勻的：兩個尺度的噪聲讓它一團一團、一縷一縷地飄（隨風慢慢走）；沒有霧的天氣（base = 0）不取樣
        if (base > 1.2e-3) {
            vec2 mp = cameraPosition.xz + dirW.xz * t;
            float m = textureLod(noise2d, mp * (1.0 / 173.0) + cloudWind() * 0.003, 0.0).r * 0.62
                    + textureLod(noise2d, mp * (1.0 / 47.0) - cloudWind() * 0.005, 0.0).g * 0.38;
            fog *= max(0.15 + 2.6 * (m - 0.30), 0.06);
        }
#endif
        fog += inv;
        // 這一點照不照得到方向光：陰影貼圖（陰影距離邊緣淡出成照得到），再乘上雲影。
        // 渲染器版：沒有硬體比較取樣，單點自己比較（每幀的步進起點不同，交給時間累積平均）
        vec3 sc = sc0 + scStep * float(i);
        vec2 sp = distortShadow(sc.xy) * 0.5 + 0.5;
        bool inMap = all(greaterThan(sp, vec2(0.0))) && all(lessThan(sp, vec2(1.0)));
        float vis1 = inMap ? step(shadowDepthOf(sc.z) - 0.0001, textureLod(shadowtex1, sp, 0.0).r) : 1.0;
        vec3 vis = vec3(vis1);
#if defined REAL_VK && !defined AB_NOGLASSBEAM
        // 彩色玻璃後面的光束（2026-12-04）：擋住這一點的是半透明的（shadowcolor0 的 a ≈ 0.5：染色玻璃、冰）就帶著它的透光色，
        // 不是黑的——地面上的影子早就染色了（shadows.glsl shadowTint），霧裡的光束現在也一樣。只在 Vulkan（OpenGL 的貼圖單元不夠）
        if (inMap && vis1 < 0.5) {
            vec4 f = textureLod(shadowcolor0, sp, 0.0);
            if (f.a > 0.25 && f.a < 0.75) vis = srgbToLinear(f.rgb);
        }
#endif
        vis = mix(vis, vec3(1.0), smoothstep(shadowDistance * 0.75, shadowDistance * 0.95, t));
        vis *= mix(cloudA, cloudB, float(i) / float(FOG_STEPS - 1));
#ifdef REAL_TERRAIN_SHADOW_GLSL   // 山的長影裡沒有光束（terrain_shadow.glsl）
        if (rf_tsh0.w > 0.0) vis *= terrainShadowAt(dirW * t);
#endif
        vec3 sigmaS = vec3(fog + haze) + ray;
        vec3 Ls = lightCol * vis * (vec3(fog * phaseFog + haze * phaseHaze) + ray * phaseRay) + amb * sigmaS;
#if defined REAL_FOG_BLOCK && !defined AB_NOFOGBLOCK && defined AB_ISOGLOW
        // （畫面 A/B 的 AB_ISOGLOW = 以前）方塊光照亮的霧：等向散射（各方向一樣亮的光暈）；鏡頭 44 格內才有資料。
        // 現在是 volumetric.fsh 的 lampGlow（往前散射、在燈的周圍取樣）
        if (rf_camFrac.w > 0.5 && t < 44.0) Ls += fogBlockLight(dirW * t) * ((fog + haze) * (1.0 / PI));
#endif
        float ext = fog + haze + ray.g;
        float Ts = exp(-ext * dt);
        scat += Ls / max(ext, 1e-7) * (T * (1.0 - Ts));   // 能量守恆的步進
        T *= Ts;
    }
    return vec4(scat, 1.0 - T);
}
#endif

#endif
