#version 460
// S1mp1e Real — 近處的霧（含光束），在 1/4 解析度（每軸 1/4，像素數 1/16）算，再靠時間累積把雜訊抹平：
// 每幀每條視線只走少少幾步、起點隨機錯開，新的結果和上一幀同一個位置的結果混合（重投影）。光影包 volumetric.glsl 的移植。
//   輸出：rgb 散射光（含穿過遮擋物的光束），a 不透明度；鏡頭在水裡時是水裡的光束（VOL_WATER）。雲在 clouds.fsh
// 歷史是另外一張（上一次的輸出），Java 端輪流交換。
#define REAL_NOISE3D
#define REAL_SHADOWS
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#include <liquidglass:real/atmosphere.glsl>
#include <liquidglass:real/noise.glsl>
#include <liquidglass:real/clouds.glsl>
#include <liquidglass:real/shadows.glsl>
#include <liquidglass:real/terrain_shadow.glsl>
#include <liquidglass:real/light_volume.glsl>
#define REAL_FOG_BLOCK
#define REAL_FOG_MIST   // 雨霧貼著地形（fog.glsl 的 groundMistAt）
#include <liquidglass:real/fog.glsl>
#include <liquidglass:real/water.glsl>

uniform sampler2D RealDepth;
uniform sampler2D RealFogHistory;

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outFog;

// 這一幀的玩家空間位置，在「上一次算體積雲霧那一幀」的畫面上的 uv（z < 0：當時不在畫面裡）。
// 和泛光隔幀輪流時那一幀是兩幀前（rf_volPrev 由 Java 照當時的相機算好）
vec3 reproject(vec3 p) {
    vec4 c = rf_fogPrev * vec4(p, 1.0);   // 霧自己的上一次（Real.fogThisFrame：和雲分開輪替）
    if (c.w <= 0.0) return vec3(0.0, 0.0, -1.0);
    vec2 uv = c.xy / c.w * 0.5 + 0.5;
    bool inside = all(greaterThan(uv, vec2(0.0))) && all(lessThan(uv, vec2(1.0)));
    return vec3(uv, inside ? 1.0 : -1.0);
}

// 鏡頭在水裡：沿視線步進那片水（越近越密：第 i 步在 (i + 抖動)² / N² 的位置），每一點照到的陽光 = 陰影貼圖（水面上方的
// 東西擋住的地方沒有）× 水面的焦散（光被聚成一道道往下斜的光柱，water.glsl 的 waterCaustics）× 從水面斜著穿下來那段水的
// 穿透率；水裡的散射光（水面透進來的天空光）也越深越暗。海水強烈向前散射（Petzold 的量測；Mobley《Light and Water》）：
// 迎著水裡的陽光看最亮。視線最多走到水面（往上看時）或 72 格（再遠幾乎看不見）。
// 回傳 rgb = 視線上「每單位不透明度」散射進來的光：最後合成用全解析度的距離自己算穿透率，近處的魚、遠處的牆各用各的，
// 四分之一解析度放大時物體邊緣不會鑲一圈亮邊；a = 2（水的模式：和空氣的霧分開，進出水面時不會混到另一種的歷史）
const int WATER_STEPS = 10;
vec4 marchWater(vec3 dirW, float maxDist, float dither) {
    vec3 ext = rf_water.xyz, scat = rf_waterScat.xyz;
    float range = maxDist;
    if (dirW.y > 1e-4) range = min(range, max(rf_water.w - cameraPosition.y, 0.0) / dirW.y);
    range = clamp(range, 0.05, 72.0);
    vec3 dl = rf_waterSun.xyz;
    float ph = mix(phaseHG(-dot(dirW, dl), 0.8), 1.0 / (4.0 * PI), 0.25);
    vec3 l = rf_lightDir.xyz;
    vec3 sunTop = directLightColor() * (cloudShadow(cameraPosition, l) * smoothstep(0.0, 0.08, l.y));
    // 水面透進來的天空光 + 一小部分陽光（水的多次散射、水底反射回來的）：和 underwaterLight 的水中散射光同一個量
    vec3 ambTop = (skyIrradianceUp() + sunTop * (saturate(-dl.y) * 0.15)) * rf_waterScat.w * (1.0 / (4.0 * PI));
    vec3 scO = shadowClipPos(vec3(0.0));
    vec3 scD = mat3(rf_shadowMVP) * dirW;
    float surfDepth0 = rf_water.w - cameraPosition.y;
    vec3 S = vec3(0.0), T = vec3(1.0);
    const float INV = 1.0 / float(WATER_STEPS);
    for (int i = 0; i < WATER_STEPS; i++) {
        float a = float(i) * INV, b = a + INV, f = (float(i) + dither) * INV;
        float t = range * f * f;
        float dt = range * (b * b - a * a);
        float depth = max(surfDepth0 - dirW.y * t, 0.0);
        float s = depth * rf_waterSun.w;
        vec3 sc = scO + scD * t;
        vec2 sp = distortShadow(sc.xy) * 0.5 + 0.5;
        float vis = (all(greaterThan(sp, vec2(0.0))) && all(lessThan(sp, vec2(1.0))))
                  ? step(shadowDepthOf(sc.z) - 0.0001, textureLod(shadowtex1, sp, 0.0).r) : 1.0;
        vec2 entry = dirW.xz * t + cameraPosition.xz - dl.xz * s;
        float sun = vis * waterCaustics(entry, depth, frameTimeCounter, 0.0) * ph;
        vec3 Ls = scat * (sunTop * sun * exp(-ext * s) + ambTop * exp(-ext * (depth * 1.2)));
        vec3 Ts = exp(-ext * dt);
        S += Ls / ext * T * (1.0 - Ts);   // 能量守恆的步進
        T *= Ts;
    }
    return vec4(S / max(1.0 - T, vec3(1e-4)), 2.0);
}

