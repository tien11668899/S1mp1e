// S1mp1e Real — 末地，移植自 IterationT 3.0.0（作者 Tahnass，經作者同意移植）的末地天空與光照：
//   黑洞與吸積盤（光線每步先被拉向奇點再前進，穿過帶 FBM 紋理、會流動的體積盤，加上光子環的光暈）、
//   被黑洞彎曲的星空、北方天空帶環的巨大行星、沿著行星環的霧，以及末地的光照（6000 K 的直射光、很弱的環境光）。
// 原作的單位：直射光 0.13 × Burley 漫射（約 0.5 × NdotL）乘在反照率上，天空與霧直接是輻射亮度。
// 這裡全部乘上 IT_K 換到本光影的單位（末地直射光 2.6、漫射 albedo / π），天空、霧與地面的相對亮度和原作一樣。
// 原作在每個天空像素每幀走 50 步（4K 約 2 ms）。光線怎麼彎只跟方向有關（黑洞不動），會變的只有吸積盤流動的紋理，
// 所以步進的結果存進以黑洞為中心的方向快取（bh_lut.fsh，2048 x 768，盤面附近最密），每幀只重算 1/16 的列、
// 和舊值做指數平均（等於原作用 TAA 把每幀隨機的起點平均掉）；天空的像素只查表，
// 星星、行星和行星環在全解析度逐像素算（星星用快取裡存的偏折後的方向）。
// IT_FOG_ONLY：只要霧（最後合成用），不宣告貼圖。
#ifndef REAL_END_ITERATIONT_GLSL
#define REAL_END_ITERATIONT_GLSL

const float IT_K = 2.6 / (0.13 * 0.5 * PI);   // 原作的亮度 → 本光影
const vec3 IT_BH_DIR = vec3(0.8564997, 0.2763556, 0.4359310);   // 末地的光源（黑洞）方向（Real.END_LIGHT_DIR）

float itCurve(float x) { return x * x * (3.0 - 2.0 * x); }
vec3 itCurve(vec3 x) { return x * x * (3.0 - 2.0 * x); }
float itRemap(float e0, float e1, float x) { return saturate((x - e0) / (e1 - e0)); }

// 原作的 Mie 相位函數（Cornette-Shanks）
float itMie(float g, float nu) {
    float gg = g * g;
    float k = 0.1193662 * (1.0 - gg) / (2.0 + gg);
    return k * (1.0 + nu * nu) * pow(1.0 + gg - 2.0 * g * nu, -1.5);
}

// 原作的 EndFog：只加不減的散射光。霧集中在行星環所在的平面附近（視線越貼著那個平面，走過的霧越多），
// 迎著光源（黑洞）的方向因為前向散射更亮。dist：到第一個表面的距離（格，天空 = 512）。回傳原作的單位
vec3 itEndFog(float dist, vec3 worldDir, vec3 lightW) {
    float VdotL = dot(lightW, worldDir);
    float angleX = -0.2372, angleY = 3.0;
    mat3 rx = mat3(1.0, 0.0, 0.0, 0.0, cos(angleX), -sin(angleX), 0.0, sin(angleX), cos(angleX));
    mat3 ry = mat3(cos(angleY), 0.0, sin(angleY), 0.0, 1.0, 0.0, -sin(angleY), 0.0, cos(angleY));
    worldDir = rx * ry * worldDir;
    dist = min(dist, 512.0);
    float h = abs(worldDir.y) * dist * 0.03;
    float density = (h > 1e-4 ? (1.0 - exp(-h)) / h : 1.0) * dist;
    density *= itMie(0.3, VdotL) * 10.0 + 0.25;
    return vec3(density * 1e-5);
}

#ifndef IT_FOG_ONLY
uniform sampler2D RealItNoise;   // 原作的雜訊貼圖 noisetex（64 x 64 RGBA，重複、線性過濾）

