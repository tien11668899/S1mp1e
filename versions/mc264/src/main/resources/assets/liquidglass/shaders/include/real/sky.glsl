// S1mp1e Real — 天體：太陽圓盤、月亮（月相、月海、地照）、星星（星等與色溫的分布）、銀河。
// 全部是程序化的，畫在大氣之上，再被大氣消光（靠近地平線變暗變紅）。要先 include atmosphere.glsl 與 noise.glsl（噪聲材質）。
#ifndef REAL_SKY_GLSL
#define REAL_SKY_GLSL

// 同下，整幀不變：Java 算好放在 rf_cel0..2（天空的每個像素原本各算一次 sin、cos、正規化）
mat3 celestialFrameNow() { return transpose(mat3(rf_cel0.xyz, rf_cel1.xyz, rf_cel2.xyz)); }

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

#ifdef STAR_SCREEN
// 星星的光斑在畫面上量距離（寬視野的透視把畫面邊緣的小圓拉長一倍半，星星會變成一道道放射狀的短線）：天球 → 視角空間，
// 和這個像素的視角座標（正切）比。starLayer 用
mat3 g_starView = mat3(1.0);
vec2 g_starScreen = vec2(0.0);
#endif

// 天球方向 → 立方體的哪一面、面上的座標（-1..1）。兩層星星共用（skyBodies）
void starCube(vec3 c, out vec2 uv, out float face) {
    vec3 a = abs(c);
    float m = max(a.x, max(a.y, a.z));
    if (m == a.x) { uv = c.yz / a.x; face = c.x > 0.0 ? 0.0 : 1.0; }
    else if (m == a.y) { uv = c.zx / a.y; face = c.y > 0.0 ? 2.0 : 3.0; }
    else { uv = c.xy / a.z; face = c.z > 0.0 ? 4.0 : 5.0; }
}

