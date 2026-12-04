#version 460
// S1mp1e Real — 星星（RealStars）：TAA 之後直接畫在輸出解析度的主畫面上的小光點。以前每個天空像素都要算兩層星星
// （立方體格子的雜湊、距離），晚上的天空因此不能粗著色（星星是一兩個像素的光點），合成、TAA 也一樣——現在天空 pass 只算
// 平滑的部分（大氣、氣輝、銀河、月亮、天體），可以和白天一樣粗著色；星星在這裡一顆一顆畫，只畫有星星的那幾個像素，
// 也不經過 TAA 的抖動與模糊（更銳利、不閃爍）。星星的位置、星等、顏色、閃爍和 sky.glsl 的 starLayer 是同一套
// （同一個立方體格子、同一個雜湊）：看起來和以前一樣。月亮後面、夜空天體的影響範圍裡（黑洞把背後的星空彎到 68° 外）不畫，
// 那一片仍由天空 pass 逐像素畫（含彎曲）。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#define REAL_NO_SKY_LUT
#include <liquidglass:real/atmosphere.glsl>

const int L1_N = 6 * 20 * 20;   // 第一層：每面 20 x 20 格（亮星）
const int L2_N = 6 * 70 * 70;   // 第二層：每面 70 x 70 格（暗星）

layout(std140) uniform RealExposureUbo { vec4 rf_exposure; };

layout(location = 0) flat out vec3 v_Col;     // 星光的輻射亮度（已乘上星等、顏色、閃爍、消光、夜晚的程度、曝光）
layout(location = 1) flat out vec4 v_Star;    // xy 星星在畫面上的位置（輸出像素），z 1 / σ²（像素²），w 畫到的半徑²（像素²）
layout(location = 2) flat out vec3 v_Bg;      // 夜空背景大約的亮度（曝光後）：AgX 照它算星星加上去多亮

const vec3 S_SKY_POLE = vec3(0.0, 0.57358, -0.81915);

// ---- 黑洞外圈（離黑洞 43°–68°）：背後的星空只有一階的平滑偏折（sky_objects.glsl 的 skyBlackHole 在快取以外的那段、
// end_iterationt.glsl 的 itBendFar）。星星在「看到的方向 a」上，a 的背景方向 bend(a) 正好是星星真正的方向：固定點迭代兩次反算 a
const vec3 S_BH_DIR = vec3(0.8564997, 0.2763556, 0.4359310);   // end_iterationt.glsl 的 IT_BH_DIR
vec3 sBendFar(vec3 d, vec3 L) {
    vec3 e = -L * 8.0;
    float sc = -dot(e, d);
    vec3 perp = e + sc * d;
    float b2 = max(dot(perp, perp), 1e-4);
    float a0 = 3.1 - sc, a1 = 13.1 - sc;
    float g = a1 * inversesqrt(b2 + a1 * a1) - a0 * inversesqrt(b2 + a0 * a0);
    return normalize(d - perp * (0.309 / b2 * g));
}
// 看到的方向 dirW → 背景（星空）的方向（F：天體座標的三欄）
vec3 sBhBend(vec3 dirW, mat3 F) {
    vec3 l = dirW * F;
    float s = length(l.xy);
    float th2 = atan(s, l.z) * 1.6;
    if (th2 > 1.9) return dirW;
    vec2 az = s > 1e-7 ? l.xy / s : vec2(1.0, 0.0);
    vec3 Ye = normalize(vec3(0.0, 1.0, 0.0) - S_BH_DIR * S_BH_DIR.y);
    mat3 Fe = mat3(cross(Ye, S_BH_DIR), Ye, S_BH_DIR);
    vec3 dE = Fe * vec3(az * sin(th2), cos(th2));
    vec3 le = sBendFar(dE, S_BH_DIR) * Fe;
    float se = length(le.xy);
    float the = atan(se, le.z) / 1.6;
    vec2 aze = se > 1e-7 ? le.xy / se : az;
    vec3 bent = F * vec3(aze * sin(the), cos(the));
    return normalize(mix(dirW, bent, 1.0 - smoothstep(1.2, 1.9, th2)));
}

void cull() {
    gl_Position = vec4(0.0, 0.0, -2.0, 1.0);
    v_Col = vec3(0.0);
    v_Star = vec4(0.0);
    v_Bg = vec3(0.0);
}

// 天上真正的仰角 → 看到的仰角（sky.glsl 的 refractToTrue 反過來：Bennett 的折射量照看到的仰角算，迭代兩次）
vec3 trueToSeen(vec3 d) {
    if (d.y > 0.21 || d.y < -0.06) return d;
    float ht = degrees(asin(clamp(d.y, -1.0, 1.0)));
    float ha = ht;
    for (int i = 0; i < 2; i++) {
        float r = 1.0 / (60.0 * tan(radians(ha + 7.31 / (ha + 4.4)))) * (1.0 - smoothstep(8.0, 12.0, ha));
        ha = ht + r;
    }
    vec2 hor = normalize(d.xz);
    float a = radians(ha);
    return vec3(hor.x * cos(a), sin(a), hor.y * cos(a));
}

