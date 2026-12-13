// S1mp1e Real — 地獄的空氣：煙霧、灰燼貼著岩漿海（y 31）最濃，往上慢慢變稀；整片岩漿海從下面把煙霧照成橘紅色
// （越低越亮、越橘），上面的煙霧是生態域的霧色（緋紅森林偏紅、詭異森林偏青、靈魂沙谷偏藍灰）。
// 最後合成的霧和天空 pass（載入範圍外的虛空）用同一個式子，載入範圍的邊緣和虛空接得起來；往下看出載入範圍是遠方的岩漿海。
// 要先 include frame.glsl、common.glsl。
#ifndef REAL_NETHER_GLSL
#define REAL_NETHER_GLSL

const float NETHER_SEA = 31.0;        // 岩漿海的高度
const float NETHER_HAZE_H = 22.0;     // 貼著岩漿海的那層濃煙：密度每升高這麼多格降到 1/e
const float NETHER_GLOW_H = 14.0;     // 岩漿的光照亮煙霧：每升高這麼多格降到 1/e
const vec3 NETHER_LAVA = vec3(1.0, 0.30, 0.05);   // 岩漿照亮的煙霧的顏色（線性，相對亮度）

// 沿視線（從高度 y0、方向的 y 分量 dy、長度 d 格）的地獄霧：rgb = 散射進視線的光、a = 穿透率。
// 濃度與「被岩漿照亮的程度」都隨高度指數變化；取視線上「看得到的那一段」（霧的平均自由路徑以內）的中點高度算，
// 不做完整的積分——霧很濃，遠處的高度差在畫面上本來就被霧吃掉了。低於岩漿海的高度當成海面
vec4 netherFog(float y0, float dy, float d) {
    float s0 = 0.010 * FOG_DENSITY;    // 到處都有的煙霧（以前整個地獄一樣：0.012）
    float s1 = 0.012 * FOG_DENSITY;    // 貼著岩漿海那層（海面上多出來的濃度）
    float dm = min(d, 1.0 / (s0 + s1)) * 0.5;
    float h = max(y0 + dy * dm - NETHER_SEA, 0.0);
    float tau = (s0 + s1 * exp(-h * (1.0 / NETHER_HAZE_H))) * d;
    float T = exp(-tau);
    // 岩漿照亮的那份在海面上約是生態域霧色的兩倍、偏橘（以前試 1.6：比被岩漿照亮的牆還亮，整個大廳一片橘白）
    vec3 L = srgbToLinear(fogColor) * 0.9 + NETHER_LAVA * (0.06 * exp(-h * (1.0 / NETHER_GLOW_H)));
    return vec4(L * (1.0 - T), T);
}

// 載入範圍外的虛空（天空 pass）：往下看是遠方的岩漿海（發光，過一段霧），其餘方向是很遠的霧
vec3 netherSky(vec3 dirW) {
    float y0 = cameraPosition.y;
    if (dirW.y < -1e-3 && y0 > NETHER_SEA) {
        float tSea = min((y0 - NETHER_SEA) / -dirW.y, 4096.0);
        vec4 f = netherFog(y0, dirW.y, tSea);
        return NETHER_LAVA * 2.2 * f.a + f.rgb;   // 岩漿的自發光（和地形裡岩漿方塊的亮度同一個量級：貼圖顏色 × 4）
    }
    return netherFog(y0, dirW.y, 512.0).rgb;
}

// 地獄的環境光（取代以前到處一樣的 dimensionAmbient）：生態域霧色的漫射光，加上岩漿海從下面照上來的光——越靠近岩漿海的
// 高度越亮、越橘，朝下、朝側面的面收到的多（洞頂、懸崖的下緣泛紅光）。完全沒有方塊光的地方（離岩漿、火都很遠的洞穴）
// 這一份只留三成，洞穴深處不會整片泛橘光。y：世界高度；n：法線；blockLm：方塊光照等級（0..1）
vec3 netherAmbient(float y, vec3 n, float blockLm) {
    vec3 base = srgbToLinear(fogColor) * 1.2 + vec3(0.02, 0.012, 0.008);
    float glow = exp(-max(y - NETHER_SEA, 0.0) * (1.0 / NETHER_GLOW_H));
    float facing = 0.35 + 0.65 * saturate(0.5 - 0.5 * n.y);   // 朝下 1、側面 0.68、朝上 0.35
    float open = 0.3 + 0.7 * smoothstep(0.03, 0.35, blockLm);
    return base + NETHER_LAVA * (0.12 * glow * facing * open);
}

#endif
