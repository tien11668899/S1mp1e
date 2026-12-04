// S1mp1e Real — 末地天空的黑洞（參考《星際效應》的 Gargantua）。
// 光在史瓦西時空裡走測地線：每條視線從觀察者往回追，看它是掉進事件視界、打到吸積盤，還是繞過黑洞逃到背景星空。
// 追蹤結果存成兩張 768 x 768 的查表（prepare1）。光線的路徑只跟黑洞的幾何有關、不隨時間變，所以每幀只重算 1/16，
// 其餘沿用上一幀；全解析度的每個像素只查表、再算吸積盤的紋理（會轉動）和背景星空。
// 長度單位：史瓦西半徑 rs = 1（事件視界的半徑）。要先 include clouds.glsl（噪聲材質）與 sky.glsl（星星）。

uniform sampler2D colortex9;    // 查表 A：視線與吸積盤的第一、第二個交點（盤面座標）
uniform sampler2D colortex10;   // 查表 B：逃逸後的方向（xyz），a = 0 表示被視界吞沒

const float BH_LUT_SIZE = 768.0;
const float BH_DIST = 14.0;        // 觀察者離黑洞多遠：近到黑洞和吸積盤佔掉一大片天空
const float BH_THETA_MAX = 1.0;    // 查表涵蓋的角半徑（弧度）；更外面用弱場公式
const float BH_R_IN = 3.0;         // 吸積盤內緣：最內穩定圓軌道（ISCO）
const float BH_R_OUT = 12.0;
const float BH_TILT = 0.075;       // 從盤面上方多少弧度看過去（幾乎側視，像電影裡那樣）
const float BH_ROLL = 0.30;        // 盤在天空中傾斜的角度
const float BH_TEMP_PEAK = 6200.0; // 盤最熱處的色溫（K）

// 黑洞的局部座標（世界空間的三個軸）：z 從觀察者指向黑洞
mat3 bhFrame(vec3 bhDirW) {
    vec3 ref = abs(bhDirW.y) > 0.95 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
    vec3 x = normalize(cross(ref, bhDirW));
    return mat3(x, cross(bhDirW, x), bhDirW);
}
// 吸積盤的法線與盤面上的兩個軸（局部座標）
vec3 bhDiskNormal() { return vec3(-sin(BH_ROLL) * cos(BH_TILT), cos(BH_ROLL) * cos(BH_TILT), -sin(BH_TILT)); }
void bhDiskAxes(out vec3 e1, out vec3 e2) {
    vec3 n = bhDiskNormal();
    e1 = normalize(cross(vec3(0.0, 0.0, 1.0), n));
    e2 = cross(n, e1);
}

// 追一條光線（局部座標，dir 為從觀察者出發的方向）。
// 史瓦西時空裡光子的軌跡等同於在 a = -1.5 h² x / r⁵ 的力場裡運動（h = 角動量），這是精確的，不是近似。
void bhTrace(vec3 dir, out vec4 hits, out vec4 escape) {
    vec3 x = vec3(0.0, 0.0, -BH_DIST), v = dir;
    vec3 hv = cross(x, v);
    float h2 = dot(hv, hv);
    vec3 n = bhDiskNormal(), e1, e2;
    bhDiskAxes(e1, e2);
    hits = vec4(1000.0, 0.0, 1000.0, 0.0);
    int nHit = 0;
    float escaped = 0.0;
    float s0 = dot(x, n);
    for (int i = 0; i < 220; i++) {
        float r2 = dot(x, x), r = sqrt(r2);
        if (r < 1.0) break;                                                   // 掉進事件視界
        if (r > BH_DIST * 1.5 && dot(x, v) > 0.0) { escaped = 1.0; break; }   // 逃走了
        float dt = clamp(0.07 * r, 0.015, 1.0);                               // 越靠近黑洞步子越小
        v += (-1.5 * h2 / (r2 * r2 * r)) * x * dt;
        vec3 xn = x + v * dt;
        float s1 = dot(xn, n);
        if (s0 * s1 < 0.0 && nHit < 2) {                                      // 穿過吸積盤所在的平面
            vec3 hp = mix(x, xn, s0 / (s0 - s1));
            vec2 hc = vec2(dot(hp, e1), dot(hp, e2));
            if (nHit == 0) hits.xy = hc; else hits.zw = hc;
            nHit++;
        }
        x = xn; s0 = s1;
    }
    escape = vec4(normalize(v), escaped);
}

