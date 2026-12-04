#version 460
// S1mp1e Real — 畫面光照緩衝（半解析度、在不透明的東西畫完之後算；下一幀的地形在畫面同一個位置讀它，見 terrain.fsh 的 screenLight）：
//   r 環境光遮蔽（GTAO，Jimenez 2016「Practical Realtime Strategies for Accurate Indirect Occlusion」）
//   g 視角空間的距離（讀的人拿來檢查是不是同一個表面）
//   b 方向光的乘數：地面的雲影（cloud_shadow.glsl）× 螢幕空間的陽光陰影（screenShadow：陰影距離外的遠景長影），時間累積過
//   a 世界尺度的天空可見度（worldSkyVis：樹冠、山壁、屋頂擋掉多少天空；頂面高度圖 RealHeightMap）
// 地形一次取樣拿到四個值，不必為了 b、a 多取樣。
// GTAO：每個像素取一個切面（方向每幀旋轉），沿切面往兩邊在深度上找最高的「地平線」，用投影到切面上的法線解析地積分出
// 那個切面裡天空看得到多少。只用深度（法線由相鄰像素的位置重建），沒有 G-buffer。每幀一個切面、和上一幀的結果做時間累積
// （重投影 + 深度檢查）。只壓暗天空光、反彈光與一部分方塊光——直射的陽光有自己的陰影。環境光遮蔽的設定關著時
// （rf_noise.w = 0）不算 r。
// 輸入 RealOpaque：半解析度的不透明畫面（a = 2x2 裡最近的反轉深度；含實體）；RealAO：上一幀的結果（歷史）。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#include <liquidglass:real/cloud_shadow.glsl>
#include <liquidglass:real/terrain_shadow.glsl>
#ifndef NETHER
#include <liquidglass:real/shadows.glsl>
#endif

uniform sampler2D RealOpaque;
uniform sampler2D RealAO;
uniform sampler2D RealGI;       // 上一幀的反彈光（歷史，輸出 1 的另一張）
layout(location = 1) out vec4 outGI;   // 反彈光的照度係數（shadows.glsl 的 bounceLight；地形再乘方向光的顏色）
uniform sampler2D RealHeight;   // 相機周圍的頂面高度（7 x 7 格平均；RealHeightMap，世界座標 & 255，重複取樣）；g 上面是樹葉的比例
float g_canopy = 0.0;           // worldSkyVis 順便算：頭上的天空有多少是被樹葉擋住的

// 世界尺度的天空可見度（Assassin's Creed 的 World AO）：這一點周圍（7 x 7 格平均）的頂面比它高多少——高出 8 格以上，
// 大半片天空被樹冠、山壁、屋頂擋住（原版的天空光照等級穿過樹葉只降一兩級）。沿法線往外推 2 格再查，牆面才不會被
// 自己那一欄擋住；圖只涵蓋相機周圍 ±128 格，100–120 格之間淡出；最多擋八成（葉縫、側面還有天光）
float worldSkyVis(vec3 P, vec3 N) {
    if (rf_world.x < 0.5) return 1.0;
    vec3 pp = viewToPlayer(P);
    vec3 nw = viewDirToWorld(N);
    vec2 xz = pp.xz + nw.xz * 2.0 + cameraPosition.xz;
    vec2 top = textureLod(RealHeight, xz * (1.0 / 256.0), 0.0).rg;
    float occ = saturate((top.r - (pp.y + cameraPosition.y) - 1.0) * 0.125);
    occ *= 1.0 - smoothstep(100.0, 120.0, length(pp.xz));
    g_canopy = 0.8 * occ * top.g;
    return 1.0 - 0.8 * occ;
}

// ---------------------------------------------------------------- 方塊光陰影
// RealLightVolume 的方向貼圖（RGBA8，鏡頭周圍 96 x 64 x 96 格排成 8 x 8 層）：r 第 7 位 = 這格完全擋光（自己發光的不算）、低 5 位 =
// 到「照到這格最亮的光源」的位移 x + 16，g、b 低 5 位 = 位移 y、z + 16（g 第 7 位 = 這格是整格實心的光源），a = 這格的光照等級 × 16
// + 那個光源的亮度。輸出 1 的 a = 方塊光的乘數：看得到那個光源 = 1；被擋住 = 只剩繞過來、反彈過來的光。
// Photonics、Rethinking Voxels 那類光影的作法（體素光線追蹤），簡化成只追最亮的那一個光源、在這個半解析度的 pass 裡追、時間累積
uniform sampler2D RealLightDir;

