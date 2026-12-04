// S1mp1e Real — 這片水的吸收與散射（從 water.glsl 分出來：地形的頂點著色器也要用，水的每個頂點算一次就好，
// 不必每個片段算——裡面有十個左右的 log2、exp2、除法）。要先 include common.glsl（WATER_ABSORB、srgbToLinear）。
#ifndef REAL_WATER_MEDIUM_GLSL
#define REAL_WATER_MEDIUM_GLSL

// 生態域的水色（原版水的頂點顏色：沼澤綠褐、紅樹林青綠、暖洋偏青、凍洋深藍…）→ 這片水的吸收與散射。
// 只看色度（除以最亮的通道：頂點顏色裡的環境光遮蔽、面的亮度都是灰的，不影響）。和預設水色 #3F76E4 比：
// 哪個通道比較弱，那個通道吸收得多（最多 4 倍）；比較強就少吸收一點（最少 0.6 倍，純水本身的吸收不能少太多）。
// 彩度低的水（沼澤、紅樹林）是混濁的：多了懸浮物的散射，顏色跟著水色。預設水色算出來就是原本的常數
void waterMedium(vec3 vc, out vec3 ext, out vec3 scat) {
    vec3 n = vc / max(max(vc.r, vc.g), max(vc.b, 1e-3));
    vec3 lin = srgbToLinear(n);
    // (LIN0 / lin)^0.35 寫成 exp2(0.35 · (log2 LIN0 − log2 lin))：省掉三個除法（log2 LIN0 是常數；LIN0 = 預設水色的線性色度）
    const vec3 LOG_LIN0 = vec3(-4.016302, -2.107803, 0.0);
    vec3 absorb = WATER_ABSORB * clamp(exp2(0.35 * (LOG_LIN0 - log2(max(lin, vec3(1e-3))))), vec3(0.6), vec3(4.0));
    float murk = clamp((0.72 - (1.0 - min(n.r, min(n.g, n.b)))) * 2.0, 0.0, 1.0);
    scat = WATER_SCATTER + murk * 0.03 * lin;
    ext = absorb + scat;
}

#endif
