#version 460
#ifdef REAL_RATE
#extension GL_EXT_fragment_shading_rate : require
#endif
// S1mp1e Real — 時間抗鋸齒 + 放大（TAAU），在色調映射之後的畫面上做。
// 最後合成（空氣透視、霧、雲、曝光、夜視、AgX）已經在內部解析度做完（final.fsh 寫進 RealScene，10 位元、顯示用的值），
// 這裡只在輸出解析度把這一幀和「上一幀的結果重投影到這一幀」混合，寫進歷史和主畫面。
// 以前合成也在輸出解析度做（4K 下每個像素好幾百個運算），現在那部分只做內部解析度的像素數；而且在顯示空間混合，
// 極亮的小點（太陽、火焰）早被色調映射壓住，不必再做亮度壓縮，鄰域夾取也更準。
// 每一幀的幾何都被偏移了不到一個像素（Halton 序列，8 個位置輪流）；歷史被夾進這一幀十字鄰域的顏色範圍（YCoCg 方差裁切）以免殘影。
// 26.3 是反轉深度：最近的點深度最大，天空 = 0。
// 2026-12-01 試過的省法（同一場 A/B 都比較慢，見 RealPipelines.LDR_FORMAT）：輸入改 8 位元＋alpha 存深度、
// 輸入／歷史打包成 R32_UINT 用 gather 取。這個 pass 不是卡在取樣次數或頻寬。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>

uniform sampler2D RealScene;     // 這一幀合成好的畫面（內部解析度，顯示用的值）
uniform sampler2D RealDepth;     // 它的深度
uniform sampler2D RealHistory;   // 上一幀的輸出（輸出解析度）

// perf.DirectPresent（Real.java 的 rf_dev.zw）：翻轉的幀上 TAA 由上往下存（第 0 列 = 畫面頂端），要直接畫進交換鏈。
// 歷史用螢幕位置（uv，往上為正）讀：讀的那張是由上往下存的（rf_dev.w 的 1）就上下顛倒
vec4 histLod(vec2 uv) { return textureLod(RealHistory, mod(rf_dev.w, 2.0) >= 0.5 ? vec2(uv.x, 1.0 - uv.y) : uv, 0.0); }

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outHistory;
layout(location = 1) out vec4 outFinal;
#ifdef MOTION_BLUR
// S1mp1e 的動態模糊（模組開著時）也在這裡做：和上一幀模糊後的畫面混合，省掉模組自己的兩個 4K pass
uniform sampler2D RealBlurPrev;   // 上一幀模糊後的畫面（輸出解析度）
// 上一幀的模糊緩衝用 gl_FragCoord 讀：這個 pass（rf_dev.z）和它存的方向（rf_dev.w ≥ 2）不同就上下顛倒
ivec2 blurPx() { ivec2 p = ivec2(gl_FragCoord.xy); return (rf_dev.z >= 0.5) != (rf_dev.w >= 1.5) ? ivec2(p.x, int(rf_output.y) - 1 - p.y) : p; }
layout(location = 2) out vec4 outBlur;
#endif

#ifdef MOTION_FIR
// S1mp1e 的動態模糊，不用第三張 4K 貼圖的版本（上一幀的權重 w 不大時：Real.java 的 firNow）。
// 模糊後的畫面 = (1−w)·(這一幀 + w·上一幀 + w²·上上一幀 + …)。畫面照 mv 在動，n 幀前在這裡的東西 = 歷史（沒模糊的上一幀）在
// x − (n−1)·mv 的地方：第 1、2 幀前合成一個取樣，更早的合成一個（各自取權重的重心）。寫一張 4K 要 0.066 ms（48 個 ROP 的極限），
// 兩次取樣便宜一半。移動不到四分之一個像素時看不出來，不取；不到 1.5 個像素時一個取樣就夠
vec3 motionFir(vec3 c, vec2 prevUv) {
    float w = rf_planes.w;
    vec2 mv = prevUv - texcoord, px = mv * rf_output.xy;
    float m2 = dot(px, px);
    if (m2 < 0.0625 || w <= 0.0) return c;
    if (m2 < 2.25) return mix(c, histLod(texcoord - mv * (w / (1.0 - w))).rgb, w);
    float k1 = (1.0 - w) * (w + w * w);
    return c * (1.0 - w) + histLod(texcoord - mv * (w / (1.0 + w))).rgb * k1
         + histLod(texcoord - mv * (2.0 + w / (1.0 - w))).rgb * (w - k1);
}
#endif

