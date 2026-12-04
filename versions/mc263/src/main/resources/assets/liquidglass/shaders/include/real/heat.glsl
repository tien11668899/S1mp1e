// S1mp1e Real — 熔岩、火的熱場（RealLightVolume.computeHeat）：鏡頭周圍 96 x 64 x 96 格，岩漿、岩漿塊、火、點著的營火往上冒的熱空氣，
// 越高越弱、4 格以上散開，整片岩漿湖上方連成一層；放在圓形衰減那張（RealLightRound）的 g，和光場同一種 8 x 8 排法。
// 要先 include frame.glsl、common.glsl。
#ifndef REAL_HEAT_GLSL
#define REAL_HEAT_GLSL
// 熔岩、火的熱浪：RealLightVolume 的熱場（鏡頭周圍 96 x 64 x 96 格；岩漿、岩漿塊、火、點著的營火往上冒的熱空氣，越高越弱、
// 4 格以上散開，整片岩漿湖上方連成一層）放在圓形衰減那張的 g，和光場同一種 8 x 8 排法。熱空氣的折射率隨溫度亂跳，
// 視線穿過它時後面的景物跟著往上翻的熱流抖動
uniform sampler2D RealLightRound;
// 一次取樣：層內雙線性、層取最近的一層（每步錯開，TAA 抹平）
float heatVolAt(vec3 q) {
    float y = clamp(floor(q.y), 0.0, 63.0);
    vec2 xz = clamp(q.xz, vec2(0.5), vec2(95.5));
    vec2 t = vec2(mod(y, 8.0), floor(y * 0.125)) * 96.0;
    return textureLod(RealLightRound, (t + xz) * (1.0 / 768.0), 0.0).g;
}
// 視線從相機到這一點穿過多少熱空氣：先和熱場的包圍盒（rf_heatLo、rf_heatHi）求交——沒穿過的像素（大部分）不取樣；
// 穿過的在盒子裡走 5 步（熱場很平滑；1/4 解析度的遮罩，每個像素、每一幀的起點錯開，TAA 抹平）。約 3 格滿熱度的空氣 ≈ 1
float lavaHeatAlong(vec3 dirW, float dist, float jitter) {
    vec3 ro = rf_lightVol.xyz;
    vec3 dd = mix(dirW, vec3(1e-6), lessThan(abs(dirW), vec3(1e-6)));
    vec3 inv = 1.0 / dd;
    vec3 ta = (rf_heatLo.xyz - ro) * inv, tb = (rf_heatHi.xyz - ro) * inv;
    vec3 tn = min(ta, tb), tf = max(ta, tb);
    float tEnter = max(max(tn.x, tn.y), max(tn.z, 0.0));
    float tExit = min(min(tf.x, tf.y), min(tf.z, min(dist, 64.0)));
    if (tExit <= tEnter) return 0.0;
    float stepLen = (tExit - tEnter) * 0.2;
    float acc = 0.0;
    for (int i = 0; i < 5; i++) acc += heatVolAt(ro + dirW * (tEnter + stepLen * (float(i) + jitter)));
    return acc * stepLen * 0.33;
}

#endif
