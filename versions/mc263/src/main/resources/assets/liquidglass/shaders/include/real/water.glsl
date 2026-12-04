// S1mp1e Real — 水面：深水波的法線、波浪在水下聚出的焦散、雨滴打出的漣漪（光影包 water.glsl）。
#ifndef REAL_WATER_GLSL
#define REAL_WATER_GLSL
#include <liquidglass:real/noise.glsl>

// 八道深水波（兩組四道）：速度來自色散關係 ω² = g k（1 格 = 1 公尺），斜率都很小；方向散開、波長不成倍數
const vec4 WAVE_LEN = vec4(2.9, 1.7, 1.05, 0.62);
const vec4 WAVE_AMP = vec4(0.0150, 0.0090, 0.00525, 0.0030);
const vec2 WAVE_D0 = vec2(0.80, 0.60), WAVE_D1 = vec2(-0.45, 0.89), WAVE_D2 = vec2(0.97, -0.24), WAVE_D3 = vec2(-0.71, -0.70);
const vec4 WAVE_LEN2 = vec4(4.3, 2.2, 1.35, 0.85);
const vec4 WAVE_AMP2 = vec4(0.0205, 0.0105, 0.00645, 0.00406);
const vec2 WAVE_E0 = vec2(0.31, 0.95), WAVE_E1 = vec2(0.99, 0.12), WAVE_E2 = vec2(-0.86, 0.51), WAVE_E3 = vec2(0.52, -0.85);

// fade / fade2：每道波的權重（遠處一個像素蓋住好幾個波長時要淡掉，不然會出現網格狀的疊紋）
// 波峰不是無限長的直線：座標先被慢慢飄的噪聲推彎（波峰彎曲、時聚時散），振幅也一片一片大小不同（波群）。
// 同一套波每道各自等速直走的話，水面是規則的平行斜紋（2026-12-02 截圖）
vec3 waterNormal(vec2 p, float t, vec4 fade, vec4 fade2) {
#ifndef AB_OLDWAVE
    vec4 nz = textureLod(noise2d, p * (1.0 / 61.0) + t * vec2(0.0021, 0.0013), 0.0);
    p += (nz.rg - 0.5) * 5.0;
    float grp = 0.55 + 0.9 * nz.r;
#else
    const float grp = 1.0;
#endif
    vec4 k = TAU / WAVE_LEN, k2 = TAU / WAVE_LEN2;
    vec4 ph = k * vec4(dot(WAVE_D0, p), dot(WAVE_D1, p), dot(WAVE_D2, p), dot(WAVE_D3, p)) - sqrt(9.81 * k) * t;
    vec4 ph2 = k2 * vec4(dot(WAVE_E0, p), dot(WAVE_E1, p), dot(WAVE_E2, p), dot(WAVE_E3, p)) - sqrt(9.81 * k2) * t;
    vec4 c = cos(ph) * WAVE_AMP * k * fade;
    vec4 c2 = cos(ph2) * WAVE_AMP2 * k2 * fade2;
    float rain = 1.0 + rf_climate.x * 1.2;   // 下雨時小波更亂（液態的雨：下雪、沙漠不算）
    c.zw *= rain;
    c2.zw *= rain;
    vec2 grad = c.x * WAVE_D0 + c.y * WAVE_D1 + c.z * WAVE_D2 + c.w * WAVE_D3
              + c2.x * WAVE_E0 + c2.y * WAVE_E1 + c2.z * WAVE_E2 + c2.w * WAVE_E3;
    grad *= grp;
    return normalize(vec3(-grad.x, 1.0, -grad.y));
}

// 焦散（水底、水裡一道道的亮紋）：起伏的水面像一片透鏡，把折射進水裡的光推偏——深 d 格處，水面上一小塊面積的光
// 落在 det(I + c·d·H) 倍的面積上（H = 水面高度的 Hessian，c ≈ 1 − 1/1.33），照度是它的倒數；det 接近 0 的地方就是
// 焦散線。只看曲率的跡（以前的作法）是一次近似，得不到交錯的亮紋網。
// 用八道專門算焦散的短波（波長 1.9 到 0.39 格、方向每 22.5° 一道，順風的 ±90° 內；曲率隨波數的平方根變大）——
// 水面畫的那幾道波方向集中，算出來是規則的斜紋格子。太陽有大小、深處的光被散開：|det| 用 s 柔化（越深越寬），
// 聚焦的深度在 5 格左右飽和，再除以平均值（約 1）。footprint：一個像素涵蓋幾格（遠處細過一個像素的亮紋要抹平）。
// 參數在 Python 裡預覽調過（看起來像泳池、淺海的水底）。回傳相對照度
const vec4 CAUS_KX0 = vec4(3.306940, 1.781088, 4.231318, 6.993870), CAUS_KZ0 = vec4(0.0, -4.299936, 4.231318, -2.896948);
const vec4 CAUS_KX1 = vec4(0.0, 10.554380, 9.658437, 6.165305), CAUS_KZ1 = vec4(9.377889, 4.371761, -9.658437, 14.884378);
const vec4 CAUS_W0 = vec4(5.69571, 6.75706, 7.66178, 8.61758), CAUS_W1 = vec4(9.59151, 10.5863, 11.5757, 12.5716);
// 每道波的曲率 × 方向的外積（xx、zz、xz）
const vec4 CAUS_XX0 = vec4(0.194914, 0.033863, 0.131095, 0.251711), CAUS_XX1 = vec4(0.0, 0.309215, 0.198062, 0.063003);
const vec4 CAUS_ZZ0 = vec4(0.0, 0.197370, 0.131095, 0.043187), CAUS_ZZ1 = vec4(0.328226, 0.053053, 0.198062, 0.367205);
const vec4 CAUS_XZ0 = vec4(0.0, -0.081753, 0.131095, -0.104262), CAUS_XZ1 = vec4(0.0, 0.128081, -0.198062, 0.152101);
float waterCaustics(vec2 p, float depth, float t, float footprint) {
    vec4 s0 = sin(CAUS_KX0 * p.x + CAUS_KZ0 * p.y - CAUS_W0 * t);
    vec4 s1 = sin(CAUS_KX1 * p.x + CAUS_KZ1 * p.y - CAUS_W1 * t);
    float cd = -0.4 * depth / (1.0 + depth * 0.2);   // −c · 有效深度（H = −Σ 曲率 · sin · D Dᵀ）
    float hxx = cd * (dot(s0, CAUS_XX0) + dot(s1, CAUS_XX1));
    float hzz = cd * (dot(s0, CAUS_ZZ0) + dot(s1, CAUS_ZZ1));
    float hxz = cd * (dot(s0, CAUS_XZ0) + dot(s1, CAUS_XZ1));
    float det = (1.0 + hxx) * (1.0 + hzz) - hxz * hxz;
    float s = 0.06 + 0.012 * depth + footprint * 0.6;
    float I = inversesqrt(det * det + s * s) / (1.0 + 0.9 * smoothstep(0.0, 8.0, depth));
    // 很深的地方（十幾格以下）亮紋淡掉；遠到一個像素蓋住好幾條亮紋時也淡掉
    return mix(1.0, I, exp(-max(depth - 8.0, 0.0) * 0.05) * (1.0 - smoothstep(0.15, 0.5, footprint)));
}

