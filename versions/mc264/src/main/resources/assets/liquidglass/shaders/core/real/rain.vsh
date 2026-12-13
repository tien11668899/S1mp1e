#version 460
// S1mp1e Real — 雨絲、雪片（RealRain）。原版的天氣是每一格一片一格寬、二十格高、面向鏡頭的貼圖直條：4K 下近處每個像素被
// 疊畫幾十次（雷雨時整個 pass 1.9 ms）。這裡沿用原版每一幀算好的格子（WeatherEffectRenderer：哪幾格下雨、哪幾格下雪
// ——生態域的交界照原版一格一格分開，上下範圍到屋頂、樹冠為止，那一格的光照），在每一格裡用頂點編號生出十幾條細雨絲或
// 雪片，不用頂點緩衝；只畫真的有雨絲的那幾個像素。雨絲：直徑約 2 公釐的水滴在一次視覺暫留裡落下的軌跡（細長、兩端淡出），
// 細過一個像素時照覆蓋率變淡；雪片：大小不一的柔邊圓片，邊落邊左右搖。打光和以前的 weather.vsh 一樣。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#define REAL_NO_SKY_LUT
#include <liquidglass:real/atmosphere.glsl>
#include <liquidglass:real/lighting.glsl>

// 每一格兩個 vec4（Java：RealRain.prepare，std140）
//   A：這一格西北角相對相機的 x、z，雨雪的下緣 y、上緣 y（相對相機）
//   B：x 這一格的種子 0..1、y 天空光等級 / 15、z 方塊光等級 / 15、w 未用
// 先放下雨的格子，再放下雪的格子
#define RAIN_MAX_COLS 640
layout(std140) uniform RealWeather {
    vec4 rw_head;                      // x 下雨的格子數、y 下雪的格子數、z 雨量（0..1）、w 天氣半徑（格）
    vec4 rw_col[2 * RAIN_MAX_COLS];
};
// 每一格幾條雨絲、幾片雪（RealRain 的 RAIN_PER_COL / SNOW_PER_COL 要一樣）
const int RAIN_PER_COL = 40;
const int SNOW_PER_COL = 36;

layout(location = 0) out vec3 v_Quad;            // x 橫向（雨：以寬度為單位；雪：以半徑為單位）、y 縱向（雨：0 下端 .. 1 上端；雪：同 x）、z 1 = 雪
layout(location = 1) out vec4 v_Light;           // rgb 這一條的輻射亮度、a 透明度

vec4 rHash(vec2 p) {
    vec4 q = fract(vec4(p.xyxy) * vec4(0.1031, 0.1030, 0.0973, 0.1099));
    q += dot(q, q.wzxy + 33.33);
    return fract((q.xxyz + q.yzzw) * q.zywx);
}

void cull() {
    gl_Position = vec4(0.0, 0.0, -2.0, 1.0);   // 在裁切範圍外：整個三角形丟掉
    v_Quad = vec3(0.0);
    v_Light = vec4(0.0);
}

