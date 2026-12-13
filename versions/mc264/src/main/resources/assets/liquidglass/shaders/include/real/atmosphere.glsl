// S1mp1e Real — 地球大氣：單次散射加近似的多次散射項，結果存成查表。
// 係數取自 Bruneton 2017 / Hillaire 2020（海平面、每公里）；長度單位公里，照度用本光影的單位（大氣頂端的太陽 = 100）。
// 渲染器版：寫查表的 pass 自己不能同時讀它（REAL_NO_SKY_LUT / REAL_NO_ATMO 把取樣器和讀它的函式拿掉）。
#ifndef REAL_ATMOSPHERE_GLSL
#define REAL_ATMOSPHERE_GLSL

#ifndef REAL_NO_SKY_LUT
uniform sampler2D colortex4;   // 天空視角查表（256 x 128）
#endif
#ifndef REAL_NO_ATMO
uniform sampler2D colortex5;   // 第 0 列：大氣常數；第 1 列：到大氣頂端的透射率（依仰角）
#ifndef ATMO_TEX
// 第 0 列的前 16 格，Java 每次算完原樣複製過來（Real 的 atmoUbo）：從 uniform buffer 讀不佔取樣器（地形每個片段讀五、六次）
layout(std140) uniform RealAtmo { vec4 rf_atmo[16]; };
#endif
#endif

const float R_GROUND = 6360.0;
const float R_TOP = 6460.0;
const vec3  RAYLEIGH_SCATTER = vec3(5.802, 13.558, 33.1) * 1e-3;
const float RAYLEIGH_H = 8.0;
// 懸浮微粒：Bruneton / Hillaire 的係數（海平面每公里 0.004，垂直光學厚度 0.005）是極乾淨的空氣：太陽旁邊沒有光暈、天空光藍得過頭
// （影子裡的草變成青色）。真實的晴天是 0.05–0.15：紅光的散射大半來自微粒，天空照度的藍紅比約 2（只有瑞利散射時是 3–4）。
// 這裡取 0.05；越短的波長散射越多（Angstrom 指數約 1），穿過來的陽光因此偏暖、夕陽更紅
#ifdef AB_OLDMIE
const vec3 MIE_SCATTER = vec3(9.99e-3);
const vec3 MIE_EXTINCT = vec3(1.10e-2);
#else
const vec3 MIE_SCATTER = vec3(0.0345, 0.0385, 0.0450);
const vec3 MIE_EXTINCT = vec3(0.0380, 0.0425, 0.0495);
#endif
const float MIE_H = 1.2;
const vec3  OZONE_ABSORB = vec3(0.650, 1.881, 0.085) * 1e-3;
const float MIE_G = 0.80;
// 二階項：已經散射過一次的光當作等向（讓暮光的天空保持藍色而不是黑的）
const float MS_FACTOR = 0.35;

const float SUN_ILLUMINANCE = 100.0;
// 真實滿月約為日光的 1/400000；能看得見靠的是眼睛的夜間適應，這裡保留曝光能達到又不會把雜訊放大的比例
// （夜晚亮度是可以調的設定：NIGHT_VISIBILITY 從 rf_night 來，不是常數）
// 月亮的「直射光」（地面、雲上的月光，atmo_const.fsh 的 bodyLight）加強的倍數（約 480 倍）在黃昏照太陽沉下去的深度慢慢加上：
// 太陽在 −1° 以上時是真實的亮度（日光的 2.5e-6），到 −11°（航海曙暮光結束）才是完整的加強——以前一直加強，黃昏時天空還亮，
// 月亮已經照出清楚的影子、把雲染成米色（現實裡那時月光不到天光的百分之一，暮光是沒有影子的漫射光）。月亮照亮的天空（天空的
// 查表）照舊加強：整個場景不會在 −6° 左右先暗下去再在夜裡亮回來（試過全部一起漸變：夜晚是加強過的，暮光反而比夜晚暗四級）。
// AB_MOONBOOST = 以前
float moonBoost() {
#ifdef AB_MOONBOOST
    return 1.0;
#else
    float t = smoothstep(-0.0175, -0.19, rf_sunDir.y);
    return exp2(8.907 * (t - 1.0));   // 480^(t − 1)
#endif
}
#define MOON_FULL (SUN_ILLUMINANCE * 1.2e-3 * NIGHT_VISIBILITY)
const vec3  MOON_TINT = vec3(1.0, 0.93, 0.85);   // 月壤反射的太陽光，略偏紅
// 無月夜的星光＋氣輝：約為滿月的 1/250
#define STARLIGHT (MOON_FULL / 250.0)