ivec4 lightDirAt(ivec3 c) {
    return ivec4(texelFetch(RealLightDir, ivec2((c.y & 7) * 96 + c.x, (c.y >> 3) * 96 + c.z), 0) * 255.0 + 0.5);
}

// 從 start 往 target 走（格座標，3D DDA：Amanatides & Woo），經過的格子（不含起點那格）有完全擋光的方塊 → 0；走到光源那格 → 1
float blockRay(vec3 start, vec3 target, ivec3 lc) {
    vec3 d = target - start;
    ivec3 c = ivec3(floor(start));
    ivec3 s = ivec3(d.x > 0.0 ? 1 : -1, d.y > 0.0 ? 1 : -1, d.z > 0.0 ? 1 : -1);
    vec3 tDelta = 1.0 / max(abs(d), vec3(1e-5));
    vec3 fr = start - vec3(c);
    vec3 tMax = vec3(d.x > 0.0 ? 1.0 - fr.x : fr.x, d.y > 0.0 ? 1.0 - fr.y : fr.y, d.z > 0.0 ? 1.0 - fr.z : fr.z) * tDelta;
    for (int i = 0; i < 40; i++) {
        float t;
        if (tMax.x < tMax.y && tMax.x < tMax.z) { c.x += s.x; t = tMax.x; tMax.x += tDelta.x; }
        else if (tMax.y < tMax.z) { c.y += s.y; t = tMax.y; tMax.y += tDelta.y; }
        else { c.z += s.z; t = tMax.z; tMax.z += tDelta.z; }
        if (t >= 1.0 || c == lc) return 1.0;
        if (any(lessThan(c, ivec3(0))) || any(greaterThanEqual(c, ivec3(96, 64, 96)))) return 1.0;
        if ((lightDirAt(c).r & 128) != 0) return 0.0;
    }
    return 1.0;
}

