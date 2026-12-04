// S1mp1e Real — 實體的影子：生物、玩家、盔甲架、掉落物、箱子在太陽（月亮）下投在地上和彼此身上的影子。
// 地形的陰影貼圖是好幾幀才畫完一張的（地形不會動），會動的實體另外畫在一張鏡頭附近的小深度圖上，每幀重畫
// （Real.drawEntityShadows，±32 格、1024²：一格約 16 個像素）。查表：2 x 2 個深度各比一次取平均（邊緣柔一點），
// 涵蓋範圍的最後一成五淡出。要先 include frame.glsl、shadow_space.glsl（shadowDepthOf）。
#ifndef REAL_ENTITY_SHADOW_GLSL
#define REAL_ENTITY_SHADOW_GLSL

uniform sampler2D RealEntShadow;

// 1 = 照得到。playerPos：以相機為原點的位置；dist：它和鏡頭的距離
float entityShadow(vec3 playerPos, float dist) {
#ifdef AB_NOENTSH   // 效能 / 畫面 A/B：沒有實體的影子（量查表的程式碼在地形裡的成本）
    return 1.0;
#endif
    if (rf_entSh.x < 0.5 || dist > rf_entSh.y) return 1.0;
    vec3 c = (rf_entShadow * vec4(playerPos, 1.0)).xyz;
    vec2 uv = c.xy * 0.5 + 0.5;
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(0.9999)))) return 1.0;
    // 這一格裡沒有會投影子的東西（Real.entityTiles）：不必查表
    ivec2 t = ivec2(uv * 16.0);
    int bit = t.y * 16 + t.x;
    uint word = bit < 128 ? rf_entTiles0[(bit >> 5) & 3] : rf_entTiles1[(bit >> 5) & 3];
    if (((word >> uint(bit & 31)) & 1u) == 0u) return 1.0;
    vec4 d = textureGather(RealEntShadow, uv, 0);
    float lit = dot(step(vec4(shadowDepthOf(c.z) - rf_entSh.w), d), vec4(0.25));
    return mix(lit, 1.0, smoothstep(rf_entSh.y * 0.85, rf_entSh.y, dist));
}

#endif