// 雨滴打在水面上：每格一圈向外擴散、逐漸消失的漣漪。回傳法線在 xz 上的偏移
vec2 rainRipple(vec2 p, float t) {
    vec2 g = p * 1.6;
    vec2 id = floor(g);
    vec2 f = g - id - 0.5;
    float age = fract(t * 1.1 + hash12(id) * 7.0);
    float d = length(f);
    float ring = sin((d - age * 0.45) * 42.0) * smoothstep(0.06, 0.0, abs(d - age * 0.45)) * (1.0 - age);
    return f / max(d, 1e-3) * ring * 0.35;
}

// 沿著穿透率為 T 的一段水路散射進眼睛的光；水被照度 light 照亮（等向相位函數）
vec3 waterInscatter(vec3 light, vec3 T) { return light * (0.25 / PI) * (WATER_SCATTER / WATER_EXT) * (1.0 - T); }
// 同上，這片水自己的散射與消光係數（water_medium.glsl 的 waterMedium）
vec3 waterInscatter(vec3 light, vec3 T, vec3 scat, vec3 ext) { return light * (0.25 / PI) * (scat / ext) * (1.0 - T); }

#include <liquidglass:real/water_medium.glsl>

#if !defined NETHER && !defined END
// 鏡頭在水裡（isEyeInWater == 1）時，水面下的一點（以相機為原點）照到的光；地形、生物、手共用。同一片水用鏡頭上方的
// 水面高度（Java 找好：rf_water.w）和那片水的介質（生態域的水色：rf_water.xyz 消光）。這一點在水面上就什麼都不改、回傳 false。
//   direct、bounce、leaf：方向光、反彈光、穿過葉子的光的照度 → 乘上從水面斜著穿下來那段水的穿透率（越深越暗、越偏藍綠），
//     方向光再乘焦散
//   ambient：水裡的散射光，取代天空光——原版的天空光照等級每格水降一級、世界尺度的天空可見度把水當成屋頂，水底的影子
//     會黑成一片；真的水裡四面八方都是被水散射、從水底反射回來的藍綠色的光。照度：水面透進來的天空光加一小部分陽光
//     （散射、水底反射），往下走一路被吸收（漫射光的路徑比垂直長兩成）；朝下的面收到的是從下面回來的一小部分
// skyLm：光照圖的天空光（0..1）。洞穴、屋簷下（比這個深度的露天水低三級以上）水裡的光照不進去。footprint：一個像素幾格
bool underwaterLight(vec3 playerPos, vec3 n, float skyLm, float footprint, inout vec3 direct, inout vec3 bounce, inout vec3 leaf,
                     out vec3 ambient) {
    ambient = vec3(0.0);
#ifdef AB_NOUW   // 效能 / 畫面 A/B：以前的水下（沒有這段）
    return false;
#endif
    float dw = rf_water.w - cameraPosition.y - playerPos.y;
    if (dw <= 0.0) return false;
    float s = dw * rf_waterSun.w;
    vec3 Tsun = exp(-rf_water.xyz * s);
    vec2 entry = playerPos.xz + cameraPosition.xz - rf_waterSun.xz * s;
    direct *= Tsun * waterCaustics(entry, dw, frameTimeCounter, footprint);
    bounce *= Tsun;
    leaf *= Tsun;
    float open = saturate((skyLm * 15.0 - 11.0 + dw) * (1.0 / 3.0)) * rf_waterScat.w;
    vec3 E = skyIrradianceUp() + directLightColor() * (saturate(-rf_waterSun.y) * 0.15);
    ambient = E * exp(-rf_water.xyz * (dw * 1.2)) * (open * (0.575 + 0.425 * n.y));
    return true;
}
#endif

#endif
