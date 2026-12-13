// S1mp1e Real — 岩漿（2026-12-02 使用者從 15 款候選挑的 5「繩狀熔岩」+ 10「熔岩波浪」+ 14「原版顏色」，而且要像水一樣看得穿）：
//   ‧ 顏色與圖案：原版（材質包）的岩漿貼圖——換材質包就跟著換；變成 HDR 的光，白天也看得出在發光
//   ‧ 繩紋：表面一層會皺的皮被底下的流動推成一圈圈彎彎的繩紋（繩狀熔岩，pahoehoe）：溝裡比較亮、脊上比較暗，有起伏
//   ‧ 液面：像水面一樣慢慢起伏的長浪（黏稠：浪很慢、很長），光滑、倒映天空與太陽
//   ‧ 看得穿：岩漿放進半透明那一層（RealSodiumLavaLayerMixin），和水同一段畫（terrain.fsh 的 shadeLava）：
//     後面的東西被折射、照深度被吸收（紅光走得最遠），深的地方只剩岩漿自己的光
//   ‧ 側面（往下流的岩漿瀑布）：一道道往下拉長的流紋（每秒約 1.5 格），薄薄一層、也看得穿
// 要先 include common.glsl、noise.glsl（noise2d）。noise2d：R 的基頻每張 4 個、G 8 個、B（Worley）8 個、A 32 個
#ifndef REAL_LAVA_GLSL
#define REAL_LAVA_GLSL

// 頂面：回傳亮度倍數（繩紋的溝亮、脊暗；遠處淡成平均）；g = 表面坡度（xz：長浪 + 繩紋的起伏）
float lavaRopeWave(vec2 p, float t, float pxw, out vec2 g) {
    vec4 wq = textureLod(noise2d, p * 0.023 + vec2(t * 0.0012, 0.0) + 0.11, 0.0);
    vec2 q = p + (wq.rg - 0.5) * 6.0;   // 繩紋彎來彎去
    float phase = q.x * 2.6 + sin(q.y * 0.7) * 1.8 + wq.b * 4.0 - t * 0.15;
    float rope = 0.5 + 0.5 * sin(phase * PI);
    float detail = 1.0 - smoothstep(0.2, 0.7, pxw);   // 繩紋細過一個像素時淡掉（不閃爍）
    vec2 dir = normalize(vec2(2.6, cos(q.y * 0.7) * 1.26));
    vec2 gRope = dir * (cos(phase * PI) * 0.18 * detail);
    // 長浪：兩層慢慢漂的噪聲當坡度（黏稠的液面，浪又慢又長）
    vec4 a = textureLod(noise2d, p * 0.021 + vec2(t * 0.0035, t * 0.0021), 0.0);
    vec4 b = textureLod(noise2d, p * 0.047 - vec2(t * 0.0042, -t * 0.0031) + 0.37, 0.0);
    g = gRope + vec2(a.r - 0.5, a.g - 0.5) * 0.45 + vec2(b.g - 0.5, b.r - 0.5) * 0.25;
    return mix(1.1, mix(1.45, 0.8, rope), detail);
}

// 側面（往下流的岩漿瀑布）：回傳亮度倍數；nOut 法線。R：一道約 1 格寬、十幾格長；G：0.3 格寬、4 格長
float lavaFallMod(vec3 w, vec3 n0, float t, out vec3 nOut) {
    vec2 tg = normalize(vec2(-n0.z, n0.x) + vec2(1e-5, 0.0));
    float u = dot(w.xz, tg);
    vec4 a = textureLod(noise2d, vec2(u * 0.23, (w.y + t * 1.5) * 0.018), 0.0);
    vec4 b = textureLod(noise2d, vec2(u * 0.42 + 0.37, (w.y + t * 1.9) * 0.031), 0.0);
    float s = a.r * 0.6 + b.g * 0.4;
    nOut = normalize(n0 + vec3(tg.x, 0.0, tg.y) * ((a.b - 0.5) * 0.5 + (b.a - 0.5) * 0.3));
    return mix(0.75, 1.3, smoothstep(0.30, 0.70, s));
}

// 一個岩漿表面的點：w 世界座標、n0 幾何法線（朝向鏡頭）、pxw 一個像素在表面上多寬（格）。回傳亮度倍數，nOut 打光用的法線
float lavaSurface(vec3 w, vec3 n0, float pxw, out vec3 nOut) {
    float t = frameTimeCounter;
    if (abs(n0.y) <= 0.5) return lavaFallMod(w, n0, t, nOut);
    vec2 g;
    float m = lavaRopeWave(w.xz, t, pxw, g);
    nOut = normalize(n0 + vec3(-g.x, 0.0, -g.y) * (n0.y < 0.0 ? -1.0 : 1.0));
    return m;
}

// 岩漿的亮度倍數（乘在原版貼圖的線性顏色上）：地獄——環境暗、眼睛適應得亮，太亮會被色調映射推成一片白；
// 主世界——白天在露天要很亮才看得出在發光（眼睛適應了陽光），夜裡、洞裡同樣的亮度會整片過曝成白色。skyLm：天空光照等級
float lavaGain(float skyLm) {
#ifdef NETHER
    return 1.2;
#else
    return mix(3.0, 36.0, smoothstep(-0.05, 0.25, rf_sunDir.y) * skyLightCurve(skyLm));
#endif
}

#endif