// 這一點的方塊光乘數（P、N 視角空間；noise、noise2：每像素每幀的雜訊，光源在它那一格裡抖動 → 軟影子，時間累積抹平）
#if defined REAL_VK && !defined AB_DIAMONDLIGHT
// 圓形的衰減（RealLightVolume.computeRound：直線距離換算的亮度 ÷ 原版菱形光照等級的亮度，1..3 倍）：火把、燈籠照在地上、牆上的光是
// 圓的，不是菱形。貼圖是 8 x 8 個 y 層並排的圖集：一層裡線性內插（夾在自己那一格裡，不讀到隔壁層），兩層之間自己內插。
// q：方塊光資料範圍裡的座標（格）。AB_DIAMONDLIGHT = 以前
uniform sampler2D RealLightRound;
float roundSlice(int y, vec2 xz) {
    if (y < 0 || y > 63) return 0.0;
    return textureLod(RealLightRound, (vec2(float((y & 7) * 96), float((y >> 3) * 96)) + xz) * (1.0 / 768.0), 0.0).r;
}
float roundRatio(vec3 q) {
    vec2 xz = clamp(q.xz, vec2(0.5), vec2(95.5));
    float cy = q.y - 0.5, y0 = floor(cy);
    int iy = int(y0);
    return 1.0 + 2.0 * mix(roundSlice(iy, xz), roundSlice(iy + 1, xz), cy - y0);
}
#endif
float blockShadow(vec3 P, vec3 N, float noise, float noise2) {
#ifdef AB_NOBLOCKSH   // 畫面 A/B
    return 1.0;
#endif
    vec3 pp = viewToPlayer(P);
    vec3 nw = viewDirToWorld(N);
    vec3 sp = pp + rf_lightVol.xyz + nw * 0.5;   // 表面前面半格（原版的光照等級是那一格空氣的）
    ivec3 c = ivec3(floor(sp));
    if (any(lessThan(c, ivec3(0))) || any(greaterThanEqual(c, ivec3(96, 64, 96)))) return 1.0;
    ivec4 dd = lightDirAt(c);
    int E = dd.a & 15;
    if ((dd.a >> 4) < 1 || E < 1) return 1.0;
    ivec3 lc = c + ivec3(dd.r & 31, dd.g & 31, dd.b) - 16;
    vec3 lp = vec3(lc) + 0.5;
    // （試過「圓形的衰減」：照直線距離 ÷ 曼哈頓距離算的亮度比放大方塊光。但每格只知道最亮的那一個光源，兩個光源的勢力範圍
    // 交界處倍率突然跳（1.0 → 1.8），地板上出現沿著方塊邊界的階梯狀明暗——拿掉了，只留陰影）
    // 陰影：從表面前面一點朝光源走，表面自己那格不算。終點是光源上離起點最近的點（每幀在光源上抖動 → 軟影子）：
    //   完全不透光的光源（螢石、海燈籠、埋在地板裡的岩漿塊）從露出來的那一面發光——朝它的中心走會先穿過旁邊的方塊，
    //   所以終點放在整格的表面上、再往外推一點；火把、燈籠這種小光源是格子中央一小塊（影子比較銳利）
    vec3 jit = (vec3(noise, noise2, fract(noise * 7.13 + noise2 * 3.71)) - 0.5) * 0.7;
    vec3 st = pp + rf_lightVol.xyz + nw * 0.08;
    bool inVol = all(greaterThanEqual(lc, ivec3(0))) && all(lessThan(lc, ivec3(96, 64, 96)));
    bool solidSrc = inVol && (lightDirAt(lc).g & 128) != 0;   // 整格實心的光源（RealLightVolume：g 的第 7 位）
    float hs = solidSrc ? 0.48 : 0.15;
    vec3 cp = clamp(st + jit, lp - hs, lp + hs);
    vec3 away = st - cp;
    vec3 tgt = solidSrc ? cp + away * (0.06 / max(length(away), 0.06)) : cp;
    float vis = blockRay(st, tgt, lc);
    // 被擋住：只剩繞過來、反彈過來的光（和別的比較暗的光源照過來的；每格只追最亮的那一個，留四成）
#if defined REAL_VK && !defined AB_DIAMONDLIGHT
    // 圓形的衰減：表面前面半格那一點的倍率；36–44 格淡回 1（44 格外不算方塊光陰影，形狀不能在那裡突然變）
    float rr = mix(roundRatio(sp), 1.0, smoothstep(36.0, 44.0, length(pp)));
    return (vis > 0.5 ? 1.0 : 0.4) * rr;
#else
    return vis > 0.5 ? 1.0 : 0.4;
#endif
}

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outAO;

const float AO_RADIUS = 1.6;   // 找遮擋物的半徑（格）
const int AO_STEPS = 4;        // 每一邊走幾步

vec3 viewAt(ivec2 px, ivec2 size) {
    px = clamp(px, ivec2(0), size - 1);
    float d = texelFetch(RealOpaque, px, 0).a;
    return screenToView((vec2(px) + 0.5) / vec2(size), max(d, 1e-7));
}

// 深度貼圖的值 → 視角空間的 z（負的）：只用投影反矩陣的 z、w 兩列（沒有抖動的對稱投影，x、y 不影響），一個除法
float viewZOf(float dev) {
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    float z = dev;
#else
    float z = dev * 2.0 - 1.0;
#endif
    return (gbufferProjectionInverse[2][2] * z + gbufferProjectionInverse[3][2])
         / (gbufferProjectionInverse[2][3] * z + gbufferProjectionInverse[3][3]);
}