// 一層星星：把天球切成立方體六個面上的格子，每格最多一顆。
//   星等：多數暗、少數亮（冪律）；顏色：從橙紅（冷的 K、M 型）到藍白（熱的 B 型）；大小：一個像素左右的光斑
vec3 starLayerF(vec2 uv, float face, float cells, float prob, float magBright, float magDim, float skew, float sigma, float seed, float twinkleAmp);
vec3 starLayer(vec3 c, float cells, float prob, float magBright, float magDim, float skew, float sigma, float seed, float twinkleAmp) {
    vec2 uv; float face;
    starCube(c, uv, face);
    return starLayerF(uv, face, cells, prob, magBright, magDim, skew, sigma, seed, twinkleAmp);
}
vec3 starLayerF(vec2 uv, float face, float cells, float prob, float magBright, float magDim, float skew, float sigma, float seed, float twinkleAmp) {
    vec2 g = (uv * 0.5 + 0.5) * cells;
    vec2 id = floor(g);
    vec3 h = hash33(vec3(id, face * 7.0 + seed));
    if (h.z > prob) return vec3(0.0);
    vec2 d = (g - id - 0.2 - 0.6 * h.xy) * (2.0 / cells);          // 與星星中心的差（面上的座標）
    float w2 = 1.0 + dot(uv, uv);                                   // 面座標 → 角距離的平方（立方體投影的度量）
    float ang2 = ((1.0 + uv.y * uv.y) * d.x * d.x - 2.0 * uv.x * uv.y * d.x * d.y + (1.0 + uv.x * uv.x) * d.y * d.y) / (w2 * w2);
    float s2 = sigma * sigma;
#ifdef STAR_SCREEN
    if (ang2 < s2 * 60.0) {
        vec2 us = uv - d;   // 星星在面上的座標 → 方向
        vec3 cs = face < 1.5 ? vec3(face < 0.5 ? 1.0 : -1.0, us) : face < 3.5 ? vec3(us.y, face < 2.5 ? 1.0 : -1.0, us.x) : vec3(us, face < 4.5 ? 1.0 : -1.0);
        vec3 vs = g_starView * cs;
        vec2 ds = vs.xy / min(vs.z, -1e-4) + g_starScreen;
        ang2 = max(dot(ds, ds), ang2 * 0.2);
    }
#endif
    // 星星不能超出自己的格子（星心離格邊至少 0.2 格）：視窗小、一個像素的張角大時，光暈會被格子切成方塊。
    // 半徑上限取格子在立方體角落的角寬，邊緣平滑地淡到零
    float rMax2 = min(s2 * 30.0, sqr(0.2 / cells));
    if (ang2 > rMax2) return vec3(0.0);
    float window = sqr(1.0 - ang2 / rMax2);
    vec3 h2 = hash33(vec3(id + 17.0, face * 5.0 + seed + 3.0));
    float mag = mix(magDim, magBright, pow(h2.x, skew));
    float flux = exp2(-1.3288 * mag);                               // 10^(-0.4 m)
    // 亮星帶一圈淡淡的光暈；低空的星星因大氣擾動而閃爍
    float psf = (exp(-ang2 / s2) + 0.04 * exp(-ang2 / (s2 * 14.0))) * window;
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

#ifndef END   // 下面要大氣（atmosphere.glsl）；末地只用上面的星星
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
// 月面是真的：NASA 科學視覺化工作室 CGI Moon Kit 的 LROC WAC 彩色月面圖（RealMoon，灰階、平均 0.5；Real.java 載入）。
// 月面的北朝天極（月亮東升西落時跟著傾斜，和真的一樣）；從北半球看，月面的東（危海那一側）在右邊。
// px：一個像素的張角（決定取哪一層 mip、圓盤邊緣的反鋸齒）；bgT：背景（星星、銀河）還看得到的比例，月亮擋住的就乘掉
uniform sampler2D RealMoon;
// 太陽、月亮真正繞著轉的軸（Real.celestial 的軌道：北方 35° 高的天極）。celestialFrame 用的 pole 是星空自己的座標，不是這個
const vec3 SKY_POLE = vec3(0.0, 0.57358, -0.81915);
vec3 moonDisk(vec3 dirW, vec3 moonW, float px, inout float bgT) {
    float r = 0.00452 * MOON_SCALE;
    float cosd = dot(dirW, moonW);
    if (cosd < cos(r * 1.05)) return vec3(0.0);
    vec3 right = normalize(cross(SKY_POLE, moonW));        // 天空上的東（從北半球往南看是畫面的左邊）
    vec3 up = cross(moonW, right);                         // 朝天極 = 月面的北
    vec2 q = vec2(dot(dirW, right), dot(dirW, up)) / sin(r);
    float r2 = dot(q, q);
    float pq = px / r;                                     // 一個像素是幾個月面半徑
    float cov = saturate((1.0 - sqrt(r2)) / pq + 0.5);     // 圓盤邊緣的覆蓋率
    if (cov <= 0.0) return vec3(0.0);
    float z = sqrt(max(1.0 - r2, 0.0));
    vec3 n = vec3(q, z);                                   // 月面法線（z 朝觀察者）
    float alpha = float(moonPhase) * (PI / 4.0);           // 相位角：0 滿月，π 新月
    vec3 lm = vec3(sin(alpha), 0.0, cos(alpha));
    float mu0 = max(dot(n, lm), 0.0);
    float lit = 2.0 * mu0 / (mu0 + z + 1e-4);
    // 月面座標：x 朝天空的東 = 月面的西（經度為負）
    float lat = asin(clamp(n.y, -1.0, 1.0));
    float lon = atan(-n.x, max(n.z, 1e-4));
    vec2 muv = vec2(0.5 + lon * (0.5 / PI), 0.5 - lat * (1.0 / PI));
    // 一個像素涵蓋幾個貼圖格：月面中央 1 弧度經度 = 1024 / 2π ≈ 163 格，越靠臨邊被壓得越扁
    float lod = log2(max(pq * 163.0 / max(z, 0.15), 1.0));
    // 平均約 0.8（和以前程序化的月面一樣亮）；對比加強一點（滿月很亮、在色調映射的肩部，月海會被壓平）
    float albedo = pow(textureLod(RealMoon, muv, lod).r * 2.0, 1.3) * 0.78;
    bgT *= 1.0 - cov;
    return MOON_TINT * albedo * (lit + 0.012) * (0.30 * NIGHT_VISIBILITY) * cov;
}

#ifdef REAL_SKY_OBJECTS
#include <liquidglass:real/sky_objects.glsl>
#endif

// 大氣折射：越靠近地平線，光在空氣裡彎得越多，天體看起來比實際高（Bennett 1982：看到的仰角 ha 度比實際高
// cot(ha + 7.31 / (ha + 4.4)) 角分；地平線上約 34'，比太陽的直徑還多）。圓盤下緣抬得比上緣多，日落時太陽和月亮被壓扁。
// 傳入看到的方向，回傳天上「實際」的方向（拿去和太陽、月亮、星星的真實位置比）
// 只在仰角 12° 以下算（以上不到 4.5'，看不出來；那段 asin、tan、sin、cos 是天空每個像素的成本），8–12° 之間淡出，不會跳
vec3 refractToTrue(vec3 dirW) {
    if (dirW.y > 0.208 || dirW.y < -0.026) return dirW;
    float ha = degrees(asin(dirW.y));
    float r = 1.0 / (60.0 * tan(radians(ha + 7.31 / (ha + 4.4)))) * (1.0 - smoothstep(8.0, 12.0, ha));
    float ht = radians(ha - r);
    vec2 hor = normalize(dirW.xz);
    return vec3(hor.x * cos(ht), sin(ht), hor.y * cos(ht));
}

// 流星：晴朗的夜裡偶爾一顆（每 11 秒一個時段，四成的時段有一顆），從仰角 30–70° 往下劃過 8–22°，只亮半秒到一秒——
// 一道越來越亮、尾巴慢慢淡掉的細線，最後一閃。px：一個像素的張角（線至少一個像素寬，更細的照覆蓋率變暗）
vec3 meteor(vec3 dirW, float px) {
#ifdef AB_NOMETEOR
    return vec3(0.0);
#endif
    float t = frameTimeCounter;
    float slot = floor(t * (1.0 / 11.0));
    vec3 h = hash33(vec3(slot, 3.7, 1.3)), h2 = hash33(vec3(slot, 9.1, 5.9));
#ifndef AB_METEORTEST
    if (h.x > 0.40) return vec3(0.0);
#endif
    float dur = 0.45 + 0.55 * h.y;
    float u = (t - slot * 11.0 - h.z * (11.0 - dur)) / dur;
#ifdef AB_METEORTEST   // 測試：每一刻都有一顆，停在路徑的六成
    u = 0.6;
#endif
    if (u < 0.0 || u > 1.0) return vec3(0.0);
    float az = h2.x * TAU, el = radians(mix(30.0, 70.0, h2.y));
    vec3 a = vec3(cos(az) * cos(el), sin(el), sin(az) * cos(el));
    vec3 side = normalize(cross(a, vec3(0.0, 1.0, 0.0)));
    vec3 dir = normalize(side * (h2.z - 0.5) * 2.0 - vec3(0.0, 1.0, 0.0) * 0.7);
    dir = normalize(dir - a * dot(dir, a));                          // 沿大圓往下
    float len = radians(mix(8.0, 22.0, h.y));
    vec3 nrm = cross(a, dir);
    float off = dot(dirW, nrm);                                       // 離這條大圓多遠（弧度）
    if (abs(off) > 0.01) return vec3(0.0);
    float s = atan(dot(dirW, dir), dot(dirW, a));                     // 沿著路徑走了多遠
    float head = u * len;
    float tail = head - len * 0.45;
    if (s > head + 0.002 || s < tail - 0.002 || dot(dirW, a) < 0.0) return vec3(0.0);
    float w = max(px * 0.7, 2.5e-4);
    float along = smoothstep(tail, head, s) * (1.0 - smoothstep(head, head + 0.002, s));
    float bright = sin(u * PI) * (0.6 + 1.6 * smoothstep(0.75, 0.95, u));   // 越來越亮，最後一閃
    return vec3(0.85, 0.95, 1.0) * (exp(-sqr(off / w)) * (2.5e-4 / w) * along * bright * 60.0);
}

// 夜空本身的微光（和銀河差不多暗：只有沒有月亮、遠離光害的夜裡看得到）：
//   氣輝：約 90 公里高的氧原子發的綠光（557.7 nm），高一點的地方帶一點紅（630 nm）。越靠近地平線，視線斜穿過那一層越長、越亮
//   （van Rhijn 效應，地平線附近約 5 倍），再被大氣消光壓下去（呼叫的人乘 tr）；高空的重力波讓它一道道明暗、慢慢飄
//   黃道光：行星際塵埃反射的陽光——天文暮光結束後（太陽在地平線下 18° 以下），從太陽落下的那一邊沿著太陽走的路斜斜升起的
//   一片暖白光錐，離太陽越遠越暗
float skyNoise(vec2 p) {
    vec2 i = floor(p), f = p - i;
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash12(i), hash12(i + vec2(1.0, 0.0)), f.x), mix(hash12(i + vec2(0.0, 1.0)), hash12(i + 1.0), f.x), f.y);
}
vec3 nightGlow(vec3 dirW, vec3 sunW, mat3 cel) {
#ifdef AB_NOAIRGLOW
    return vec3(0.0);
#endif
    float el = max(dirW.y, 0.0);
    float vr = inversesqrt(max(1.0 - 0.97232 * (1.0 - el * el), 0.03));   // van Rhijn：R = 6371 km、h = 90 km
    vec2 p = dirW.xz / (dirW.y + 0.25) * 3.0 + vec2(frameTimeCounter * 0.004, 0.0);
#ifdef AB_OLDGLOW   // 畫面 / 效能 A/B：以前的值噪聲
    float waves = 0.65 + 0.35 * (skyNoise(p) * 0.6 + skyNoise(p * vec2(2.7, 0.9) + 7.0) * 0.4);
#else
    // 值噪聲（每個像素八次雜湊、四次 mix）換成噪聲貼圖的兩次取樣：R 一個單位四格、G 八格，特徵大小和原本一樣約一個單位
    float waves = 0.65 + 0.35 * (textureLod(noise2d, p * 0.25, 0.0).r * 0.6 + textureLod(noise2d, (p * vec2(2.7, 0.9) + 7.0) * 0.125, 0.0).g * 0.4);
#endif
    vec3 airglow = (vec3(0.28, 1.0, 0.40) + vec3(0.55, 0.12, 0.08) * smoothstep(0.1, 0.6, el)) * (vr * waves);
    // 黃道光：太陽走的路是繞著天極（cel 的第三欄）的大圓
    float beta = abs(dot(dirW, vec3(cel[0].z, cel[1].z, cel[2].z)));
    float elong = acos(clamp(dot(dirW, sunW), -1.0, 1.0));
    float zod = exp(-beta * 5.0) * smoothstep(0.35, 0.6, elong) * sqr(max(1.0 - elong / 2.4, 0.0)) / max(elong, 0.35)
              * smoothstep(-0.22, -0.32, sunW.y);
    // 0.14：再強的話新月夜整片天空明顯發綠（照片裡的氣輝是長時間曝光的顏色，肉眼只看得到一點點）
    return (airglow * 0.14 + vec3(1.0, 0.94, 0.82) * (zod * 1.6)) * (MILKY_WAY * 1.1e-3 * NIGHT_VISIBILITY);
}

