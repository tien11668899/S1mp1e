// S1mp1e Real — 天體：太陽圓盤、月亮（月相、月海、地照）、星星（星等與色溫的分布）、銀河。
// 全部是程序化的，畫在大氣之上，再被大氣消光（靠近地平線變暗變紅）。要先 include atmosphere.glsl 與 clouds.glsl（噪聲材質）。

// 世界方向 → 天球座標（x 朝太陽、z 是天極）：星空跟著太陽一起繞天極轉，一年（96 天）相對太陽再轉一圈
mat3 celestialFrame(vec3 sunW) {
    float rot = radians(sunPathRotation);
    vec3 pole = vec3(0.0, -sin(rot), cos(rot));
    vec3 e3 = normalize(pole - sunW * dot(pole, sunW));
    vec3 e2 = cross(e3, sunW);
    float a = float(worldDay % 96) / 96.0 * TAU + 2.2;
    vec3 x = sunW * cos(a) + e2 * sin(a), y = e2 * cos(a) - sunW * sin(a);
    return transpose(mat3(x, y, e3));
}

// 一層星星：把天球切成立方體六個面上的格子，每格最多一顆。
//   星等：多數暗、少數亮（冪律）；顏色：從橙紅（冷的 K、M 型）到藍白（熱的 B 型）；大小：一個像素左右的光斑
vec3 starLayer(vec3 c, float cells, float prob, float magBright, float magDim, float skew, float sigma, float seed, float twinkleAmp) {
    vec3 a = abs(c);
    float m = max(a.x, max(a.y, a.z));
    vec2 uv; float face;
    if (m == a.x) { uv = c.yz / a.x; face = c.x > 0.0 ? 0.0 : 1.0; }
    else if (m == a.y) { uv = c.zx / a.y; face = c.y > 0.0 ? 2.0 : 3.0; }
    else { uv = c.xy / a.z; face = c.z > 0.0 ? 4.0 : 5.0; }
    vec2 g = (uv * 0.5 + 0.5) * cells;
    vec2 id = floor(g);
    vec3 h = hash33(vec3(id, face * 7.0 + seed));
    if (h.z > prob) return vec3(0.0);
    vec2 d = (g - id - 0.2 - 0.6 * h.xy) * (2.0 / cells);          // 與星星中心的差（面上的座標）
    float w2 = 1.0 + dot(uv, uv);                                   // 面座標 → 角距離的平方（立方體投影的度量）
    float ang2 = ((1.0 + uv.y * uv.y) * d.x * d.x - 2.0 * uv.x * uv.y * d.x * d.y + (1.0 + uv.x * uv.x) * d.y * d.y) / (w2 * w2);
    float s2 = sigma * sigma;
    if (ang2 > s2 * 30.0) return vec3(0.0);
    vec3 h2 = hash33(vec3(id + 17.0, face * 5.0 + seed + 3.0));
    float mag = mix(magDim, magBright, pow(h2.x, skew));
    float flux = exp2(-1.3288 * mag);                               // 10^(-0.4 m)
    // 亮星帶一圈淡淡的光暈；低空的星星因大氣擾動而閃爍
    float psf = exp(-ang2 / s2) + 0.04 * exp(-ang2 / (s2 * 14.0));
    float twinkle = 1.0 + twinkleAmp * sin(frameTimeCounter * (6.0 + h2.z * 18.0) + h2.y * 100.0);
    vec3 col = h2.y < 0.35 ? mix(vec3(1.0, 0.62, 0.36), vec3(1.0, 0.93, 0.84), h2.y / 0.35)
                           : mix(vec3(1.0, 0.93, 0.84), vec3(0.70, 0.80, 1.0), (h2.y - 0.35) / 0.65);
    return col * (flux * psf * twinkle);
}

// 銀河：盤面沿銀緯指數變暗、朝銀心更亮更厚，中間有被塵埃遮住的暗帶；未解析的恆星形成顆粒
// c：天球座標方向。density 回傳盤面的星星密度（讓銀河裡的星星更多）
vec3 milkyWay(vec3 c, out float density) {
    const vec3 GAL_POLE = vec3(-0.8677, -0.1980, 0.4560);     // 北銀極與銀心的方向（和真實天空一樣，銀道面對天赤道傾 63 度）
    const vec3 GAL_CENTER = vec3(-0.0550, -0.8730, -0.4840);
    vec3 galY = cross(GAL_POLE, GAL_CENTER);
    float sinb = dot(c, GAL_POLE);
    float cl = dot(c, GAL_CENTER), sl = dot(c, galY);
    float l = atan(sl, cl);
    float towardCenter = 0.5 + 0.5 * cl / max(length(vec2(cl, sl)), 1e-4);
    float thick = mix(0.085, 0.17, towardCenter * towardCenter);
    float disk = exp(-abs(sinb) / thick) * mix(0.28, 1.0, towardCenter);
    float bulge = exp(-(1.0 - cl) * 9.0 - sinb * sinb * 45.0);
    density = disk;
    if (disk + bulge < 0.01) return vec3(0.0);
    vec2 uv = vec2(l / TAU * 4.0, sinb * 1.9);
    vec4 n1 = textureLod(noise2d, uv, 0.0);
    vec4 n2 = textureLod(noise2d, uv * 5.0 + 0.37, 0.0);
    // 塵埃帶：沿中線蜿蜒，寬窄不一
    float lane = smoothstep(0.045, 0.0, abs(sinb + (n1.r - 0.5) * 0.09) - 0.02 * n1.g);
    float dust = saturate(lane * (0.35 + 1.1 * n2.b) + smoothstep(0.50, 0.80, n1.g * 0.6 + n2.r * 0.6) * 0.7);
    float grain = 0.55 + 0.9 * n2.a * (0.4 + n1.r);
    vec3 col = mix(vec3(0.70, 0.80, 1.0), vec3(1.0, 0.84, 0.60), saturate(bulge * 1.5 + towardCenter * 0.3)) * (disk * grain + bulge * 1.6);
    col *= 1.0 - dust * 0.82;
    col = mix(col, col * vec3(1.0, 0.62, 0.40), dust * 0.6);                                   // 塵埃讓星光變紅
    col += vec3(1.0, 0.22, 0.34) * smoothstep(0.80, 0.95, n2.g * 0.7 + n1.b * 0.5) * disk * 0.35;   // 零星的發射星雲
    return col;
}