// 螢幕空間的陽光陰影（Bend Studio 在 Days Gone 的作法；步長幾何倍增照 Photon 的 ssrt.glsl）：從這一點往光源走幾步，
// 碰到比光線更靠近鏡頭、又不太厚的東西就是被擋住。補上陰影貼圖沒有的：
//   近（陰影距離八成以內）：2.5 格內——實體的影子（陰影貼圖只畫地形）、貼地的接觸陰影（陰影貼圖有法線偏移、每幾幀才更新）
//   遠：最長 160 格——陰影距離（96 格）外的遠山、樹林在夕陽下投的長影
// 走出畫面就當成照得到（畫面外的遮擋物看不到）。noise：每個像素、每幀錯開的起點
float screenShadow(vec3 P, vec3 N, float dist, ivec2 size, float noise) {
#ifdef AB_NOSSSHADOW   // 效能 A/B
    return 1.0;
#endif
    // 近的（陰影距離八成以內）先關掉：2026-12-01 截圖裡每一叢草都在地上投出幾乎全黑的斑塊（半解析度深度取 2x2 裡最近的、
    // 草葉被加粗；遮擋判斷是全有全無，草叢那種稀疏的半影變成實心的黑影）。那個範圍裡地形的影子陰影貼圖已經有了；
    // 實體的影子要另外的方法（只畫實體的陰影層）
    bool farMode = dist > shadowDistance * 0.8;
    if (!farMode) return 1.0;
    vec3 Lv = mat3(gbufferModelView) * rf_lightDir.xyz;
    if (dot(N, Lv) <= 0.02) return 1.0;   // 背光面本來就沒有直射光
    float len = farMode ? min(dist * 0.6, rf_far.y > 0.5 ? 420.0 : 160.0) : 2.5;   // 有遠景地形時，遠山的影子拉得更長
    if (Lv.z > 0.0) len = min(len, (-P.z - 0.5) / Lv.z);   // 終點不能跑到鏡頭後面
    if (len <= 0.05) return 1.0;
    float tol = farMode ? max(4.0, dist * 0.04) : 1.0;     // 擋光的東西至少這麼厚（格）才算
    int steps = farMode ? 8 : 5;
    vec3 s0 = viewToScreen(P + N * (0.03 + dist * 0.003)), s1 = viewToScreen(P + Lv * len);
    float dt = farMode ? 1.0 / 255.0 : 1.0 / 31.0;          // 每一步加倍，總和剛好走到終點
    float t = dt * noise;
    for (int i = 0; i < steps; i++) {
        t += dt;
        dt *= 2.0;
        vec3 s = mix(s0, s1, min(t, 1.0));
        if (any(lessThan(s.xy, vec2(0.0))) || any(greaterThan(s.xy, vec2(1.0)))) break;
        float d = texelFetch(RealOpaque, ivec2(s.xy * vec2(size)), 0).a;
        if (d > s.z && !isSkyDepth(d) && viewZOf(d) - viewZOf(s.z) < tol) return 0.0;   // 反轉深度：越大越近
    }
    return 1.0;
}

