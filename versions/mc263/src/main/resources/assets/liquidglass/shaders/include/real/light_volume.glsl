// S1mp1e Real — 彩色的方塊光：鏡頭周圍 96 x 64 x 96 格，每格「非火光的光」的顏色與比例（RealLightVolume 在工作執行緒照原版的
// 光照規則把每種顏色的光源各自傳播、依亮度混好）。768 x 768 的 RGBA8：64 層、每層 96 x 96 格排成 8 x 8；rgb 預乘了 a。
// 取樣點從表面沿法線往外推半格多（光照在表面前面那一格空氣裡，表面後面的方塊是暗的），層內雙線性、層間線性內插。
// 範圍的最外一成多淡回火光色。要先 include frame.glsl、common.glsl（BLOCKLIGHT_COLOR、luminance）。
#ifndef REAL_LIGHT_VOLUME_GLSL
#define REAL_LIGHT_VOLUME_GLSL

uniform sampler2D RealLightVol;

const vec3 LV_SIZE = vec3(96.0, 64.0, 96.0);
const float LV_ATLAS = 768.0;

vec4 lightVolSample(vec3 q) {
    float y = clamp(q.y - 0.5, 0.0, LV_SIZE.y - 1.0);
    float y0 = floor(y), y1 = min(y0 + 1.0, LV_SIZE.y - 1.0);
    vec2 xz = clamp(q.xz, vec2(0.5), LV_SIZE.xz - 0.5);   // 不要跨到隔壁那一層
    vec2 t0 = vec2(mod(y0, 8.0), floor(y0 * 0.125)) * LV_SIZE.xz, t1 = vec2(mod(y1, 8.0), floor(y1 * 0.125)) * LV_SIZE.xz;
    vec4 a = textureLod(RealLightVol, (t0 + xz) * (1.0 / LV_ATLAS), 0.0);
    vec4 b = textureLod(RealLightVol, (t1 + xz) * (1.0 / LV_ATLAS), 0.0);
    return mix(a, b, y - y0);
}

// 這一點（以相機為原點）的方塊光顏色：和火光色一樣亮，色相照附近的光源
vec3 blockLightColourAt(vec3 playerPos, vec3 n) {
#ifdef AB_NOCOLOURLIGHT   // 效能 / 畫面 A/B
    return BLOCKLIGHT_COLOR;
#endif
    if (rf_lightVol.w < 0.5) return BLOCKLIGHT_COLOR;
    vec3 q = playerPos + n * 0.6 + rf_lightVol.xyz;
    vec3 e = abs(q - LV_SIZE * 0.5) / (LV_SIZE * 0.5);
    float edge = max(e.x, max(e.y, e.z));
    if (edge >= 1.0) return BLOCKLIGHT_COLOR;
    vec4 s = lightVolSample(q);
    float a = s.a * (1.0 - smoothstep(0.8, 0.98, edge));
    if (a < 0.004) return BLOCKLIGHT_COLOR;
    vec3 c = s.rgb / max(s.a, 1e-3);
    c *= luminance(BLOCKLIGHT_COLOR) / max(luminance(c), 1e-3);
    return mix(BLOCKLIGHT_COLOR, c, a);
}

#endif