// 太陽圓盤：照到眼睛的照度攤在圓盤的立體角上，加上隨波長不同的臨邊昏暗
vec3 sunDisk(vec3 dirW, vec3 sunW) {
    float cosR = cos(SUN_ANGULAR_RADIUS);
    float c = dot(dirW, sunW);
    if (c <= cosR) return vec3(0.0);
    float x = saturate((1.0 - c) / (1.0 - cosR));
    vec3 limb = pow(vec3(sqrt(1.0 - x)), vec3(0.397, 0.503, 0.652));
    return min(sunLightAtViewer() / (PI * SUN_ANGULAR_RADIUS * SUN_ANGULAR_RADIUS) * limb, vec3(60000.0));
}

// 月亮：一顆被太陽照亮的球。月相決定光從哪一側來；月面沒有臨邊昏暗（Lommel-Seeliger）；
// 暗的那一面被地球反射的光微微照亮（地照）。亮度壓到眼睛局部適應後看得見月海的程度。
vec3 moonDisk(vec3 dirW, vec3 moonW, vec3 pole) {
    float r = 0.00452 * MOON_SCALE;
    float cosd = dot(dirW, moonW);
    if (cosd < cos(r * 1.05)) return vec3(0.0);
    vec3 right = normalize(cross(pole, moonW));
    vec3 up = cross(moonW, right);
    vec2 q = vec2(dot(dirW, right), dot(dirW, up)) / sin(r);
    float r2 = dot(q, q);
    if (r2 >= 1.0) return vec3(0.0);
    float z = sqrt(1.0 - r2);
    vec3 n = vec3(q, z);                                   // 月面法線（z 朝觀察者）
    float alpha = float(moonPhase) * (PI / 4.0);           // 相位角：0 滿月，π 新月
    vec3 lm = vec3(sin(alpha), 0.0, cos(alpha));
    float mu0 = max(dot(n, lm), 0.0);
    float lit = 2.0 * mu0 / (mu0 + z + 1e-4);
    // 月海（暗的玄武岩平原）與高地
    float maria = textureLod(noise2d, q * 0.19 + vec2(0.31, 0.62), 0.0).r;
    float fine = textureLod(noise2d, q * 0.9 + vec2(0.11, 0.07), 0.0).a;
    float albedo = mix(0.55, 1.0, smoothstep(0.40, 0.60, maria)) * (0.88 + 0.24 * fine);
    float edge = smoothstep(1.0, 0.94, r2);
    return MOON_TINT * albedo * (lit + 0.012) * (0.30 * NIGHT_VISIBILITY) * edge;
}

// 一個方向上所有天體的輻射亮度。px：一個像素的張角；night：0 白天（眼睛沒有暗適應，星星看不見）.. 1 夜晚
vec3 skyBodies(vec3 dirW, vec3 sunW, vec3 moonW, mat3 cel, float px) {
    if (dirW.y < -0.03) return vec3(0.0);
    vec3 col = sunDisk(dirW, sunW);
    float night = smoothstep(-0.02, -0.20, sunW.y);
    vec3 tr = skyTransmittance(asin(saturate(dirW.y)));
    if (night > 0.0) {
        vec3 c = cel * dirW;
        float mwDensity;
        vec3 mw = milkyWay(c, mwDensity) * (MILKY_WAY * 1.1e-3 * NIGHT_VISIBILITY);
        float sigma = max(px * 0.9, 4.5e-4);
        float tw = 0.35 * sqr(1.0 - saturate(dirW.y));   // 越靠近地平線，穿過的空氣越多，閃得越厲害
        vec3 stars = starLayer(c, 20.0, 0.55, -1.0, 5.6, 5.0, sigma * 1.25, 1.0, tw)
                   + starLayer(c, 70.0, 0.80, 4.8, 8.2, 2.0, sigma, 11.0, tw) * (1.0 + 2.5 * mwDensity);
        col += (mw + stars * (STARS * NIGHT_VISIBILITY)) * tr * night;
    }
    col += moonDisk(dirW, moonW, vec3(cel[0].z, cel[1].z, cel[2].z)) * tr;
    return col;
}