void main() {
    ivec2 size = textureSize(RealOpaque, 0);
    ivec2 px = ivec2(gl_FragCoord.xy);
    float d = texelFetch(RealOpaque, px, 0).a;
    outGI = vec4(0.0, 0.0, 0.0, 1.0);   // a = 方塊光的乘數（1 = 照原版）
    if (isSkyDepth(d)) { outAO = vec4(1.0, 1e5, 1.0, 1.0); return; }
    vec2 uv = (vec2(px) + 0.5) / vec2(size);
    vec3 P = screenToView(uv, d);
    float dist = length(P);
    vec3 V = -P / dist;
    float skyVis = 1.0;

    // 這個點在上一幀畫面上的位置，以及那裡的歷史（深度對得上才算）
    vec4 c = rf_aoReproject * vec4(uv * 2.0 - 1.0,
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
                                 d,
#else
                                 d * 2.0 - 1.0,
#endif
                                 1.0);
    bool histOk = false;
    vec4 hist = vec4(1.0);
    vec3 histGI = vec3(0.0);
    float histBsh = 1.0;
    vec2 prevUv = vec2(0.5);
    if (rf_jitter.w < 0.5 && c.w > 1e-6) {
        prevUv = c.xy / c.w * 0.5 + 0.5;
        if (all(greaterThan(prevUv, vec2(0.0))) && all(lessThan(prevUv, vec2(1.0)))) {
            hist = textureLod(RealAO, prevUv, 0.0);
            histOk = abs(hist.g - dist) < 0.06 * dist + 0.15;
            vec4 hg = textureLod(RealGI, prevUv, 0.0);
            histGI = hg.rgb;
            histBsh = hg.a >= 0.0 && hg.a < 8.0 ? hg.a : 1.0;   // 壞值（NaN）不要傳下去
        }
    }
    // 8 x 8 一格的棋盤：每格隔一幀才重算一次（另一幀沿用重投影過來的歷史），成本減半；歷史拿不到的地方一律重算。
    // 格子要大：逐像素的棋盤會讓同一個 warp 裡一半提早結束、一半算完整，整個 warp 還是要等完整的那一半（實測反而更慢）
    // 兩幀一組換邊（frameCounter >> 1）：TAA 的抖動是 Halton 序列，偶數幀的 x 偏移都在像素左半、奇數幀都在右半——以前一組格子
    // 永遠只在偶數幀算、另一組只在奇數幀算，兩組看到的幾何差半個像素，斜看的牆面上兩組收斂到不同的值，留下固定的方格紋
    // （2026-12-01 白地板旁的綠牆截圖）。現在每一組格子偶數、奇數幀都會算到
    // 格子本身每 4 幀換一個位置（往右、往下錯開 0..7 格）：兩組格子的累積還是差一點點（新算的那一組比較「新」），格子固定時那一點差
    // 留成淡淡的方格紋；格線每次在不同的地方，TAA 把它抹平
    // rf_sched.y：每幀、隔幀算時是幀數，三幀一輪時是跑過幾次（奇偶幀照樣都輪得到）
    int aoc = int(rf_sched.y + 0.5);
    int ph = aoc >> 2;
    ivec2 tq = (px + ivec2((ph * 3) & 7, (ph * 5) & 7)) >> 3;
#ifdef AB_AO2   // 效能 / 畫面 A/B：以前兩幀一輪
    bool skipAo = ((tq.x + tq.y + (aoc >> 1)) & 1) != 0;
#else
    // 高幀率（200 fps 以上）時四個相位輪流：每格 4 x 2 幀才重算一次（500 fps 時 16 毫秒），遮蔽、反彈光本來就平滑，看不出來，成本再少一半。
    // 幀率低時維持兩個相位（不然 60 fps 要 130 毫秒才跟上）
    // 250 fps 以上：這個 pass 隔幀才跑（Real.beginLateTranslucent），跑的時候兩個相位輪流（每格 4 幀算一次，和四相位每幀跑一樣多）
    bool skipAo = frameTime < 0.004 ? ((tq.x + tq.y + (aoc >> 1)) & 1) != 0
                : frameTime < 0.005 ? ((((tq.x & 1) + (tq.y & 1) * 2) + (aoc >> 1)) & 3) != 0
                                    : ((tq.x + tq.y + (aoc >> 1)) & 1) != 0;
#endif
    if (histOk && skipAo) {
        outAO = vec4(hist.r, dist, hist.b, hist.a);
        outGI = vec4(dot(histGI, vec3(1.0)) < 60.0 ? histGI : vec3(0.0), histBsh);
        return;
    }

    // 法線：左右、上下各取比較近（深度差小）的那一邊，避開物體邊緣
    vec3 pl = viewAt(px - ivec2(1, 0), size), pr = viewAt(px + ivec2(1, 0), size);
    vec3 pd = viewAt(px - ivec2(0, 1), size), pu = viewAt(px + ivec2(0, 1), size);
    vec3 dx = abs(pr.z - P.z) < abs(P.z - pl.z) ? pr - P : P - pl;
    vec3 dy = abs(pu.z - P.z) < abs(P.z - pd.z) ? pu - P : P - pd;
    vec3 N = cross(dx, dy);
    N *= inversesqrt(max(dot(N, N), 1e-20));   // 兩邊重合（退化）時不是 NaN
    if (dot(N, V) < 0.0) N = -N;
    skyVis = worldSkyVis(P, N);

    // 切面：螢幕上的一個方向，每個像素、每幀不同（交錯梯度雜訊 + 黃金比例）
    float noise = fract(ign(gl_FragCoord.xy) + rf_noise.x);   // rf_noise：每幀的時間位移（Java 算好）
    float noise2 = fract(ign(gl_FragCoord.xy + 37.0) + rf_noise.y);

    // 方向光的乘數 = 地面的雲影（一次取樣）× 螢幕空間的陽光陰影，時間累積（每次重算佔三成：半影變軟、雜訊被抹平；
    // 雲飄得慢，跟著累積也看不出來）。地形不必自己查雲影圖（那段程式碼放在地形裡會讓它變慢）
    vec3 playerP = viewToPlayer(P);
    float ss = cloudShadowFar(playerP) * terrainShadowAt(playerP);
    if (ss > 0.01) ss *= screenShadow(P, N, dist, size, noise2);
    // 新的結果佔多少：照這一格隔多久重算一次（高幀率時每 6 幀、低幀率時每 2 幀），時間常數約 45 / 60 毫秒。以前固定 0.45：
    // 三幀一輪之後只剩兩三個樣本在平均，背光的白牆上看得到反彈光的斑點
    float aoBlend = 1.0 - exp(-rf_sched2.x * (1.0 / 0.045)), aoMix = 1.0 - exp(-rf_sched2.x * (1.0 / 0.06));
    float shadowOut = clamp(histOk ? mix(hist.b, ss, aoBlend) : ss, 0.0, 1.0);   // 夾住：歷史裡萬一有 NaN 會一直傳下去

    // 方塊光陰影 + 圓形的衰減（RealLightVolume 的方向貼圖；鏡頭 44 格內、有光源時）：光源位置每次抖動，時間常數 80 毫秒
    // 每一格重算時是連續兩次（偶數、奇數）：體素光線只在偶數那次追（追一條光線要走十幾格、每格一次相依的取樣，是夜裡這個 pass
    // 最貴的部分），奇數那次沿用歷史；方塊光的影子只在方塊改變時才變，時間常數照實際隔的時間算（AB_BSHEVERY = 以前每次都追）
    float bsh = 1.0, bshOut = histBsh;
#ifdef AB_BSHEVERY
    bool bshNow = true;
#else
    bool bshNow = !histOk || (aoc & 1) == 0;
#endif
    if (bshNow) {
        if (rf_camFrac.w > 0.5 && dist < 44.0) bsh = blockShadow(P, N, noise, noise2);
        bshOut = histOk ? mix(histBsh, bsh, 1.0 - exp(-rf_sched2.x * (1.0 / 0.08))) : bsh;
    }

    // 反彈光（反射陰影圖的一次反彈，shadows.glsl 的 bounceLight）：以前在地形每個背光、影子裡的片段各算一次（2 次取樣、
    // 三次矩陣乘向量、約 95 個運算；那段程式碼也拖慢整個地形著色器），現在半解析度、棋盤格隔幀算、時間累積，地形只讀一次。
    // 取樣圖樣每個像素、每幀旋轉（雜訊交給時間累積）；只在有陰影貼圖、陰影距離內
#ifndef NETHER
    vec3 gi = vec3(0.0);
#ifdef AB_NOGI   // 效能探測：不算反彈光
    if (false) {
#else
    if (rf_held.y > 0.5 && dist < shadowDistance * 0.85) {
#endif
        vec3 pw = viewToPlayer(P), nw = viewDirToWorld(N);
        // 被直射光照到五成五以上的地方，地形不用反彈光（terrain.fsh 的 giWeight = 0）：先用一次陰影查表（加上雲影、螢幕空間陰影）
        // 估計，照得到就不必算反彈光的兩次取樣——晴天大部分的像素是這種（不這樣做的話，這個 pass 比以前在地形裡逐像素算還貴）
        float nl = dot(nw, rf_lightDir.xyz);
        float litEst = nl > 0.0 ? shadowVisibilityFast(pw, nw) * ss * nl : 0.0;
        if (litEst < 0.6) {
            float phiGI = fract(noise + 0.5) * TAU;
            gi = bounceLightJ(pw, nw, rf_lightDir.xyz, vec2(cos(phiGI), sin(phiGI)), fract(noise2 * 7.0 + noise * 3.0));
        }
    }
#ifndef AB_NOCANOPY   // 畫面 A/B：樹冠底下沒有穿過樹葉的光
    // 樹冠底下：被樹葉擋住的那片天空換成穿過樹葉、在樹葉之間彈來彈去的光（一片葉子透過、反射的大多是綠光）。樹冠上面收到的是
    // 陽光加天空光（天空約陽光的四分之一）；單位和反彈光一樣（之後乘方向光的顏色）。朝上、朝側面的都收得到，朝下的少一半
    if (g_canopy > 0.0) gi += vec3(0.045, 0.085, 0.022) * (g_canopy * (max(rf_lightDir.y, 0.0) + 0.25) * (0.75 + 0.25 * viewDirToWorld(N).y));
#endif
    // 反彈光是一次兩個取樣的估計，雜訊大、變化慢：時間常數 200 毫秒
    // 歷史順便和旁邊一兩格（每次換方向）平均：一次次下來等於很寬的模糊（反彈光本來就是七格半徑的平均，糊一點看不出來），雜訊小得多
    if (histOk) {
        vec2 o = vec2(cos(noise2 * TAU), sin(noise2 * TAU)) * 1.6 / vec2(size);
        histGI = histGI * 0.5 + 0.25 * (textureLod(RealGI, prevUv + o, 0.0).rgb + textureLod(RealGI, prevUv - o, 0.0).rgb);
        if (!(dot(histGI, vec3(1.0)) < 60.0)) histGI = vec3(0.0);   // 壞值（NaN、無限大）會被模糊越擴越大：丟掉
    }
    if (!(dot(gi, vec3(1.0)) < 60.0)) gi = vec3(0.0);
    outGI = vec4(histOk ? mix(histGI, gi, 1.0 - exp(-rf_sched2.x * (1.0 / 0.2))) : gi, bshOut);
#else
    outGI = vec4(0.0, 0.0, 0.0, bshOut);
#endif

    if (rf_noise.w < 0.5) { outAO = vec4(1.0, dist, shadowOut, skyVis); return; }   // 環境光遮蔽關著

    float phi = noise * PI;
    vec2 dir = vec2(cos(phi), sin(phi));
    // 半徑換成像素：投影矩陣把視角空間的 y/z 乘上 P11 變成 NDC
    float radiusPx = AO_RADIUS * 0.5 * float(size.y) * abs(gbufferProjection[1][1]) / max(-P.z, 0.05);
    radiusPx = min(radiusPx, 48.0);
    if (radiusPx < 1.0) { outAO = vec4(1.0, dist, shadowOut, skyVis); return; }

    // 法線投影到切面上（切面包含視線 V 與螢幕方向 dir）；n = 投影後的法線和視線的夾角（往 +dir 那邊為正）
    vec3 dirV = vec3(dir, 0.0);
    vec3 ortho = normalize(dirV - dot(dirV, V) * V);
    vec3 axis = cross(dirV, V);
    vec3 projN = N - axis * dot(N, axis);
    float projLen = max(length(projN), 1e-4);
    float cosN = saturate(dot(projN / projLen, V));
    float n = sign(dot(projN, ortho)) * acos(cosN);

    // 兩邊的地平線（cos），從表面切線那麼低開始往上找；離得越遠的遮擋物越不算（淡回最低）
    float low[2] = float[2](cos(n + 0.5 * PI), cos(n - 0.5 * PI));
    float hc[2] = float[2](low[0], low[1]);
    for (int s = 0; s < 2; s++) {
        vec2 sd = s == 0 ? dir : -dir;
        for (int k = 0; k < AO_STEPS; k++) {
            float t = (float(k) + noise2) / float(AO_STEPS);
            vec2 off = sd * max(t * t * radiusPx, 1.0 + float(k));   // 靠近中心取得密一點
            ivec2 q = px + ivec2(round(off));
            if (any(lessThan(q, ivec2(0))) || any(greaterThanEqual(q, size))) break;
            float dq = texelFetch(RealOpaque, q, 0).a;
            if (isSkyDepth(dq)) continue;
            vec3 S = screenToView((vec2(q) + 0.5) / vec2(size), dq);
            vec3 v = S - P;
            float l2 = dot(v, v);
            float cosH = dot(v, V) * inversesqrt(max(l2, 1e-6));
            float falloff = saturate(1.0 - l2 / (AO_RADIUS * AO_RADIUS));
            hc[s] = max(hc[s], mix(low[s], cosH, falloff));
        }
    }

    float h0 = n + clamp(-acos(hc[1]) - n, -0.5 * PI, 0.5 * PI);   // -dir 那一邊
    float h1 = n + clamp(acos(hc[0]) - n, -0.5 * PI, 0.5 * PI);    // +dir 那一邊
    float sinN = sin(n);
    float vis = projLen * 0.25 * ((-cos(2.0 * h0 - n) + cosN + 2.0 * h0 * sinN) + (-cos(2.0 * h1 - n) + cosN + 2.0 * h1 * sinN));
    vis = saturate(vis);

    // 時間累積：和上一幀的結果混合（每次重算佔兩成）
    outAO = vec4(histOk ? mix(hist.r, vis, aoMix) : vis, dist, shadowOut, skyVis);
}
