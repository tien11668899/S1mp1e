#version 460
// S1mp1e Real — 原生解析度（內部解析度 = 輸出，渲染比例 1）時的 TAA + 最後合成（TAA_RESOLVE）：在 HDR 的場景上做時間抗鋸齒，
// 混合好的結果直接做空氣透視、霧、雲、曝光、AgX 寫進主畫面。分開做（final.fsh 寫一張 10 位元的中間畫面，taa_ldr.fsh 再讀回來）
// 在原生 4K 下多搬一整張（約 66 MB）、多一個 pass；內部解析度比輸出小（TAAU）時照舊分開（合成在小的解析度做比較便宜）。
// 每一幀的幾何都被偏移了不到一個像素（Halton 序列）；這一幀和「上一幀的結果重投影到這一幀」混合，歷史被夾進這一幀十字鄰域的
// 顏色範圍（YCoCg 方差裁切）以免殘影。鄰域在可逆的亮度壓縮後的空間裡算（Karis）：太陽、火焰這種極亮的小點不會在邊緣閃。
// 26.3 是反轉深度：最近的點深度最大，天空 = 0。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>

uniform sampler2D RealScene;          // 這一幀的場景（HDR）
uniform sampler2D RealDepth;
uniform sampler2D RealHistory;        // 上一幀的輸出（歷史，見 encodeHistory）

// perf.DirectPresent（Real.java 的 rf_dev.zw）：翻轉的幀上 TAA 由上往下存（第 0 列 = 畫面頂端），要直接畫進交換鏈。
// 歷史用螢幕位置（uv，往上為正）讀：讀的那張是由上往下存的（rf_dev.w 的 1）就上下顛倒
vec4 histLod(vec2 uv) { return textureLod(RealHistory, mod(rf_dev.w, 2.0) >= 0.5 ? vec2(uv.x, 1.0 - uv.y) : uv, 0.0); }
uniform sampler2D RealExposure;
uniform sampler2D RealPrevExposure;   // 寫歷史那一幀的曝光（歷史是用它壓縮存起來的）

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outHistory;
#ifdef TAA_RESOLVE
#include <liquidglass:real/finalize.glsl>
layout(location = 1) out vec4 outFinal;
#endif
#ifdef MOTION_BLUR
// S1mp1e 的動態模糊（模組開著時）也在這裡做：和上一幀模糊後的畫面混合
uniform sampler2D RealBlurPrev;
// 上一幀的模糊緩衝用 gl_FragCoord 讀：這個 pass（rf_dev.z）和它存的方向（rf_dev.w ≥ 2）不同就上下顛倒
ivec2 blurPx() { ivec2 p = ivec2(gl_FragCoord.xy); return (rf_dev.z >= 0.5) != (rf_dev.w >= 1.5) ? ivec2(p.x, int(rf_output.y) - 1 - p.y) : p; }
layout(location = 2) out vec4 outBlur;
#endif

vec3 toYCoCg(vec3 c) { return vec3(0.25 * c.r + 0.5 * c.g + 0.25 * c.b, 0.5 * c.r - 0.5 * c.b, -0.25 * c.r + 0.5 * c.g - 0.25 * c.b); }
vec3 fromYCoCg(vec3 c) { return vec3(c.x + c.y - c.z, c.x + c.z, c.x - c.y - c.z); }

// 可逆的亮度壓縮（Karis）：在曝光後的空間裡混合
float expo;
vec3 compress(vec3 c) { c *= expo; return c / (1.0 + luminance(c)); }
vec3 expand(vec3 c) { return c / max(1.0 - luminance(c), 1e-4) / expo; }

// 歷史的存法：曝光後的顏色依最大的那個色版壓縮到 0..1（可逆），再開根號，存成 10 位元（RGB10A2）
float max3(vec3 c) { return max(c.r, max(c.g, c.b)); }
vec3 encodeHistory(vec3 c) { vec3 e = max(c, vec3(0.0)) * expo; return sqrt(e / (1.0 + max3(e))); }
vec3 decodeHistory(vec3 s, float exposureThen) { vec3 y = min(s * s, vec3(0.998)); return y / (1.0 - max3(y)) / exposureThen; }

// Catmull-Rom 取歷史（5 次雙線性取樣，比單純雙線性銳利，連續幾幀下來不會越來越糊）；歷史是輸出解析度
vec3 historyCatmullRom(vec2 uv) {
    vec2 pos = uv * rf_output.xy;
    vec2 c = floor(pos - 0.5) + 0.5;
    vec2 f = pos - c;
    vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
    vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
    vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
    vec2 w3 = f * f * (-0.5 + 0.5 * f);
    vec2 w12 = w1 + w2;
    vec2 inv = rf_output.zw;
    vec2 tc0 = (c - 1.0) * inv, tc3 = (c + 2.0) * inv, tc12 = (c + w2 / w12) * inv;
    vec3 r = histLod(vec2(tc12.x, tc0.y)).rgb * (w12.x * w0.y)
           + histLod(vec2(tc0.x, tc12.y)).rgb * (w0.x * w12.y)
           + histLod(tc12).rgb * (w12.x * w12.y)
           + histLod(vec2(tc3.x, tc12.y)).rgb * (w3.x * w12.y)
           + histLod(vec2(tc12.x, tc3.y)).rgb * (w12.x * w3.y);
    float wsum = w12.x * w0.y + w0.x * w12.y + w12.x * w12.y + w3.x * w12.y + w12.x * w3.y;
    return clamp(r / wsum, vec3(0.0), vec3(1.0));
}