#ifdef AB_NODITHER   // 效能探測：不抖動（記憶體壓縮得好不好）
#define DITHER 0.0
#else
#define DITHER ((ign(gl_FragCoord.xy) - 0.5) / 255.0)
#endif

vec3 toYCoCg(vec3 c) { return vec3(0.25 * c.r + 0.5 * c.g + 0.25 * c.b, 0.5 * c.r - 0.5 * c.b, -0.25 * c.r + 0.5 * c.g - 0.25 * c.b); }
vec3 fromYCoCg(vec3 c) { return vec3(c.x + c.y - c.z, c.x + c.z, c.x - c.y - c.z); }

// Catmull-Rom 取歷史（5 次雙線性取樣，比單純雙線性銳利，連續幾幀下來不會越來越糊）
vec3 historyCatmullRom(vec2 uv) {
#ifdef TAA_BILINEAR   // 效能剖析：只取一次
    return histLod(uv).rgb;
#endif
    vec2 pos = uv * rf_output.xy;
    vec2 c = floor(pos - 0.5) + 0.5;
    vec2 f = pos - c;
    vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
    vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
    vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
    vec2 w3 = f * f * (-0.5 + 0.5 * f);
    vec2 w12 = w1 + w2;
    vec2 inv = rf_output.zw;   // 1/寬、1/高（Java 算好）：除法在這張卡上要走特殊函數單元，換成乘法
    vec2 tc0 = (c - 1.0) * inv, tc3 = (c + 2.0) * inv, tc12 = (c + w2 / w12) * inv;
    vec3 r = histLod(vec2(tc12.x, tc0.y)).rgb * (w12.x * w0.y)
           + histLod(vec2(tc0.x, tc12.y)).rgb * (w0.x * w12.y)
           + histLod(tc12).rgb * (w12.x * w12.y)
           + histLod(vec2(tc3.x, tc12.y)).rgb * (w3.x * w12.y)
           + histLod(vec2(tc12.x, tc3.y)).rgb * (w12.x * w3.y);
    float wsum = w12.x * w0.y + w0.x * w12.y + w12.x * w12.y + w3.x * w12.y + w12.x * w3.y;
    return clamp(r / wsum, vec3(0.0), vec3(1.0));
}

vec3 historyBilinear(vec2 uv) { return histLod(uv).rgb; }

// 把歷史朝範圍中心拉回範圍內（不是逐軸夾，顏色不會偏）。invExtent：範圍半寬的倒數（直接由變異數的 inversesqrt 得到，
// 不必先開根號再除——開根號、除法都要走特殊函數單元，這個 pass 就卡在那裡）
vec3 clipToBox(vec3 h, vec3 center, vec3 invExtent) {
    vec3 d = h - center;
    vec3 u = abs(d * invExtent);
    float m = max(u.x, max(u.y, u.z));
    return m > 1.0 ? center + d / m : h;
}

// Lanczos2 的近似（FSR2：輸入是距離的平方，兩個像素外為 0；1 附近之後是負的旁瓣）
float lanczos2Sq(float x) {
    x = min(x, 4.0);
    float a = 0.4 * x - 1.0, b = 0.25 * x - 1.0;
    return (1.5625 * a * a - 0.5625) * (b * b);
}

