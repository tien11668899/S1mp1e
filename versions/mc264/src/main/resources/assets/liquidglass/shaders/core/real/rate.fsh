#version 460
// S1mp1e Real — 著色率附件（VK_KHR_fragment_shading_rate，RealVrs）：畫面每 16 x 16 像素一格，決定那一格一次著色要蓋住幾個像素。
//   輸出 0（最後合成、TAA）：整格（往外多 4 個像素）都是天空、顏色又平滑 → 沒有雲的 4x4 一次、有雲的 2x2 一次
//   輸出 1（之後的地形、水、天空）：天空同上；其餘照 NVIDIA Adaptive Shading（Yang 等 2019「Visually Lossless Content and Motion
//   Adaptive Shading in Games」）：這一格相鄰像素的亮度差（除以亮度加上一個環境值 = 韋伯對比）小於看得出來的門檻，水平、垂直各自減半；
//   鏡頭轉得快時門檻放寬（每一次螢幕更新移動好幾個像素，眼睛看到的本來就是糊的）
//   輸出 2：對比的統計（r 水平、g 垂直，開根號；b 0.5 = 輸出 0 是 2x2、1 = 4x4），下一次再讀
// 編碼（Vulkan 規格）：寬 = 2^((值 / 4) & 3)、高 = 2^(值 & 3)：4x4 = 10、2x2 = 5、2x1 = 4、1x2 = 1、1x1 = 0
// 頻寬：把整張 4K 的 HDR 畫面讀一遍要 0.09 ms（33 MB）。所以每次只看每格裡四分之一（8 x 8 像素，四次輪完），統計留著：
// 變大馬上跟上（該細的地方馬上細），變小慢慢降。天空用半解析度的遮罩判斷（一格一個位元組）。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>

uniform sampler2D RealScene;      // HDR 場景（半透明都畫完了）
uniform sampler2D RealDepth;      // 它的深度
uniform sampler2D RealBloomSrc;   // 上一次的統計
uniform sampler2D RealClouds;     // 雲（半解析度；合成時才疊上，HDR 場景裡沒有）
uniform sampler2D RealCloudSrc;   // 半解析度的遮罩（opaque_half.fsh 的 SKY_MASK：0 = 天空）
layout(std140) uniform RealExposureUbo { vec4 rf_exposure; };

layout(location = 0) in vec2 texcoord;
layout(location = 0) out uint outPost;
layout(location = 1) out uint outScene;
layout(location = 2) out vec4 outStats;

