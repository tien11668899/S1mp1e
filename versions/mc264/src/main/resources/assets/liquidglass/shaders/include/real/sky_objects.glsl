// S1mp1e Real — 主世界夜空的天體（設定「夜空天體」= rf_night.w；sky.glsl 的 skyBodies 呼叫）。做得像末地的天空：
//   1 帶環的巨大行星：被真正的太陽照亮（有盈虧，半夜幾乎是滿的），環照土星分成 C、B、A 環與卡西尼縫、恩克縫，
//     環的影子落在行星上、行星的影子落在環上；從環沒被照到的那一面看，稀薄的 C 環、卡西尼縫反而亮（光穿過來）
//   2 黑洞與吸積盤：和末地同一張方向快取（IterationT 的光線步進，bh_lut.fsh）——天空的方向先轉進「黑洞座標」再查表，
//     背後的星空、銀河被彎曲（愛因斯坦環），陰影裡什麼都沒有
//   3 紅超巨星（像參宿四）：約 3600 K，很強的臨邊昏暗，表面幾個巨大的對流胞慢慢翻動，外面一圈被它照亮的塵埃殼
//   4 藍巨星：約 22000 K，很亮的小圓盤與光暈，周圍一片被它照亮的藍色反射星雲（像昴宿星團）
// 天體固定在跟著太陽轉的天球座標裡（離反日點偏 35° 時角、往天極偏 25°）：每天晚上都在夜空裡東升西落，不會和月亮（反日點）重疊。
// 亮度和月亮同一個量級，跟著「夜晚亮度」一起調；只是天上的景色，不照亮地面。
#ifndef REAL_SKY_OBJECTS_GLSL
#define REAL_SKY_OBJECTS_GLSL
#include <liquidglass:real/end_iterationt.glsl>

// 天體的座標系（三欄）：z 指向天體、y 朝天極（天體在天空上的「上」）、x = y × z。dirW * F = 天體座標裡的方向。
// 天體跟著月亮（反日點）走：在月亮東邊 30°、往天極偏 15°——每天晚上都高掛在夜空裡，白天在地平線下（Real.skyObjectDir 同一個式子）
mat3 skyObjFrame(vec3 moonW) {
    vec3 east = normalize(cross(SKY_POLE, moonW));
    vec3 O = normalize(normalize(moonW * 0.86603 + east * 0.5) * 0.96593 + SKY_POLE * 0.25882);
    vec3 y = normalize(SKY_POLE - O * dot(SKY_POLE, O));
    return mat3(cross(y, O), y, O);
}

// ---------------------------------------------------------------- 2 黑洞
const float BH_ZOOM = 1.6;    // 比末地的小一點：離黑洞的角度乘上它再查末地的快取（彎曲的角度除回來）
const float BH_GAIN = 0.05;   // 吸積盤的亮度：末地裡它是唯一的光源、眼睛照它適應；這裡和滿月同一個量級

vec3 skyBlackHole(vec3 l, mat3 F, inout vec3 bgDir, inout float bgT) {
    float s = length(l.xy);
    float th2 = atan(s, l.z) * BH_ZOOM;
    if (th2 > 1.9) return vec3(0.0);
    vec2 az = s > 1e-7 ? l.xy / s : vec2(1.0, 0.0);
    // 末地的黑洞座標：IT_BH_DIR 指向黑洞、y 是世界的上方投影上去（和天體座標同一種排法：轉過去就是一個旋轉）
    vec3 Ze = IT_BH_DIR;
    vec3 Ye = normalize(vec3(0.0, 1.0, 0.0) - Ze * Ze.y);
    mat3 Fe = mat3(cross(Ye, Ze), Ye, Ze);
    vec3 dE = Fe * vec3(az * sin(th2), cos(th2));
    // 末地天空查快取的那段（end_iterationt.glsl 的 itEndSky）。快取只涵蓋盤面座標各 ±1 弧度（對角 1.42）：外圈（th2 > 1.45，
    // 黑洞這一片的四成像素）只有一階的偏折，查快取的座標（atan、asin、兩個 asinh）不必算
    mat3 fr = itBhFrame(IT_BH_DIR);
    vec2 a = vec2(0.0), c = vec2(2.0);
    float w = 0.0;
    if (th2 < 1.45) {
        vec3 dl = dE * fr;
        a = vec2(atan(dl.x, dl.z), asin(clamp(dl.y, -1.0, 1.0)));
        c = itCacheCoord(a);
        w = dl.z > 0.0 ? 1.0 - smoothstep(0.88, 1.0, max(abs(c.x), abs(c.y))) : 0.0;
    }
    vec3 escE = itBendFar(dE, IT_BH_DIR);
    vec3 light = vec3(0.0);
    float T = 1.0;
    if (w > 0.0) {
        vec2 uv = c * 0.5 + 0.5;
        vec4 A = textureLod(RealBhHits, uv, 0.0);
        vec4 Bv = textureLod(RealBhEscape, uv, 0.0);
        vec3 eu, ev;
        itCacheDir(a, fr, eu, ev);
        escE = normalize(mix(escE, itBendDecode(dE, Bv.gb, eu, ev), w));
        light = A.rgb * w;
        T = mix(1.0, Bv.r, w);
    }
    // 逃出去的方向轉回天體座標，離黑洞的角度除回 BH_ZOOM；外圈的彎曲慢慢淡掉（不然在 1.9 弧度那圈星星會跳一下）
    vec3 le = escE * Fe;
    float se = length(le.xy);
    float the = atan(se, le.z) / BH_ZOOM;
    vec2 aze = se > 1e-7 ? le.xy / se : az;
    vec3 bent = F * vec3(aze * sin(the), cos(the));
    bgDir = normalize(mix(bgDir, bent, 1.0 - smoothstep(1.2, 1.9, th2)));
    bgT *= T;
    return light * (IT_K * BH_GAIN * NIGHT_VISIBILITY);
}

