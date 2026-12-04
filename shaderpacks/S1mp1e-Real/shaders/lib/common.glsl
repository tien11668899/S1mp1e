// S1mp1e Real — 常數與工具函式（色彩、編碼、雜湊、反射模型）。

const float PI = 3.14159265359;
const float TAU = 6.28318530718;
#define saturate(x) clamp(x, 0.0, 1.0)

// block.properties 裡的方塊編號
const int ID_WATER = 10001;
const int ID_LEAVES = 10002;
const int ID_PLANTS = 10003;
const int ID_PLANTS_TALL_TOP = 10004;
const int ID_EMISSIVE = 10005;
const int ID_EMISSIVE_PART = 10006;
const int ID_LAVA = 10007;
const int ID_EMISSIVE_RED = 10008;   // 發光部位是飽和色的光源（紅石、岩漿塊、哭泣黑曜石）

// 水：每公尺的吸收與散射。純水先吃掉紅光；少量懸浮物散射藍綠光
const vec3 WATER_ABSORB = vec3(0.32, 0.068, 0.036);
const vec3 WATER_SCATTER = vec3(0.004, 0.0065, 0.009);
const vec3 WATER_EXT = WATER_ABSORB + WATER_SCATTER;

// 火光顏色：黑體輻射轉線性 sRGB、亮度歸一；五個選項值預先算好
#if BLOCKLIGHT_TEMPERATURE == 1900
const vec3 BLOCKLIGHT_COLOR = vec3(2.6526, 0.6097, 0.0000);
#elif BLOCKLIGHT_TEMPERATURE == 2300
const vec3 BLOCKLIGHT_COLOR = vec3(2.2961, 0.7082, 0.0739);
#elif BLOCKLIGHT_TEMPERATURE == 3200
const vec3 BLOCKLIGHT_COLOR = vec3(1.7601, 0.8398, 0.3493);
#elif BLOCKLIGHT_TEMPERATURE == 4000
const vec3 BLOCKLIGHT_COLOR = vec3(1.4691, 0.9049, 0.5608);
#else
const vec3 BLOCKLIGHT_COLOR = vec3(2.0206, 0.7779, 0.1944);
#endif

float luminance(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
float sqr(float x) { return x * x; }
float pow5(float x) { float x2 = x * x; return x2 * x2 * x; }
float remap(float v, float a, float b, float c, float d) { return c + (d - c) * saturate((v - a) / (b - a)); }

// sRGB → 線性：三次多項式近似（誤差 < 0.5%）
vec3 srgbToLinear(vec3 c) { return c * (c * (c * 0.305306011 + 0.682171111) + 0.012522878); }
vec3 linearToSrgb(vec3 c) {
    c = max(c, 0.0);
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(0.0031308, c));
}

// 原版光照圖座標（1/32 .. 31/32）→ 0..1
vec2 normalizeLightmap(vec2 lm) { return saturate((lm - 1.0 / 32.0) * 16.0 / 15.0); }

// 雜湊（Dave Hoskins，不用三角函數）
float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}
vec3 hash33(vec3 p3) {
    p3 = fract(p3 * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yxz + 33.33);
    return fract((p3.xxy + p3.yxx) * p3.zyx);
}
// 交錯梯度雜訊（Jimenez 2014），抖動用
float ign(vec2 p) { return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715)))); }

// 八面體法線編碼
vec2 octWrap(vec2 v) { return (1.0 - abs(v.yx)) * vec2(v.x >= 0.0 ? 1.0 : -1.0, v.y >= 0.0 ? 1.0 : -1.0); }
vec2 encodeNormal(vec3 n) {
    n /= abs(n.x) + abs(n.y) + abs(n.z);
    n.xy = n.z >= 0.0 ? n.xy : octWrap(n.xy);
    return n.xy * 0.5 + 0.5;
}
vec3 decodeNormal(vec2 e) {
    e = e * 2.0 - 1.0;
    vec3 n = vec3(e.xy, 1.0 - abs(e.x) - abs(e.y));
    float t = saturate(-n.z);
    n.x += n.x >= 0.0 ? -t : t;
    n.y += n.y >= 0.0 ? -t : t;
    return normalize(n);
}

// 黑體輻射的顏色（Tanner Helland 擬合，線性 sRGB、亮度歸一），1000 K 以上
vec3 blackbody(float t) {
    t /= 100.0;
    vec3 c;
    c.r = t <= 66.0 ? 1.0 : saturate(1.29293618606 * pow(t - 60.0, -0.1332047592));
    c.g = t <= 66.0 ? saturate(0.39008157876 * log(t) - 0.63184144378)
                    : saturate(1.12989086089 * pow(t - 60.0, -0.0755148492));
    c.b = t >= 66.0 ? 1.0 : (t <= 19.0 ? 0.0 : saturate(0.54320678911 * log(t - 10.0) - 1.19625408914));
    c = srgbToLinear(c);
    return c / max(luminance(c), 1e-4);
}

// 相位函數：Henyey-Greenstein
float phaseHG(float c, float g) {
    float g2 = g * g;
    return (1.0 - g2) / (4.0 * PI * pow(1.0 + g2 - 2.0 * g * c, 1.5));
}

// 反射模型
vec3 fresnelSchlick(float cosTheta, vec3 f0) { return f0 + (1.0 - f0) * pow5(1.0 - saturate(cosTheta)); }
float fresnelSchlick(float cosTheta, float f0) { return f0 + (1.0 - f0) * pow5(1.0 - saturate(cosTheta)); }
// GGX ＋ 高度相關的 Smith 遮蔽；回傳 D * V（再乘上 F 與 NdotL）
float ggxDV(float NdotH, float NdotV, float NdotL, float alpha) {
    float a2 = alpha * alpha;
    float d = (NdotH * a2 - NdotH) * NdotH + 1.0;
    float D = a2 / (PI * d * d + 1e-7);
    float gv = NdotL * sqrt(NdotV * NdotV * (1.0 - a2) + a2);
    float gl = NdotV * sqrt(NdotL * NdotL * (1.0 - a2) + a2);
    return D * 0.5 / (gv + gl + 1e-7);
}

// 固定的 Vogel 圓盤取樣
vec2 vogelDisk(int i, int n) {
    float r = sqrt((float(i) + 0.5) / float(n));
    float a = float(i) * 2.39996323;
    return r * vec2(cos(a), sin(a));
}