// 黑體的顏色（普朗克軌跡擬合 → XYZ → 線性 sRGB，亮度 Y = 1）
vec3 itBlackbody(float temperature) {
    const vec4 xc0 = vec4(-0.2661293e9, -0.2343589e6, 0.8776956e3, 0.179910);   // 1667–4000 K
    const vec4 xc1 = vec4(-3.0258469e9, 2.1070479e6, 0.2226347e3, 0.240390);    // 4000–25000 K
    const vec4 yc0 = vec4(-1.1063814, -1.34811020, 2.18555832, -0.20219683);
    const vec4 yc1 = vec4(-0.9549476, -1.37418593, 2.09137015, -0.16748867);
    const vec4 yc2 = vec4(3.0817580, -5.87338670, 3.75112997, -0.37001483);
    float t2 = temperature * temperature;
    vec4 t = vec4(t2 * temperature, t2, temperature, 1.0);
    float x = dot(1.0 / t, temperature < 4000.0 ? xc0 : xc1);
    float x2 = x * x;
    vec4 xv = vec4(x2 * x, x2, x, 1.0);
    vec3 xyz;
    xyz.y = 1.0;
    xyz.z = 1.0 / dot(xv, temperature < 2222.0 ? yc0 : temperature < 4000.0 ? yc1 : yc2);
    xyz.x = x * xyz.z;
    xyz.z = xyz.z - xyz.x - 1.0;
    const mat3 xyzToSrgb = mat3(3.24097, -0.96924, 0.05563, -1.53738, 1.87597, -0.20398, -0.49861, 0.04156, 1.05697);
    return max(xyzToSrgb * xyz, vec3(0.0));
}

// 原作的 3D 雜訊：2D 貼圖的兩個通道當成相鄰兩層，z 每加 1 貼圖座標移 17 格
float itNoise3D(vec3 position) {
    vec3 p = floor(position);
    vec3 b = itCurve(fract(position));
    vec2 uv = 17.0 * p.z + p.xy + b.xy;
    vec2 rg = textureLod(RealItNoise, (uv + 0.5) / 64.0, 0.0).zy;
    return mix(rg.x, rg.y, b.z);
}

float itCloudFbm(vec3 position, vec3 shift) {
    const float octAlpha = 0.87, octScale = 2.5, octShift = (octAlpha / octScale) / 4.0;
    float accum = 0.0, alpha = 0.5;
    for (int i = 0; i < 4; i++) {
        accum += alpha * itNoise3D(position);
        position = (position + shift) * octScale;
        alpha *= octAlpha;
    }
    return accum + octShift;
}

// ---------------------------------------------------------------- 黑洞與吸積盤（原作 BlackHole_AccretionDisc_Stars）
// 吸積盤的座標系：原作 RotateMatrix(0.1, 0.0, -0.35)（繞 x 0.1、繞 z -0.35 弧度）
mat3 itDiscRot() {
    const float x = 0.1, z = -0.35;
    return mat3(1.0, 0.0, 0.0, 0.0, cos(x), sin(x), 0.0, -sin(x), cos(x))
         * mat3(cos(z), sin(z), 0.0, -sin(z), cos(z), 0.0, 0.0, 0.0, 1.0);
}
const float IT_CAPTURE = 0.25;   // 光線離奇點比這更近就出不來（背景看不到）