// ---------------------------------------------------------------- 1 帶環的行星
const float PL_RHO = 0.0960;   // 行星的角半徑（5.5°）；環到 2.28 倍半徑（約 12.6°）
// 自轉軸 = 環面的法線（天體座標）：環張開約 22°（看得到環的北面），在天空上斜 20°
const vec3 PL_AXIS = vec3(0.3172, 0.8715, -0.3746);

// 環紋：三種頻率的值噪聲（每個行星半徑 40、130、420 條），比一個像素還細的淡成平均值。w：一個像素在環面上是多少半徑
float ringNoise(float r, float w) {
    float n = 0.0;
    float f = 40.0, amp = 0.5;
    for (int i = 0; i < 3; i++) {
        float a = amp * (1.0 - smoothstep(0.25, 0.8, w * f));
        float x = r * f;
        float i0 = floor(x), fr = x - i0;
        fr = fr * fr * (3.0 - 2.0 * fr);
        n += a * (mix(hash12(vec2(i0, f)), hash12(vec2(i0 + 1.0, f)), fr) - 0.5);
        f *= 3.25;
        amp *= 0.62;
    }
    return n;
}
// 環的光學深度（照土星，r 以行星半徑為單位）：C 環稀薄、B 環最密、卡西尼縫、A 環（外緣附近的恩克縫）
float ringTau(float r, float w) {
    if (r < 1.24 || r > 2.28) return 0.0;
    float e = max(w, 0.004);   // 邊界的寬度至少一個像素（不然會有鋸齒）
    float cRing = 0.10 + 0.05 * smoothstep(1.40, 1.53, r);
    float bRing = mix(1.1, 2.3, smoothstep(1.53, 1.78, r)) * (1.0 - 0.3 * smoothstep(1.86, 1.95, r));
    float aRing = 0.55 * (1.0 - 0.5 * smoothstep(2.18, 2.27, r)) * (1.0 - 0.9 * exp(-sqr((r - 2.214) / max(0.004, e))));
    float tau = cRing;
    tau = mix(tau, bRing, smoothstep(1.53 - e, 1.53 + e, r));
    tau = mix(tau, 0.08, smoothstep(1.95 - e, 1.95 + e, r));   // 卡西尼縫
    tau = mix(tau, aRing, smoothstep(2.03 - e, 2.03 + e, r));
    tau *= smoothstep(1.24, 1.24 + e * 2.0, r) * (1.0 - smoothstep(2.28 - e * 2.0, 2.28, r));
    return max(tau * (1.0 + 1.4 * ringNoise(r, w)), 0.0);
}
float hg4pi(float c, float g) { float gg = g * g; return (1.0 - gg) / pow(max(1.0 + gg - 2.0 * g * c, 1e-4), 1.5); }