#if !defined NETHER && !defined END && defined AB_FARSHAFTS
// （預設不開，AB_FARSHAFTS 才編進去。2026-12-03 試過：走到 4000 格時天空出現一道道很好看的放射光柱，但大半是雲層以上那段
// 算出來的（雲影投影在雲層以上沒有意義）；限制在雲底以下之後光柱幾乎看不見，靠近太陽的雲反而被扣出灰黑的一塊——天空、雲
// 本來就沒有加上它們前面那段空氣的散射，用「扣掉」的方式做不對。要做得在雲、天空合成的地方把那段空氣的散射一起算）
// 雲隙光（從雲縫射出、橫過天空的光柱）的遠段。近處（FOG_RANGE 以內）的步進每一步都查雲影，光束是對的；更遠的空氣透視、
// 地面霧（最後合成的閉式解）卻當成整段都照得到陽光——雲縫之間的光柱、雲影裡暗下來的長條在 224 格外就沒了。
// 這裡沿視線在 224 到 4000 格之間走六步（等比的間距、每幀錯開，時間累積抹平），每一步查那裡被雲擋掉多少陽光
// （noise.glsl 的 cloudShadow，和近處同一個；不多讀貼圖：OpenGL 後端只有 12 個貼圖單元），算出被擋掉的那份陽光散射
// （空氣、霧霾、地面霧的密度與相位都和 marchFog 同一套），回傳要從近處霧的散射光裡扣掉的量（霧的緩衝是 16 位浮點，可以是負的；
// 最後合成是「後面 × (1 − a) + rgb」，所以扣的量先乘上近處霧的穿透率）。雲影的強度（太陽太低、下雨時淡掉）照樣乘上
vec3 farShafts(vec3 dirW, float sceneDist, float dither, vec3 l, vec3 lightCol) {
    float end = min(sceneDist, 4000.0);
    // 光柱在雲底下的空氣裡：往上看的視線走到雲底為止（雲和雲後面的天空本來就沒有加上這段空氣的散射，扣掉就變成黑洞）
    if (dirW.y > 0.02 && cameraPosition.y < CLOUD_BOTTOM) end = min(end, (CLOUD_BOTTOM - cameraPosition.y) / dirW.y);
    if (end <= FOG_RANGE * 1.05 || rf_cloudSh1.w <= 0.0 || l.y <= 0.0) return vec3(0.0);
    float cosT = dot(dirW, l);
    float haze = airHazeNow(), base = groundFogNow();
    vec3 ray = RAYLEIGH_SCATTER * 0.0015;
    float phaseFog = mix(phaseHG(cosT, 0.72), 1.0 / (4.0 * PI), 0.35);
    float phaseHaze = mix(phaseHG(cosT, 0.76), 1.0 / (4.0 * PI), 0.2);
    float phaseRay = 3.0 / (16.0 * PI) * (1.0 + cosT * cosT);
    const int N = 6;
    float lr = log(end / FOG_RANGE) / float(N);
    vec3 dS = vec3(0.0), T = vec3(1.0);
    float t0 = FOG_RANGE;
    for (int i = 0; i < N; i++) {
        float t1 = FOG_RANGE * exp(lr * float(i + 1));
        vec3 p = cameraPosition + dirW * mix(t0, t1, dither);
        float fogD = fogDensityAt(p.y, base);
        vec3 ext = vec3(fogD + haze) + ray;
        vec3 Ts = exp(-ext * (t1 - t0));
        float shade = 1.0 - cloudShadow(p, l);
        if (shade > 0.002) dS += (vec3(fogD * phaseFog + haze * phaseHaze) + ray * phaseRay) * (shade / ext) * T * (1.0 - Ts);
        T *= Ts;
        t0 = t1;
    }
    return dS * lightCol * rf_cloudSh1.w;
}
#endif