// 吸積盤上一個點發出的光。hc：盤面座標。回傳 rgb = 輻射亮度（已乘不透明度），a = 不透明度
vec4 bhDisk(vec2 hc) {
    float r = length(hc);
    float edge = smoothstep(BH_R_IN, BH_R_IN * 1.06, r) * (1.0 - smoothstep(BH_R_OUT * 0.55, BH_R_OUT, r));
    if (edge <= 0.0) return vec4(0.0);
    vec3 e1, e2; bhDiskAxes(e1, e2);
    vec3 n = bhDiskNormal();
    vec3 hp = e1 * hc.x + e2 * hc.y;
    // 溫度剖面（薄盤模型）：T ∝ r^-3/4 (1 - sqrt(r_in / r))^1/4，最熱處在內緣外一點
    float xr = BH_R_IN / r;
    float tn = pow(xr, 0.75) * pow(max(1.0 - sqrt(xr) * 0.98, 0.0), 0.25) / 0.488;
    // 相對論：盤上的氣體以接近光速公轉，朝我們來的一側變亮變藍（都卜勒束射），加上重力紅移
    float beta = sqrt(0.5 / (r - 1.0));
    vec3 vel = normalize(cross(n, hp));
    float cosPsi = dot(vel, normalize(vec3(0.0, 0.0, -BH_DIST) - hp));
    float g = sqrt(1.0 - 1.0 / r) * sqrt(1.0 - beta * beta) / (1.0 - beta * cosPsi);
    g = mix(1.0, g, BH_DOPPLER);
    // 盤面的紋理：沿公轉方向拉長的氣流條紋，內圈轉得快（克卜勒）；兩個相位交替淡入淡出，剪切不會越纏越細
    float phi = atan(hc.y, hc.x);
    float omega = 9.0 * pow(r, -1.5);
    float t = frameTimeCounter * 0.05;
    float pa = fract(t), pb = fract(t + 0.5);
    vec2 base = vec2(phi / TAU * 8.0, log(r) * 3.2);
    float na = textureLod(noise2d, base + vec2(omega * (pa - 0.5) * 2.0, 0.0), 0.0).g;
    float nb = textureLod(noise2d, base + vec2(omega * (pb - 0.5) * 2.0, 0.37), 0.0).g;
    float streak = mix(na, nb, abs(1.0 - 2.0 * pa));
    float fine = textureLod(noise2d, base * vec2(3.0, 5.0) + vec2(omega * t * 0.3, 0.0), 0.0).a;
    float dens = saturate(0.25 + 1.3 * streak * (0.6 + 0.6 * fine));
    // 亮度跟著溫度的四次方（Stefan-Boltzmann），再乘上都卜勒與紅移的 g⁴；顏色是被 g 平移過的黑體
    float g2 = g * g;
    float intensity = sqr(sqr(tn)) * g2 * g2 * (0.35 + 0.65 * dens) * edge;
    // 亮度壓在眼睛適應末地之後還看得出顏色的範圍（太亮會被色調映射洗成白色）
    vec3 col = blackbody(clamp(BH_TEMP_PEAK * tn * g, 1000.0, 20000.0)) * intensity * 0.75;
    float alpha = saturate(edge * (0.55 + 0.6 * dens));
    return vec4(col * alpha, alpha);
}