// 一條視線：觀察者在光源的反方向、離黑洞 8 單位，從 3 單位處起走 50 步、每步 0.2，每步先被拉向奇點（拉力 0.06 / 距離²）。
// dirW：世界方向；jitter：起點的隨機偏移（0..1）。light：吸積盤與光子環的光（原作的單位）；T：背景剩下的比例；
// escape：走完之後的方向（世界，星星用）。回傳 false = 掉進奇點附近
bool itMarch(vec3 dirW, vec3 lightW, float jitter, out vec3 light, out float T, out vec3 escape) {
    const float PC_K = pow(4.9, 4.9) / (pow(4.0, 4.0) * pow(0.9, 0.9));   // 原作 pcurve(x, 4, 0.9) 的常數
    const vec3 TORUS = vec3(0.8272, 0.9942, 1.5665);                     // 12000 K
    mat3 rot = itDiscRot();
    vec3 d = rot * dirW;   // 直接在盤面座標裡走（往奇點的拉力不受旋轉影響）
    vec3 P = rot * (-lightW * 8.0) + d * (3.0 + 0.2 * jitter);
    vec3 shift = frameTimeCounter * vec3(0.1, 0.07, 0.0);
    vec3 res = vec3(0.0);
    T = 1.0;
    float rMin = 1e9;
    for (int i = 0; i < 50; i++) {
        if (T < 1e-4) break;
        float d2 = dot(P, P);
        d = normalize(d - P * (inversesqrt(max(d2, 1e-12)) * 0.06 / (d2 + 1e-6)));
        P += d * 0.2;
        float r = length(P);
        rMin = min(rMin, r);
        float h = P.y;
        float rg = 1.0 - saturate((r - 0.5) / 3.5 * 0.5);   // 盤內緣 0.5、寬 3.5
        float thick = max(0.1 * rg, 1e-6);
        float fr = abs(r - 0.5) + 0.4;
        fr *= fr;
        float bloomF = 1.0 / (h * h * 40.0 + fr * fr * 0.04 + 0.00002);
        bloomF *= saturate(2.0 - abs(h) / thick);
        bloomF *= bloomF;
        float dr = PC_K * sqr(sqr(rg)) * pow(1.0 - rg, 0.9);
        float density = saturate(dr * saturate(1.0 - abs(h) / thick) * 0.7);
        density = saturate(density + bloomF * 0.1);
        if (density > 0.0001) {
            float p = atan(-P.x, -P.z);
            vec3 discCoord = vec3(r, p * (1.0 - rg * 0.5), h * 0.1) * 3.5;
            float fbm = itCloudFbm(discCoord, shift);
            float fbm2 = fbm * fbm;
            density *= fbm2 * fbm2 * fbm * dr;
            float gr = sqr(1.0 - rg);
            float glowStrength = 1.0 / (gr * gr * 400.0 + 0.002);
            vec3 glow = itBlackbody(2700.0 + glowStrength * 50.0) * glowStrength;
            float stepT = exp(-density * 5.0);
            T *= stepT;
            res += (1.0 - stepT) * T * glow;
        }
        // 光子環：以 (0, 0.05, 0) 為中心、半徑約 1 的光暈（奇點旁 0.5 以內沒有）
        float tl = length(P - vec3(0.0, 0.05, 0.0));
        float td = length(vec2(tl - 1.0, tl - 0.01));
        if (r >= 0.5) res += TORUS * (0.1 * T / (td * td * td * sqrt(td) + 0.001));
    }
    light = res / 50.0;
    escape = d * rot;   // 盤面座標 → 世界（正交矩陣：轉置就是反矩陣）
    return rMin > IT_CAPTURE;
}

