// S1mp1e Real — 吹動樹葉和植物的微風（世界空間，相鄰的一起動，像真的風）。光影包 wind.glsl。
#ifndef REAL_WIND_GLSL
#define REAL_WIND_GLSL

float windHash(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}
// 平滑的數值噪聲（四個角的雜湊雙三次內插）
float windNoise(vec2 p) {
    vec2 i = floor(p), f = p - i;
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(windHash(i), windHash(i + vec2(1.0, 0.0)), f.x), mix(windHash(i + vec2(0.0, 1.0)), windHash(i + 1.0), f.x), f.y);
}

const vec2 WIND_DIR = vec2(0.8, 0.6);   // 和卷雲、雲一樣的風向

vec3 windOffset(vec3 worldPos, float amplitude) {
    float t = frameTimeCounter;
#ifdef AB_OLDWIND
    float gust = 0.55 + 0.45 * sin(t * 0.31 + worldPos.x * 0.021 + worldPos.z * 0.017);
#else
    // 陣風：一片片幾十格大的強風區順著風向掠過草地、樹林（每秒 6 格），經過的地方整片一起被壓低、搖得厲害——遠看是一道道
    // 掃過草原的風浪；風停的地方只剩輕輕的晃動
    float gust = 0.25 + 1.15 * smoothstep(0.30, 0.85, windNoise(worldPos.xz * (1.0 / 26.0) - WIND_DIR * (t * 0.23)));
#endif
    float sway = sin(t * 1.43 + worldPos.x * 0.53 + worldPos.z * 0.37) * 0.65
               + sin(t * 2.71 + worldPos.x * 1.21 - worldPos.z * 0.83) * 0.35;
    float storm = 1.0 + rainStrength * 1.5;
    // 擺動之外，順著風被推過去一點（陣風越強推得越多）
    vec2 push = WIND_DIR * (0.35 * gust * gust);
    return vec3(sway * 0.8 + push.x, 0.0, sway * 0.44 + push.y) * amplitude * gust * storm;
}

// 草浪（honami，2026-12-04；Py et al. 2006）：陣風把草壓彎、露出葉面，一片片亮的草順著風掠過草原（和 windOffset 的陣風同一個場，
// 每秒約 6 格往風向走）。回傳乘在草地頂面上的倍率；v = 從表面指向相機。順著風看（風往前吹）看到被吹倒的葉背，最亮；
// 逆風看幾乎沒有。下雨（風大）時更明顯
float grassGust(vec2 xz, vec3 v) {
    float g = smoothstep(0.30, 0.85, windNoise(xz * (1.0 / 26.0) - WIND_DIR * (frameTimeCounter * 0.23)));
    vec2 vd = -v.xz;
    float along = 0.55 + 0.45 * dot(vd * inversesqrt(max(dot(vd, vd), 1e-6)), WIND_DIR);
    return 1.0 + (g - 0.35) * (0.14 + 0.10 * rainStrength) * along;
}

// 方塊類別（Java 端 RealBlockClass，放在 Sodium 材質值的第 3..7 位）
const int CLASS_WATER = 1, CLASS_LEAVES = 2, CLASS_PLANTS = 3, CLASS_TALL_TOP = 4, CLASS_EMISSIVE = 5, CLASS_EMISSIVE_PART = 6,
          CLASS_LAVA = 7, CLASS_EMISSIVE_RED = 8, CLASS_GLASS = 9, CLASS_ICE = 10,
          // 材質（RealBlockClass 的 material；terrain.fsh 的 materialOf）
          CLASS_POLISHED = 11, CLASS_METAL = 12, CLASS_COPPER = 13, CLASS_PATINA = 14, CLASS_OBSIDIAN = 15, CLASS_GEM = 16,
          CLASS_SAND = 17, CLASS_SNOW = 18, CLASS_WOOD = 19, CLASS_CONCRETE = 20, CLASS_TERRACOTTA = 21, CLASS_GLAZED = 22,
          CLASS_WATER_FLOW = 23,   // 流動的水（急流、溪）
          CLASS_WATER_FALL = 24,   // 24..29 往下落的水（瀑布）：離瀑布頂端第 0..5 格（RealBlockClass.beginFluid 往上數）
          CLASS_WATER_FOAM = 30,   // 瀑布落下的那一池（水柱打進去的地方和旁邊一格）：翻騰的白沫
          CLASS_WATER_FALL_DEEP = 31;   // 往下落的水，離頂端六格以上

// 這個頂點要擺多少：樹葉整片擺；草花只有頂端擺（Sodium 的貼圖座標偏移位元：v 小於整個四邊形中心 = 貼圖上方 = 植物頂端）；
// 高植物的上半整個跟著擺
float windAmplitude(int blockClass, vec2 texBias) {
    if (blockClass == CLASS_LEAVES) return 0.035;
    if (blockClass == CLASS_TALL_TOP) return 0.075;
    if (blockClass == CLASS_PLANTS && texBias.y > 0.0) return 0.075;
    return 0.0;
}

#endif