// 月相的亮度（相對滿月）：Allen 的相位函數，半月只有滿月的 9%
float moonPhaseLight(int phase) {
    const float L[8] = float[8](1.0, 0.335, 0.091, 0.0116, 0.0006, 0.0116, 0.091, 0.335);
    return L[phase & 7];
}

vec2 raySphere(vec3 ro, vec3 rd, float r) {
    float b = dot(ro, rd);
    float c = dot(ro, ro) - r * r;
    float d = b * b - c;
    if (d < 0.0) return vec2(-1.0);   // 沒碰到：當成兩個交點都在後方
    d = sqrt(d);
    return vec2(-b - d, -b + d);
}

float densityRayleigh(float h) { return exp(-max(h, 0.0) / RAYLEIGH_H); }
float densityMie(float h) { return exp(-max(h, 0.0) / MIE_H); }
float densityOzone(float h) { return max(0.0, 1.0 - abs(h - 25.0) / 15.0); }
vec3 extinctionAt(float h) {
    return RAYLEIGH_SCATTER * densityRayleigh(h) + MIE_EXTINCT * densityMie(h) + OZONE_ABSORB * densityOzone(h);
}
float phaseRayleigh(float mu) { return 3.0 / (16.0 * PI) * (1.0 + mu * mu); }
float phaseMie(float mu) {   // Cornette-Shanks
    float g = MIE_G, g2 = g * g;
    return 3.0 / (8.0 * PI) * (1.0 - g2) * (1.0 + mu * mu) / ((2.0 + g2) * pow(1.0 + g2 - 2.0 * g * mu, 1.5));
}

// 從 p 沿 dir 到大氣頂端的透射率（被地面擋住時為 0）
vec3 transmittanceToTop(vec3 p, vec3 dir) {
    vec2 g = raySphere(p, dir, R_GROUND);
    if (g.x > 0.0) return vec3(0.0);
    float tMax = raySphere(p, dir, R_TOP).y;
    const int N = 8;
    float dt = tMax / float(N);
    vec3 od = vec3(0.0);
    for (int i = 0; i < N; i++) {
        vec3 q = p + dir * ((float(i) + 0.5) * dt);
        od += extinctionAt(length(q) - R_GROUND) * dt;
    }
    return exp(-od);
}

#ifdef REAL_MS_LUT
uniform sampler2D RealMs;   // 多次散射查表（32 x 32，ms_lut.fsh）：x 太陽天頂角的餘弦、y 高度（0..100 公里）
vec3 msPsi(float h, float muS) {
    vec2 uv = vec2(muS * 0.5 + 0.5, clamp(h * 0.01, 0.0, 1.0));
    return textureLod(RealMs, uv * (31.0 / 32.0) + (0.5 / 32.0), 0.0).rgb;
}
#endif
// 從 p0 出發的視線上，被一個遠方光源照亮而散射進來的輻射亮度
vec3 integrateScattering(vec3 p0, vec3 dir, vec3 lightDir, vec3 lightIlluminance, int steps) {
    float tMax = raySphere(p0, dir, R_TOP).y;
    vec2 gnd = raySphere(p0, dir, R_GROUND);
    if (gnd.x > 0.0) tMax = min(tMax, gnd.x);
    if (tMax <= 0.0) return vec3(0.0);
    float mu = dot(dir, lightDir);
    float pR = phaseRayleigh(mu), pM = phaseMie(mu);
    float dt = tMax / float(steps);
    vec3 L = vec3(0.0), transmittance = vec3(1.0);
    for (int i = 0; i < steps; i++) {
        vec3 p = p0 + dir * ((float(i) + 0.5) * dt);
        float h = length(p) - R_GROUND;
        vec3 ext = extinctionAt(h);
        vec3 stepT = exp(-ext * dt);
        vec3 lightT = transmittanceToTop(p, lightDir);
        vec3 scR = RAYLEIGH_SCATTER * densityRayleigh(h);
        vec3 scM = MIE_SCATTER * densityMie(h);
#ifdef REAL_MS_LUT
        // 多次散射（ms_lut.fsh，Hillaire 2020）：這個高度、這個太陽天頂角，所有更高次散射進來的光（照度 1 時的各向同性輻射亮度）
        vec3 psi = msPsi(h, dot(p, lightDir) / max(length(p), 1e-3));
        vec3 S = lightIlluminance * ((scR * pR + scM * pM) * lightT + (scR + scM) * psi);
#else
        vec3 S = lightIlluminance * ((scR * pR + scM * pM) * lightT + (scR + scM) * lightT * (MS_FACTOR / (4.0 * PI)));
#endif
        L += transmittance * (S - S * stepT) / max(ext, vec3(1e-7));   // 能量守恆的步進（Hillaire）
        transmittance *= stepT;
    }
    return L;
}

