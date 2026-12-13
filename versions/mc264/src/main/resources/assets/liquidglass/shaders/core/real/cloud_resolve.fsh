#version 460
// S1mp1e Real — 體積雲（半解析度）：這次步進好的那一格（clouds.fsh）和歷史混合，其餘沿用重投影過來的歷史；16 次輪完一遍。
// 步進的起點每次錯開，雜訊抹平。以前和霧一起在 1/4 解析度、2 x 2 輪流：現在步進的像素數一樣多，雲的輪廓清楚一倍
// （Horizon Zero Dawn 的作法）。只看方向，不管前面有沒有地形（地形後面的雲一直都在，不會露出來才補）。
//   輸出：rgb 散射光（已含大氣透視），a 不透明度。歷史是另一張（上一次的輸出），Java 端輪流交換
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>

uniform sampler2D RealCloudHistory;
uniform sampler2D RealCloudSrc;    // 這一次步進的（1/4 大小）
uniform sampler2D RealBloomSrc;    // 它們有多遠（借泛光的名字）

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outCloud;

ivec2 bayerInv2(int v) { return ivec2(int(v == 1 || v == 2), v & 1); }
ivec2 cloudSlot(int run) { return bayerInv2((run >> 2) & 3) + 2 * bayerInv2(run & 3); }

// 歷史：鏡頭不動時取樣點剛好在格子中心（一次取樣）；轉動時在格子之間——雙線性連取十幾次會越來越糊，改用 Catmull-Rom（5 次雙線性）
vec4 history(vec2 uv, vec2 size) {
    vec2 p = uv * size, c = floor(p - 0.5) + 0.5, f = p - c;
    vec2 e = abs(f - 0.5);
    if (min(e.x, e.y) > 0.46) return textureLod(RealCloudHistory, uv, 0.0);
    vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f)), w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
    vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f)), w3 = f * f * (-0.5 + 0.5 * f);
    vec2 w12 = w1 + w2, t12 = (c + w2 / w12) / size, t0 = (c - 1.0) / size, t3 = (c + 2.0) / size;
    float a = w12.x * w0.y, b = w0.x * w12.y, m = w12.x * w12.y, d = w3.x * w12.y, g = w12.x * w3.y;
    vec4 s = textureLod(RealCloudHistory, vec2(t12.x, t0.y), 0.0) * a + textureLod(RealCloudHistory, vec2(t0.x, t12.y), 0.0) * b
           + textureLod(RealCloudHistory, t12, 0.0) * m + textureLod(RealCloudHistory, vec2(t3.x, t12.y), 0.0) * d
           + textureLod(RealCloudHistory, vec2(t12.x, t3.y), 0.0) * g;
    s = max(s / (a + b + m + d + g), vec4(0.0));
    s.a = min(s.a, 1.0);
    return s;
}

void main() {
    vec2 size = vec2(textureSize(RealCloudHistory, 0)), lowSize = vec2(textureSize(RealCloudSrc, 0));
    ivec2 px = ivec2(gl_FragCoord.xy);
    ivec2 slot = cloudSlot(int(rf_sched.x + 0.5));
    // 這一格在步進那張小圖上的位置（小圖的一個像素 = 4 x 4 裡的 slot 那一格）
    vec2 lowUv = ((vec2(px) - vec2(slot)) * 0.25 + 0.5) / lowSize;
    vec3 dirW = normalize(viewDirToWorld(screenToView(texcoord, SKY_DEPTH)));
    vec4 c = rf_volPrev * vec4(dirW * textureLod(RealBloomSrc, lowUv, 0.0).r, 1.0);
    vec2 uv = c.xy / max(c.w, 1e-6) * 0.5 + 0.5;
    bool lost = rf_jitter.w > 0.5 || c.w <= 0.0 || any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)));
    bool mine = all(equal(px & 3, slot));
    if (lost) {
        // 沒有歷史（畫面邊緣剛轉進來、剛開始）：先用這次步進的內插過來，之後輪到時再變清楚
        outCloud = textureLod(RealCloudSrc, lowUv, 0.0);
        return;
    }
    vec4 hist = history(uv, size);
    // 雲每秒只飄 1.7 格：新結果只佔兩成——步進的雜訊平均得乾淨
    outCloud = mine ? mix(hist, texelFetch(RealCloudSrc, px >> 2, 0), 0.2) : hist;
}
