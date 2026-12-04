// S1mp1e Real — 水面：深水波的法線，以及波浪聚焦在水下形成的焦散。

// 四道深水波：速度來自色散關係 ω² = g k（1 格 = 1 公尺），斜率都很小
const vec4 WAVE_LEN = vec4(2.9, 1.7, 1.05, 0.62);
const vec4 WAVE_AMP = vec4(0.020, 0.012, 0.007, 0.004);
const vec2 WAVE_D0 = vec2(0.80, 0.60), WAVE_D1 = vec2(-0.45, 0.89), WAVE_D2 = vec2(0.97, -0.24), WAVE_D3 = vec2(-0.71, -0.70);

vec4 wavePhase(vec2 p, float t) {
    vec4 k = TAU / WAVE_LEN;
    return k * vec4(dot(WAVE_D0, p), dot(WAVE_D1, p), dot(WAVE_D2, p), dot(WAVE_D3, p)) - sqrt(9.81 * k) * t;
}

// fade：每道波的權重（遠處一個像素蓋住好幾個波長時要淡掉，不然會出現網格狀的疊紋）
vec3 waterNormal(vec2 p, float t, vec4 fade) {
    vec4 k = TAU / WAVE_LEN;
    vec4 c = cos(wavePhase(p, t)) * WAVE_AMP * k * fade;
    c.zw *= 1.0 + rainStrength * 1.2;   // 下雨時小波更亂
    vec2 grad = c.x * WAVE_D0 + c.y * WAVE_D1 + c.z * WAVE_D2 + c.w * WAVE_D3;
    return normalize(vec3(-grad.x, 1.0, -grad.y));
}

// 焦散：水面像一片起伏的透鏡，曲率（高度的拉普拉斯）決定光在水下 depth 格處是聚還是散。
// 回傳相對照度（平均約 1）；越深，各道波的焦點交錯得越模糊。
float waterCaustics(vec2 p, float depth, float t) {
    vec4 k = TAU / WAVE_LEN;
    float lap = -dot(WAVE_AMP * k * k, sin(wavePhase(p, t)));
    float focus = 1.0 / max(1.0 + 0.55 * min(depth, 5.0) * lap, 0.3);
    return mix(1.0, focus, exp(-depth * 0.1));
}

// 雨滴打在水面上：每格一圈向外擴散、逐漸消失的漣漪。回傳法線在 xz 上的偏移
vec2 rainRipple(vec2 p, float t) {
    vec2 g = p * 1.6;
    vec2 id = floor(g);
    vec2 f = g - id - 0.5;
    float age = fract(t * 1.1 + hash12(id) * 7.0);   // 0 剛落下 .. 1 消失
    float d = length(f);
    float ring = sin((d - age * 0.45) * 42.0) * smoothstep(0.06, 0.0, abs(d - age * 0.45)) * (1.0 - age);
    return f / max(d, 1e-3) * ring * 0.35;
}