// 一個方向上所有天體的輻射亮度。px：一個像素的張角；night：0 白天（眼睛沒有暗適應，星星看不見）.. 1 夜晚
vec3 skyBodies(vec3 dirW, vec3 sunW, vec3 moonW, mat3 cel, float px) {
    if (dirW.y < -0.03) return vec3(0.0);
    float seenY = dirW.y;
    dirW = refractToTrue(dirW);
    vec3 col = sunDisk(dirW, sunW);
    float night = smoothstep(-0.02, -0.20, sunW.y);
    float bgT = 1.0;          // 背景（星星、銀河）還看得到的比例：月亮、行星、恆星的圓盤擋住它，黑洞的陰影吞掉它
    vec3 bgDir = dirW;         // 背景的方向：黑洞旁邊的光被彎曲，看到的是別處的星星
    vec3 moon = moonDisk(dirW, moonW, px, bgT);
#if defined REAL_SKY_OBJECTS && !defined AB_NOOBJ   // AB_NOOBJ：效能探測，不畫夜空的天體
    // 夜空的天體（設定的「夜空天體」；sky_objects.glsl）
    vec3 obj = rf_night.w > 0.5 ? skyObject(int(rf_night.w + 0.5), dirW, sunW, moonW, px, bgDir, bgT) : vec3(0.0);
#else
    const vec3 obj = vec3(0.0);
#endif
    if (night <= 0.0 && moon == vec3(0.0) && obj == vec3(0.0)) return col;   // 白天、不在月亮上：下面的星光與大氣消光都不用算
    vec3 tr = skyTransmittance(asin(saturate(seenY)));   // 星光、月光穿過大氣被消光（照看到的仰角算）
    col += (moon + obj) * tr;
    if (night > 0.0) {
        vec3 starAndMw = vec3(0.0);
        if (bgT > 0.0) {
            vec3 c = cel * bgDir;
#ifdef STAR_SCREEN
            g_starView = mat3(gbufferModelView) * transpose(cel);
            vec3 sv = mat3(gbufferModelView) * bgDir;
            g_starScreen = sv.xy / max(-sv.z, 1e-4);   // vs.xy / vs.z 是負的：相加就是差
#endif
#ifdef AB_NOMW   // 效能探測：沒有銀河
            float mwDensity = 0.0;
            vec3 mw = vec3(0.0);
#else
            float mwDensity;
            vec3 mw = milkyWay(c, mwDensity) * (MILKY_WAY * 1.1e-3 * NIGHT_VISIBILITY);
#endif
            float sigma = max(px * 0.9, 4.5e-4);
            float tw = 0.35 * sqr(1.0 - saturate(dirW.y));   // 越靠近地平線，穿過的空氣越多，閃得越厲害
#ifdef REAL_STAR_SPRITES
            // 星星改由 RealStars 在 TAA 之後畫成光點（stars.vsh）：這裡只畫夜空天體影響範圍裡的那一片——黑洞的內圈（43° 以內：
            // 強透鏡、愛因斯坦環、陰影；外圈的一階偏折 stars.vsh 自己反算）、行星與恆星擋住背後的星星（30°）；stars.vsh 不畫同一個範圍
            bool starsHere = false;
            if (rf_night.w > 0.5) {
                vec3 east = normalize(cross(SKY_POLE, moonW));
                vec3 O = normalize(normalize(moonW * 0.86603 + east * 0.5) * 0.96593 + SKY_POLE * 0.25882);
#ifdef AB_BHCONE43
                starsHere = dot(dirW, O) > (abs(rf_night.w - 2.0) < 0.5 ? 0.7317 : 0.8678);
#else
                // 黑洞：22° 以內（強透鏡、多重影像）逐像素；外面的由 RealStars 畫（stars.vsh 同一個門檻）
                starsHere = dot(dirW, O) > (abs(rf_night.w - 2.0) < 0.5 ? 0.9272 : 0.8678);
#endif
            }
#else
            const bool starsHere = true;
#endif
#ifdef AB_NOSTARS   // 效能探測：沒有星星
            vec3 stars = vec3(0.0);
#else
            vec3 stars = vec3(0.0);
            if (starsHere) {
                vec2 suv;
                float sface;
                starCube(c, suv, sface);   // 兩層同一個方向：立方體投影只算一次
                stars = starLayerF(suv, sface, 20.0, 0.55, -1.0, 5.6, 5.0, sigma * 1.25, 1.0, tw)
                      + starLayerF(suv, sface, 70.0, 0.80, 4.8, 8.2, 2.0, sigma, 11.0, tw) * (1.0 + 2.5 * mwDensity);
            }
#endif
            starAndMw = (mw + stars * (STARS * NIGHT_VISIBILITY)) * bgT;
        }
        // 流星、氣輝、黃道光在大氣裡（月亮、天體的前面）
        col += (starAndMw + meteor(dirW, px) + nightGlow(dirW, sunW, cel)) * tr * night;
    }
    return col;
}