void main() {
    int inst = gl_VertexIndex / 6, corner = gl_VertexIndex - inst * 6;
    // 兩個三角形：(0,0) (1,0) (1,1) / (0,0) (1,1) (0,1)
    vec2 cq = vec2(corner == 1 || corner == 2 || corner == 4 ? 1.0 : 0.0, corner == 2 || corner == 4 || corner == 5 ? 1.0 : 0.0);
    int nRain = int(rw_head.x + 0.5);
    int rainInst = nRain * RAIN_PER_COL;
    bool snow = inst >= rainInst;
    int col = snow ? nRain + (inst - rainInst) / SNOW_PER_COL : inst / RAIN_PER_COL;
    int k = snow ? (inst - rainInst) % SNOW_PER_COL : inst % RAIN_PER_COL;
    vec4 A = rw_col[2 * col], B = rw_col[2 * col + 1];
    float kf = float(k);
    vec4 h = rHash(vec2(B.x * 4099.0 + kf * 1.618, kf * 7.31 + B.x * 113.0));
    vec4 h2 = rHash(h.zw * 97.0 + h.xy * 13.0 + kf);
    float rain = rw_head.z;
    // 小雨時少一點（雨量越大，留下的越多）
    if (h2.z > 0.25 + 0.75 * rain) { cull(); return; }
    float t = frameTimeCounter;
    float y0 = A.z, y1 = A.w, H = max(y1 - y0, 0.5);
    float pxA = rf_sky0.x;   // 一個像素的張角
    vec3 p;
    float alpha;
    if (!snow) {
        // ---- 雨絲：每秒落 8–10.5 格，長 0.35–0.75 格（一次視覺暫留的軌跡；遊戲裡習慣畫得比照片長，才看得出是雨）
        float v = 8.0 + 2.5 * h.z, L = 0.35 + 0.40 * h.w;
        float s = mod(h2.x * (H + L) + t * v, H + L);
        float yb = y1 - s, yt = yb + L;                        // 這一條的下端、上端（還沒截）
        float lo = max(yb, y0), hi = min(yt, y1);              // 截在這一格的範圍裡（打到屋頂、地面就沒了）
        if (hi <= lo) { cull(); return; }
        vec3 c = vec3(A.x + 0.05 + 0.9 * h.x, 0.5 * (lo + hi), A.y + 0.05 + 0.9 * h.y);
        float dist = length(c);
        if (dist < 0.35) { cull(); return; }
        vec3 side = normalize(vec3(c.z, 0.0, -c.x) + vec3(1e-4, 0.0, 0.0));   // 水平、垂直於視線（繞著鉛直軸面向鏡頭）
        float w0 = 0.0011 + 0.0007 * h2.y;                     // 水線的半寬（格）
        float ws = max(w0, pxA * dist * 0.6);                  // 至少約一個像素寬：細過一個像素的照覆蓋率變淡
        float y = mix(lo, hi, cq.y);
        float across = (cq.x * 2.0 - 1.0) * 2.5;               // exp(-q²) 到 2.5 個寬度就看不見了
        p = vec3(c.x, y, c.z) + side * (across * ws);
        v_Quad = vec3(across, (y - yb) / L, 0.0);
        alpha = 0.55 * (w0 / ws) * smoothstep(0.35, 1.2, dist);
    } else {
        // ---- 雪片：每秒落 0.9–1.5 格，左右搖 ±0.25 格
        float v = 0.9 + 0.6 * h.z;
        float s = mod(h2.x * H + t * v, H);
        float y = y1 - s;
        float sway = sin(t * (0.7 + h.w) + h.x * 40.0);
        vec3 c = vec3(A.x + 0.1 + 0.8 * h.x + 0.25 * sway, y, A.y + 0.1 + 0.8 * h.y + 0.25 * cos(t * (0.5 + h.z) + h.y * 30.0));
        float dist = length(c);
        if (dist < 0.3) { cull(); return; }
        float r0 = 0.010 + 0.018 * h2.y;                        // 半徑（格）
        float rs = max(r0, pxA * dist * 0.9);
        vec3 right = vec3(gbufferModelView[0][0], gbufferModelView[1][0], gbufferModelView[2][0]);
        vec3 up = vec3(gbufferModelView[0][1], gbufferModelView[1][1], gbufferModelView[2][1]);
        vec2 q = cq * 2.0 - 1.0;
        p = c + (right * q.x + up * q.y) * (rs * 1.2);
        v_Quad = vec3(q * 1.2, 1.0);
        alpha = 0.9 * sqr(r0 / rs) * smoothstep(0.3, 1.0, dist);
    }
    // 天氣半徑的邊緣淡出（不會看到一圈圓柱的邊）；雨量
    float R = rw_head.w;
    alpha *= smoothstep(R + 0.5, R - 2.5, length(p.xz)) * min(rain * 1.4, 1.0);
    // 打光（和以前的 weather.vsh 一樣）：雨滴像一顆小小的廣角鏡，看到的是周圍一百多度的景象平均起來的亮度（多半是天空）；
    // 雪是白色的漫反射。這一格的天空光、方塊光等級（原版算好的；雪的已經換回真的等級）
    float sky = skyLightCurve(B.y);
    vec3 upE = skyIrradianceUp() * sky;
    vec3 block = (B.z > 0.07 ? blockLight(B.z) : vec3(0.0)) + nightVisionLight();
    vec3 bolt = lightningLight(p, vec3(0.0, 1.0, 0.0));
    vec3 light = snow ? (upE * 0.80 + directLightColor() * (0.22 * sky) + block * 0.8 + bolt) * (0.85 / PI)
                      : upE * (0.85 / PI) + block * (0.45 / PI) + bolt * (0.6 / PI);
    v_Light = vec4(light, alpha);
    vec4 clip = gbufferProjection * (gbufferModelView * vec4(p, 1.0));
    clip.xy += rf_jitter.xy * clip.w;   // 這一幀的 TAA 抖動（和地形一樣）
    gl_Position = clip;
}