#if !defined NETHER && !defined END && !defined AB_ISOGLOW && !defined AB_NOFOGBLOCK
// 火把、燈籠在霧裡、雨裡的光暈：霧滴、雨滴把點光源的光大多往前散射（Henyey-Greenstein g ≈ 0.8；Narasimhan & Nayar 2003），
// 迎著燈看時燈的四周一圈亮（約 15° 內），背著看只剩一點點；晴朗的空氣裡幾乎沒有。以前在霧的 6 步步進裡等向散射（還多了 4 倍：
// 用了 1/π），一兩百格的步進只有一兩點落在燈附近：燈後面一大片斑駁的暖色，不是一圈光暈。
// 現在：視線前 40 格內沿線探三處，找光照等級最高那一格記著的光源（RealLightDir：照到每一格最亮的光源在哪），
// 在那盞燈的周圍做等角取樣（equi-angular sampling，Kulla & Fajardo 2012）三點——點都落在燈的附近，三點就夠平滑。
// 照度照距離衰減（和方塊光照亮表面的 blockLightK 同一條曲線），那一點的光照等級比直線傳過去該有的低很多（中間有牆）就不算。
// AB_ISOGLOW = 以前
vec3 lampGlow(vec3 dirW, float maxDist, float dither) {
    if (rf_camFrac.w < 0.5) return vec3(0.0);
    float base = groundFogNow(), haze = airHazeNow();
    float mistK = rf_world.x > 0.5 ? (rf_climate.x * 0.010 + rf_climate.y * 0.012) * FOG_DENSITY : 0.0;
    if (fogDensityAt(cameraPosition.y, base) + haze + mistK < 8e-4) return vec3(0.0);   // 晴朗的空氣：看不出光暈
    float tEnd = min(maxDist, 40.0);
    int best = 0, L0 = 0;
    ivec3 lc = ivec3(0);
    for (int k = 0; k < 3; k++) {
        ivec3 c = ivec3(floor(dirW * (tEnd * (float(k) + dither) * (1.0 / 3.0)) + rf_lightVol.xyz));
        if (any(lessThan(c, ivec3(0))) || any(greaterThanEqual(c, ivec3(96, 64, 96)))) continue;
        ivec4 dd = ivec4(texelFetch(RealLightDir, ivec2((c.y & 7) * 96 + c.x, (c.y >> 3) * 96 + c.z), 0) * 255.0 + 0.5);
        int lvl = dd.a >> 4;
        if (lvl > best) {
            best = lvl;
            L0 = dd.a & 15;
            lc = c + ivec3(dd.r & 31, dd.g & 31, dd.b & 31) - 16;
        }
    }
    if (best < 2 || L0 < 1) return vec3(0.0);
    vec3 Lp = vec3(lc) + vec3(0.5, 0.62, 0.5) - rf_lightVol.xyz;   // 燈（以相機為原點；火焰在格子中央偏上）
    float delta = dot(Lp, dirW);                                   // 視線上離燈最近的那一點
    float D = max(length(Lp - dirW * delta), 0.08);                // 燈到視線的距離
    float thA = atan(-delta, D), thB = atan(tEnd - delta, D);
    float span = thB - thA;
    if (span < 1e-4) return vec3(0.0);
    vec3 S = vec3(0.0);
    for (int i = 0; i < 3; i++) {
        float th = thA + span * ((float(i) + fract(dither + float(i) * 0.618034)) * (1.0 / 3.0));
        float t = delta + D * tan(th);
        vec3 p = dirW * t;
        vec3 toL = Lp - p;
        float r = length(toL);
        ivec3 c = ivec3(floor(p + rf_lightVol.xyz));
        float lv = 0.0;
        if (all(greaterThanEqual(c, ivec3(0))) && all(lessThan(c, ivec3(96, 64, 96))))
            lv = float(int(texelFetch(RealLightDir, ivec2((c.y & 7) * 96 + c.x, (c.y >> 3) * 96 + c.z), 0).a * 255.0 + 0.5) >> 4);
        // Minecraft 的光照等級照方塊步數遞減（斜著走最多 √3 倍）：比直線傳過去該有的（L0 − 1.75 r）低兩級以上 = 被擋住
        float occ = lv > 0.5 ? saturate(lv - (float(L0) - 1.75 * r - 2.5)) : 0.0;
        float dl = 15.0 - float(L0) + r;
        float E = 12.0 * max(1.0 / ((dl + 1.0) * (dl + 1.0)) - 1.0 / 256.0, 0.0);
        float sig = fogDensityAt(cameraPosition.y + p.y, base) + haze;
        if (mistK > 0.0) sig += mistK * groundMistAt(cameraPosition + p);
        float ph = mix(phaseHG(dot(toL, dirW) / max(r, 1e-3), 0.8), 1.0 / (4.0 * PI), 0.3);
        float invPdf = span * (D * D + (t - delta) * (t - delta)) / D;   // 等角取樣的機率密度 D / (span (D² + (t − δ)²)) 的倒數
        S += blockLightColourAt(p, vec3(0.0)) * (E * occ * ph * sig * exp(-sig * (t + r)) * invPdf);
    }
    return S * (1.0 / 3.0);
}
#endif

