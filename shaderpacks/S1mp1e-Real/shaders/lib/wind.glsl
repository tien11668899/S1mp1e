// S1mp1e Real — 吹動樹葉和植物的微風（世界空間，相鄰的一起動，像真的風）。

vec3 windOffset(vec3 worldPos, float amplitude) {
    float t = frameTimeCounter;
    // 一陣緩慢掠過世界的陣風包絡，上面疊兩個頻率錯開的擺動
    float gust = 0.55 + 0.45 * sin(t * 0.31 + worldPos.x * 0.021 + worldPos.z * 0.017);
    float sway = sin(t * 1.43 + worldPos.x * 0.53 + worldPos.z * 0.37) * 0.65
               + sin(t * 2.71 + worldPos.x * 1.21 - worldPos.z * 0.83) * 0.35;
    float storm = 1.0 + rainStrength * 1.5;
    return vec3(sway, 0.0, sway * 0.55) * amplitude * gust * storm;
}