// ---------------------------------------------------------------- 方向快取的座標
// 以黑洞為中心的座標系（世界的三個軸）：z 指向黑洞，y 是吸積盤的法線在天空上的投影（盤面在快取裡是水平的）
mat3 itBhFrame(vec3 L) {
    vec3 n = vec3(0.0, 1.0, 0.0) * itDiscRot();   // 盤面法線（世界）
    vec3 y = normalize(n - dot(n, L) * L);
    return mat3(cross(y, L), y, L);
}
// 快取涵蓋 u（沿盤面）與 v（垂直盤面）各 ±1 弧度；sinh 映射讓中央較密（v 的中央是均勻分布的 4 倍）
const float IT_KU = 1.5, IT_KV = 3.3;
vec2 itCacheAngles(vec2 tc) {
    vec2 s = tc * 2.0 - 1.0;
    return vec2(sinh(IT_KU * s.x) / sinh(IT_KU), sinh(IT_KV * s.y) / sinh(IT_KV));
}
vec2 itCacheCoord(vec2 a) {   // 角度 → -1..1
    return vec2(asinh(a.x * sinh(IT_KU)) / IT_KU, asinh(a.y * sinh(IT_KV)) / IT_KV);
}
// 角度 → 世界方向，以及切平面上 u、v 增加的兩個方向（單位向量、互相垂直）
vec3 itCacheDir(vec2 a, mat3 fr, out vec3 eu, out vec3 ev) {
    float su = sin(a.x), cu = cos(a.x), sv = sin(a.y), cv = cos(a.y);
    eu = fr * vec3(cu, 0.0, -su);
    ev = fr * vec3(-sv * su, cv, -sv * cu);
    return fr * vec3(su * cv, sv, cu * cv);
}
// 偏折存成切平面上的旋轉向量（長度 = 轉過的角度）：小角度精度高，內插也平滑
vec2 itBendEncode(vec3 d, vec3 e, vec3 eu, vec3 ev) {
    vec3 w = e - dot(e, d) * d;
    float s = length(w);
    if (s < 1e-7) return vec2(0.0);
    return vec2(dot(w, eu), dot(w, ev)) * (atan(s, dot(e, d)) / s);
}
vec3 itBendDecode(vec3 d, vec2 b, vec3 eu, vec3 ev) {
    float ang = length(b);
    if (ang < 1e-7) return d;
    return normalize(cos(ang) * d + (sin(ang) / ang) * (b.x * eu + b.y * ev));
}
// 快取以外（離黑洞超過 1 弧度）的偏折：一階近似，沿著直線把每步的拉力加起來（每單位長度 0.3 / 距離²）。
// 實際的光線越彎越靠近黑洞、拉力更大：和原作 50 步的結果比，一階近似一致地少約 3%（0.6–2.5 弧度），乘回去後差 < 0.02°
vec3 itBendFar(vec3 d, vec3 L) {
    vec3 e = -L * 8.0;
    float sc = -dot(e, d);             // 直線上離黑洞最近的點
    vec3 perp = e + sc * d;
    float b2 = max(dot(perp, perp), 1e-4);
    float a0 = 3.1 - sc, a1 = 13.1 - sc;
    float g = a1 * inversesqrt(b2 + a1 * a1) - a0 * inversesqrt(b2 + a0 * a0);
    return normalize(d - perp * (0.309 / b2 * g));
}

#ifndef BH_LUT_PASS
uniform sampler2D RealBhHits;     // 快取 A：rgb 吸積盤與光子環的光（原作的單位）
uniform sampler2D RealBhEscape;   // 快取 B：r 背景剩下的比例，gb 偏折

// 星空（原作 CalculateStars）：384 格的三維網格，0.7% 的格子有一顆星，4000–8000 K；整片星空每秒繞 y 軸轉 0.002 弧度
vec3 itStars(vec3 worldDir, vec3 sunW) {
    float angleY = frameTimeCounter * 0.002;
    worldDir = mat3(cos(angleY), 0.0, sin(angleY), 0.0, 1.0, 0.0, -sin(angleY), 0.0, cos(angleY)) * worldDir;
    float cosine = sunW.z;
    vec3 axis = cross(sunW, vec3(0.0, 0.0, 1.0));
    float cosecantSquared = 1.0 / max(dot(axis, axis), 1e-8);
    worldDir = cosine * worldDir + cross(axis, worldDir) + (cosecantSquared - cosecantSquared * cosine) * dot(axis, worldDir) * axis;
    vec3 p = worldDir * 384.0;
    vec3 i = floor(p);
    vec3 f = p - i;
    float r = dot(f - 0.5, f - 0.5);
    vec3 i3 = fract(i * vec3(443.897, 441.423, 437.195));
    i3 += dot(i3, i3.yzx + 19.19);
    vec2 hash = fract((i3.xx + i3.yz) * i3.zy);
    hash.y = 2.0 * hash.y - 4.0 * hash.y * hash.y + 3.0 * hash.y * hash.y * hash.y;
    float c = itRemap(1.0 - 0.007, 1.0, hash.x);
    if (c <= 0.0) return vec3(0.0);
    return (0.04 * itRemap(0.25, 0.0, r) * c * c) * itBlackbody(mix(4000.0, 8000.0, hash.y));
}