// 把歷史朝範圍中心拉回範圍內（不是逐軸夾，顏色不會偏）。invExtent：範圍半寬的倒數
vec3 clipToBox(vec3 h, vec3 center, vec3 invExtent) {
    vec3 d = h - center;
    vec3 u = abs(d * invExtent);
    float m = max(u.x, max(u.y, u.z));
    return m > 1.0 ? center + d / m : h;
}

void main() {
    expo = max(texelFetch(RealExposure, ivec2(0), 0).r, 1e-6);
    vec2 lowSize = vec2(viewWidth, viewHeight);
    vec2 invLow = rf_screen.zw;
    ivec2 maxPx = ivec2(lowSize) - 1;
    vec2 lowPos = (texcoord + rf_jitter.xy * 0.5) * lowSize - 0.5;
    ivec2 px = clamp(ivec2(floor(lowPos + 0.5)), ivec2(0), maxPx);
    vec2 pxf = vec2(px);
    vec3 cur = texelFetch(RealScene, px, 0).rgb;

    // 鄰域（中心與上下左右，十字形）：顏色的平均與變異數（壓縮後的空間）
    vec3 curC = toYCoCg(compress(cur));
    vec3 cN = toYCoCg(compress(texelFetch(RealScene, clamp(px + ivec2(0, 1), ivec2(0), maxPx), 0).rgb));
    vec3 cS = toYCoCg(compress(texelFetch(RealScene, clamp(px - ivec2(0, 1), ivec2(0), maxPx), 0).rgb));
    vec3 cE = toYCoCg(compress(texelFetch(RealScene, clamp(px + ivec2(1, 0), ivec2(0), maxPx), 0).rgb));
    vec3 cW = toYCoCg(compress(texelFetch(RealScene, clamp(px - ivec2(1, 0), ivec2(0), maxPx), 0).rgb));
    vec3 mean = (curC + cN + cS + cE + cW) * 0.2;
    vec3 variance = max((curC * curC + cN * cN + cS * cS + cE * cE + cW * cW) * 0.2 - mean * mean, vec3(1e-10));
    vec3 invBox = inversesqrt(variance) * (1.0 / 1.25);
    // 最近的深度（反轉深度：取最大）：一次 gather 拿這個像素（w）和右、上、右上三個鄰居
    vec4 dq = textureGather(RealDepth, (pxf + 1.0) * invLow, 0);
    float closest = max(max(dq.x, dq.y), max(dq.z, dq.w));

    // 重投影：Java 把「這一幀裁切座標 → 上一幀裁切座標」（含相機位移）合成一個矩陣
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    float ndcZ = closest;
#else
    float ndcZ = closest * 2.0 - 1.0;
#endif
    vec4 c = rf_reproject * vec4(texcoord * 2.0 - 1.0, ndcZ, 1.0);
    vec2 prevUv = c.w > 1e-7 ? c.xy / c.w * 0.5 + 0.5 : vec2(-1.0);
    bool valid = all(greaterThan(prevUv, vec2(0.0))) && all(lessThan(prevUv, vec2(1.0)));
    vec3 resolved = cur;   // 歷史失效（rf_jitter.w）或拿不到時只用這一幀
    if (valid && rf_jitter.w < 0.5) {
        float motionPx = length((prevUv - texcoord) * rf_output.xy);
        // 歷史怎麼取（和 taa_ldr.fsh 同一套）：鄰域很平、鏡頭沒動、動得很快時雙線性一次就好；其餘 Catmull-Rom
        bool flatNb = max(variance.x, max(variance.y, variance.z)) < 4e-6;
        bool cheap = flatNb || motionPx < 0.01 || motionPx > 4.0 || motionPx > 800.0 * frameTime;
        float exposureThen = max(texelFetch(RealPrevExposure, ivec2(0), 0).r, 1e-6);
        vec3 histRaw = cheap ? histLod(prevUv).rgb : historyCatmullRom(prevUv);
        vec3 hist = clipToBox(toYCoCg(compress(decodeHistory(histRaw, exposureThen))), mean, invBox);
        // 鏡頭動得快時多相信這一幀（模糊比殘影少）；靜止時累積更多幀
        float alpha = mix(0.1, 0.35, clamp(motionPx / 12.0, 0.0, 1.0));
        resolved = expand(max(fromYCoCg(mix(hist, curC, alpha)), vec3(0.0)));
    }
    outHistory = vec4(encodeHistory(resolved), 1.0);
#ifdef TAA_RESOLVE
    // 最後合成：這個像素自己的深度（gather 的 w）
    vec4 fin = finalize(texcoord, resolved, dq.w);
#ifdef MOTION_BLUR
    // 權重 w = 模組的強度^(這一幀秒數 × 60)（Java 算好放在 rf_planes.w；剛開始、瞬移時是 0）
    fin.rgb = mix(fin.rgb, texelFetch(RealBlurPrev, blurPx(), 0).rgb, rf_planes.w);
    outBlur = vec4(fin.rgb, 1.0);
#endif
    outFinal = fin;
#endif
}