vec3 skyRingedPlanet(vec3 l, vec3 s, float px, inout float bgT) {
    const float D = 1.0 / 0.09585;           // 到行星中心的距離（行星半徑 = 1）：1 / sin(5.5°)
    if (l.z < 0.97) return vec3(0.0);        // 離中心 14° 以外：環也到不了
    vec3 C = vec3(0.0, 0.0, D);
    float pw = D * px;                       // 一個像素在行星那裡是幾個行星半徑
    // 球：b = 視線上離中心最近的點、dist = 那裡離中心多遠
    float b = l.z * D;
    float dist = sqrt(max(D * D - b * b, 0.0));
    float covP = saturate((1.0 - dist) / pw + 0.5);
    float tS = b - sqrt(max(1.0 - dist * dist, 0.0));
    // 環面
    float dn = dot(l, PL_AXIS);
    float tR = abs(dn) > 1e-6 ? dot(C, PL_AXIS) / dn : -1.0;
    vec3 ringC = vec3(0.0);
    float aR = 0.0;
    if (tR > 0.0) {
        vec3 rel = l * tR - C;
        float r = length(rel);
        float mu = max(abs(dn), 0.02);
        float tau = ringTau(r, pw / mu);
        if (tau > 0.0) {
            float sd = dot(s, PL_AXIS);
            float mu0 = max(abs(sd), 0.02);
            float tv = tau / mu, ts = tau / mu0;
            // 一層冰的顆粒（單次散射）：照得到的那一面反射；從背面看是穿過來的散射光（越密越暗）
            float refl = mu0 / (mu0 + mu) * (1.0 - exp(-(tv + ts)));
            bool litSide = -dot(C, PL_AXIS) * sd > 0.0;
            float f = litSide ? refl : refl * exp(-ts) * 0.9;
            // 行星的影子：從環上這點往太陽看被行星擋住
            float bs = dot(rel, s);
            float hs = bs * bs - (dot(rel, rel) - 1.0);
            float shadow = bs < 0.0 ? 1.0 - smoothstep(-0.03, 0.03, hs) : 1.0;
            // 顆粒的相位函數：多半往回散射（衝日時環特別亮），一些往前
            float cosT = dot(s, l);
            float ph = 0.75 * hg4pi(cosT, -0.35) + 0.25 * hg4pi(cosT, 0.6);
            vec3 alb = mix(vec3(0.56, 0.53, 0.50), vec3(0.86, 0.75, 0.60), smoothstep(1.50, 1.56, r) * (1.0 - 0.45 * smoothstep(1.97, 2.03, r)));
            ringC = alb * (f * ph * shadow * 0.55 * NIGHT_VISIBILITY);
            aR = 1.0 - exp(-tv);
            // 環在行星後面：被擋住（邊緣的像素照覆蓋率）
            if (tR > tS) {
                ringC *= 1.0 - covP;
                aR *= 1.0 - covP;
            }
        }
    }
    vec3 planet = vec3(0.0);
    if (covP > 0.0) {
        vec3 Q = l * tS;
        vec3 N = normalize(Q - C);
        float lat = asin(clamp(dot(N, PL_AXIS), -1.0, 1.0));
        vec3 ex = normalize(cross(PL_AXIS, vec3(0.0, 0.0, 1.0)));
        vec3 ey = cross(PL_AXIS, ex);
        float lon = atan(dot(N, ey), dot(N, ex)) + frameTimeCounter * 0.004;
        // 雲帶：沿緯度一條條（帶一點擾動），兩極偏藍灰
        float turb = textureLod(noise2d, vec2(lon * 0.6, lat * 3.0), 0.0).g - 0.5;
        float band = textureLod(noise2d, vec2(0.37, lat * 0.9 + turb * 0.02), 0.0).r;
        float fineB = textureLod(noise2d, vec2(0.81, lat * 3.1 + turb * 0.05), 0.0).b;
        vec3 alb = mix(vec3(0.74, 0.62, 0.42), vec3(0.93, 0.86, 0.68), smoothstep(0.35, 0.65, band * 0.7 + fineB * 0.3));
        alb = mix(alb, vec3(0.62, 0.68, 0.74), smoothstep(1.0, 1.35, abs(lat)) * 0.7);
        // 氣體行星的多次散射（IterationT 的行星表面：Chandrasekhar 的 H 函數）
        planet = itPpss(alb, N, -l, s) * (3.0 * NIGHT_VISIBILITY);
        // 環的影子落在行星上
        float sd = dot(s, PL_AXIS);
        if (abs(sd) > 1e-4) {
            float tt = dot(C - Q, PL_AXIS) / sd;
            if (tt > 0.0) planet *= exp(-ringTau(length(Q + s * tt - C), 0.02) / max(abs(sd), 0.05));
        }
        planet += alb * (0.002 * NIGHT_VISIBILITY);   // 夜面：環反射過來的微光
        planet *= covP;
    }
    bgT *= (1.0 - covP) * (1.0 - aR);
    // 環在行星前面：擋住一部分行星
    return ringC + planet * (tR > 0.0 && tR < tS ? 1.0 - aR : 1.0);
}

