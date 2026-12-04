// S1mp1e Real — 地形的長影：整座山在日出、日落時投下的影子（1 = 照得到）。查 RealTerrainShadow 每 0.25 秒算一次的圖：
// 每一格存「影子頂端的高度」（r）與擋光的山在多遠（g）。這一點先往光源走一段（rf_tsh1.xy：再近的地形交給陰影貼圖，
// 也不會被自己腳下的起伏擋住），那裡光線的高度比影子頂端高就照得到；擋光的山越遠半影越寬（太陽的角半徑 0.27 度）。
#ifndef REAL_TERRAIN_SHADOW_GLSL
#define REAL_TERRAIN_SHADOW_GLSL

#if !defined NETHER && !defined END
uniform sampler2D RealTerrainShadow;

float terrainShadowAt(vec3 playerPos) {
#ifdef AB_NOTSH   // 效能 / 畫面 A/B：沒有地形的長影
    return 1.0;
#endif
    if (rf_tsh0.w <= 0.0) return 1.0;
    vec2 uv = (playerPos.xz + rf_tsh1.xy + rf_tsh0.xy) * rf_tsh0.z + 0.5;
    vec2 s = textureLod(RealTerrainShadow, uv, 0.0).rg;
    float y = playerPos.y + cameraPosition.y + rf_tsh1.z;
    float S = s.x - s.y * rf_tsh1.w;              // 算圖之後太陽又走了一點
    float pen = 1.2 + s.y * 0.006;
    float lit = smoothstep(-pen, pen, y - S);
    vec2 e = abs(uv - 0.5);
    lit = mix(lit, 1.0, smoothstep(0.45, 0.5, max(e.x, e.y)));   // 圖的邊界外：照得到
    return mix(1.0, lit, rf_tsh0.w);
}
#else
float terrainShadowAt(vec3 playerPos) { return 1.0; }
#endif

#endif