// ---------------------------------------------------------------- 帶環的行星（原作 PlanetEnd2）
vec2 itRaySphereIO(vec3 p, vec3 dir, float r) {
    float b = dot(p, dir);
    float c = -r * r + dot(p, p);
    float d = b * b - c;
    if (d < 0.0) return vec2(-1e10, 1e10);
    d = sqrt(d);
    return vec2(-b + d, -b - d);
}
vec3 itRayPlane(vec3 ori, vec3 dir, vec3 normal) {
    float a = dot(dir, normal);
    return abs(a) > 0.0001 ? ori + dir * (dot(-ori, normal) / a) : dir * 1e8;
}
vec3 itH(vec3 albedo, float a) {   // Chandrasekhar 的 H 函數（近似）
    vec3 R = sqrt(vec3(1.0) - albedo);
    vec3 r = (1.0 - R) / (1.0 + R);
    vec3 H = (r + (0.5 - r * a) * log((1.0 + a) / a)) * albedo * a;
    return 1.0 / (1.0 - H);
}
vec3 itPpss(vec3 albedo, vec3 normal, vec3 eyeDir, vec3 lightDir) {   // 多次散射的行星表面
    float NdotL = dot(normal, lightDir);
    float NdotV = dot(normal, eyeDir);
    if (NdotL <= 0.0 || NdotV <= 0.0) return vec3(0.0);
    albedo *= itCurve(saturate(NdotL));
    return saturate(albedo * itH(albedo, NdotL) * itH(albedo, NdotV) / (4.0 * PI * (NdotL + NdotV)));
}
float itDisc(float a, float s, float h) {
    float disc = itCurve(saturate((a - (1.0 - s)) * h));
    return disc * disc;
}
// 行星環的明暗：一維的五層雜訊（沿半徑）
float itRingNoise(float rayRadius) {
    float accum = 0.0, alpha = 0.5;
    float position = rayRadius * 0.5 + 0.69;
    for (int i = 0; i < 5; i++) {
        accum += alpha * textureLod(RealItNoise, vec2(position, 0.0), 0.0).z;
        position *= 4.0;
        alpha *= 0.5;
    }
    return accum + (0.5 / 4.0) / 5.0;
}

