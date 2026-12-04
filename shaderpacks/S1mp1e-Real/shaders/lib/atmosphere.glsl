// S1mp1e Real — 地球大氣：單次散射加近似的多次散射項，結果存成查表。
// 係數取自 Bruneton 2017 / Hillaire 2020（海平面、每公里）；長度單位公里，照度用本光影的單位（大氣頂端的太陽 = 100）。

uniform sampler2D colortex4;   // 天空視角查表（256 x 128）
uniform sampler2D colortex5;   // 第 0 列：大氣常數；第 1 列：到大氣頂端的透射率（依仰角）

const float R_GROUND = 6360.0;
const float R_TOP = 6460.0;
const vec3  RAYLEIGH_SCATTER = vec3(5.802, 13.558, 33.1) * 1e-3;
const float RAYLEIGH_H = 8.0;
const float MIE_SCATTER = 3.996e-3;
const float MIE_EXTINCT = 4.40e-3;
const float MIE_H = 1.2;
const vec3  OZONE_ABSORB = vec3(0.650, 1.881, 0.085) * 1e-3;
const float MIE_G = 0.80;
// 二階項：已經散射過一次的光當作等向（讓暮光的天空保持藍色而不是黑的）
const float MS_FACTOR = 0.35;

const float SUN_ILLUMINANCE = 100.0;
// 真實滿月約為日光的 1/400000；能看得見靠的是眼睛的夜間適應，這裡保留曝光能達到又不會把雜訊放大的比例
const float MOON_FULL = SUN_ILLUMINANCE * 1.2e-3 * NIGHT_VISIBILITY;
const vec3  MOON_TINT = vec3(1.0, 0.93, 0.85);   // 月壤反射的太陽光，略偏紅
// 無月夜的星光＋氣輝：約為滿月的 1/250
const float STARLIGHT = MOON_FULL / 250.0;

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
        float scM = MIE_SCATTER * densityMie(h);
        vec3 S = lightIlluminance * ((scR * pR + scM * pM) * lightT + (scR + scM) * lightT * (MS_FACTOR / (4.0 * PI)));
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

vec2 skyLutUv(vec3 dir, vec3 sunDir) {
    float elev = asin(clamp(dir.y, -1.0, 1.0));
    vec2 dh = dir.xz, sh = sunDir.xz;
    float ld = length(dh), ls = length(sh);
    float cosAz = (ld > 1e-4 && ls > 1e-4) ? dot(dh / ld, sh / ls) : 1.0;
    float u = acos(clamp(cosAz, -1.0, 1.0)) / PI;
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
// 某個方向的天空輻射亮度；地平線以下（載入範圍之外的陸地和海）和地平線本身一樣朦朧
vec3 skyLut(vec3 dir, vec3 sunW) {
    if (dir.y < 0.012) dir = normalize(vec3(dir.x, 0.012, dir.z));
    return textureLod(colortex4, skyLutUv(dir, sunW), 0.0).rgb;
}

// ---------------------------------------------------------------- 大氣常數（prepare2 每幀算好）
vec3 atmoConst(int i) { return texelFetch(colortex5, ivec2(i, 0), 0).rgb; }
vec3 sunLightAtViewer()  { return atmoConst(0); }   // 照到地面的太陽光
vec3 moonLightAtViewer() { return atmoConst(1); }   // 月光（含月相）
vec3 skyIrradianceUp()   { return atmoConst(2); }   // 朝上表面受到的天空照度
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