void main() {
#ifdef J_starquad   // A/B（Java 的 starquad 同時畫 6 個頂點）：以前，兩個三角形拼成正方形
    int inst = gl_VertexIndex / 6, corner = gl_VertexIndex - inst * 6;
    vec2 cq = vec2(corner == 1 || corner == 2 || corner == 4 ? 1.0 : -1.0, corner == 2 || corner == 4 || corner == 5 ? 1.0 : -1.0);
#else
    // 一個正三角形包住半徑 rMax 的圓（內切圓 = rMax：外接圓半徑 2 rMax）：面積多三成（圓外的像素在片段著色器第一行就丟掉，
    // 不取樣），頂點少一半——每顆星前面那一長串（雜湊、剔除、黑洞的偏折、折射、消光）只算 3 次
    int inst = gl_VertexIndex / 3, corner = gl_VertexIndex - inst * 3;
    vec2 cq = corner == 0 ? vec2(0.0, 2.0) : corner == 1 ? vec2(-1.7320508, -1.0) : vec2(1.7320508, -1.0);
#endif
    vec3 sunW = rf_sunDir.xyz;
    float night = smoothstep(-0.02, -0.20, sunW.y);
    if (night <= 0.0 || STARS <= 0.0) { cull(); return; }
    bool l1 = inst < L1_N;
    int ci = l1 ? inst : inst - L1_N;
    int cells = l1 ? 20 : 70;
    int per = cells * cells;
    int face = ci / per, rem = ci - face * per;
    vec2 id = vec2(float(rem % cells), float(rem / cells));
    float fcells = float(cells), seed = l1 ? 1.0 : 11.0;
    float ff = float(face);
    vec3 h = hash33(vec3(id, ff * 7.0 + seed));
    if (h.z > (l1 ? 0.55 : 0.80)) { cull(); return; }
    vec2 us = (id + 0.2 + 0.6 * h.xy) * (2.0 / fcells) - 1.0;
    vec3 cs = normalize(ff < 1.5 ? vec3(ff < 0.5 ? 1.0 : -1.0, us) : ff < 3.5 ? vec3(us.y, ff < 2.5 ? 1.0 : -1.0, us.x) : vec3(us, ff < 4.5 ? 1.0 : -1.0));
    // 天球 → 世界（c = cel * dirW；cel 是正交矩陣）
    vec3 dTrue = mat3(rf_cel0.xyz, rf_cel1.xyz, rf_cel2.xyz) * cs;
    if (dTrue.y < -0.06) { cull(); return; }
#ifndef AB_STARLATECULL   // 效能 A/B：B = 以前（所有的格子都先算月亮、黑洞的偏折、消光，最後才看在不在畫面裡）
    // 提早剔除：真正的方向在畫面外 8° 以上的格子，後面的偏折（黑洞外圈最多 3.4°）、折射（0.6°）、光暈和邊上的 1.05 餘量
    // （約 1.3°）加起來都不可能把它帶進畫面。點到視錐四個側面的有號 sin(角度)：相機看 −z，右側面的法線是 (P00, 0, 1) 正規化
    {
        vec3 vv = mat3(gbufferModelView) * dTrue;
        float px = abs(gbufferProjection[0][0]), py = abs(gbufferProjection[1][1]);
        float ox = (px * abs(vv.x) + vv.z) * inversesqrt(px * px + 1.0);
        float oy = (py * abs(vv.y) + vv.z) * inversesqrt(py * py + 1.0);
        if (max(ox, oy) > 0.139) { cull(); return; }   // sin 8°
    }
#endif
    // 月亮擋住的不畫；夜空天體的影響範圍由天空 pass 畫（sky.glsl 的 skyBodies 同一個範圍）
    vec3 moonW = rf_moonDir.xyz;
    if (dot(dTrue, moonW) > cos(0.00452 * MOON_SCALE)) { cull(); return; }
    if (rf_night.w > 0.5) {
        vec3 east = normalize(cross(S_SKY_POLE, moonW));
        vec3 O = normalize(normalize(moonW * 0.86603 + east * 0.5) * 0.96593 + S_SKY_POLE * 0.25882);
        if (abs(rf_night.w - 2.0) < 0.5) {
            // 黑洞：外圈的星星畫在被彎曲後看到的位置；內圈（43° 以內：強透鏡、快取、陰影）由天空 pass 逐像素畫
            if (dot(dTrue, O) > 0.20) {
                vec3 yv = normalize(S_SKY_POLE - O * dot(S_SKY_POLE, O));
                mat3 F = mat3(cross(yv, O), yv, O);
                vec3 a = dTrue;
#ifdef AB_BHCONE43
                for (int i = 0; i < 2; i++) a = normalize(a + (dTrue - sBhBend(a, F)));
                if (dot(a, O) > 0.7317) { cull(); return; }   // cos 43°
#else
                // 22° 以內由天空 pass 逐像素畫（sky.glsl 同一個門檻）；22° 附近偏折比較大，不動點多疊代幾次（5 次：誤差 0.002°）
                for (int i = 0; i < 5; i++) a = normalize(a + (dTrue - sBhBend(a, F)));
                if (dot(a, O) > 0.9272) { cull(); return; }   // cos 22°
#endif
                dTrue = a;
            }
        } else if (dot(dTrue, O) > 0.8678) { cull(); return; }   // 行星、恆星：30° 以內由天空 pass 畫（被擋住的背景）
    }
    vec3 dSeen = trueToSeen(dTrue);
    if (dSeen.y < -0.03) { cull(); return; }
    // 星等、顏色（starLayer 同一個雜湊）
    vec3 h2 = hash33(vec3(id + 17.0, ff * 5.0 + seed + 3.0));
    float mag = l1 ? mix(5.6, -1.0, pow(h2.x, 5.0)) : mix(8.2, 4.8, pow(h2.x, 2.0));
    float flux = exp2(-1.3288 * mag);
    float tw = 0.35 * sqr(1.0 - saturate(dSeen.y));
    float twinkle = 1.0 + tw * sin(frameTimeCounter * (6.0 + h2.z * 18.0) + h2.y * 100.0);
    vec3 col = h2.y < 0.35 ? mix(vec3(1.0, 0.62, 0.36), vec3(1.0, 0.93, 0.84), h2.y / 0.35)
                           : mix(vec3(1.0, 0.93, 0.84), vec3(0.70, 0.80, 1.0), (h2.y - 0.35) / 0.65);
    // 銀河盤面上的暗星多一些（skyBodies 的 1 + 2.5 × 盤面密度）
    if (!l1) {
        const vec3 GAL_POLE = vec3(-0.8677, -0.1980, 0.4560);
        const vec3 GAL_CENTER = vec3(-0.0550, -0.8730, -0.4840);
        float sinb = dot(cs, GAL_POLE);
        float cl = dot(cs, GAL_CENTER), sl = dot(cs, cross(GAL_POLE, GAL_CENTER));
        float towardCenter = 0.5 + 0.5 * cl / max(length(vec2(cl, sl)), 1e-4);
        float thick = mix(0.085, 0.17, towardCenter * towardCenter);
        flux *= 1.0 + 2.5 * exp(-abs(sinb) / thick) * mix(0.28, 1.0, towardCenter);
    }
    // 星光穿過大氣被消光（照看到的仰角）
    vec3 tr = skyTransmittance(asin(saturate(dSeen.y)));
    float expo = rf_exposure.x;
    v_Col = col * (flux * twinkle) * tr * (STARS * NIGHT_VISIBILITY * night * expo);
    v_Bg = skyIrradianceUp() * (expo / PI);
    // 光斑的大小：和以前一樣是「內部解析度的 0.9 個像素」的高斯（第一層的亮星 1.25 倍），換算成輸出像素
    float pxIn = rf_sky0.x;                                // 內部解析度一個像素的張角
    float pxOut = pxIn * rf_screen.x * rf_output.z;        // 輸出一個像素的張角
    float sigma = max(pxIn * 0.9, 4.5e-4) * (l1 ? 1.25 : 1.0) / pxOut;   // 輸出像素
    float s2 = sigma * sigma;
    // 光暈畫到幾個 σ：亮星帶淡淡的一圈光暈（到 5.5 σ），暗星只畫核心（3 σ），像素少很多
    float rMax = sigma * (flux > 0.02 ? 5.5 : 3.0);
    vec4 clip = gbufferProjection * vec4(mat3(gbufferModelView) * dSeen, 0.0);
    if (clip.w <= 1e-6) { cull(); return; }
    vec2 ndc = clip.xy / clip.w;
    if (any(greaterThan(abs(ndc), vec2(1.05)))) { cull(); return; }   // 畫面外（邊上留一點給光暈）
    vec2 centerPx = (ndc * 0.5 + 0.5) * rf_output.xy;
    v_Star = vec4(centerPx, 1.0 / s2, rMax * rMax);
    vec2 cornerPx = centerPx + cq * rMax;
    gl_Position = vec4(cornerPx * rf_output.zw * 2.0 - 1.0, 0.5, 1.0);
}