// 由相機高度換算的觀察者海拔（公里，y = 62 為海平面）
float viewerAltitude(float cameraY) { return clamp((cameraY - 62.0) * 0.001, 0.0, 8.0) + 0.05; }

// ---------------------------------------------------------------- 天空視角查表
// u：與太陽的方位角差 0..π（天空對太陽所在的鉛直面對稱；月亮在 u = 1）
// v：仰角，用平方根映射讓地平線附近分到最多像素（Hillaire 2020）
const vec2 SKY_LUT_SIZE = vec2(256.0, 128.0);

// 快速的 acos / asin（誤差約 1e-4 弧度，比查表的一格小兩個數量級）：每個看天空、水面反射、遠景的像素都要算一次
float fastAcos(float x) {
    float ax = min(abs(x), 1.0);
    float r = sqrt(1.0 - ax) * (1.5707288 + ax * (-0.2121144 + ax * (0.0742610 - 0.0187293 * ax)));
    return x < 0.0 ? PI - r : r;
}
float fastAsin(float x) { return 0.5 * PI - fastAcos(x); }

vec2 skyLutUv(vec3 dir, vec3 sunDir) {
    float elev = fastAsin(clamp(dir.y, -1.0, 1.0));
    // 太陽方位的單位向量整幀不變（Java 算好，rf_sky0.zw；太陽在正頭頂時是 (1, 0)）：每次查表省一個開根號、兩個除法
    // （呼叫的人傳的 sunDir 一定是 rf_sunDir）
    vec2 dh = dir.xz;
    float ld2 = dot(dh, dh);
    float cosAz = ld2 > 1e-8 ? dot(dh, rf_sky0.zw) * inversesqrt(ld2) : 1.0;
    float u = fastAcos(clamp(cosAz, -1.0, 1.0)) / PI;
    float v = 0.5 + 0.5 * sign(elev) * sqrt(abs(elev) / (0.5 * PI));
    return (vec2(u, v) * (SKY_LUT_SIZE - 1.0) + 0.5) / SKY_LUT_SIZE;   // 離邊緣半個像素
}
vec3 skyLutDir(vec2 uv) {   // 反函數：在太陽方位為 +x 的座標系裡
    vec2 t = (uv * SKY_LUT_SIZE - 0.5) / (SKY_LUT_SIZE - 1.0);
    float az = t.x * PI;
    float e = t.y * 2.0 - 1.0;
    float elev = sign(e) * e * e * 0.5 * PI;
    return vec3(cos(elev) * cos(az), sin(elev), cos(elev) * sin(az));
}
#ifndef REAL_NO_SKY_LUT
// 某個方向的天空輻射亮度；地平線以下（載入範圍之外的陸地和海）和地平線本身一樣朦朧
vec3 skyLut(vec3 dir, vec3 sunW) {
    if (dir.y < 0.012) dir = normalize(vec3(dir.x, 0.012, dir.z));
    return textureLod(colortex4, skyLutUv(dir, sunW), 0.0).rgb;
}
#endif

// 上半球的八面體映射（hemi-oct）：方向 ↔ 0..1 的 uv（天頂在中心，地平線是外框）。一個倒數、沒有三角函數，方向不必先單位化
vec2 hemiOctUv(vec3 d) {
    vec2 p = d.xz * (1.0 / (abs(d.x) + abs(d.z) + d.y));
    return vec2(p.x + p.y, p.x - p.y) * 0.5 + 0.5;
}
vec3 hemiOctDir(vec2 uv) {
    vec2 e = uv * 2.0 - 1.0, p = vec2(e.x + e.y, e.x - e.y) * 0.5;
    return normalize(vec3(p.x, 1.0 - abs(p.x) - abs(p.y), p.y));
}

#if !defined REAL_NO_SKY_ENV && !defined NETHER && !defined END
// 天空環境圖（sky_env.fsh）：晴空被體積雲擋住、加上雲本身的光——倒影、光滑表面的反射從這裡查（以前查沒有雲的晴空）
uniform sampler2D RealSkyEnv;
vec3 skyEnv(vec3 dir) { return textureLod(RealSkyEnv, hemiOctUv(vec3(dir.x, max(dir.y, 0.012), dir.z)), 0.0).rgb; }
#endif