#if !defined NETHER && !defined END
// ---------------------------------------------------------------- 夜空的細節
// 晚上的天空以前一律逐像素（星星是一兩個像素的光點）。其實大部分的格子裡沒有星星：這裡照 sky.glsl 的 starLayer 同一套
// 立方體格子（每格最多一顆，位置由雜湊決定）直接算出星星在哪，加上月亮、夜空的天體（黑洞把背後的星空彎曲到 68° 外）、
// 銀河盤面亮的地方、正在劃過的流星——一樣都沒有的格子和白天的天空一樣粗著色（天空 pass、合成、TAA）
const vec3 R_SKY_POLE = vec3(0.0, 0.57358, -0.81915);
// 看到的方向 → 天上真正的方向（sky.glsl 的 refractToTrue：地平線附近的大氣折射）
vec3 rRefract(vec3 d) {
    if (d.y > 0.208 || d.y < -0.026) return d;
    float ha = degrees(asin(d.y));
    float r = 1.0 / (60.0 * tan(radians(ha + 7.31 / (ha + 4.4)))) * (1.0 - smoothstep(8.0, 12.0, ha));
    float ht = radians(ha - r);
    vec2 hor = normalize(d.xz);
    return vec3(hor.x * cos(ht), sin(ht), hor.y * cos(ht));
}
// 天球方向 c 所在的那一格（立方體面 cells x cells）有沒有一顆星星離 tc 不到 acos(cosR)
bool rStarNear(vec3 c, vec3 tc, float cells, float prob, float seed, float cosR) {
    vec3 a = abs(c);
    float m = max(a.x, max(a.y, a.z));
    vec2 uv; float face;
    if (m == a.x) { uv = c.yz / a.x; face = c.x > 0.0 ? 0.0 : 1.0; }
    else if (m == a.y) { uv = c.zx / a.y; face = c.y > 0.0 ? 2.0 : 3.0; }
    else { uv = c.xy / a.z; face = c.z > 0.0 ? 4.0 : 5.0; }
    vec2 id = floor((uv * 0.5 + 0.5) * cells);
    vec3 h = hash33(vec3(id, face * 7.0 + seed));
    if (h.z > prob) return false;
    vec2 us = (id + 0.2 + 0.6 * h.xy) * (2.0 / cells) - 1.0;   // 星星在面上的座標
    vec3 cs = face < 1.5 ? vec3(face < 0.5 ? 1.0 : -1.0, us) : face < 3.5 ? vec3(us.y, face < 2.5 ? 1.0 : -1.0, us.x) : vec3(us, face < 4.5 ? 1.0 : -1.0);
    return dot(normalize(cs), tc) > cosR;
}
vec3 rDir(vec2 px) {
    return normalize(viewDirToWorld(screenToView(px * rf_screen.zw, SKY_DEPTH)));
}
// tile：這一格左上角的像素。回傳這一格最粗可以到哪一級：0 逐像素（月亮、黑洞內圈、流星、星星）、1 最多 2x2（銀河帶、
// 黑洞外圈：平滑但有細節）、2 可以 4x4
int nightLevel(vec2 tile) {
#ifdef AB_NIGHTFULL   // 畫面 / 效能 A/B：夜空一律逐像素（以前）
    return 0;
#endif
    float pxA = rf_sky0.x;
    vec3 tw = rDir(tile + 8.0);
    // 月亮（圓盤加一點餘量、加上格子的半對角線與外擴的 4 個像素）
    if (dot(tw, rf_moonDir.xyz) > cos(0.00452 * MOON_SCALE * 1.1 + 16.0 * pxA)) return 0;
    // 夜空的天體（sky_objects.glsl 的 skyObjFrame 同一個方向）：黑洞內圈（43° 以內：強透鏡、星星逐像素）、外圈（68° 以內：
    // 星空一階的平滑偏折，星星的光點自己反算位置；銀河被彎曲）；行星連環 14°、紅超巨星的塵埃殼、藍巨星的星雲 30° 以內
    int lvl = 2;
    float mwThr = 0.10;   // 銀河：盤面亮度超過它的格子最多 2x2（下面）
    if (rf_night.w > 0.5) {
        vec3 mw = rf_moonDir.xyz;
        vec3 east = normalize(cross(R_SKY_POLE, mw));
        vec3 O = normalize(normalize(mw * 0.86603 + east * 0.5) * 0.96593 + R_SKY_POLE * 0.25882);
        float cO = dot(tw, O);
        if (abs(rf_night.w - 2.0) < 0.5) {
#ifdef REAL_STAR_SPRITES
#ifdef AB_BHCONE43   // 以前：43° 以內逐像素
            if (cO > 0.7317) return 0;
#else
            // 22° 以內逐像素（強透鏡：愛因斯坦環約 9°，多重影像在 18° 以內）；22° 外的星星由 RealStars 畫在彎曲後的位置
            // （stars.vsh 的一階偏折在 22° 的誤差 < 0.02°）。加上格子的半對角線與外擴（16 個像素）。以前 43° 以內的格子整片逐像素：
            // 天空 pass、最後的合成、TAA 都在那一大片全速（黑洞在畫面一角時佔天空著色的三分之二）
            if (cO > cos(0.384 + 16.0 * pxA)) return 0;
#endif
#ifdef AB_BHRING68   // 畫面 / 效能 A/B：以前 68° 以內整圈最多 2x2
            if (cO > 0.3714) lvl = 1;
#else
            // 30° 以內（吸積盤在主世界約到 27°）最多 2x2。30°–68° 的外圈：星星是光點（stars.vsh 自己反算偏折），天空 pass 在這裡
            // 只有平滑的大氣、氣輝和被彎曲的銀河——只有銀河需要細一點：偏折最多 3.4°，盤面的亮度（厚度 4.9° 起）最多差兩倍，
            // 所以用沒彎曲的方向、門檻減半判斷。黑洞在畫面一角時這圈佔天空格子的四成，現在大多可以 4x4
            if (cO > 0.8660) lvl = 1;
            else if (cO > 0.3714) mwThr = 0.05;
#endif
#else
            if (cO > 0.3714) return 0;
#endif
        } else if (cO > 0.8678) return 0;
    }
    // 流星（sky.glsl 的 meteor：每 11 秒一個時段，四成的時段有一顆）：正在劃過的那一秒夜空全部逐像素
    {
        float t = frameTimeCounter;
        float slot = floor(t * (1.0 / 11.0));
        vec3 h = hash33(vec3(slot, 3.7, 1.3));
        float dur = 0.45 + 0.55 * h.y;
        float u = (t - slot * 11.0 - h.z * (11.0 - dur)) / dur;
#ifdef AB_METEORALL   // 以前：流星劃過的那一秒整片夜空逐像素
        if (h.x <= 0.40 && u > -0.1 && u < 1.1) return 0;
#else
        // 只有流星的路徑（sky.glsl 的 meteor 同一條大圓、同一段弧，含拖尾）經過的格子逐像素；以前整片夜空逐像素，那一秒每幀多 0.3–0.4 ms
        if (h.x <= 0.40 && u > -0.1 && u < 1.1) {
            vec3 h2 = hash33(vec3(slot, 9.1, 5.9));
            float az = h2.x * TAU, el = radians(mix(30.0, 70.0, h2.y));
            vec3 a = vec3(cos(az) * cos(el), sin(el), sin(az) * cos(el));
            vec3 side = normalize(cross(a, vec3(0.0, 1.0, 0.0)));
            vec3 dir = normalize(side * (h2.z - 0.5) * 2.0 - vec3(0.0, 1.0, 0.0) * 0.7);
            dir = normalize(dir - a * dot(dir, a));
            float len = radians(mix(8.0, 22.0, h.y));
            vec3 nrm = cross(a, dir);
            float m = 0.01 + 16.0 * pxA;
            float s = atan(dot(tw, dir), dot(tw, a));
            if (abs(dot(tw, nrm)) < m && s > -0.45 * len - m && s < len + m && dot(tw, a) > -m) return 0;
        }
#endif
    }
    mat3 cel = transpose(mat3(rf_cel0.xyz, rf_cel1.xyz, rf_cel2.xyz));
    vec3 tc = cel * rRefract(tw);
    // 銀河：盤面夠亮的地方最多 2x2（未解析恆星的顆粒約 20 個像素、塵埃帶的邊緣；sky.glsl 的 milkyWay 同一個盤面）
    {
        const vec3 GAL_POLE = vec3(-0.8677, -0.1980, 0.4560);
        const vec3 GAL_CENTER = vec3(-0.0550, -0.8730, -0.4840);
        float sinb = dot(tc, GAL_POLE);
        float cl = dot(tc, GAL_CENTER), sl = dot(tc, cross(GAL_POLE, GAL_CENTER));
        float towardCenter = 0.5 + 0.5 * cl / max(length(vec2(cl, sl)), 1e-4);
        float thick = mix(0.085, 0.17, towardCenter * towardCenter);
        float disk = exp(-abs(sinb) / thick) * mix(0.28, 1.0, towardCenter);
        float bulge = exp(-(1.0 - cl) * 9.0 - sinb * sinb * 45.0);
        if (disk + bulge > mwThr) lvl = 1;
    }
#ifndef REAL_STAR_SPRITES   // 星星畫成 TAA 之後的光點（RealStars）時，天空、合成、TAA 裡都沒有星星
    // 星星：格子（往外 4 個像素）四個角所在的星星格，兩層。距離 = 格子半對角線 + 外擴 + 光暈半徑（寬視野的畫面邊緣光斑拉長 1.5 倍）
    float cosR = cos(26.0 * pxA);
    for (int k = 0; k < 4; k++) {
        vec2 cp = tile + vec2(float(k & 1), float(k >> 1)) * 24.0 - 4.0;
        vec3 c = cel * rRefract(rDir(cp));
        if (rStarNear(c, tc, 20.0, 0.55, 1.0, cosR) || rStarNear(c, tc, 70.0, 0.80, 11.0, cosR)) return 0;
    }
#endif
    return lvl;
}
#endif