void main() {
    vec2 lowSize = rf_world.zw;   // 這張緩衝的大小（Java 決定：原生 4K 時維持 0.8 倍輸出的 1/4）
    ivec2 cpx = ivec2(texcoord * lowSize);
    float depth = textureLod(RealDepth, texcoord, 0.0).r;
    vec3 viewPos = screenToView(texcoord, depth);
    float sceneDist = isSkyDepth(depth) ? 1e6 : length(viewPos);
    vec3 dirW = normalize(viewDirToWorld(viewPos));
    int vfc = int(rf_sched.x + 0.5);   // 這個 pass 跑過幾次（輪替時不是每幀跑）：依序輪到每一格
    // 每幀錯開的起點：黃金比例的序列要照「這個像素第幾次重算」往前走。雲每 4 次才輪到、霧每 2 次：以前一律用幀數，
    // 每 4 次走 2.472（小數 0.472），只在兩群值之間來回——累積不到中間，雲裡留下固定的細直紋
    float dither = fract(ign(vec2(cpx)) + float((vfc >> 1) % 64) * 0.61803399);
    bool reset = rf_jitter.w > 0.5;

    // ---- 霧：雲影在步進裡逐點算（雲的縫隙也會在空氣裡投出光柱）；洞穴裡的空氣沒有天光
    // 棋盤格：每個像素隔一幀步進一次，另一幀沿用重投影過來的歷史（霧很平滑，看不出差別，步進的成本減半）
    vec3 l = rf_lightDir.xyz;
    float eyeSky = rf_weather.w;
    // 鏡頭在水裡：這張存的是水裡的光束（marchWater，a = 2），不是空氣的霧（最後合成的水下那段讀它）
    // VOL_WATER：鏡頭在水裡時 Java 換這個版本（RealPipelines.volumetricWater）；兩種步進各自一個管線
#if defined VOL_WATER && !defined AB_NOUW   // AB_NOUW：效能 / 畫面 A/B，以前的水下（水裡不步進）
    const bool water = true;
#else
    const bool water = false;
#endif
    vec3 rf = reproject(dirW * min(sceneDist, water ? 16.0 : 48.0));
    vec4 histF = textureLod(RealFogHistory, rf.xy, 0.0);
    bool fogHist = !reset && rf.z > 0.0 && histF.a >= 0.0 && (histF.a > 1.5) == water;
    bool fogUpdate = ((cpx.x + cpx.y + vfc) & 1) == 0 || !fogHist;
    vec4 fog = histF;
    if (fogUpdate) {
        fog = water ? marchWater(dirW, sceneDist, dither)
                    : marchFog(dirW, sceneDist, dither, l, directLightColor(), skyIrradianceUp() * smoothstep(0.0, 1.0, eyeSky));
#if !defined NETHER && !defined END && defined AB_FARSHAFTS
        if (!water) fog.rgb -= farShafts(dirW, sceneDist, dither, l, directLightColor()) * (1.0 - fog.a);
#endif
#if !defined NETHER && !defined END && !defined AB_ISOGLOW && !defined AB_NOFOGBLOCK
        if (!water) fog.rgb += lampGlow(dirW, sceneDist, dither);
#endif
    }

    // 水裡的光柱跟著水面的波浪動得比霧快：新的結果佔多一點。
    // 鏡頭的位置沒動（只轉頭或靜止，rf_sched2.z = 1：重投影是精確的）時新的結果只佔 0.15：每一格是自己的取樣的指數平均，
    // 0.28 時每格還留著四成的取樣雜訊（各格互不相關，放大四倍後是一格格的馬賽克：雨夜燈旁的霧最明顯），0.15 剩不到三成。AB_FOGEMA = 以前
#ifdef AB_FOGEMA
    float fogNew = water ? 0.4 : 0.28;
#else
    float fogNew = water ? 0.4 : (rf_sched2.z > 0.5 ? 0.15 : 0.28);
#endif
    outFog = fogHist ? (fogUpdate ? mix(histF, fog, fogNew) : histF) : fog;
}