// 閃電把雲層從裡面照亮：雲的輻射亮度（離放電點越遠越暗）。雲、天空照度、地平線都加上它，
// 整片天空和它照到的地面、霧、遠方一起亮一下，不會只有雲亮、地平線和遠山還是黑的
// rf_lightning.w：1 = 落地的閃電（RealLightningMixin）；2 + 亮度 = 雲裡的閃光（Real.cloudFlash：不落地，光大半被雲層擋住，
// 整片天空亮得少，亮的是閃光所在的那一塊雲，見 lightningCloudGlowDir）
vec3 lightningCloudGlow() {
    float w = lightningBoltPosition.w;
    if (w < 0.5) return vec3(0.0);
    float k = w > 1.5 ? (w - 2.0) * 0.4 : 1.0;
    return vec3(0.72, 0.80, 1.0) * (6.0e4 / (dot(lightningBoltPosition.xz, lightningBoltPosition.xz) + 2.0e5) * k);
}
// 雲裡的閃光照亮的那一團雲（最後合成每幀加在雲上：雲的緩衝是好幾幀累積的，閃光放進去會拖成兩三秒的一個圓盤）：
// 朝閃光的方向亮、往外慢慢暗，兩個尺度的雜訊讓亮的地方一團一團、邊緣不規則；呼叫的人乘上雲的不透明度（雲縫裡沒有）
float flashNoise(vec2 p) {
    vec2 i = floor(p), f = p - i;
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash12(i), hash12(i + vec2(1.0, 0.0)), f.x), mix(hash12(i + vec2(0.0, 1.0)), hash12(i + 1.0), f.x), f.y);
}
vec3 lightningFlashSky(vec3 dirW) {
    if (lightningBoltPosition.w < 1.5) return vec3(0.0);
#ifdef AB_NOFLASHDIR
    return vec3(0.0);
#endif
    float c = dot(dirW, normalize(lightningBoltPosition.xyz));
    float ang2 = max(2.0 * (1.0 - c), 0.0);   // ≈ 夾角²
    vec2 q = dirW.xz / (abs(dirW.y) + 0.35) * 5.0 + lightningBoltPosition.xz * 0.002;
    float n = flashNoise(q) * 0.65 + flashNoise(q * 2.7 + 5.3) * 0.35;
    float local = exp(-ang2 * (1.0 / 0.10)) * smoothstep(0.2, 0.8, n + 0.25 * exp(-ang2 * (1.0 / 0.02)));
    return lightningCloudGlow() * (0.3 + 14.0 * local);
}

#ifndef REAL_NO_ATMO
// ---------------------------------------------------------------- 大氣常數（prepare2 每幀算好）
#ifdef ATMO_TEX
vec3 atmoConst(int i) { return texelFetch(colortex5, ivec2(i, 0), 0).rgb; }
#else
vec3 atmoConst(int i) { return rf_atmo[i].rgb; }
#endif
vec3 sunLightAtViewer()  { return atmoConst(0); }   // 照到地面的太陽光
vec3 moonLightAtViewer() { return atmoConst(1); }   // 月光（含月相）
vec3 skyIrradianceUp()   { return atmoConst(2); }   // 朝上表面受到的天空照度（含雲）
vec3 skyIrradianceClear() { return atmoConst(12); } // 沒有雲的天空照度（雲自己收到的）
vec3 horizonRadiance()   { return atmoConst(3); }   // 地平線上方一圈的平均輻射亮度
vec3 sunLightAtClouds()  { return atmoConst(4); }   // 雲層高度的太陽光（地面日落後雲還亮著）
vec3 moonLightAtClouds() { return atmoConst(5); }
// 陰影貼圖的光源：白天是太陽，夜裡是月亮
#ifndef END
vec3 directLightColor() { return sunAngle < 0.5 ? sunLightAtViewer() : moonLightAtViewer(); }
#endif
// 從地面看出去、仰角 elev 方向到大氣頂端的透射率（星光與月光穿過大氣被消光）
vec3 skyTransmittance(float elev) {
    float t = sqrt(saturate(elev / (0.5 * PI)));
    return textureLod(colortex5, vec2((t * 63.0 + 0.5) / 64.0, 0.75), 0.0).rgb;
}
#endif

#endif