// 末地的深空：密密麻麻的暗星和少數亮星、一條淡淡的星系盤、幾縷極暗的星雲與塵埃、遠方的星系。d：世界方向
vec3 endSky(vec3 d, float px) {
    vec2 n1 = textureLod(noise3d, d * 0.9 + 0.13, 0.0).rg;
    vec2 n2 = textureLod(noise3d, d * 2.7 + 0.41, 0.0).rg;
    float neb = smoothstep(0.55, 0.95, n1.r * 0.7 + n2.r * 0.45);
    float dust = smoothstep(0.45, 0.85, n2.g * n1.g * 2.0);
    vec3 nebCol = mix(vec3(0.30, 0.10, 0.50), vec3(0.10, 0.25, 0.55), smoothstep(0.3, 0.7, n1.g));
    // 星系盤：一條斜過天空、中間有塵埃暗帶的淡光
    const vec3 BAND_POLE = vec3(0.35, 0.80, -0.48);
    float b = dot(d, normalize(BAND_POLE));
    float band = exp(-abs(b) * 9.0) * (0.6 + 0.8 * n2.r) * (1.0 - smoothstep(0.03, 0.0, abs(b + (n1.g - 0.5) * 0.05)) * 0.7);
    vec3 col = nebCol * (neb * (1.0 - dust * 0.8) * 0.014) + vec3(0.85, 0.80, 0.95) * band * 0.010;
    float sigma = max(px * 0.9, 4.5e-4);
    col += (starLayer(d, 22.0, 0.55, -1.0, 5.4, 5.0, sigma * 1.25, 31.0, 0.0)
          + starLayer(d, 80.0, 0.85, 4.6, 8.0, 2.0, sigma, 47.0, 0.0) * (1.0 + 4.0 * band)) * 1.6;
    // 遠方的星系：稀疏的橢圓光斑（一個亮核加一圈暗盤）
    vec3 a = abs(d);
    float m = max(a.x, max(a.y, a.z));
    vec2 uv; float face;
    if (m == a.x) { uv = d.yz / a.x; face = d.x > 0.0 ? 0.0 : 1.0; }
    else if (m == a.y) { uv = d.zx / a.y; face = d.y > 0.0 ? 2.0 : 3.0; }
    else { uv = d.xy / a.z; face = d.z > 0.0 ? 4.0 : 5.0; }
    vec2 gq = (uv * 0.5 + 0.5) * 5.0;
    vec2 id = floor(gq);
    vec3 h = hash33(vec3(id, face * 3.0 + 71.0));
    if (h.z < 0.30) {
        vec2 f = gq - id - 0.25 - 0.5 * h.xy;
        float ang = h.x * TAU, ca = cos(ang), sa = sin(ang);
        vec2 q = vec2(ca * f.x + sa * f.y, (ca * f.y - sa * f.x) * (1.6 + 4.0 * h.y)) * (30.0 + 30.0 * h.z);
        float r2 = dot(q, q);
        col += mix(vec3(1.0, 0.86, 0.66), vec3(0.72, 0.82, 1.0), h.y) * (exp(-r2 * 6.0) * 0.12 + exp(-r2 * 0.8) * 0.02);
    }
    return col;
}

// 末地天空某個方向看到的東西：被重力透鏡彎曲的星空，前面疊上吸積盤的兩個像（正面的盤，以及被彎到黑洞上下的背面）
vec3 blackHoleSky(vec3 dirW, vec3 bhDirW, float px) {
#ifndef BLACK_HOLE
    return endSky(dirW, px);
#else
    mat3 fr = bhFrame(bhDirW);
    vec3 dl = dirW * fr;                       // 世界 → 局部
    float theta = acos(clamp(dl.z, -1.0, 1.0));
    float rl = max(length(dl.xy), 1e-5);
    // 弱場：離黑洞遠的光線只被稍微彎向黑洞（偏折角約 2 rs / b），背景看起來被往外推；背對黑洞的方向不受影響
    float b = BH_DIST * sin(theta);
    float bend = (2.0 / max(b, 1.0) + 2.945 / max(b * b, 1.0)) * smoothstep(1.9, 1.3, theta);
    float thOut = theta - bend;
    vec3 weak = vec3(dl.xy / rl * sin(thOut), cos(thOut));
    if (theta > BH_THETA_MAX) return endSky(fr * weak, px);

    vec2 uv = dl.xy / rl * (theta / BH_THETA_MAX) * 0.5 + 0.5;
    vec4 hit = textureLod(colortex9, uv, 0.0);
    vec4 esc = textureLod(colortex10, uv, 0.0);
    // 查表邊緣和弱場公式接起來
    vec3 outDir = normalize(mix(esc.xyz, weak, smoothstep(0.90, 1.0, theta / BH_THETA_MAX)));
    // 事件視界裡沒有光出來；貼著視界邊緣繞了大半圈才逃走的光，是整片天空被壓成的細環，解析不出來，讓它淡掉
    float seen = smoothstep(0.80, 1.0, esc.a) * smoothstep(-0.95, -0.35, dot(normalize(esc.xyz), dl));
    vec3 col = endSky(fr * outDir, px) * seen;
    vec4 d2 = bhDisk(hit.zw);   // 遠的交點（繞過黑洞看到的盤背面）
    col = col * (1.0 - d2.a) + d2.rgb;
    vec4 d1 = bhDisk(hit.xy);   // 近的交點
    return col * (1.0 - d1.a) + d1.rgb;
#endif
}