// 觀察者在行星（半徑 2000 萬）上空 1500 萬處，行星佔掉北方天空半徑約 35° 的一大片；環在行星的赤道面、半徑 1.6–2.6 倍，
// 觀察者幾乎就在環面上，所以環是一條斜斜繞過天空的細帶。color：原作的單位，就地修改
void itPlanet(inout vec3 color, vec3 rayDir, vec3 lightDir) {
    const float Rground = 20e6;
    vec3 eye = vec3(0.0, Rground + 15e6, 0.0);
    float VdotL = dot(lightDir, rayDir);
    float angleX = -1.8, angleY = 3.0;
    mat3 eyeRot = mat3(1.0, 0.0, 0.0, 0.0, cos(angleX), -sin(angleX), 0.0, sin(angleX), cos(angleX))
                * mat3(cos(angleY), 0.0, sin(angleY), 0.0, 1.0, 0.0, -sin(angleY), 0.0, cos(angleY));
    float ringAngle = 0.008;
    mat3 ringRot = mat3(1.0, 0.0, 0.0, 0.0, cos(ringAngle), sin(ringAngle), 0.0, -sin(ringAngle), cos(ringAngle));
    mat3 ringRotInv = transpose(ringRot);
    rayDir = eyeRot * rayDir;
    lightDir = eyeRot * lightDir;
    vec3 rayDirRing = ringRot * rayDir;
    vec3 lightDirRing = ringRot * lightDir;
    vec3 ringOrigin = vec3(0.0, cos(ringAngle), sin(ringAngle)) * (eye.y / Rground);
    const vec2 ringRadius = vec2(1.6, 2.6);

    vec3 surface = vec3(0.0);
    vec2 hitG = itRaySphereIO(eye, rayDir, Rground);
    if (hitG.x > 0.0) {
        color *= 0.0;
        vec3 surfacePos = rayDir * hitG.y;
        vec3 surfaceNormal = normalize(surfacePos - vec3(0.0, -eye.y, 0.0));
        const vec3 surfaceAlbedo = vec3(1.0, 0.87, 0.55);
        surface = itPpss(surfaceAlbedo, surfaceNormal, -rayDir, lightDir) * 70.0;
        // 環落在行星表面的影子
        vec3 origin = ringOrigin + surfacePos / Rground;
        vec3 rayPos = itRayPlane(origin, lightDirRing, vec3(0.0, 0.0, 1.0));
        float rayRadius = length(rayPos);
        if (rayRadius > ringRadius.x && rayRadius < ringRadius.y && dot(rayPos - origin, lightDirRing) > 0.0) {
            surface *= exp(-pow(saturate(itRingNoise(rayRadius) - 0.1) * 1.5, 3.0) * smoothstep(ringRadius.x, ringRadius.x * 1.1, rayRadius));
        }
        // 環反射到行星夜面的光
        float UdotN = saturate(dot(ringRotInv[2], surfaceNormal));
        float DdotN = saturate(dot(-ringRotInv[2], surfaceNormal));
        float OLdotN = saturate(dot(ringRotInv * normalize(vec3(-lightDir.xy, 0.0)), surfaceNormal));
        float ringLighting = itDisc(UdotN, 1.2, 1.5) * (1.0 - itDisc(UdotN, 3.4, 0.3));
        ringLighting += itDisc(DdotN, 1.2, 1.5) * (1.0 - itDisc(DdotN, 3.4, 0.3));
        ringLighting *= 1.0 - itDisc(OLdotN, 0.7, 1.3);
        surface += surfaceAlbedo * (0.01 + ringLighting * 0.7);
    }
    color += surface * 0.007;

    // 環本身：視線往環面走、在半徑 1.6–2.6 倍之間碰到環面
    float ring = 0.0;
    if (rayDirRing.z * ringAngle < 0.0) {
        vec3 ringPos = itRayPlane(ringOrigin, rayDirRing, vec3(0.0, 0.0, 1.0));
        float rayRadius = length(ringPos);
        if (rayRadius > ringRadius.x && rayRadius < ringRadius.y) {
            ring = pow(saturate(itRingNoise(rayRadius) - 0.1) * 1.5, 3.0);
            ring *= smoothstep(ringRadius.x, ringRadius.x * 1.1, rayRadius);
            if (ringPos.y < 0.0 && hitG.x > 0.0) ring = 0.0;   // 行星擋在環前面
            else color *= exp(-ring * 3.0);
            if (length(cross(lightDirRing, ringPos)) < 1.0 && dot(lightDirRing, ringPos) < 0.0) ring *= 0.025;   // 行星的影子
        }
    }
    color += ring * vec3(1.0, 0.85, 0.60) * (1.0 + itMie(0.8, VdotL) * 10.0) * 0.01;
}

// 末地的天空：快取裡的黑洞（以及被它彎曲的星空）＋ 行星與環，回傳本光影的單位（霧在最後合成另外加）
vec3 itEndSky(vec3 dirW) {
    vec3 L = rf_lightDir.xyz;
    mat3 fr = itBhFrame(L);
    vec3 dl = dirW * fr;
    vec2 a = vec2(atan(dl.x, dl.z), asin(clamp(dl.y, -1.0, 1.0)));
    vec2 c = itCacheCoord(a);
    float w = dl.z > 0.0 ? 1.0 - smoothstep(0.88, 1.0, max(abs(c.x), abs(c.y))) : 0.0;
    vec3 escape = itBendFar(dirW, L);
    vec3 light = vec3(0.0);
    float T = 1.0;
    if (w > 0.0) {
        vec2 uv = c * 0.5 + 0.5;
        vec4 A = textureLod(RealBhHits, uv, 0.0);
        vec4 B = textureLod(RealBhEscape, uv, 0.0);
        vec3 eu, ev;
        itCacheDir(a, fr, eu, ev);
        escape = normalize(mix(escape, itBendDecode(dirW, B.gb, eu, ev), w));
        light = A.rgb * w;
        T = mix(1.0, B.r, w);
    }
    vec3 color = itStars(escape, L) * T + light;
    itPlanet(color, dirW, L);
    return color * IT_K;
}
#endif   // !BH_LUT_PASS
#endif   // !IT_FOG_ONLY
#endif