// ---------------------------------------------------------------- 3、4 恆星
// rho：角半徑；temp：表面溫度；k：亮度；red：紅超巨星（大對流胞、塵埃殼）或藍巨星（光暈）
vec3 skyStar(vec3 l, float px, float rho, float temp, float k, bool red, inout float bgT) {
    float s = length(l.xy);
    float R = atan(s, l.z) / rho;             // 離中心幾個恆星半徑
    if (R > (red ? 4.5 : 40.0)) return vec3(0.0);
    vec3 col = vec3(0.0);
    float cov = saturate((1.0 - R) / (px / rho) + 0.5);
    if (cov > 0.0) {
        vec2 q = (s > 1e-7 ? l.xy / s : vec2(0.0)) * min(R, 1.0);
        float mu = sqrt(max(1.0 - dot(q, q), 0.0));
        // 臨邊昏暗（二次式）：紅超巨星的大氣很厚，邊緣暗得很厲害；藍巨星溫和
        float u = 1.0 - mu;
        float limb = red ? 1.0 - 0.80 * u - 0.12 * u * u : 1.0 - 0.40 * u - 0.18 * u * u;
        float T = temp;
        if (red) {
            // 幾個巨大的對流胞（參宿四的干涉影像就是這樣），慢慢翻動：溫度差幾百度，亮度照 T⁴
            float t = frameTimeCounter * 0.006;
            vec2 sp = q / (0.55 + 0.45 * mu);   // 球面上的座標（邊緣拉開一點，像繞著球面）
            float cells = textureLod(noise2d, sp * 0.33 + vec2(t, -t * 0.7) + 0.21, 0.0).r;
            float fineC = textureLod(noise2d, sp * 1.3 + vec2(-t * 1.3, t) + 0.57, 0.0).g;
            T += (cells - 0.5) * 1300.0 + (fineC - 0.5) * 360.0;
        }
        float lum = sqr(sqr(T / temp));
        col += itBlackbody(T) * (limb * lum * k * cov);
        bgT *= 1.0 - cov;
    }
    if (red) {
        // 外面一圈被它照亮的塵埃殼：暗紅、一絲一絲的
        float halo = exp(-(max(R, 1.0) - 1.0) * 2.4) * 0.05 * (0.6 + 0.8 * textureLod(noise2d, l.xy * (6.0 / rho), 0.0).b);
        col += itBlackbody(temp - 800.0) * (halo * k) * step(1.0, R);
    } else {
        // 眼睛裡的光暈（亮度隨角度的平方衰減）
        col += itBlackbody(temp) * (k * 0.012 / (1.0 + sqr(max(R, 1.0) - 0.6))) * step(1.0, R);
    }
    return col;
}

// 藍巨星周圍的反射星雲：被它照亮的塵埃，藍色、一絲一絲，離星越遠越淡
vec3 skyNebula(vec3 l) {
    vec2 p = l.xy / max(l.z, 0.2);   // 切平面上的座標
    float r = length(p);
    if (r > 0.5) return vec3(0.0);
    float n1 = textureLod(noise2d, p * 2.1 + 0.31, 0.0).r;
    float n2 = textureLod(noise2d, p * 5.7 + 0.77, 0.0).g;
    float n3 = textureLod(noise2d, p * 14.0 + 0.13, 0.0).b;
    float fbm = n1 * 0.55 + n2 * 0.30 + n3 * 0.15;
    float dens = smoothstep(0.40, 0.75, fbm) * exp(-r * 6.5);
    float streak = textureLod(noise2d, vec2(p.x * 3.0 + p.y * 9.0, p.y * 3.0 - p.x) * 1.3, 0.0).a;
    dens *= 0.5 + 0.9 * streak;
    return vec3(0.42, 0.62, 1.0) * (dens * 0.03 * NIGHT_VISIBILITY);
}

// 一個方向上的天體：回傳要加上去的輻射亮度（大氣消光由呼叫的人乘），並改 bgDir（被彎曲的背景方向）、bgT（背景還看得到的比例）
vec3 skyObject(int kind, vec3 dirW, vec3 sunW, vec3 moonW, float px, inout vec3 bgDir, inout float bgT) {
    mat3 F = skyObjFrame(moonW);
    vec3 l = dirW * F;
    if (l.z < 0.3) return vec3(0.0);   // 離天體 72° 以外
    if (kind == 1) return skyRingedPlanet(l, sunW * F, px, bgT);
    if (kind == 2) return skyBlackHole(l, F, bgDir, bgT);
    if (kind == 3) return skyStar(l, px, 0.0454, 3500.0, 0.40 * NIGHT_VISIBILITY, true, bgT);   // 角半徑 2.6°
    // 藍巨星：角半徑 1.1°；亮度壓在看得出藍白色的程度（太亮的話色調映射整個推成白點），光暈與星雲另外加
    return skyStar(l, px, 0.0192, 22000.0, 0.55 * NIGHT_VISIBILITY, false, bgT) + skyNebula(l);
}

#endif