// 彩虹：雨剛停、太陽還在天上的時候，背對太陽、離反日點約 42° 的一圈。雨滴裡一次內反射的光在 40.4°（紫）– 42.4°（紅），
// 兩次內反射的副虹在 50.4°（紅）– 53.6°（紫）、顏色反過來、暗得多；兩道虹之間的天空比較暗（亞歷山大暗帶），
// 主虹內側比較亮。太陽圓盤有 0.5°，各色的帶子互相重疊，顏色偏粉。sky：這個方向原本的天空。回傳要加上去的量
vec3 bowColor(float t) {   // 0 紫 → 1 紅
    return vec3(exp(-sqr((t - 0.92) / 0.22)) + 0.3 * exp(-sqr((t + 0.02) / 0.12)),
                exp(-sqr((t - 0.56) / 0.22)),
                exp(-sqr((t - 0.18) / 0.22)));
}
vec3 rainbow(vec3 dirW, vec3 sunW, vec3 sky) {
    // 整幀不變的部分（雨剛停、雨小了、太陽在天上、露天）Java 算好：rf_sky0.y；這裡只剩仰角那一項
    if (rf_sky0.y <= 0.0) return vec3(0.0);
    float f = rf_sky0.y * smoothstep(-0.02, 0.04, dirW.y);
    if (f <= 0.0) return vec3(0.0);
    float ang = degrees(acos(clamp(dot(dirW, -sunW), -1.0, 1.0)));
    if (ang > 58.0) return vec3(0.0);
    vec3 bow = bowColor((ang - 40.4) / 2.0) + 0.4 * bowColor((53.6 - ang) / 3.2);
    float inside = 0.06 * smoothstep(25.0, 40.0, ang) * (1.0 - smoothstep(40.0, 41.0, ang));
    float dark = 0.08 * smoothstep(42.0, 43.5, ang) * (1.0 - smoothstep(49.0, 50.5, ang));
    return f * (sky * (inside - dark) + bow * (sunLightAtViewer() * 0.022));
}
#endif   // END

#endif