void main() {
    // 這個輸出像素對到世界畫面（內部解析度、這一幀有抖動）的哪個取樣：世界被偏移了 jitter，
    // 所以輸出位置 uv 的東西出現在 uv + jitter / 2；取最近的那個取樣，並記下它離輸出像素中心多遠
    vec2 lowSize = vec2(viewWidth, viewHeight);
    vec2 invLow = rf_screen.zw;   // 1/寬、1/高（Java 算好）
    vec2 lowPos = (texcoord + rf_jitter.xy * 0.5) * lowSize - 0.5;
    // 用 texelFetch（不經過取樣器）。2026-12-01 試過浮點定址 + textureLodOffset（省掉整數浮點轉換）：同一場 A/B 反而
    // 慢 0.016 ms——走取樣器的過濾路徑比 texelFetch 貴，轉換省下的不夠補
    ivec2 maxPx = ivec2(lowSize) - 1;
    ivec2 px = clamp(ivec2(floor(lowPos + 0.5)), ivec2(0), maxPx);
    vec2 pxf = vec2(px);
    vec3 cur = texelFetch(RealScene, px, 0).rgb;
#ifdef REAL_RATE
    if (gl_ShadingRateEXT != 0) {
        // 整格天空、或非常平的一格（rate.fsh）：一次著色 2x2 個像素。顏色平滑，鄰域就是自己上下幾個百分點；歷史夾進那個範圍
        // （不會留殘影），一次雙線性就好
        float cd = texelFetch(RealDepth, px, 0).r;
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
        vec4 sc = rf_reproject * vec4(texcoord * 2.0 - 1.0, cd, 1.0);
#else
        vec4 sc = rf_reproject * vec4(texcoord * 2.0 - 1.0, cd * 2.0 - 1.0, 1.0);
#endif
        vec2 su = sc.w > 1e-7 ? sc.xy / sc.w * 0.5 + 0.5 : vec2(-1.0);
        vec3 res = cur;
        if (rf_jitter.w < 0.5 && all(greaterThan(su, vec2(0.0))) && all(lessThan(su, vec2(1.0)))) {
            // 天空（反轉深度 = 0）放寬；其他平的格子（霧裡、水裡、雪地、平滑的水面）收緊：移動的東西不會在平的地方拖出殘影
            vec3 eps = cd > 0.0 ? cur * 0.04 + 0.006 : cur * 0.10 + 0.015;
            res = mix(clamp(histLod(su).rgb, cur - eps, cur + eps), cur, 0.12);
        }
        outHistory = vec4(res, 1.0);
#if defined MOTION_FIR && !defined TAA_NO_SHOW
        if (sc.w > 1e-7) res = motionFir(res, su);
#endif
#ifdef MOTION_BLUR
        res = mix(res, texelFetch(RealBlurPrev, blurPx(), 0).rgb, rf_planes.w);
        outBlur = vec4(res, 1.0);
#endif
#ifdef TAA_NO_SHOW
        outFinal = vec4(0.0);
#else
        outFinal = vec4(res + DITHER, 1.0);
#endif
        return;
    }
#endif

    // 最近的深度（反轉深度：取最大）：一次 gather 拿這個像素和右、上、右上三個鄰居。重投影用最近的點，
    // 物體邊緣才不會拖出背景的殘影
#ifdef AB_TAADEPTH   // 效能 A/B：以前（每個像素都讀深度）
    vec4 dq = textureGather(RealDepth, (pxf + 1.0) * invLow, 0);
    float closest = max(max(dq.x, dq.y), max(dq.z, dq.w));
#else
    // 鏡頭的位置這一幀沒動（只轉頭、或完全靜止：Java 設 rf_sched2.z = 1）：純旋轉的重投影和深度無關（針孔相機：同一條視線
    // 轉過去還是同一條，抖動只是移動主點），深度隨便給（0 = 無限遠）就好，這次 gather 省掉
    float closest = 0.0;
    if (rf_sched2.z < 0.5) {
        vec4 dq = textureGather(RealDepth, (pxf + 1.0) * invLow, 0);
        closest = max(max(dq.x, dq.y), max(dq.z, dq.w));
    }
#endif
    // （2026-12-02 試過：白天的天空像素走一條省九次取樣的快速路徑——整個 pass 反而慢 0.007 ms，多出來的程式碼拖慢主要的那條路）
    // 鄰域（中心與上下左右，十字形）：顏色的平均與標準差
    vec3 curC = toYCoCg(cur);
#ifdef TAA_QUAD
    // 原生解析度（渲染比例 1，Real 換這個版本）：輸出像素就是內部像素，一個 2x2 quad 的四個像素正好取到四個相鄰的取樣。
    // 十字鄰域裡和自己同一個 quad 的左右、上下鄰居，用導數直接拿它取到的值（dFdxFine = 右邊的值 − 左邊的值，
    // GPU 在 quad 裡交換，不經過取樣單元），只有 quad 外面的那一邊才取樣：5 次變 3 次（這個 pass 卡在取樣單元）。
    // 鄰居在畫面上的哪一邊不重要（平均與變異數不分方向）；取樣座標往哪邊走一格也用導數問（畫面的 y 和貼圖的列方向相反）
    // 導數要在所有像素都會走到的地方算：這段在任何分支之前
    ivec2 q = ivec2(gl_FragCoord.xy) & 1;
    float sx = q.x == 0 ? 1.0 : -1.0, sy = q.y == 0 ? 1.0 : -1.0;   // 同一個 quad 的鄰居在右（+）還是左（−）、下還是上
    vec3 cE = curC + sx * dFdxFine(curC);
    vec3 cN = curC + sy * dFdyFine(curC);
    ivec2 stepPx = ivec2(round(vec2(dFdxFine(pxf.x), dFdyFine(pxf.y))));   // 往右、往下一個像素，取樣座標走幾格（±1）
    vec3 cW = toYCoCg(texelFetch(RealScene, clamp(px - ivec2(int(sx) * stepPx.x, 0), ivec2(0), maxPx), 0).rgb);
    vec3 cS = toYCoCg(texelFetch(RealScene, clamp(px - ivec2(0, int(sy) * stepPx.y), ivec2(0), maxPx), 0).rgb);
#else
    vec2 offOut = (pxf - lowPos) * invLow * rf_output.xy;   // 取樣與輸出像素中心的距離（輸出像素）
    float sampleWeight = exp(-2.0 * dot(offOut, offOut));
    // （2026-12-02 試過：R、G、B 各一次 gather 取最近的四個（5 次取樣變 3 次）——慢 0.026 ms：gather 一次回傳四個浮點數，比 texelFetch 貴。
    // 也試過：一個 2x2 quad 的四個輸出像素各取兩個、再用細導數交換成八個——取樣 5 次變 2 次，整個 pass 反而慢 0.039 ms：
    // 單點 texelFetch 很便宜，十幾個 vec3 的導數交換比較貴）
    vec3 cN = toYCoCg(texelFetch(RealScene, clamp(px + ivec2(0, 1), ivec2(0), maxPx), 0).rgb);
    vec3 cS = toYCoCg(texelFetch(RealScene, clamp(px - ivec2(0, 1), ivec2(0), maxPx), 0).rgb);
    vec3 cE = toYCoCg(texelFetch(RealScene, clamp(px + ivec2(1, 0), ivec2(0), maxPx), 0).rgb);
    vec3 cW = toYCoCg(texelFetch(RealScene, clamp(px - ivec2(1, 0), ivec2(0), maxPx), 0).rgb);
#endif
    vec3 mean = (curC + cN + cS + cE + cW) * 0.2;
    vec3 variance = max((curC * curC + cN * cN + cS * cS + cE * cE + cW * cW) * 0.2 - mean * mean, vec3(1e-10));
    vec3 curRec = curC;   // 這一幀對這個輸出像素的估計（放大時重建，原生解析度就是取樣本身）
#if !defined TAA_QUAD && defined AB_LANCZOS
    // 2026-12-04 FSR2 式的重建（選用：A/B 的 AB_LANCZOS 打開）：以前這一幀只用最近的一個取樣（移動時是 1.4–1.7 倍大的方塊），
    // 五個十字取樣各依離輸出像素中心的距離（輸出像素為單位）用 Lanczos2 加權——負的旁瓣讓放大後更銳——結果夾回鄰域的最小最大值
    // （不振鈴）。同一場 A/B（4K、比例 0.697、橫搖）：TAA pass +0.017 ms、648 vs 655 fps，靜止的畫面看不出差別（歷史收斂後
    // 重建的差異很小），好處只在移動中——FPS 優先，預設關；之後做動態解析度（比例更低）時再開
    if (rf_output.x > viewWidth + 0.5) {
        vec2 kO = rf_output.xy * invLow;   // 一個內部像素是幾個輸出像素
        vec2 oN = offOut + vec2(0.0, kO.y), oS = offOut - vec2(0.0, kO.y), oE = offOut + vec2(kO.x, 0.0), oW = offOut - vec2(kO.x, 0.0);
        float w0 = lanczos2Sq(dot(offOut, offOut)), wN = lanczos2Sq(dot(oN, oN)), wS = lanczos2Sq(dot(oS, oS));
        float wE = lanczos2Sq(dot(oE, oE)), wW = lanczos2Sq(dot(oW, oW));
        float wSum = w0 + wN + wS + wE + wW;
        if (wSum > 1e-3) {
            vec3 bMin = min(curC, min(min(cN, cS), min(cE, cW))), bMax = max(curC, max(max(cN, cS), max(cE, cW)));
            curRec = clamp((curC * w0 + cN * wN + cS * wS + cE * wE + cW * wW) / wSum, bMin, bMax);
        }
    }
#endif
    float lumLo = min(curC.x, min(min(cN.x, cS.x), min(cE.x, cW.x))), lumHi = max(curC.x, max(max(cN.x, cS.x), max(cE.x, cW.x)));
    vec3 invBox = inversesqrt(variance) * (1.0 / 1.25);   // 範圍 = 1.25 個標準差，存它的倒數

    // 重投影：這個點在上一幀的畫面位置。Java 把「這一幀裁切座標 → 上一幀裁切座標」（含相機位移）合成一個矩陣，
    // 這裡一次乘法就好（以前是反投影、轉回世界、再投影三次）
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    float ndcZ = closest;
#else
    float ndcZ = closest * 2.0 - 1.0;
#endif
    vec4 c = rf_reproject * vec4(texcoord * 2.0 - 1.0, ndcZ, 1.0);
    vec2 prevUv = c.w > 1e-7 ? c.xy / c.w * 0.5 + 0.5 : vec2(-1.0);
    bool valid = all(greaterThan(prevUv, vec2(0.0))) && all(lessThan(prevUv, vec2(1.0)));
    vec3 resolved = fromYCoCg(curRec);   // 歷史失效（剛開始、換世界、瞬移：rf_jitter.w）或拿不到時只用這一幀
    vec3 shown = resolved;               // 顯示用的（銳化過；歷史不銳化，不會一幀一幀越疊越銳）
    if (valid && rf_jitter.w < 0.5) {
        // 鏡頭動得快時多相信這一幀（模糊比殘影少）；靜止時累積更多幀。
        // 內部解析度比輸出低時，這一幀的取樣離輸出像素越遠，越不能代表它（權重小）
        float motionPx = length((prevUv - texcoord) * rf_output.xy);
        // 歷史怎麼取（這個 pass 卡在取樣單元：同一場 A/B，Catmull-Rom 的 5 次換成 1 次，0.376 → 0.294 ms）：
        //  - 鏡頭沒動（不到百分之一個像素）：取樣點就在像素中心，雙線性剛好就是那個像素，和 Catmull-Rom 一樣
        //  - 動得快（每秒超過 800 個輸出像素，或一幀超過 4 個像素）：歷史的權重本來就小；而且 239 Hz 的螢幕上眼睛跟著看時，
        //    本來就有 3 個像素以上的殘留模糊（sample-and-hold），雙線性多出來不到一個像素的柔化看不出來
        //  - 其餘（慢慢轉、微動）：Catmull-Rom，連續幾幀下來不會越來越糊
        //  - 鄰域很平（三個軸的變異數都小於 4e-6：1.25 個標準差的盒子比顯示的半格還窄）：歷史反正會被夾進這個盒子，
        //    Catmull-Rom 的銳利留不下來——天空、雲、直射光下貼圖像素的內部大多是這種
        bool flatNb = max(variance.x, max(variance.y, variance.z)) < 4e-6;
        bool cheap = flatNb || motionPx < 0.01 || motionPx > 4.0 || motionPx > 800.0 * frameTime;
        vec3 histRaw = cheap ? historyBilinear(prevUv) : historyCatmullRom(prevUv);
        vec3 hist = clipToBox(toYCoCg(histRaw), mean, invBox);
        // Catmull-Rom 的負權重會在星星、亮點旁邊挖出一圈暗的：不比這一幀鄰域最暗的還暗
        hist.x = max(hist.x, lumLo);
        float alpha = mix(0.1, 0.35, clamp(motionPx / 12.0, 0.0, 1.0));
#ifndef TAA_QUAD   // 原生解析度的版本：取樣就在像素中心，不必依距離調權重
        if (rf_output.x > viewWidth + 0.5) alpha = clamp(alpha * sampleWeight * 1.6, 0.04, 0.6);
#endif
        vec3 resC = mix(hist, curRec, alpha);
        resolved = clamp(fromYCoCg(resC), vec3(0.0), vec3(1.0));
        shown = resolved;
#if !defined AB_NOSHARP && !(defined TAA_NO_SHOW && !defined MOTION_BLUR)   // 不顯示的幀：銳化只為顯示（動態模糊的緩衝要它）
        // 放大後的畫面偏軟：亮度離十字鄰域的平均越遠就推得更遠一點（反遮罩），但不超過鄰域最亮、最暗的值（不會有光暈、
        // 振鈴）；明暗差大的邊緣本來就清楚，少推一點。鄰域本來就取好了，不必多取樣
        float lo = lumLo, hi = lumHi;
#ifdef TAA_QUAD
        float k = 0.22;
#else
        float k = 0.45;
#endif
        float y = resC.x + (resC.x - mean.x) * k * (1.0 - smoothstep(0.12, 0.5, hi - lo));
        resC.x = clamp(y, min(lo, resC.x), max(hi, resC.x));
        shown = clamp(fromYCoCg(resC), vec3(0.0), vec3(1.0));
#endif
    }
    outHistory = vec4(resolved, 1.0);
    resolved = shown;
#if defined MOTION_FIR && !defined TAA_NO_SHOW
    if (valid) resolved = motionFir(resolved, prevUv);
#endif
#ifdef MOTION_BLUR
    // 權重 w = 模組的強度^(這一幀秒數 × 60)（Java 算好放在 rf_planes.w；剛開始、瞬移時是 0）
    resolved = mix(resolved, texelFetch(RealBlurPrev, blurPx(), 0).rgb, rf_planes.w);
    outBlur = vec4(resolved, 1.0);
#endif
    // 主畫面是 8 位元：抖動一下，天空的漸層才不會出現色階
#ifdef TAA_NO_SHOW
    // 不會 present 的幀（HudSkip）：主畫面的寫入遮罩是 0（Real 換這個雙胞胎管線），只更新歷史（和動態模糊的緩衝）
    outFinal = vec4(0.0);
#else
    outFinal = vec4(resolved + DITHER, 1.0);
#endif
}