void main() {
    vec2 cell = floor(gl_FragCoord.xy);
    vec2 tile = cell * 16.0;                          // 這一格左上角的像素
    vec2 inv = rf_screen.zw;
    // ---- 整格（往外 4 個像素：這張圖隔一幀才更新）都是天空？讀半解析度的遮罩（線性取樣，一次平均 2x2 格）
    vec2 u0 = (tile - 4.0) * inv, du = 24.0 * 0.2 * inv;
    float any = 0.0;
    for (int j = 0; j < 5; j++)
        for (int i = 0; i < 5; i++) any += textureLod(RealCloudSrc, u0 + du * (vec2(float(i), float(j)) + 0.5), 0.0).r;
    bool sky = any <= 0.0;
    // ---- 對比：這次輪到的那四分之一
    int q = (int(rf_sched.w + 0.5) + int(cell.x) + int(cell.y) * 3) & 3;
    vec2 base = tile + vec2(float(q & 1), float(q >> 1)) * 8.0 + 2.0;
    float sum = 0.0, dh = 0.0, dv = 0.0;
    for (int i = 0; i < 4; i++) {
        vec2 c = base + vec2(float(i & 1), float(i >> 1)) * 4.0;       // 2x2 取樣跨過著色塊的邊界（塊對齊偶數像素）
        vec4 g = textureGather(RealScene, c * inv, 1);                  // w z / x y
        sum += g.x + g.y + g.z + g.w;
        float a = g.w - g.z, b = g.x - g.y, e = g.w - g.x, f = g.z - g.y;
        dh += a * a + b * b;
        dv += e * e + f * f;
    }
    float mean = sum * (1.0 / 16.0);
    float env = 0.02 / max(rf_exposure.x, 1e-4);
    float k = 0.5 / (mean + env);
    vec2 now = sqrt(vec2(dh, dv) * (1.0 / 8.0)) * k;
    vec2 prev = texelFetch(RealBloomSrc, ivec2(cell), 0).rg;
    prev = prev * prev * 0.25;
    vec2 e = mix(prev, now, step(prev, now) * 0.75 + 0.25);            // 變大：全收；變小：每次四分之一
    if (rf_jitter.w > 0.5) e = now;
#if defined NETHER || defined END
    bool flatSky = false;
    const int nlev = 0;
#else
    // 晚上：這一格沒有星星、月亮、天體、流星（nightLevel）才算平的；銀河帶、黑洞外圈最多 2x2
    int nlev = 2;
    if (rf_sunDir.y <= 0.0) {
        bool covered = false;
#ifndef AB_NIGHTCLOUD   // 以前：雲後面的格子照樣看星星、天體
        // 整格都被厚雲蓋住（九個點的雲不透明度都 > 0.985）：後面的星星、銀河、天體、流星都看不到——和白天一樣可以粗
        if (sky) {
            float amn = 1.0;
            for (int j = 0; j < 3; j++)
                for (int i = 0; i < 3; i++) amn = min(amn, textureLod(RealClouds, u0 + du * (vec2(float(i), float(j)) * 2.0 + 0.5), 0.0).a);
            covered = amn > 0.985;
        }
#endif
        nlev = covered ? 2 : nightLevel(tile);
    }
    bool flatSky = sky && max(e.x, e.y) < 0.045 && nlev > 0;
#endif
    // 這一格的雲：都沒有 / 柔的（裡面）/ 有邊緣
    uint level = 0u;
#if !defined NETHER && !defined END
    if (flatSky && isEyeInWater == 0 && rainStrength < 0.02) {
        float amx = 0.0;
        for (int j = 0; j < 3; j++)
            for (int i = 0; i < 3; i++) {
                vec4 c = textureLod(RealClouds, u0 + du * (vec2(float(i), float(j)) * 2.0 + 0.5), 0.0);
                amx = max(amx, c.a);
            }
#ifdef AB_RATE22   // 效能 / 畫面 A/B：以前（天空一律 2x2）
        level = 5u;
#else
        // 有雲的地方 2x2（雲的邊緣逐像素的話多 0.03 ms：最後合成對 2x2 的片段每幀錯開取樣，見 final.fsh）
        level = amx < 0.015 && max(e.x, e.y) < 0.012 && nlev == 2 ? 10u : 5u;
#endif
    }
#endif
    // 合成、TAA：下雨時雨絲畫在天空上、在水裡：照舊
    outPost = level;
    uint rate = 0u;
    if (sky) {
#ifdef AB_RATE22
        rate = flatSky ? 5u : 0u;
#else
        rate = flatSky ? (max(e.x, e.y) < 0.012 && nlev == 2 ? 10u : 5u) : 0u;
#endif
#if !defined NETHER && !defined END && !defined AB_SKYRAINFULL
        // 下雨時的天空（整片陰天，雨絲畫在上面）：以前整片逐像素（雨絲讓對比變高，天空 pass、最後的合成、TAA 都全速；雷雨夜
        // TAA + 合成 0.41 ms，中午 0.28）。雨絲、閃電幾乎都是直的：上下兩個像素一次著色（1x2）看不出來，那幾個 pass 在天空省一半。
        // 水裡照舊（AB_SKYRAINFULL = 以前）
        if (rainStrength >= 0.02 && isEyeInWater == 0) {
            if (!flatSky) {
                rate = 1u;
                outPost = 1u;
            }
#ifndef AB_RAINFLATFULL
            // 平坦的雨天天空（天空 pass 已經是 2x2 以上）：以前最後的合成、TAA 在這裡反而逐像素（上面雲的那段只在不下雨時算，
            // outPost 停在 0）——雷雨夜的 TAA 因此比中午貴 0.06 ms。平坦的格子沒有雨絲（對比低）：1x2，非常平的 2x2
            else outPost = max(e.x, e.y) < 0.012 && nlev == 2 ? 5u : 1u;
#endif
        }
#endif
#ifndef AB_UWPOSTFULL
        // 鏡頭在水裡、岩漿、細雪裡：天空的格子（從水下看到的水面、整片的霧色）——上面的雲、雨天兩段都排除了水下，
        // outPost 停在 0：最後的合成、TAA 在這裡逐像素（水下的 TAA 0.28 ms，中午 0.20）。水的散射、吸收本來就把它糊開了：
        // 對比很低的 2x2、其餘 1x2；岩漿、細雪裡整個畫面是霧色：2x2。AB_UWPOSTFULL = 以前
        if (isEyeInWater != 0) outPost = isEyeInWater >= 2 || max(e.x, e.y) < 0.012 ? 5u : 1u;
#endif
    } else {
        // 這一格的中心一秒移動幾個像素 → 每次螢幕更新（239 Hz）移動幾個像素
        vec2 uv = (tile + 8.0) * inv;
        vec4 dq = textureGather(RealDepth, uv, 0);
        float nearD = max(max(dq.x, dq.y), max(dq.z, dq.w));
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
        vec4 pc = rf_reproject * vec4(uv * 2.0 - 1.0, nearD, 1.0);
#else
        vec4 pc = rf_reproject * vec4(uv * 2.0 - 1.0, nearD * 2.0 - 1.0, 1.0);
#endif
        vec2 mv = pc.w > 1e-6 ? abs((pc.xy / pc.w * 0.5 + 0.5 - uv) * rf_screen.xy) : vec2(0.0);
        mv = min(mv * (1.0 / (239.0 * max(frameTime, 1e-4))), vec2(16.0));
        // NAS：動得越快越看不出來，誤差乘上 (1 + (1.05 v)^3.1)^-0.35
        vec2 b = pow(1.0 + pow(1.05 * mv, vec2(3.1)), vec2(-0.35));
#ifdef AB_RATET   // 效能 / 畫面 A/B：門檻放寬
        const float T = 0.045;
#elif defined AB_RATET6
        const float T = 0.060;
#elif defined AB_RATEALL
        const float T = 9.0;
#elif defined AB_RATENONE
        const float T = -1.0;
#else
        const float T0 = 0.038;
        // 自適應著色率（Real.vrsPressure，rf_weather2.z）：顯示卡跟不上目標幀率時門檻放寬，到 1 時三倍、超載段（最多 1.5）到四倍
        float T = T0 * (1.0 + 2.0 * min(rf_weather2.z, 1.0) + 2.0 * max(rf_weather2.z - 1.0, 0.0));
#endif
        if (e.x * b.x < T) rate |= 4u;
        if (e.y * b.y < T) rate |= 1u;
#if !defined AB_POSTFULL
        // 合成、TAA 也照同樣的對比，門檻嚴一點（這是最後的畫面，之後沒有 TAA 再補細節）：霧裡、水裡、遠方的霧氣、平滑的水面、
        // 雪地這些格子一次著色 2x1 / 1x2 / 2x2（TAA 走便宜的那條路：一次歷史取樣）。下雨時也是：雨絲（RealRain）在場景裡，
        // 有雨絲的格子對比高、照舊逐像素；雨絲在內部解析度有兩三個像素寬，偶爾落在粗的格子裡也只是寬一點（AB_POSTRAIN = 以前下雨時全逐像素）
#ifdef AB_POSTRAIN
        if (rainStrength < 0.02) {
#else
        {
#endif
            uint pr = 0u;
            float Tpost = T * 0.6 / (1.0 + 0.5 * rf_weather2.z);   // 地形的門檻已經乘了壓力：最後的畫面放寬得少一點（最多 1.5 倍）
            if (e.x * b.x < Tpost) pr |= 4u;
            if (e.y * b.y < Tpost) pr |= 1u;
            outPost = pr;
        }
#endif
    }
#ifdef AB_RATESKY   // 效能 A/B：只有天空
    if (!sky) rate = 0u;
#endif
    outScene = rate;
    // a：合成、TAA 的著色率（rate_out.fsh 換到輸出解析度的格子）
    outStats = vec4(sqrt(min(e * 4.0, vec2(1.0))), level == 10u ? 1.0 : level == 5u ? 0.5 : 0.0, float(outPost) * (1.0 / 16.0));
}
