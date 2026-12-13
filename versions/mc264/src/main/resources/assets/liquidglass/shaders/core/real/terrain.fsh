#version 460
#ifdef REAL_VRS
#extension GL_EXT_fragment_shading_rate : require
#endif
// S1mp1e Real — Sodium 地形的片段著色器：前向著色，每個片段在畫的當下就算完整光照，寫出 HDR 輻射亮度。
// 光照沿用光影包（lighting.glsl 的 shadeSurface：方向光、天空光、方塊光、閃電；光的單位是大氣頂端的太陽 = 100）。
// 方塊類別（RealBlockClass）：草花和樹葉透光、草花的法線朝上、發光方塊自己發光。
// 半透明的那一段（REAL_TRANSLUCENT，在主 pass 後面我們自己的 pass 裡畫）：
//   水：讀不透明的畫面與深度做折射、依水深的 Beer-Lambert 吸收與散射、菲涅耳反射天空、太陽的閃光；從水下看是斯涅爾窗
//   玻璃、冰：前向打光加菲涅耳反射，照透明度混合
#include <sodium:globals.glsl>
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#if !defined NETHER && !defined END
#include <liquidglass:real/atmosphere.glsl>
#endif
#include <liquidglass:real/lighting.glsl>
#include <liquidglass:real/light_volume.glsl>
#ifndef NETHER
#include <liquidglass:real/shadows.glsl>
#include <liquidglass:real/entity_shadow.glsl>
#endif
#include <liquidglass:real/wind.glsl>
#include <liquidglass:real/noise.glsl>
#include <liquidglass:real/water.glsl>
#include <liquidglass:real/lava.glsl>
#include <liquidglass:real/cloud_shadow.glsl>
#ifdef REAL_TRANSLUCENT
#include <liquidglass:real/terrain_shadow.glsl>
#include <liquidglass:real/water_far.glsl>
uniform sampler2D RealOpaque;        // 半透明的東西畫之前的畫面（半解析度；a = 深度）
uniform sampler2D RealOpaqueDepth;   // 同一張，最近點取樣（反射光線步進讀深度：不內插、在邊緣不會把前景和背景的深度平均掉）
#else
uniform sampler2D RealAO;            // 上一幀的畫面光照緩衝（gtao.fsh；r 環境光遮蔽、g 當時的距離、b 螢幕空間陰影、a 天空可見度）

// 這個點的畫面光照緩衝：讀上一幀在畫面同一個位置算好的結果，那時的距離對得上才算（剛露出來的地方、動的東西就不算）。
// 不重投影：這些都很平滑，幾百 fps 下一幀只轉不到一兩個半解析度像素；每個地形片段省下兩次 4x4 矩陣乘法
// （重投影版整體多花 0.066 ms）。rf_noise.z = 緩衝有效、rf_jitter.z = 環境光遮蔽的強度（0 = 關）。
// 回傳 (環境光遮蔽, 方向光的乘數, 天空可見度, 反彈光可以讀)
uniform sampler2D RealGI;            // 上一幀的反彈光（gtao.fsh 的輸出 1，半解析度；照度係數，再乘方向光的顏色）
vec4 screenLight(float d) {   // d：這個點到相機的距離
    if (rf_noise.z < 0.5) return vec4(1.0, 1.0, 1.0, 0.0);
    vec4 a = textureLod(RealAO, gl_FragCoord.xy * rf_screen.zw, 0.0);
    float diff = abs(a.g - d);
    bool sameSurf = diff < 0.06 * d + 0.25;   // （near 是 frame.glsl 的巨集：近平面）
    float ao = sameSurf ? mix(1.0, a.r, rf_jitter.z) : 1.0;
    // 雲影、遠景長影、天空可見度都很平滑：放寬一點（半解析度的距離取 2x2 裡最近的，斜看的遠方地形差得比較多，
    // 檢查太嚴的話雲影會變成一點一點的）
    return vec4(ao, diff < 0.25 * d + 1.0 ? a.ba : vec2(1.0), sameSurf ? 1.0 : 0.0);
}

uniform sampler2D RealOpaquePrev;    // 上一幀的不透明畫面（半解析度；a = 深度）：光滑表面、積水的反射

// 以這一幀相機為原點的位置 → 上一幀的畫面座標（uv、深度貼圖的值）
vec3 prevScreen(vec3 pp) {
    vec4 c = rf_prevVP * vec4(pp, 1.0);
    vec3 n = c.xyz / max(c.w, 1e-6);
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    return vec3(n.xy * 0.5 + 0.5, n.z);
#else
    return n * 0.5 + 0.5;
#endif
}
// 深度貼圖的值 → 視角 z（負的）：投影反矩陣的 z、w 兩列，一個除法（上一幀和這一幀的投影一樣）
float viewZOfDepth(float dev) {
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    float z = dev;
#else
    float z = dev * 2.0 - 1.0;
#endif
    return (gbufferProjectionInverse[2][2] * z + gbufferProjectionInverse[3][2])
         / (gbufferProjectionInverse[2][3] * z + gbufferProjectionInverse[3][3]);
}

// 光滑表面、積水的螢幕空間反射（Photon 的作法：讀上一幀）：不透明的地形畫的時候，這一幀的畫面還沒畫完，但上一幀的半解析度
// 副本還在（這一幀的副本在不透明的東西畫完之後才做）。沿反射方向在上一幀的畫面上走 8 步，第一次跑到某個表面後面時二分 3 次，
// 交點和光線夠近（在表面上，不是從前景後面穿過）就拿那裡的顏色——水坑倒映房子和樹、夜雨裡倒映火把、磨光的地板倒映牆。
// 回傳 rgb、a = 可信度（畫面邊緣、快走到盡頭時淡出；沒打到 0，照舊用天空）
vec4 prevSsr(vec3 pp, vec3 r, float jitter) {
#ifdef AB_NOPREVSSR
    return vec4(0.0);
#endif
    float len = 48.0;
    vec4 c0 = rf_prevVP * vec4(pp, 1.0), c1 = rf_prevVP * vec4(pp + r * len, 1.0);
    if (c0.w < 0.1) return vec4(0.0);
    if (c1.w < 0.1) {   // 終點跑到上一幀的鏡頭後面：截短到鏡頭前
        len *= (c0.w - 0.1) / max(c0.w - c1.w, 1e-4);
        if (len < 0.5) return vec4(0.0);
    }
    vec3 s0 = prevScreen(pp), s1 = prevScreen(pp + r * len);
    // 終點裁到畫面的邊界（走出畫面之後就沒有資料了）
    vec2 d = s1.xy - s0.xy;
    float tMax = 1.0;
    if (d.x > 1e-6) tMax = min(tMax, (1.0 - s0.x) / d.x); else if (d.x < -1e-6) tMax = min(tMax, -s0.x / d.x);
    if (d.y > 1e-6) tMax = min(tMax, (1.0 - s0.y) / d.y); else if (d.y < -1e-6) tMax = min(tMax, -s0.y / d.y);
    const int STEPS = 8;
    vec3 delta = (s1 - s0) * (max(tMax, 0.0) * (1.0 / float(STEPS)));
    vec3 p = s0 + delta * jitter;
    for (int i = 0; i < STEPS; i++) {
        p += delta;
        float sd = textureLod(RealOpaquePrev, p.xy, 0.0).a;
        if (sd > p.z && !isSkyDepth(sd)) {   // 反轉深度：場景比光線近 → 光線剛跑到它後面
            vec3 lo = p - delta, hi = p;
            for (int k = 0; k < 3; k++) {
                vec3 mid = (lo + hi) * 0.5;
                if (textureLod(RealOpaquePrev, mid.xy, 0.0).a > mid.z) hi = mid; else lo = mid;
            }
            vec4 hit = textureLod(RealOpaquePrev, hi.xy, 0.0);
            float rz = -viewZOfDepth(hi.z), sz = -viewZOfDepth(hit.a);
            if (rz - sz < max(1.0, rz * 0.05)) {
                vec2 e = min(hi.xy, 1.0 - hi.xy);
                float fade = smoothstep(0.0, 0.06, min(e.x, e.y)) * (1.0 - smoothstep(0.6, 1.0, float(i) * (1.0 / float(STEPS))));
                return vec4(hit.rgb, fade);
            }
        }
    }
    return vec4(0.0);
}
#endif

#ifdef REAL_BRICK
// 體素磚（bricks.Bricks、brick.vsh）：一個遠處區塊的盒子。片段著色器在盒子裡一格一格走（brickTrace），打到的那一格把
// 原本從頂點來的這些值（位置、顏色、光照、類別、貼圖）填好，後面照同一套打光；寫回真正的深度（比盒子的面遠：depth_less）
layout(location = 0) in vec3 b_Pos;        // 盒子表面（以相機為原點）
layout(location = 1) flat in uint b_Addr;  // 磚的資料從哪裡開始（RealBrickPool）
layout(location = 2) flat in vec3 b_Origin;   // 區塊原點（以相機為原點）
uniform usamplerBuffer RealBrickPool;
layout(depth_less) out float gl_FragDepth;
vec4 v_Color;
vec2 v_TexCoord;
vec2 v_Light;
vec3 v_Pos;
int v_Class;
vec2 v_TexFlat;
vec3 g_brickN;
// 視線方向與它在畫面上的導數：在 main 一開頭（還沒有任何像素被丟掉、所有像素走同一條路）算。視線方向是像素位置的連續函數，
// 不管相鄰像素打到哪一格都可靠；打到的平面上的貼圖導數由它解析地算（光線微分），不用 dFdx(位置)——相鄰像素打到不同的格子、
// 不同的面時位置會跳，導數暴增，選到太高的 mip：貼圖集裡相鄰的貼圖滲進來（草方塊側面變綠、樹葉變亮）
vec3 g_brickDir, g_brickDx, g_brickDy;
int g_brickFace;
uint g_brickRec, g_brickPe;
#else
layout(location = 0) in vec4 v_Color;
layout(location = 1) in vec2 v_TexCoord;
layout(location = 2) in vec2 v_Light;
layout(location = 3) in vec3 v_Pos;
layout(location = 4) flat in int v_Class;
#if !defined ALPHA_CUTOUT && !defined REAL_TRANSLUCENT
layout(location = 5) flat in vec2 v_TexFlat;   // 鋪貼圖的面：貼圖中央（帶頭頂點的；terrain.vsh）
#endif
#endif
#ifdef REAL_TRANSLUCENT
layout(location = 5) in vec3 v_WaterExt;    // 這片水的消光與散射（頂點著色器照生態域的水色算好，water_medium.glsl）
layout(location = 6) in vec3 v_WaterScat;
#endif

uniform sampler2D u_BlockTex;

#ifdef REAL_BRICK
uint brickWord(int i) { return texelFetch(RealBrickPool, i).r; }

// 磚的版面見 BrickBuilder.java：[0] 包圍盒、[5] 紀錄的起點、[8..135] 表層遮罩、[136..199] 前綴、[200..] 調色盤（每筆 4 個）
bool brickTrace() {
    int base = int(b_Addr);
    uint bb = brickWord(base);
    ivec3 lo = ivec3(int(bb & 15u), int((bb >> 4u) & 15u), int((bb >> 8u) & 15u));
    ivec3 hi = ivec3(int((bb >> 12u) & 15u), int((bb >> 16u) & 15u), int((bb >> 20u) & 15u));
    vec3 dir = g_brickDir;
    vec3 d = vec3(abs(dir.x) < 1e-6 ? 1e-6 : dir.x, abs(dir.y) < 1e-6 ? 1e-6 : dir.y, abs(dir.z) < 1e-6 ? 1e-6 : dir.z);
    vec3 inv = 1.0 / d;
    vec3 o = -b_Origin;   // 相機（磚的座標，格）
    vec3 t0 = (vec3(lo) - o) * inv, t1 = (vec3(hi) + 1.0 - o) * inv;
    vec3 tmin = min(t0, t1), tmax = max(t0, t1);
    float tEnter = max(max(tmin.x, tmin.y), tmin.z), tExit = min(min(tmax.x, tmax.y), tmax.z);
    if (tExit <= max(tEnter, 0.0)) return false;
    int axis = (tmin.x >= tmin.y && tmin.x >= tmin.z) ? 0 : (tmin.y >= tmin.z ? 1 : 2);
    float t = max(tEnter, 0.0);
    ivec3 cell = clamp(ivec3(floor(o + d * (t + 1e-3))), lo, hi);
    ivec3 st = ivec3(d.x > 0.0 ? 1 : -1, d.y > 0.0 ? 1 : -1, d.z > 0.0 ? 1 : -1);
    vec3 tDelta = abs(inv);
    vec3 tMax = (vec3(cell) + vec3(greaterThan(d, vec3(0.0))) - o) * inv;
    for (int i = 0; i < 48; i++) {
        int v = (cell.y << 8) | (cell.z << 4) | cell.x;
        uint w = brickWord(base + 8 + (v >> 5));
        uint bit = 1u << uint(v & 31);
        if ((w & bit) != 0u) {
            uint pw = brickWord(base + 136 + (v >> 6));
            uint rank = (((v >> 5) & 1) == 0 ? (pw & 0xFFFFu) : (pw >> 16u)) + uint(bitCount(w & (bit - 1u)));
            int ra = base + int(brickWord(base + 5)) + 2 * int(rank);   // 紀錄每格兩個字（BrickBuilder）
            uint rec = brickWord(ra);
            uint look = brickWord(ra + 1);
            int pal = base + 200 + int(rec & 255u) * 4;
            vec3 n = vec3(0.0);
            n[axis] = -float(st[axis]);
            int face = axis == 1 ? (n.y > 0.0 ? 0 : 2) : 1;   // 0 頂、1 側、2 底
            g_brickFace = face;
            uint pe = brickWord(pal + face), flags = brickWord(pal + 3);
            g_brickRec = rec;
            g_brickPe = pe;
            v_Pos = dir * t;
            g_brickN = n;
            v_Light = vec2(float((rec >> 12u) & 15u), float((rec >> 8u) & 15u)) * (1.0 / 16.0);
            uint tint = rec >> 16u;
            vec3 tc = (pe & (1u << 24u)) != 0u ? vec3(float(tint >> 11u) * (1.0 / 31.0), float((tint >> 5u) & 63u) * (1.0 / 63.0), float(tint & 31u) * (1.0 / 31.0)) : vec3(1.0);
            // 原版的面亮度（頂 1、底 0.5、南北 0.8、東西 0.6）× 角落陰影放在 alpha，和 GrassTint.shade 一樣。角落陰影（2026-12-13）：
            // BrickBuilder 記的一面四個角的平均（頂面、側面；底面照側面再暗一點）
            float shade = face == 0 ? 1.0 : face == 2 ? 0.5 : (axis == 2 ? 0.8 : 0.6);
            float aoB = float(face == 0 ? ((look >> 16u) & 15u) : ((look >> 20u) & 15u)) * (1.0 / 15.0) * (face == 2 ? 0.7 : 1.0);
            v_Color = vec4(tc, shade * aoB * (254.0 / 255.0));
            // 貼圖集的真實大小用 rf_tex.xy（Java 從貼圖讀的），不用借來的 u_TexelSize（2026-12-04：用它換算，取到別的貼圖：
            // 草方塊側面變綠、樹葉沒紋理）
            v_TexFlat = (vec2(float(pe & 0xFFFu), float((pe >> 12u) & 0xFFFu)) * 16.0 + 8.0) / rf_tex.xy;
            v_TexCoord = v_TexFlat;
            // 鋪貼圖：頂、底照 (x, z)；側面 v 反過來（貼圖的上緣在方塊的上緣：草方塊側面的草邊在上面）
            v_Class = int(flags & 31u) | ((face == 1 ? 3 : 1) << 5);
            vec4 clip = u_ProjectionMatrix * (u_ModelViewMatrix * vec4(v_Pos, 1.0));
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
            gl_FragDepth = clip.z / clip.w;
#else
            gl_FragDepth = clip.z / clip.w * 0.5 + 0.5;
#endif
            return true;
        }
        if (tMax.x < tMax.y && tMax.x < tMax.z) { t = tMax.x; tMax.x += tDelta.x; cell.x += st.x; axis = 0; }
        else if (tMax.y < tMax.z) { t = tMax.y; tMax.y += tDelta.y; cell.y += st.y; axis = 1; }
        else { t = tMax.z; tMax.z += tDelta.z; cell.z += st.z; axis = 2; }
        if (any(lessThan(cell, lo)) || any(greaterThan(cell, hi))) return false;
    }
    return false;
}
#endif

layout(location = 0) out vec4 fragColor;

// 像素風貼圖的取樣：放大時方塊的像素保持硬邊，邊界只在一個螢幕像素寬的範圍裡過渡（不閃爍）；縮小時照常走 mipmap。
// mip 層自己算（各向同性，和硬體同一個式子）再用 textureLod：明確給梯度的 textureGrad 在 NVIDIA 上是慢的取樣指令，
// 而地形取樣器本來就沒有各向異性過濾（開了各向異性時 REAL_ANISO 走原本的 textureGrad）。貼圖大小用 Sodium 給的
// u_TexelSize，不必每個片段再查一次 textureSize（那也是一個取樣單元的指令）
// 內部解析度比輸出低時（TAAU），mip 層照輸出解析度選（偏移 log2(內部/輸出)，0.8 → -0.32）：TAA 把幾幀的取樣
// 合回輸出解析度，貼圖的細節才不會比原生解析度糊
// 除法、log2 在這張卡上走特殊函數單元（每 SM 每時脈 16 個）：貼圖集大小與 mip 偏移是整幀不變的，Java 算好放在 rf_tex；
// 和 Sodium 的 u_TexelSize 對不上時（別的貼圖集）才自己算倒數
// t：貼圖集上的像素座標，dx、dy：它的螢幕導數（main 算好，合併過的面照世界座標鋪，見 main 的「鋪貼圖」），
// lo、hi：最後取樣位置的範圍（合併過的面不出自己那張貼圖；一般的面不限）
#if defined ALPHA_CUTOUT && defined REAL_VRS && defined REAL_CUT_MASK && !defined AB_CUTCOARSE
// 同 sampleTexelsT，只要透明度、逐像素的 mip（沒有粗著色的偏移）：粗片段裡每個像素各自的門檻
float alphaTexelsT(sampler2D s, vec2 t, vec2 dx, vec2 dy, vec2 lo, vec2 hi) {
    vec2 w = max(abs(dx) + abs(dy), vec2(1e-4));
    vec2 c = floor(t + 0.5);
    vec2 iw = w.yx * (1.0 / (w.x * w.y));
    vec2 f = clamp((t - c) * iw + 0.5, 0.0, 1.0);
    vec2 q = clamp(c - 0.5 + f, lo, hi);
    return textureLod(s, q * u_TexelSize, 0.5 * log2(max(dot(dx, dx), dot(dy, dy))) + rf_tex.z).a;
}
#endif
#ifdef REAL_BRICK
#define TEXEL_UV (1.0 / rf_tex.xy)
#else
#define TEXEL_UV u_TexelSize
#endif
vec4 sampleTexelsT(sampler2D s, vec2 t, vec2 dx, vec2 dy, vec2 lo, vec2 hi) {
    vec2 w = max(abs(dx) + abs(dy), vec2(1e-4));
    vec2 c = floor(t + 0.5);
    vec2 iw = w.yx * (1.0 / (w.x * w.y));   // (1/w.x, 1/w.y)：一個除法給兩軸
    vec2 f = clamp((t - c) * iw + 0.5, 0.0, 1.0);
    vec2 q = clamp(c - 0.5 + f, lo, hi);
#ifdef REAL_ANISO
    return textureGrad(s, q * TEXEL_UV, dx * (rf_tex.w * TEXEL_UV), dy * (rf_tex.w * TEXEL_UV));
#else
#ifdef REAL_VRS
    // 一次著色給 2x2（或 1x2）個像素時，導數是兩個像素的差，mip 會多降一級；扣回來一些，遠處才不會比逐像素的糊
    float vrsBias = (gl_ShadingRateEXT & gl_ShadingRateFlag2HorizontalPixelsEXT) != 0 || (gl_ShadingRateEXT & gl_ShadingRateFlag2VerticalPixelsEXT) != 0
                  ? ((gl_ShadingRateEXT & (gl_ShadingRateFlag2HorizontalPixelsEXT | gl_ShadingRateFlag2VerticalPixelsEXT)) == (gl_ShadingRateFlag2HorizontalPixelsEXT | gl_ShadingRateFlag2VerticalPixelsEXT) ? -0.75 : -0.35) : 0.0;
    return textureLod(s, q * TEXEL_UV, 0.5 * log2(max(dot(dx, dx), dot(dy, dy))) + rf_tex.z + vrsBias);
#else
    return textureLod(s, q * TEXEL_UV, 0.5 * log2(max(dot(dx, dx), dot(dy, dy))) + rf_tex.z);
#endif
#endif
}

// 方向光照不照得到（陰影貼圖；還沒有的幀用天空光照等級推估）
float sunVisibility(vec3 n, vec2 lm) {
#ifdef NETHER
    return 0.0;
#else
    return rf_held.y > 0.5 ? shadowVisibility(v_Pos, n, shadowRotationCS(gl_FragCoord.xy)) : smoothstep(0.80, 0.97, lm.y);
#endif
}

// 同上，但穿過染色玻璃的光帶著玻璃的顏色（草、花、樹葉走 foliageVisibility）。cs：取樣圖樣旋轉角的 (cos, sin)，
// 一個像素在 main 裡算一次，陰影和反彈光共用（在不同分支裡各算一次的話編譯器合不起來）
// 天空光照等級 0（完全封閉：洞穴深處、沒有窗的室內）：Sodium 把光照座標夾在 8/256 以上，等級 0 是 0.0333、等級 1 是 0.1——
// 以前用 < 0.02 判斷，永遠不成立：洞穴裡照樣查陰影貼圖、算反彈光（反彈光還沒有遮擋測試，把地表的光漏到洞穴地板上）。
// AB_LMY002 = 以前
#ifdef AB_LMY002
#define SKY_DARK(y) ((y) < 0.02)
#else
#define SKY_DARK(y) ((y) < 0.05)
#endif
vec3 sunVisibilityTinted(vec3 n, vec2 lm, vec2 cs) {
#ifdef NETHER
    return vec3(0.0);
#else
    if (rf_held.y < 0.5) return vec3(smoothstep(0.80, 0.97, lm.y));
#ifndef END   // 末地沒有天空光照等級（處處是 0），只能靠陰影貼圖
    if (SKY_DARK(lm.y)) return vec3(0.0);   // 天空光照等級 0：完全封閉（洞穴深處），陽光照不進來，不必查陰影貼圖
#endif
#ifdef AB_NOTSHADOW   // 效能剖析：地形不查陰影貼圖（量陰影的成本）
    return vec3(smoothstep(0.80, 0.97, lm.y));
#endif
    return shadowVisibilityTinted(v_Pos, n, cs);
#endif
}

// 材質表（Complementary 的 IPBR 簡化版，依方塊類別）：x 光滑度、y F0（> 0.5 = 金屬：F0 取貼圖的顏色）、
// z 孔隙率（下雨時吸水變暗多少：泥土、沙吸很多，金屬、玻璃不吸）、w 光滑度隨貼圖亮度變化的幅度（磨光的石頭、木紋才不像一層均勻的塑膠）
#if defined REAL_LITE && !defined AB_EARLYMAT   // 晴天的版本：材質晚一點算（同一場 A/B 實心 + 鏤空快 0.011 ms）
#define LATE_MAT
#endif
vec4 materialOf(int c) {
#ifdef AB_NOMAT   // 效能 A/B：材質表以前的樣子（只有玻璃、冰光滑）
    return c == CLASS_GLASS || c == CLASS_ICE ? vec4(0.9, 0.04, 0.8, 0.0) : vec4(0.0, 0.04, 0.8, 0.0);
#endif
    if (c < CLASS_POLISHED) {
        if (c == CLASS_GLASS || c == CLASS_ICE) return vec4(0.9, 0.04, 0.0, 0.0);
#ifdef AB_NOLEAFSPEC   // 效能 A/B：樹葉沒有鏡面反射
        if (c == CLASS_LEAVES) return vec4(0.0, 0.04, 0.3, 0.0);
#endif
        if (c == CLASS_LEAVES) return vec4(0.25, 0.04, 0.3, 0.6);   // 葉面有蠟質：斜看時邊緣反光
        return vec4(0.0, 0.04, 0.8, 0.0);
    }
#ifndef AB_MATCONST   // 效能 A/B：以前的常數陣列
    // 表在 RealFrame 的 rf_mat（Real.MATERIALS）：用變數索引著色器裡的常數陣列，驅動可能每個像素先在區域記憶體裡建一份
    return rf_mat[min(c - CLASS_POLISHED, 11)];
#endif
    const vec4 MAT[12] = vec4[12](
        vec4(0.50, 0.04, 0.30, 0.5),   // 磨製的石頭、石英、平滑石、方解石
        vec4(0.62, 1.00, 0.00, 0.6),   // 鐵、金、獄髓、鐵欄杆、鍊、鐵砧、煉藥鍋
        vec4(0.55, 1.00, 0.00, 0.6),   // 還沒氧化的銅
        vec4(0.15, 0.04, 0.40, 0.3),   // 風化、氧化的銅（銅綠）
        vec4(0.80, 0.04, 0.00, 0.2),   // 黑曜石（火山玻璃）
        vec4(0.70, 0.10, 0.00, 0.3),   // 鑽石、綠寶石、紫水晶
        vec4(0.00, 0.04, 1.00, 0.0),   // 沙（粗糙；只是吸水很多）
        vec4(0.25, 0.02, 0.40, 0.0),   // 雪
        vec4(0.12, 0.04, 0.60, 0.6),   // 木頭
        vec4(0.30, 0.04, 0.25, 0.2),   // 混凝土
        vec4(0.10, 0.04, 0.60, 0.2),   // 陶瓦
        vec4(0.70, 0.04, 0.00, 0.2));  // 釉陶
    return MAT[min(c - CLASS_POLISHED, 11)];
}

// 葉子、草：方向光的可見度，和光穿過了幾格（shadows.glsl 的 shadowVisibilityLeaf）
float foliageVisibility(vec3 n, vec2 lm, out float thick) {
    thick = 0.0;
#ifdef NETHER
    return 0.0;
#else
    if (rf_held.y < 0.5) return smoothstep(0.80, 0.97, lm.y);
#ifndef END
    if (SKY_DARK(lm.y)) return 0.0;
#endif
#if defined AB_NOLEAF || (!defined ALPHA_CUTOUT && !defined REAL_TRANSLUCENT && !defined AB_SOLIDLEAF)
    // AB_NOLEAF：效能 A/B，不算葉子的厚度。實心的那一段（沒有 ALPHA_CUTOUT）裡的樹葉只有「快速」畫質的不透明樹葉和遠景簡化建的
    // 遠方樹葉（陰影距離外，本來就不查陰影）：不算光穿過幾格葉子——這段程式碼光是在實心的管線裡就讓整個實心 pass 慢 0.014 ms
    // （暫存器；同一場 A/B）。精緻畫質的樹葉在鏤空的那一段，照舊算（AB_SOLIDLEAF：A/B 用，實心的也算）
    return shadowVisibilityFast(v_Pos, n);
#endif
#ifdef AB_NOTSHADOW
    return smoothstep(0.80, 0.97, lm.y);
#endif
    return shadowVisibilityLeaf(v_Pos, n, thick);
#endif
}

#if !defined REAL_TRANSLUCENT && !defined AB_NORELIEF
// 近處方塊的表面凹凸：像素貼圖的亮度當成高度（亮 = 凸、暗 = 凹），四個相鄰像素（一次 textureGather）算出雙線性的坡度，
// 換成世界座標後把法線推歪一點——石頭、磚、木紋有了真正的凹凸，光與高光跟著起伏；不必另外準備法線貼圖。
// 切線不必從模型取：貼圖座標與世界座標的螢幕導數解出「一個像素往 u、v 方向走在世界裡是哪個向量」（Mikkelsen 2010）。
// 只在近處（26 格以內，遠的像素比一個螢幕像素還小，凹凸只會變成閃爍）；貼圖格的邊界（16 的倍數）不跨到別的貼圖
const float RELIEF_HEIGHT = 0.055;   // 亮度差 1 對應的高度（格）
vec3 reliefNormal(vec3 n, float k, vec2 t, vec2 du1, vec2 du2, vec3 dp1, vec3 dp2) {
    float det = du1.x * du2.y - du1.y * du2.x;
    if (abs(det) < 1e-12) return n;
    float invDet = 1.0 / det;
    vec3 T = (dp1 * du2.y - dp2 * du1.y) * invDet;   // 往 +u 走一個貼圖像素
    vec3 B = (dp2 * du1.x - dp1 * du2.x) * invDet;   // 往 +v
    vec2 st = t - 0.5;
    vec2 i = floor(st), f = st - i;
#ifdef REAL_FINE_DERIV   // Vulkan：取綠色（最接近亮度）
    vec4 g = textureGather(u_BlockTex, (i + 1.0) * u_TexelSize, 1);   // x (i0,j1)、y (i1,j1)、z (i1,j0)、w (i0,j0)
#else                    // OpenGL 後端（GLSL 3.3）的 textureGather 只能取第 0 個通道，寫別的通道整個地形管線編不過
    vec4 g = textureGather(u_BlockTex, (i + 1.0) * u_TexelSize, 0);
#endif
    float hu = mix(g.z - g.w, g.y - g.x, f.y);
    float hv = mix(g.x - g.w, g.y - g.z, f.x);
    // 貼圖格的邊界（16 的倍數）：跨過去就是另一張貼圖，不算
    vec2 cell = mod(i + 1.0, 16.0);
    if (cell.x < 0.5) hu = 0.0;
    if (cell.y < 0.5) hv = 0.0;
    vec3 grad = T * (hu / max(dot(T, T), 1e-8)) + B * (hv / max(dot(B, B), 1e-8));
    // 坡度夾在 0.6 以內（卵石、礫石那種對比強的貼圖，邊緣才不會變成黑線）
    vec3 off = grad * (RELIEF_HEIGHT * k);
    float m = dot(off, off);
    off *= 1.0 / sqrt(1.0 + m * 2.8);
    return normalize(n - off);
}
#endif

// 反射方向上的天空（水面、玻璃、雨天的積水、光滑的方塊）：主世界查含雲的天空環境圖（sky_env.fsh）——
// 天上的積雲倒映在水裡，陰天的海面是灰的（以前查晴空的 skyLut，陰天也倒映藍天）
#if !defined NETHER && !defined END
#ifdef AB_NOSKYENV   // 效能 / 畫面 A/B：以前的晴空
vec3 skyRadiance(vec3 dir) { return skyLut(normalize(vec3(dir.x, max(dir.y, 0.01), dir.z)), rf_sunDir.xyz); }
#else
vec3 skyRadiance(vec3 dir) { return skyEnv(dir); }
#endif
#elif defined END
vec3 skyRadiance(vec3 dir) { return skyReflection(dir); }
#else
vec3 skyRadiance(vec3 dir) { return srgbToLinear(fogColor) * 0.9; }
#endif

#if (!defined REAL_LITE || defined REAL_MID || defined REAL_TRANSLUCENT) && !defined AB_NOBLOCKSPEC && defined REAL_VK
#ifndef REAL_FOG_BLOCK
uniform sampler2D RealLightDir;   // 只在 Vulkan（REAL_VK）：OpenGL 後端只有 12 個貼圖單元
#endif
// 方塊光的高光要知道光源在哪：RealLightVolume 的方向貼圖存著「照到這格最亮的光源」的位移（gtao.fsh 的 lightDirAt）。
// 表面前面半格那一格查一次；整格實心的光源（螢石、海燈籠、岩漿塊：g 的第 7 位）半徑 0.5、中心在格子中央，火把、燈籠這種
// 小的半徑 0.12、火焰在格子中央偏上。pp：以相機為原點的位置；nw：幾何法線；k：高光的乘數。寫進 g_blockSpec（lighting.glsl）
void blockSpecSource(vec3 pp, vec3 nw, float k) {
    vec3 base = pp + rf_lightVol.xyz;
    ivec3 c = ivec3(floor(base + nw * 0.5));
    if (any(lessThan(c, ivec3(0))) || any(greaterThanEqual(c, ivec3(96, 64, 96)))) return;
    ivec4 dd = ivec4(texelFetch(RealLightDir, ivec2((c.y & 7) * 96 + c.x, (c.y >> 3) * 96 + c.z), 0) * 255.0 + 0.5);
    if ((dd.a >> 4) < 1 || (dd.a & 15) < 1) return;
    ivec3 lc = c + ivec3(dd.r & 31, dd.g & 31, dd.b & 31) - 16;
    bool solid = false;
    if (all(greaterThanEqual(lc, ivec3(0))) && all(lessThan(lc, ivec3(96, 64, 96))))
        solid = (int(texelFetch(RealLightDir, ivec2((lc.y & 7) * 96 + lc.x, (lc.y >> 3) * 96 + lc.z), 0).g * 255.0 + 0.5) & 128) != 0;
    g_blockSpec = vec4(vec3(lc) + (solid ? vec3(0.5) : vec3(0.5, 0.62, 0.5)) - base, solid ? 0.5 : 0.12);
    g_blockSpecK = k;
}
#endif

#ifdef REAL_TRANSLUCENT

// 水面的螢幕空間反射：沿反射方向在半解析度的不透明畫面（RealOpaque，a = 深度）裡一步一步走，光線第一次跑到某個表面的
// 後面時，在那兩步之間二分找交點；交點和光線的距離夠近（不是從前景物體的後面穿過去）就拿那裡的顏色——島、懸崖、樹倒映
// 在水裡。朝著鏡頭的反射、走出畫面、沒打到的部分回傳可信度 0（照舊用天空）。起點每個像素、每幀錯開一點，雜訊交給 TAA。
// 深度在螢幕空間是線性的（投影後的 z），所以光線的深度直接在兩端點之間內插。回傳 rgb = 反射到的顏色，a = 可信度
const int SSR_STEPS = 12;

// 第 i 步（0 起算）的取樣點 p 跑到某個表面後面了：在它和前一步之間二分找交點；交點和光線夠近（在表面上，不是從前景物體的
// 後面穿過去）就給出那裡的顏色與可信度，回傳 true
bool ssrResolve(vec3 p, vec3 delta, float i, float invSteps, vec3 viewPos, out vec4 result, out float segLen) {
    vec3 lo = p - delta, hi = p;
    // 二分 4 次（交點落在一步的 1/16 裡）。粗著色的片段（遠處的水面：2x1、2x2，terrain.vsh）二分 2 次就夠——倒影本來就被波紋、
    // 粗糙度糊開，一塊 2x2 的片段在螢幕上也比 1/4 步大；每次二分是一個接一個等的讀取。AB_SSRBIS4 = 以前（一律 4 次）
    int bis = 4;
#if defined REAL_VRS && !defined AB_SSRBIS4
    if (gl_ShadingRateEXT != 0) bis = 2;
#endif
    for (int k = 0; k < bis; k++) {
        vec3 mid = (lo + hi) * 0.5;
        if (textureLod(RealOpaqueDepth, mid.xy, 0.0).a > mid.z) hi = mid; else lo = mid;
    }
    vec4 hit = textureLod(RealOpaque, hi.xy, 0.0);
    vec3 hitView = screenToView(hi.xy, hit.a);
    float rz = -screenToView(hi.xy, hi.z).z, sz = -hitView.z;
    result = vec4(0.0);
    segLen = 0.0;
    if (rz - sz >= max(1.5, rz * 0.06)) return false;
    vec2 e = min(hi.xy, 1.0 - hi.xy);
    // 畫面邊緣、快走到盡頭時淡出；倒影裡的東西在載入範圍邊緣時也淡出（最後合成把那裡的陸地淡進背後的天空，
    // 本體看不見了，倒影也不該留著）
    float fade = smoothstep(0.0, 0.06, min(e.x, e.y)) * (1.0 - smoothstep(0.75, 1.0, i * invSteps))
               * (1.0 - smoothstep(farVisible * 0.8, farVisible, length(hitView)));
    segLen = length(hitView - viewPos);
    result = vec4(hit.rgb, fade);
    return true;
}

#if defined REAL_FINE_DERIV && defined AB_SSRSHARED   // 預設不用：雨夜池邊同一場 A/B 慢 0.014 ms（整個 quad 都得走）
#define SSR_SHARED
// 一個 2x2 quad（四個片段；粗著色時是四個粗片段）一起走倒影的步進：四條光線在半解析度的深度圖上幾乎是同一條，
// 每個片段只取 16 個點裡的 4 個（交錯：第 4k + lane 個），一次發出去、等一次；誰的點跑到表面後面，就把那一位設起來，
// 四個片段用細導數把位元加總（不重疊 = 聯集），每個片段再從最前面的候選開始、在「自己的」光線上確認、二分找交點。
// 以前每個片段自己走 12 步、要等三次；現在 16 個點（細的東西——池邊的燈籠——比較不會被跨過去）、等一次。
// 細導數要四個片段都走到：呼叫的地方先用 quadSum 決定整個 quad 要不要走（AB_SSRSERIAL = 以前一個一個走）
ivec2 g_q = ivec2(0);
vec2 g_qid = vec2(0.0);
void quadInit() {
    ivec2 r = ivec2(1);
#ifdef REAL_VRS   // 粗著色時 gl_FragCoord 是那一塊的中心
    if ((gl_ShadingRateEXT & gl_ShadingRateFlag2HorizontalPixelsEXT) != 0) r.x = 2;
    if ((gl_ShadingRateEXT & gl_ShadingRateFlag2VerticalPixelsEXT) != 0) r.y = 2;
#endif
    ivec2 c = ivec2(gl_FragCoord.xy) / r;
    g_q = c & 1;
    g_qid = vec2(c >> 1);
}
// quad 裡四個值的和（dFdxFine = 右 − 左：左邊的鄰居是 v + d、右邊的是 v − d），小的整數加起來是精確的
float quadSum(float v) {
    float d = dFdxFine(v);
    v += g_q.x == 0 ? v + d : v - d;
    d = dFdyFine(v);
    return v + (g_q.y == 0 ? v + d : v - d);
}
vec4 waterSsr(vec3 viewPos, vec3 viewN, bool want, out float segLen) {
    segLen = 0.0;
    vec3 rd = reflect(normalize(viewPos), viewN);
    bool ok = want && rd.z <= -0.02;   // 朝鏡頭回來的反射打不到畫面上的東西（不能提早 return：quadSum 要四個都走到）
    float len = max(farVisible, 64.0) * 1.5;
    vec3 s0 = viewToScreen(viewPos);
    vec3 s1 = viewToScreen(viewPos + rd * len);
    vec2 d = s1.xy - s0.xy;
    float tMax = 1.0;
    if (d.x > 1e-6) tMax = min(tMax, (1.0 - s0.x) / d.x); else if (d.x < -1e-6) tMax = min(tMax, -s0.x / d.x);
    if (d.y > 1e-6) tMax = min(tMax, (1.0 - s0.y) / d.y); else if (d.y < -1e-6) tMax = min(tMax, -s0.y / d.y);
    vec3 dq = (s1 - s0) * (max(tMax, 0.0) * (1.0 / 16.0));
    float j = fract(ign(g_qid) + rf_noise.x);   // 一個 quad 一個起點：四個片段的點正好錯開
    int lane = g_q.x + 2 * g_q.y;
    float bits = 0.0;
    for (int k = 0; k < 4; k++) {
        int g = 4 * k + lane;
        vec3 p = s0 + dq * (float(g) + j);
        float dd = textureLod(RealOpaqueDepth, p.xy, 0.0).a;
        if (ok && dd > p.z && !isSkyDepth(dd)) bits += float(1 << g);
    }
    bits = quadSum(bits);
    if (ok) {
        vec4 result;
        for (uint m = uint(bits + 0.5); m != 0u; m &= m - 1u) {
            int g = findLSB(m);
            vec3 p = s0 + dq * (float(g) + j);
            if ((g & 3) != lane) {   // 別人的點：在自己的光線上確認一次
                float dd = textureLod(RealOpaqueDepth, p.xy, 0.0).a;
                if (dd <= p.z || isSkyDepth(dd)) continue;
            }
            if (ssrResolve(p, dq, float(g), 1.0 / 16.0, viewPos, result, segLen)) return result;
        }
    }
    segLen = 0.0;
    return vec4(0.0);
}
#else
vec4 waterSsr(vec3 viewPos, vec3 viewN, float jitter, float wgt, out float segLen) {
    segLen = 0.0;
    vec3 rd = reflect(normalize(viewPos), viewN);
    if (rd.z > -0.02) return vec4(0.0);   // 視角空間裡鏡頭看向 -z：朝鏡頭回來的反射打不到畫面上的東西
    float len = max(farVisible, 64.0) * 1.5;
    vec3 s0 = viewToScreen(viewPos);
    vec3 s1 = viewToScreen(viewPos + rd * len);
    // 終點裁到畫面的邊界（走出畫面之後就沒有資料了）
    vec2 d = s1.xy - s0.xy;
    float tMax = 1.0;
    if (d.x > 1e-6) tMax = min(tMax, (1.0 - s0.x) / d.x); else if (d.x < -1e-6) tMax = min(tMax, -s0.x / d.x);
    if (d.y > 1e-6) tMax = min(tMax, (1.0 - s0.y) / d.y); else if (d.y < -1e-6) tMax = min(tMax, -s0.y / d.y);
    // 步數依光線在畫面上走多長：遠方的水往地平線反射，在畫面上只走一小段，不必走滿。每步約 6 個「被走的那張深度」的像素
    // （RealOpaqueDepth 是效果解析度的一半 = 體積緩衝 rf_world.zw 的兩倍）：以前照內部解析度算（每步 12 個內部像素），
    // 原生 4K 時內部像素變多、深度圖還是一樣大，同一段路多走兩成五的步數
    float lenPx = length((s1.xy - s0.xy) * max(tMax, 0.0) * rf_world.zw);
    // 步數用浮點（整數和浮點的轉換在這張卡上也走特殊函數單元）
    // （試過 2026-12-03：反射的權重小的地方步數也少（4..12 步，AB_SSRCAP）——水池那一場 A/B 量不出差別，雨夜池邊燈籠的倒影
    // 卻不見了（斜看的近處水面只走 4 步，跨過了細細的燈籠）。照舊只依長度）
#ifdef AB_SSRCAP
    float cap = mix(4.0, float(SSR_STEPS), smoothstep(0.06, 0.3, wgt));
#else
    float cap = float(SSR_STEPS);
#endif
    float steps = clamp(min(floor(lenPx * (1.0 / 3.0)), cap), 3.0, float(SSR_STEPS));
    float invSteps = 1.0 / steps;
    vec3 delta = (s1 - s0) * (max(tMax, 0.0) * invSteps);
    vec3 p = s0 + delta * jitter;
    // 四步一批：四個深度彼此不相依，一起發出去、等一次（以前一步一步讀，每一步都要等上一步的結果才知道要不要停）。
    // 再依序找第一個跑到表面後面的（反轉深度：場景比光線近）——結果和一步一步走完全一樣，最多多讀三個深度
    vec4 result;
    for (int b = 0; b < SSR_STEPS; b += 4) {
        float fb = float(b);
        if (fb >= steps) break;
        vec3 p1 = p + delta, p2 = p1 + delta, p3 = p2 + delta, p4 = p3 + delta;
        float d1 = textureLod(RealOpaqueDepth, p1.xy, 0.0).a;
        float d2 = textureLod(RealOpaqueDepth, p2.xy, 0.0).a;
        float d3 = textureLod(RealOpaqueDepth, p3.xy, 0.0).a;
        float d4 = textureLod(RealOpaqueDepth, p4.xy, 0.0).a;
        if (d1 > p1.z && !isSkyDepth(d1) && ssrResolve(p1, delta, fb, invSteps, viewPos, result, segLen)) return result;
        if (fb + 1.0 < steps && d2 > p2.z && !isSkyDepth(d2) && ssrResolve(p2, delta, fb + 1.0, invSteps, viewPos, result, segLen)) return result;
        if (fb + 2.0 < steps && d3 > p3.z && !isSkyDepth(d3) && ssrResolve(p3, delta, fb + 2.0, invSteps, viewPos, result, segLen)) return result;
        if (fb + 3.0 < steps && d4 > p4.z && !isSkyDepth(d4) && ssrResolve(p4, delta, fb + 3.0, invSteps, viewPos, result, segLen)) return result;
        p = p4;
    }
    segLen = 0.0;
    return vec4(0.0);
}
#endif

// 水面反射到的地形（waterSsr），加上水面到倒影裡那個東西這段路的空氣和地面霧（最後合成只算了鏡頭到水面）：遠方霧裡幾乎看不見的島，
// 倒影不會反而又黑又清楚。rgb = 反射的顏色、a = 可信度；r：反射方向（世界）；refl：那個方向的天空（霧的顏色用它）
vec4 waterReflection(vec3 viewPos, vec3 n, vec3 r, vec3 refl, float F, bool want) {
    vec3 viewN = normalize(mat3(gbufferModelView) * n);
    float segLen;
#ifdef SSR_SHARED
    vec4 ssr = waterSsr(viewPos, viewN, want, segLen);
#else
    vec4 ssr = waterSsr(viewPos, viewN, fract(ign(gl_FragCoord.xy) + rf_noise.x), F, segLen);
#endif
#if !defined NETHER && !defined END
    if (ssr.a > 0.0) {
        vec3 tau = atmoConst(7) * segLen;
        float k = max(r.y * segLen / 28.0, -30.0);
        tau += atmoConst(6).x * exp(-max(v_Pos.y + cameraPosition.y - 62.0, 0.0) / 28.0) * segLen * (abs(k) > 1e-3 ? (1.0 - exp(-k)) / k : 1.0);
        vec3 Th = exp(-tau);
        ssr.rgb = ssr.rgb * Th + refl * (1.0 - Th);
    }
#endif
    return ssr;
}

#if !defined NETHER && !defined END && defined REAL_VK
// 沒打中的反射（走出畫面、從前景後面穿過去）照舊是天空——但懸崖下、樹下的水面，那個方向其實是山壁、樹冠，倒映的不該是
// 亮亮的天空。沿反射方向在頂面高度圖（RealHeightMap：7 x 7 格平均、含水面與樹葉，世界座標 & 255 環狀排列）上走四步
// （3、7、15、31 格）：光線低於那一欄的頂面 = 被擋住。水面實際比高度圖低 0.11 格，先補回 0.15，空曠的海面貼著看也不會變暗。
// 圖只涵蓋鏡頭周圍 ±128 格，超出的那幾步不算。回傳 1 = 看得到天空
uniform sampler2D RealHeight;
float reflSkyVis(vec3 pW, vec3 r) {
    if (rf_world.x < 0.5) return 1.0;
    float vis = 1.0;
    float D = 3.0;
    for (int i = 0; i < 4; i++) {
        vec3 q = pW + r * D;
        vec2 rel = q.xz - cameraPosition.xz;
        if (dot(rel, rel) < 118.0 * 118.0) {
            float top = textureLod(RealHeight, q.xz * (1.0 / 256.0), 0.0).r;
            vis = min(vis, smoothstep(-1.5 - 0.1 * D, 0.0, q.y + 0.15 - top));
        }
        D = D * 2.0 + 1.0;
    }
    return vis;
}

#ifndef AB_NOSURF
// 海岸的碎浪白沫（2026-12-04）：海平面的水在淺岸處（水深 1.6 格內、周圍 7 x 7 有陸地：頂面高度圖 RealHeight 的 b 是水的比例），
// 浪一陣陣沖上來：白沫帶的寬度跟著浪的起伏（和岸邊濕沙 shoreWetness 同一個相位，濕的帶子升起時白沫也湧上來），泡沫是兩層往岸邊
// 漂的雜訊。風大（雨、雷雨）時更多。只有海平面、頭上是開放天空的水（海、河口、潟湖；天空光 ≥ 0.9）：山上的池塘、
// 玩家蓋的水池（2026-12-04 測試：池壁一圈白沫，不自然）、室內的水不起浪。回傳白沫的濃度 0..1
float shoreFoam(vec3 pW, float depthB, float dist, float skyL) {
    if (rf_world.x < 0.5 || dist > 96.0 || depthB > 1.6 || skyL < 0.9) return 0.0;
    float sea = rf_far2.w > 1.0 ? rf_far2.w - 0.11 : 62.89;
    if (abs(pW.y - sea) > 0.3) return 0.0;
    vec4 h = textureLod(RealHeight, pW.xz * (1.0 / 256.0), 0.0);
    float land = 1.0 - h.b;
    if (land < 0.03) return 0.0;
    float t = frameTimeCounter;
    float swash = 0.3 * sin(t * 0.7 + dot(pW.xz, vec2(0.11, 0.07))) + 0.3;   // 0..0.6，和 shoreWetness 同相
    float band = (1.0 - smoothstep(0.15 + 0.5 * swash, 0.9 + 0.9 * swash, depthB)) * smoothstep(0.03, 0.25, land);
    if (band <= 0.0) return 0.0;
    float n1 = textureLod(noise2d, pW.xz * 0.21 + vec2(t * 0.031, t * 0.017), 0.0).r;
    float n2 = textureLod(noise2d, pW.xz * 0.53 - vec2(t * 0.047, -t * 0.039) + 0.37, 0.0).g;
    float bubbles = smoothstep(0.40, 0.62, n1 * 0.65 + n2 * 0.35);
    float windU = rf_climate.x * (8.0 + 8.0 * clamp(rf_weather.z, 0.0, 1.0));
    float amp = 0.5 + 0.4 * smoothstep(3.0, 12.0, windU);
    return band * mix(0.30, 1.0, bubbles) * amp * (1.0 - smoothstep(60.0, 96.0, dist));
}
#define REAL_SURF
#endif
#endif

// 流動的水的水花（0..1）與法線：n0 = 幾何法線。瀑布、側面：一道道往下落的白色水花（每秒約 4 格），越往外側越碎；
// 有坡度的水面：順著坡度（幾何法線的水平分量就是下坡的方向）往下流的細浪，兩個相位輪流（流動貼圖的標準作法，不會越拉越長）
// cls：水的類別（瀑布 24..29 帶著離頂端第幾格）；fallMode：0 不是瀑布、1 往下落的水、2 瀑布的出水口（還沒落下的那一格朝外的側面）；
// nBelow：這一格下面還有幾格往下落的水（0 = 最下面一格；−1 = 不知道）；thick：這層水有多厚（格；瀑布用，決定透出後面多少）
float flowWater(vec3 n0, float dist, int cls, int fallMode, float nBelow, inout vec3 n, inout float s2, inout float thick) {
    vec3 w = v_Pos + cameraPosition;
    float t = frameTimeCounter;
    float fineK = exp(-dist * 0.012);        // 遠處的細紋小於一個像素：淡成平均值
#ifndef AB_OLDFALLS
    if (abs(n0.y) <= 0.5 && fallMode != 0) {
        // ---- 瀑布（往下落的水柱的側面）。離頂端多遠：類別裡是第幾格（0..5；31 = 六格以上），格子裡照高度補上小數；
        //      出水口那一格（還在水平流、正要翻過邊緣）是負的：這一格的底 = 瀑布的頂（0）
        vec2 tg = normalize(vec2(-n0.z, n0.x) + vec2(1e-5, 0.0));
        float u = dot(w.xz, tg);
        bool deep = cls == CLASS_WATER_FALL_DEEP;
        float fd = fallMode == 2 ? -fract(w.y) : deep ? 6.5 : float(cls - CLASS_WATER_FALL) + (1.0 - fract(w.y));
        // 自由落體：落到這裡要 τ = √(2d / g) 秒（g = 9.8 格/s²）。噪聲沿著 τ − t 取樣：每個花紋照當地的速度往下走——
        // 剛翻過頂端的地方慢、花紋短，越往下越快、被拉得越長（和真的水柱一樣邊落邊被拉長、撕開）。
        // 六格以上不知道確切離頂端多遠：照那裡的速度（約每秒 11 格）等速往下捲，座標是連續的世界高度（每一格之間沒有接縫）；
        // 第 5 格裡兩種取樣交叉淡化。出水口照頂端的速度（每秒約 1.5 格）接上去，相位在交界是連續的
        float dev = smoothstep(0.1, 3.2, fd);   // 碎開的程度：0 = 剛翻過頂端（一片平滑透明的水）、1 = 完全碎成白水
        const float V6 = 10.95;                 // √(2 · 9.8 · 6.12)
        const float TAU0 = 0.15649, V0 = 1.5336;   // √(2 · 0.12 / 9.8)、√(2 · 9.8 · 0.12)
        float ph = deep ? -(w.y + t * V6) * (1.0 / V6)
                 : fd < 0.0 ? TAU0 + fd * (1.0 / V0) - t
                 : sqrt(2.0 * (fd + 0.12) * (1.0 / 9.8)) - t;
        // A：一道道 0.16 格寬的水柱；G：0.6 格寬的「指」；R：幾格寬的明暗（一整片的水量多寡）
        vec4 a = textureLod(noise2d, vec2(u * 0.20, ph * 0.10), 0.0);
        vec4 b = textureLod(noise2d, vec2(u * 0.21 + 0.37, ph * 0.06), 0.0);
        vec4 c = textureLod(noise2d, vec2(u * 0.06 + 0.71, ph * 0.02), 0.0);
        if (cls == CLASS_WATER_FALL + 5) {
            float phL = -(w.y + t * V6) * (1.0 / V6);
            float wl = smoothstep(0.0, 1.0, 1.0 - fract(w.y));   // 這一格的頂端 0（接上面那格）→ 底端 1（接下面的等速段）
            a = mix(a, textureLod(noise2d, vec2(u * 0.20, phL * 0.10), 0.0), wl);
            b = mix(b, textureLod(noise2d, vec2(u * 0.21 + 0.37, phL * 0.06), 0.0), wl);
            c = mix(c, textureLod(noise2d, vec2(u * 0.06 + 0.71, phL * 0.02), 0.0), wl);
        }
        float s = mix(0.5, a.a * 0.45 + b.g * 0.35 + c.r * 0.20, fineK);
        // 白水（打進空氣的水）：頂端幾乎沒有，兩三格之後大半是白的；水柱之間的縫透出後面
        float th = mix(0.70, 0.38, dev);
        float foam = smoothstep(th - 0.07, th + 0.09, s) * mix(0.30, 1.0, dev);
        // 法線：水柱圓圓的一條條（橫向起伏），下面碎開後也有上下的皺褶
        float ridge = ((a.b - 0.484) * 1.6 + (b.a - 0.498) * 1.0) * mix(0.35, 1.0, dev);
        n = normalize(n0 + vec3(tg.x, 0.0, tg.y) * ridge * fineK + vec3(0.0, (b.r - 0.49) * 0.8 * dev, 0.0));
        // 出水口：水在邊緣彎下去——越靠近上緣，法線越朝上（和上面的水面接起來，倒映的天空一樣，不是一片垂直切下去的牆）
        if (fd < 0.0) n = normalize(mix(n, vec3(0.0, 1.0, 0.0), smoothstep(0.12, 0.75, -fd) * 0.8));
        // 剛翻過邊緣的那一段（落水面的頂端）：水是一片圓滑彎下來的玻璃，法線從 45° 慢慢轉成垂直——和上面斜斜的水面接成一個圓角；
        // 那裡還沒有白水
        else if (fallMode == 1) {
            float brinkW = 1.0 - smoothstep(0.0, 0.45, fd);
            n = normalize(mix(n, normalize(n0 + vec3(0.0, 1.0, 0.0)), brinkW * 0.75));
            foam *= smoothstep(0.0, 0.30, fd);
        }
        s2 = mix(0.003, 0.02, dev);
        // 水層的厚度：剛翻過頂端是一片薄薄的水（後面看得清楚、被折射扭曲），下面被空氣撐開、更不透明
        thick = mix(0.12, 0.9, dev) * (0.55 + 0.9 * c.g);
        // 底部：水柱打進水池、地面——撞擊的地方濺起一片白水，水花往上噴、表面翻騰。濺多高照整道瀑布有多高：
        // 一格的小落差只有最底下約 0.4 格是白的（以前整面都在 1.4 格的範圍裡，每一階都是一片白板），五、六格以上約 1.4 格
        if (nBelow >= 0.0) {
            float toImpact = nBelow + fract(w.y);
            // 整道瀑布多高（出水口直接倒進水裡的算半格：只有最底下約 0.35 格是白的）
            float hTot = deep ? 8.0 : fallMode == 2 ? 0.5 : float(cls - CLASS_WATER_FALL) + nBelow + 1.0;
            float splashH = clamp(0.2 + 0.2 * hTot, 0.35, 1.4);
            float sp = 1.0 - smoothstep(0.02, splashH, toImpact);
            if (sp > 0.0) {
                // 往上噴的水花：座標隨時間減少 = 花紋往上走
                vec4 e = textureLod(noise2d, vec2(u * 0.55 + 0.19, (w.y - t * 2.2) * 0.12), 0.0);
                float spray = smoothstep(0.35, 0.65, e.a * 0.6 + e.g * 0.4 + sp * 0.35);
                foam = max(foam, sp * (0.55 + 0.45 * spray));
                thick = max(thick, 0.9 * sp);
                n = normalize(n + (vec3(tg.x, 0.0, tg.y) * (e.b - 0.5) + vec3(0.0, e.r - 0.5, 0.0)) * sp);
                s2 = max(s2, 0.03 * sp);
            }
        }
        return foam;
    }
#endif
    if (abs(n0.y) <= 0.5) {
        vec2 tg = normalize(vec2(-n0.z, n0.x) + vec2(1e-5, 0.0));
        float u = dot(w.xz, tg);
        vec4 a = textureLod(noise2d, vec2(u * 0.146, (w.y + t * 3.6) * 0.0105), 0.0);
        vec4 b = textureLod(noise2d, vec2(u * 0.137 + 0.37, (w.y + t * 4.4) * 0.023), 0.0);
        float s = mix(0.497, a.a * 0.55 + b.g * 0.45, fineK);
        n = normalize(n0 + vec3(tg.x, 0.0, tg.y) * ((a.b - 0.484) * 1.2 + (b.a - 0.498) * 0.8) * fineK + vec3(0.0, (b.r - 0.489) * 0.6, 0.0));
        s2 = 0.01;
        return smoothstep(0.43, 0.63, s);
    }
    float slope = length(n0.xz);
    if (slope < 0.02) return 0.0;
    vec2 d = n0.xz / slope;
    if (n0.y < 0.0) d = -d;
    float spd = 0.9 + 2.6 * slope, f = t * 0.7, p0 = fract(f), p1 = fract(f + 0.5), wt = abs(2.0 * p0 - 1.0);
    vec4 a = textureLod(noise2d, (w.xz - d * (spd * (p0 - 0.5) / 0.7)) * 0.21, 0.0);
    vec4 b = textureLod(noise2d, (w.xz - d * (spd * (p1 - 0.5) / 0.7)) * 0.21 + 0.41, 0.0);
    vec4 m = mix(a, b, wt);
    n = normalize(n0 + vec3(m.g - 0.498, 0.0, m.b - 0.484) * ((0.30 + 0.55 * slope) * fineK));
    s2 = 0.006 + 0.010 * slope;
    return smoothstep(0.52, 0.70, mix(0.498, m.a, fineK)) * smoothstep(0.08, 0.7, slope) * 0.6;
}

#if !defined NETHER && !defined END && !defined AB_NOWHITECAP
// 白浪的白沫（見 shadeWater）：wp = 水面的世界座標（xz），windU = 風速（m/s），k = 像素寬度的倒數（shadeWater 的波浪淡出用的那個）。
// 回傳這裡白沫的濃度 0..1
float whitecap(vec2 wp, float windU, float k) {
    float W = min(3.84e-6 * pow(windU, 3.41), 0.12);
    // 沿著風 / 橫過風的座標：浪頭橫過風向，所以白沫在「橫過」的方向拉長
    vec2 a = vec2(dot(wp, WIND_DIR), dot(wp, vec2(-WIND_DIR.y, WIND_DIR.x)));
    float t = frameTimeCounter;
    // 一團白沫順風約 6 格、橫向十幾格（浪頭的寬度），往下風漂
    float s = textureLod(noise2d, vec2(a.x * 0.085 - t * 0.120, a.y * 0.030), 0.0).r * 0.65
            + textureLod(noise2d, vec2(a.x * 0.230 - t * 0.260, a.y * 0.085) + 0.37, 0.0).g * 0.35;
    // 門檻：讓大約 W 的面積變白。兩個雜訊相加的分布近似常態（平均 0.5；noise2d 是內插過的，標準差只有 ~0.115，不是均勻分布的
    // 0.29）：門檻 = 0.5 + 0.115 · z(1 − W)，z 用 Abramowitz & Stegun 26.2.23 的有理近似（誤差 < 4.5e-4）
    float tq = sqrt(-2.0 * log(max(W, 1e-6)));
    float z = tq - (2.515517 + 0.802853 * tq + 0.010328 * tq * tq) / (1.0 + 1.432788 * tq + 0.189269 * tq * tq + 0.001308 * tq * tq * tq);
    float th = 0.5 + 0.115 * z;
    float crest = smoothstep(th - 0.025, th + 0.05, s);
    // 一團白沫（~6 格）比一個像素還小的地方：合成平均的覆蓋率，不閃
    float nearK = clamp(6.0 * k - 0.25, 0.0, 1.0);
    return mix(W, crest, nearK);
}
#endif

// 水面：n0 = 幾何法線（朝向鏡頭），lm = 光照圖；cls = 方塊類別（靜止的水、流動的、往下落的）
vec3 shadeWater(vec3 n0, vec2 lm, int cls) {
    // 瀑布的資料在水的頂點 alpha（RealBlockClass.fallAlpha）：32 = 出水口（下面是往下落的水柱）、48 = 直接倒進下面的水裡
    // （一格的小落差落進水池，這一格的側面就是整段落水）、64 + 16n = 往下落的水、下面還有 n 格
    float a8 = v_Color.a * 255.0;
    bool pourFlag = abs(a8 - 48.0) < 6.0;
    bool lipFlag = (abs(a8 - 32.0) < 6.0 || pourFlag) && abs(n0.y) <= 0.5 && (cls == CLASS_WATER || cls == CLASS_WATER_FLOW);
    float nBelow = (a8 > 56.0 && a8 < 184.0) ? floor((a8 - 64.0) * (1.0 / 16.0) + 0.5) : -1.0;
    bool flow = cls != CLASS_WATER || lipFlag;
    float invDist = inversesqrt(max(dot(v_Pos, v_Pos), 1e-8));
    float dist = dot(v_Pos, v_Pos) * invDist;
    vec3 v = -v_Pos * invDist;
    vec3 n = n0;
    // 這片水的吸收與散射：照生態域的水色（頂點著色器算好，water_medium.glsl 的 waterMedium）
    vec3 wExt = v_WaterExt, wScat = v_WaterScat;
    float s2 = 0.0;   // 看不清的細浪變成的坡度變異數（water_far.glsl）
    float foam = 0.0;
    float thick = 0.8;   // 瀑布、水流側面那層水的厚度（格）
    bool sheet = flow && abs(n0.y) <= 0.5;   // 瀑布、水流的側面：一層薄薄的水
    int fallMode = !sheet ? 0 : (cls >= CLASS_WATER_FALL && cls != CLASS_WATER_FOAM) ? 1 : lipFlag ? 2 : 0;
    bool fall = fallMode != 0;
    if (flow && cls != CLASS_WATER_FOAM && (sheet || abs(n0.y) < 0.9995)) {
        // 直接倒進水裡的出水口：撞擊的地方就在這一格的底（下面沒有水柱：nBelow 當 0）
        foam = flowWater(n0, dist, cls, fallMode, fallMode == 1 ? nBelow : (fallMode == 2 && pourFlag ? 0.0 : -1.0), n, s2, thick);
        // 淺淺的水流（草地上薄薄一層）的側面不是瀑布：只有往下落的水柱、夠高的側面才有水花
        if (sheet && cls == CLASS_WATER_FLOW && fallMode == 0) foam *= smoothstep(0.30, 0.75, fract(v_Pos.y + cameraPosition.y));
#ifndef AB_OLDFALLS
    } else if (cls == CLASS_WATER_FOAM && abs(n0.y) > 0.5) {
        // ---- 瀑布底下的那一池：水柱打進來，翻騰的白沫一團團往外漂、散開，水面被攪得很亂（法線的大起伏、很粗糙）
        vec2 wp = v_Pos.xz + cameraPosition.xz;
        float t = frameTimeCounter;
        vec4 a = textureLod(noise2d, wp * 0.11 + vec2(t * 0.050, -t * 0.037), 0.0);
        vec4 b = textureLod(noise2d, wp * 0.26 - vec2(t * 0.083, t * 0.061) + 0.43, 0.0);
        vec4 c = textureLod(noise2d, wp * 0.047 + vec2(-t * 0.021, t * 0.029) + 0.17, 0.0);
        float s = a.b * 0.45 + b.g * 0.35 + c.a * 0.20;
        // 離水柱多遠（頂點 alpha，RealBlockClass.foamAlpha：64..184 = 0..3 格）：水柱底下整片翻白，往外一團團散開、淡掉
        float rd = (a8 > 56.0 && a8 < 190.0) ? (a8 - 64.0) * (3.0 / 120.0) : 1.0;
        float closeK = 1.0 - smoothstep(0.35, 2.3, rd + (s - 0.5) * 0.8);
        foam = max(smoothstep(0.33, 0.56, s) * 0.9 * closeK, (1.0 - smoothstep(0.0, 0.75, rd)) * 0.85) * exp(-dist * 0.004);
        n = normalize(vec3((a.g - 0.5) * 0.9 + (b.a - 0.5) * 0.6, 1.0, (a.a - 0.5) * 0.9 + (b.r - 0.5) * 0.6));
        if (n0.y < 0.0) n = -n;
        s2 = 0.03;
#endif
    } else if (abs(n0.y) > 0.5) {
        vec2 wp = v_Pos.xz + cameraPosition.xz;
        // 一個像素涵蓋多寬的水面（距離 × 像素張角 / 斜看的程度）：比波長的幾分之一還寬時，那道波就淡掉。
        // 像素張角 = 2 / (P11 · 高)，整理成乘法：WAVE_LEN / (5 · 寬) = WAVE_LEN · |v.y| / 距離 · P11 · 高 / 10
        float k = max(abs(v.y), 0.04) * invDist * abs(gbufferProjection[1][1]) * viewHeight * 0.1;
        vec4 fade = clamp(WAVE_LEN * k - 0.25, 0.0, 1.0), fade2 = clamp(WAVE_LEN2 * k - 0.25, 0.0, 1.0);
#ifdef AB_FLATWATER   // 效能探測：平的水面（不算波浪的法線、細浪的粗糙度）
        n = n0;
#else
        n = waterNormal(wp, frameTimeCounter, fade, fade2);
#endif
#if !defined NETHER && !defined END && !defined AB_NOWROUGH
        // 淡掉的那部分波不是消失，是變成坡度的分布：倒影抹開、菲涅耳變小（和遠景的水同一套）
        s2 = dot(WAVE_VAR, 1.0 - fade * fade) + dot(WAVE_VAR2, 1.0 - fade2 * fade2);
        float sStorm = stormSlopeVar();   // 暴風雨的風浪（water_far.glsl）
        if (s2 + sStorm > 1e-4) s2 = (s2 + sStorm) * waterPatch(wp);
#endif
#if !defined NETHER && !defined END && !defined AB_NOWHITECAP
        // 白浪：風大時浪頭碎成白沫。海面被白沫蓋住的比例 W = 3.84e-6 · U^3.41（Monahan & O'Muircheartaigh 1980，U = 10 m 高的風速）；
        // 風速照天氣估（和 stormSlopeVar 同一套）：大雨 ~8 m/s → W ≈ 0.5 %，雷雨 ~16 m/s → ≈ 5 %。浪頭和風向垂直，白沫沿著浪頭一道道
        // 拉長、往下風漂，幾秒鐘冒出來又散掉；遠到一團白沫不到一個像素時，合成一層淡淡的白（覆蓋率 W，看起來是灰白的暴風雨海面）
        float windU = rf_climate.x * (8.0 + 8.0 * clamp(rf_weather.z, 0.0, 1.0));
        if (windU > 5.0) foam = whitecap(wp, windU, k);
#endif
#ifndef REAL_LITE   // 晴天的管線（REAL_LITE）沒有這段
        if (rf_climate.x > 0.0) {   // 晴天、下雪不必算雨滴的漣漪（液態的雨是 0）
            vec2 rip = rainRipple(wp, frameTimeCounter) * (rf_climate.x * smoothstep(0.85, 0.97, lm.y));
            n = normalize(n + vec3(rip.x, 0.0, rip.y));
        }
#endif
        if (n0.y < 0.0) n = -n;   // 從下面看的同一個水面
    }
    vec2 uv = gl_FragCoord.xy * rf_screen.zw;   // 畫面上的位置（和取樣貼圖的座標一致，兩種後端都是）
    float skyVis = skyLightCurve(lm.y);
#ifdef NETHER
    vec3 l = vec3(0.0, 1.0, 0.0);
    vec3 lightCol = vec3(0.0);
    float sunVis = 0.0;
    vec3 inLight = vec3(0.08);
#else
    vec3 l = rf_lightDir.xyz;
    vec3 lightCol = directLightColor();
    float cloudT = cloudShadowAt(v_Pos) * terrainShadowAt(v_Pos);   // 雲影、山的長影（水面的閃光、照進水裡的光、水底的焦散一起暗下來）
    float sunVis = (rf_held.y > 0.5 ? shadowVisibilityFast(v_Pos, n0) : smoothstep(0.80, 0.97, lm.y)) * cloudT;
#ifdef END
    vec3 inSky = skyAmbient(vec3(0.0, 1.0, 0.0), 1.0);
#else
    vec3 inSky = skyIrradianceUp() * skyVis;
#endif
    vec3 inSun = lightCol * clamp(l.y, 0.0, 1.0) * sunVis;
    vec3 inLight = inSky + inSun;
#endif
    // 附近的火把、燈籠照亮的水（以前水面完全不吃方塊光，火把照不亮池子）
    if (lm.x > 0.07) inLight += blockLight(lm.x);   // 方塊光等級 1 以上（等級 0 是 0.033，見 SKY_DARK）
    inLight += nightVisionLight();   // 夜視藥水
    float cosV = clamp(dot(n, v), 0.0, 1.0);
    vec3 viewPos = (gbufferModelView * vec4(v_Pos, 1.0)).xyz;
    if (isEyeInWater != 1) {
        // 折射：透過水面看到的水底隨水面斜率偏移；偏移後碰到的是水面前方的東西就不偏
        // （RealOpaque：半解析度的不透明畫面，a = 深度）
        // 瀑布：後面的東西被一條條水柱扭得厲害（水柱是圓的、像一排透鏡），而且被落下的水抹成直的一道道
        float refrK = fall ? 0.10 : 0.03;
        vec2 ruv = clamp(uv + (abs(n0.y) > 0.5 ? n.xz : n.xz - n0.xz) * refrK / (1.0 + dist * 0.06), vec2(0.001), vec2(0.999));
        vec4 opq = textureLod(RealOpaque, ruv, 0.0);
        if (opq.a > gl_FragCoord.z) { ruv = uv; opq = textureLod(RealOpaque, uv, 0.0); }   // 反轉深度：越大越近
        float rd = opq.a;
        vec3 behind = opq.rgb;
#ifndef AB_OLDFALLS
        if (fall) {
            // 沿著畫面上「往下」的方向多取三點平均：落下的水把後面的景物抹成直條（像長曝光）
            vec2 dn = (gbufferProjection * vec4(mat3(gbufferModelView) * vec3(0.0, -1.0, 0.0), 0.0)).xy;
            dn = normalize(dn + vec2(0.0, -1e-4)) * (0.012 / (1.0 + dist * 0.08));
            vec3 acc = behind;
            for (int k = 1; k <= 3; k++) {
                vec2 q = clamp(ruv + dn * (float(k) - 1.5), vec2(0.001), vec2(0.999));
                vec4 o = textureLod(RealOpaque, q, 0.0);
                acc += o.a > gl_FragCoord.z ? behind : o.rgb;
            }
            behind = acc * 0.25;
        }
#endif
        vec3 bedView = screenToView(ruv, rd);
        // 後面什麼都沒有：水面往下看（載入範圍邊緣看出去、遠景的水不畫在載入範圍裡）= 深水；水柱、瀑布的側面照舊當 64 格
        float path = isSkyDepth(rd) ? (n0.y > 0.5 ? 4000.0 : 64.0) : length(bedView - viewPos);
#ifdef REAL_SURF
        // 岸邊的碎浪：靜止的水面（不是流動的、瀑布）、往上的面
        if (n0.y > 0.5 && !flow && !isSkyDepth(rd)) {
            float depthB = v_Pos.y - (mat3(gbufferModelViewInverse) * bedView).y;
            foam = max(foam, shoreFoam(v_Pos + cameraPosition, depthB, dist, lm.y));
        }
#endif
        if (sheet) path = min(path, thick);   // 瀑布的後面是空氣，不是一路到底的水（厚度：剛翻過頂端薄、下面被空氣撐開）
        // 載入範圍邊緣：縮小的不透明畫面裡，緊鄰的遠景水面會被當成水底（近遠兩層水疊在一起，一條虛線）——不低於水面的不算水底
        // （2026-12-13：Sodium 真正畫到的邊界比它的圓柱半徑 rf_far.y 少一圈區塊——外面那圈鄰居沒載入它不畫、遠景接手——斜角最多差兩個區塊：48 格）
        if (n0.y > 0.5 && rf_far.y > 1.0 && dot(v_Pos.xz, v_Pos.xz) > sqr(rf_far.y - 48.0)
                && (mat3(gbufferModelViewInverse) * bedView).y > v_Pos.y - 0.4) path = 4000.0;
        vec3 T = exp(-wExt * path);
#ifndef NETHER
        // 水底的陽光：從水面穿過整段水才到水底（越深越暗、越偏藍綠），起伏的水面像透鏡把光聚成焦散的亮紋
        // （water.glsl 的 waterCaustics：水面曲率決定聚散）。不透明畫面裡的水底已經照了沒打折的陽光，
        // 這裡把其中直射光的份量（約七成五）換成穿過水、聚散過的光；水底在影子裡就不動。
        // 水底透上來的不到 3%（深水、混濁、遠處斜看）時看不出來，不必算
        if (!isSkyDepth(rd) && sunVis > 0.0 && l.y > 0.0 && max(T.r, max(T.g, T.b)) > 0.03) {
            vec3 bed = mat3(gbufferModelViewInverse) * bedView;   // 以相機為原點
            float depthW = v_Pos.y - bed.y;
            if (depthW > 0.05) {
                vec3 dl = rf_waterSun.xyz;          // 折射進水裡的陽光（往下走；Java 算好）
                float s = depthW * rf_waterSun.w;   // 斜著穿過的路徑長（rf_waterSun.w = 1 / max(-dl.y, 0.2)）
                float sunBed = rf_held.y > 0.5 ? shadowVisibilityFast(bed + vec3(0.0, 0.05, 0.0), vec3(0.0, 1.0, 0.0)) * cloudT : sunVis;
                vec2 entry = bed.xz + cameraPosition.xz - dl.xz * s;
#ifdef AB_NOCAUSTICS   // 效能探測：水底的焦散
                float caus = 1.0;
#else
                float caus = waterCaustics(entry, depthW, frameTimeCounter, length(bed) * rf_sky0.x);
#endif
                behind *= mix(vec3(1.0), exp(-wExt * s) * caus, 0.75 * sunBed * smoothstep(0.0, 0.15, l.y));
            }
        }
#endif
#ifndef NETHER
        // 水裡的散射強烈偏向前方（Mobley《Light and Water》；海水的相位函數）：迎著低低的太陽看進水裡，陽光穿過波浪透出
        // 青綠的光；背著太陽往下看是深藍。視線折射進水裡的方向對上折射進水裡的陽光（反方向 = 朝向光源），HG g = 0.5，
        // 乘上 4π（等向時 = 1，和天空光、方塊光一樣代入 waterInscatter 的 1/4π）
        vec3 rdW = refract(-v, n, 0.75);
        float ph = phaseHG(-dot(rdW, rf_waterSun.xyz), 0.5) * (4.0 * PI);
        vec3 inScat = inLight + inSun * (ph - 1.0);
#else
        vec3 inScat = inLight;
#endif
        vec3 under = behind * T + waterInscatter(inScat, T, wScat, wExt);
#if !defined NETHER && !defined END
        vec3 nr = n;
        vec2 vh = v.xz * inversesqrt(max(dot(v.xz, v.xz), 1e-6));
        if (s2 > 1e-4) nr = normalize(n + vec3(vh.x, 0.0, vh.y) * waterTilt(s2, max(v.y, 0.0)));
        float F = fresnelSchlick(clamp(dot(nr, v), 0.0, 1.0), 0.02);
        vec3 r = reflect(-v, nr);
        vec3 refl = (s2 > 3e-4 ? waterSky(v, nr, vh, s2) : skyRadiance(r)) * skyVis;
        float alphaW = sqrt(0.000144 + 2.0 * s2);
#else
        vec3 nr = n;
        float F = fresnelSchlick(cosV, 0.02);
        vec3 r = reflect(-v, n);
        vec3 refl = skyRadiance(r) * skyVis;
        const float alphaW = 0.012;
#endif
        // 水面反射：畫面裡看得到的地形。幾乎垂直往下看的水面反射只有百分之二到五，看不出來，不必找
        bool wantSsr = rf_held.z > 0.5 && n0.y > 0.5 && F > 0.06;
#if defined REAL_FINE_DERIV && defined SSR_QUAD
        // （預設不用）一個 2x2 quad 只有左上那個像素找反射，結果用導數傳給另外三個（dFdxFine / dFdyFine 在 quad 裡交換）。
        // 2026-12-01 原生 4K、同一場 A/B：只省 0.014 ms（整個 warp 照樣跑步進的迴圈，省的只是取樣），斜看水池時對岸草叢的倒影
        // 少了細節——不值得。傳值的導數要在 quad 的四個像素都會走到的地方算：這裡不在任何依像素分歧的分支裡
        ivec2 qd = ivec2(gl_FragCoord.xy) & 1;
        vec4 ssr = vec4(0.0);
        if (wantSsr && qd.x == 0 && qd.y == 0) ssr = waterReflection(viewPos, nr, r, refl, F, true);
        ssr = qd.x == 1 ? ssr - dFdxFine(ssr) : ssr;   // (1, y) 拿到 (0, y) 的值
        ssr = qd.y == 1 ? ssr - dFdyFine(ssr) : ssr;   // (x, 1) 拿到 (x, 0) 的值 = 左上的
        if (!wantSsr) ssr = vec4(0.0);
#elif defined SSR_SHARED
        // 整個 quad 一起走（只要有一個片段要倒影）：quadSum 在四個片段都會走到的地方
        vec4 ssr = vec4(0.0);
        quadInit();
        if (quadSum(wantSsr ? 1.0 : 0.0) > 0.0) ssr = waterReflection(viewPos, nr, r, refl, F, wantSsr);
        if (!wantSsr) ssr = vec4(0.0);
#else
        vec4 ssr = vec4(0.0);
        if (wantSsr) ssr = waterReflection(viewPos, nr, r, refl, F, true);
#endif
#if !defined NETHER && !defined END && !defined AB_NOREFLOCC && defined REAL_VK
        // 畫面裡找不到倒影的部分：那個方向被山壁、樹冠擋住，倒映的是它們（約略：反照率 0.2、照到一半天光和兩成陽光的岩壁、
        // 樹葉），不是天空。幾乎垂直往下看（菲涅耳 < 3%）的水面反射本來就看不出來，不查
        if (ssr.a < 0.99 && F > 0.03 && dist < 110.0) {
            float rv = reflSkyVis(v_Pos + cameraPosition, r);
            if (rv < 1.0) refl = mix((inSky * 0.4 + lightCol * (0.2 * sunVis)) * (0.2 / PI), refl, rv);
        }
#endif
        if (ssr.a > 0.0) refl = mix(refl, ssr.rgb, ssr.a);
        vec3 color = mix(under, refl, F);
#ifndef NETHER
        // 太陽（月亮）的閃光：近乎鏡面的 GGX
        vec3 h = normalize(v + l);
        float NdotL = clamp(dot(n, l), 0.0, 1.0);
        float spec = fresnelSchlick(clamp(dot(v, h), 0.0, 1.0), 0.02) * ggxDV(clamp(dot(n, h), 0.0, 1.0), max(cosV, 0.001), max(NdotL, 0.001), alphaW) * NdotL;
        color += lightCol * sunVis * min(spec, 600.0);
#if !defined AB_NOBLOCKSPEC && defined REAL_VK
        // 火把、燈籠映在水面上：被波浪拉成一條條晃動的光（blockSpecular；粗糙度和太陽的閃光一樣，看不清的細浪變成的坡度變異數）。
        // 螢幕空間反射已經映出那個光源的地方不重複加（× 1 − 可信度）
        if (lm.x > 0.07 && dist < 48.0 && rf_camFrac.w > 0.5) {
            blockSpecSource(v_Pos, n0, 1.0 - ssr.a);
            if (g_blockSpec.w > 0.0) color += blockSpecular(n, v, max(cosV, 0.001), alphaW, vec3(0.02), lm.x);
        }
#endif
        // 水花：打進水裡的氣泡，白色、幾乎朗伯（反照率 0.8），陽光從背後也透得過來
        if (foam > 0.0) {
            vec3 Ef = inSky * 0.75 + lightCol * (sunVis * (0.30 + 0.70 * saturate(dot(n, l)))) + (lm.x > 0.07 ? blockLight(lm.x) : vec3(0.0))
                    + nightVisionLight();
            // 瀑布的白水是一整團打進空氣的水（多次散射，反照率高、幾乎不透光）；池裡的白沫是一層浮在水面上的泡泡
            color = mix(color, Ef * (0.8 / PI), foam * (fall ? 0.94 : 0.85));
        }
#endif
        return color;
    }
    // 從水下往上看：斯涅爾窗。超過臨界角時水面像鏡子一樣反射下方的水
    float sinT2 = 1.7689 * (1.0 - cosV * cosV);
    vec3 deep = waterInscatter(inLight, vec3(0.0), wScat, wExt);
#if !defined NETHER && !defined END && !defined AB_NOTIR && !defined SSR_SHARED
    // 全反射（48.6° 以外整面反射；窗邊照菲涅耳）：水面從下面看是一面鏡子，映出水底、岸壁、水裡的東西。以前一律回傳深水的顏色，
    // 畫面上方三分之一一片平平的藍。映到的東西照水面到它那段水路吸收、散射（和水面往下看的水底同一套）；
    // 找不到（畫面外、太遠、沒開倒影）照舊是深水的顏色。AB_NOTIR = 以前
    vec3 mirror = deep;
    float Fm = sinT2 >= 1.0 ? 1.0 : fresnelSchlick(sqrt(1.0 - sinT2), 0.02);
    if (rf_held.z > 0.5 && Fm > 0.06 && dist < 64.0) {
        float segM;
        vec3 viewNm = normalize(mat3(gbufferModelView) * n);
        vec4 hitM = waterSsr(viewPos, viewNm, fract(ign(gl_FragCoord.xy) + rf_noise.x), Fm, segM);
        if (hitM.a > 0.0) {
            vec3 Tm = exp(-wExt * segM);
            mirror = mix(deep, hitM.rgb * Tm + waterInscatter(inLight, Tm, wScat, wExt), hitM.a);
        }
    }
    if (sinT2 >= 1.0) return mirror;
#else
    vec3 mirror = deep;
    if (sinT2 >= 1.0) return deep;
#endif
#if defined NETHER || defined END || defined AB_NOUW
    vec3 above = textureLod(RealOpaque, uv, 0.0).rgb;
#else
    // 窗裡看的是折射後的方向（離開水面時偏離法線：整個天空被壓進正上方約 97° 的圓錐，越靠窗的邊緣越扁，岸邊的東西擠在
    // 窗的邊緣）。折射方向往外 24 格的點投到畫面上：那裡有水面上方的東西（岸、樹、橋）就拿它的顏色，否則是含雲的天空。
    // 水裡看到的輻射亮度是空氣裡的 n² = 1.77 倍（輻射亮度 / n² 不變），再乘菲涅耳的穿透
    vec3 rOut = refract(-v, n, 1.33);
    vec3 above = skyRadiance(rOut);
    vec3 qs = viewToScreen((gbufferModelView * vec4(v_Pos + rOut * 24.0, 1.0)).xyz);
    if (all(greaterThan(qs.xy, vec2(0.0))) && all(lessThan(qs.xy, vec2(1.0)))) {
        vec4 o = textureLod(RealOpaque, qs.xy, 0.0);
        if (!isSkyDepth(o.a) && viewToPlayer(screenToView(qs.xy, o.a)).y > v_Pos.y + 0.3) above = o.rgb;
    }
    // 太陽：折射後的方向對上太陽時，一團被細小波浪抹開（約 1°）的亮光
    float th2 = 2.0 * max(1.0 - dot(rOut, l), 0.0);
    above += lightCol * (sunVis * exp(-th2 * 2200.0) * 700.0);
    above = min(above * 1.77, vec3(60000.0));
#endif
    return mix(above, mirror, fresnelSchlick(sqrt(1.0 - sinT2), 0.02));
}

// 岩漿，像水一樣看得穿（岩漿在半透明那一層：RealSodiumLavaLayerMixin）。表面照 lava.glsl（原版貼圖的顏色、繩紋、慢慢起伏的長浪），
// 後面的東西（岩漿池的底、沉在裡面的方塊）被折射、照深度被吸收：紅光走得最遠，淺的地方看得到底、橘紅色的；
// 越深岩漿自己的光越多（發光又吸收的介質：L = 後面 × T + 自己的光 × (1 − T)），一兩格以下就只剩它的光。
// 液面光滑，倒映天空、太陽（地獄：被岩漿照亮的煙霧）。n0 = 幾何法線（朝向鏡頭），texRgb = 原版岩漿貼圖這一點的顏色
vec3 shadeLava(vec3 n0, vec2 lm, vec3 texRgb) {
    float invDist = inversesqrt(max(dot(v_Pos, v_Pos), 1e-8));
    float dist = dot(v_Pos, v_Pos) * invDist;
    vec3 v = -v_Pos * invDist;
    bool side = abs(n0.y) <= 0.5;
    float pxw = dist * rf_sky0.x / max(abs(dot(n0, v)), 0.12);
    vec3 n;
    float lavaMod = lavaSurface(v_Pos + cameraPosition, n0, pxw, n);
    vec3 glow = srgbToLinear(clamp(texRgb, 0.0, 1.0)) * (lavaMod * lavaGain(lm.y));
    // 後面：折射偏移後的不透明畫面（RealOpaque，a = 深度），碰到岩漿前面的東西就不偏
    vec2 uv = gl_FragCoord.xy * rf_screen.zw;
    vec3 viewPos = (gbufferModelView * vec4(v_Pos, 1.0)).xyz;
    vec2 ruv = clamp(uv + (side ? n.xz - n0.xz : n.xz) * 0.04 / (1.0 + dist * 0.06), vec2(0.001), vec2(0.999));
    vec4 opq = textureLod(RealOpaque, ruv, 0.0);
    if (opq.a > gl_FragCoord.z) { ruv = uv; opq = textureLod(RealOpaque, uv, 0.0); }
    float path = isSkyDepth(opq.a) ? 64.0 : length(screenToView(ruv, opq.a) - viewPos);
    if (side) path = min(path, 0.6);   // 往下流的岩漿瀑布：薄薄一層
    const vec3 LAVA_EXT = vec3(0.22, 0.50, 1.00);   // 每格的消光：紅光走得最遠（一格深約剩 80 %、61 %、37 %）
    vec3 T = exp(-LAVA_EXT * path);
    // 表面那層圖案（原版貼圖、繩紋）一直都在，四成；其餘六成是越深越多的岩漿本身的光——淺的地方看得到底。
    // 池底：照亮它的光（陽光、岩漿滿格的方塊光）本來就要先穿過岩漿才到得了底，再穿回來被看見：衰減兩次（不然一格深的
    // 岩漿下面，被方塊光照得比岩漿還亮的地面透上來，整片岩漿泛白）
    vec3 body = opq.rgb * (T * T) + glow * (0.4 + 0.6 * (1.0 - T));
    float cosV = clamp(dot(n, v), 0.0, 1.0);
    float F = fresnelSchlick(cosV, 0.05);
#if !defined NETHER && !defined END
    vec3 refl = skyRadiance(reflect(-v, n)) * skyLightCurve(lm.y);
    vec3 l = rf_lightDir.xyz;
    vec3 h = normalize(v + l);
    float NdotL = clamp(dot(n, l), 0.0, 1.0);
    float sunVis = smoothstep(0.80, 0.97, lm.y) * cloudShadowAt(v_Pos);
    // 太陽的反光：比水粗一點（黏稠的液面、表面有繩紋），一片柔和的亮光，不是一條條刺眼的白線
    float spec = fresnelSchlick(clamp(dot(v, h), 0.0, 1.0), 0.05) * ggxDV(clamp(dot(n, h), 0.0, 1.0), max(cosV, 0.001), max(NdotL, 0.001), 0.14) * NdotL;
    return mix(body, refl, F) + directLightColor() * (sunVis * min(spec, 40.0));
#else
    return mix(body, srgbToLinear(fogColor) * 0.5, F);   // 地獄、末地：倒映著被照亮的煙霧
#endif
}
#endif
#if !defined NETHER && !defined END && defined REAL_VK && !defined REAL_TRANSLUCENT && !defined ALPHA_CUTOUT && !defined AB_NOSHORE
// 岸邊的濕沙：水線上一兩格內的多孔材質（沙、泥、礫石、黏土）被浪打濕——吸了水的孔隙讓光在裡面多走幾趟、多被吸收（Lagarde：
// 暗一點、亮滑，和下雨同一套）。浪一陣陣沖上來又退下去：濕的那條帶子跟著上下。頂面高度圖（RealHeightMap）每格記著周圍
// 7 x 7 欄有多少水面（b）、那些水面多高（a）。回傳濕的程度 0..1
// （水面的管線在上面 REAL_TRANSLUCENT 那段宣告 RealHeight；這段只編進不透明的地形）
uniform sampler2D RealHeight;
float shoreWetness(vec3 pos, float porosity) {
    // 只有沙類（材質表的孔隙率 1.0：沙、紅沙、礫石）：其他方塊每個像素多讀一次高度圖，中午的實心地形多 0.02 ms
    if (porosity < 0.95 || rf_world.x < 0.5 || dot(pos.xz, pos.xz) > 118.0 * 118.0) return 0.0;
    vec3 wp = pos + cameraPosition;
    vec4 h = textureLod(RealHeight, wp.xz * (1.0 / 256.0), 0.0);
    if (h.b < 0.02) return 0.0;
    float dh = wp.y - h.a;   // 高出水面多少
    float swash = 0.3 * sin(frameTimeCounter * 0.7 + dot(wp.xz, vec2(0.11, 0.07)));
    return (1.0 - smoothstep(0.5 + swash, 1.7 + swash, dh)) * smoothstep(0.02, 0.2, h.b);
}
#define REAL_SHORE
#endif

void main() {
#ifdef REAL_BRICK
    g_brickDir = normalize(b_Pos);
    g_brickDx = dFdx(g_brickDir);
    g_brickDy = dFdy(g_brickDir);
    if (!brickTrace()) discard;
#ifdef AB_BRICKFLAT
    // 效能探測：走完格子就輸出（不打光）——磚的成本裡走格子、光柵化佔多少
    fragColor = vec4(v_Color.rgb * 0.2, 1.0);
    return;
#endif
#if BRICK_DEBUG == 13
    // 除錯：固定取草方塊側面的中央（泥土，應該 R > G）：左半畫面照原樣、右半上下翻轉；R > G 輸出紅，否則綠
    {
        vec2 uv = vec2(1416.0 / 4096.0, 392.0 / 2048.0);
        if (gl_FragCoord.x > rf_screen.x * 0.5) uv.y = 1.0 - uv.y;
        vec3 t = textureLod(u_BlockTex, uv, 0.0).rgb;
        fragColor = vec4((t.r > t.g ? vec3(1, 0, 0) : vec3(0, 1, 0)) * 60.0, 1.0);
        return;
    }
#endif
#if BRICK_DEBUG == 12
    // 除錯：這一面的貼圖格 = 草方塊側面（0x18058）紅、草頂（0x21058）黃、泥土（0x2d049）洋紅、其他藍
    {
        uint cellw = g_brickPe & 0xFFFFFFu;
        vec3 c = cellw == 0x18058u ? vec3(1, 0, 0) : cellw == 0x21058u ? vec3(1, 1, 0) : cellw == 0x2d049u ? vec3(1, 0, 1) : vec3(0, 0, 1);
        fragColor = vec4(c * 60.0, 1.0);
        return;
    }
#endif
#if BRICK_DEBUG == 11
    // 除錯：固定取草方塊側面的中央（1408+8, 384+8 / 4096x2048），上半畫面照原樣、下半上下翻轉
    {
        vec2 uv = vec2(1416.0 / 4096.0, 392.0 / 2048.0);
        if (gl_FragCoord.y > rf_screen.y * 0.5) uv.y = 1.0 - uv.y;
        fragColor = vec4(textureLod(u_BlockTex, uv, 0.0).rgb * 40.0, 1.0);
        return;
    }
#endif
#if BRICK_DEBUG == 10
    // 除錯：r = 這一面的貼圖吃不吃色調、g = 調色盤編號 / 8、b = 面（0 頂、0.5 側、1 底）——輸出很大，曝光壓不掉
    fragColor = vec4(vec3((g_brickPe & (1u << 24u)) != 0u ? 50.0 : 0.0, float(g_brickRec & 255u) * 6.0, float(g_brickFace) * 25.0), 1.0);
    return;
#endif
#if BRICK_DEBUG == 1
    // 除錯：頂面紅、側面綠、底面藍（S1MP1E_BRICK_DEBUG=1）
    fragColor = vec4(g_brickFace == 0 ? vec3(0.8, 0.1, 0.1) : g_brickFace == 1 ? vec3(0.1, 0.8, 0.1) : vec3(0.1, 0.1, 0.8), 1.0);
    return;
#endif
#endif
    int blockClass = v_Class & 31;   // 第 5..7 位是合併過的面的鋪法（terrain.vsh）
    // 草花（交叉面片）照地面的方式打光：法線朝上，不必算。方塊類別是 flat 的（同一個三角形一樣），一個 2x2 的 quad 裡
    // 不會分歧，分支裡的 dFdx / dFdy 照樣正確
    bool plant = blockClass == CLASS_PLANTS || blockClass == CLASS_TALL_TOP;
    bool foliage = plant || blockClass == CLASS_LEAVES;

    // ---- 法線：方塊的面是平的，用相鄰像素的位置差算出面的法線（Sodium 的頂點格式沒有法線），翻成朝向相機
    vec3 n = vec3(0.0, 1.0, 0.0);
#ifdef REAL_BRICK
    n = g_brickN;   // 走格子時知道打到哪一面（相鄰像素可能打到不同的格子，導數不可靠）
#else
    if (!plant) {
        n = normalize(cross(dFdx(v_Pos), dFdy(v_Pos)));
        if (dot(n, v_Pos) > 0.0) n = -n;
    }
#endif
    vec2 lm = clamp(v_Light * (16.0 / 15.0), 0.0, 1.0);

#ifdef REAL_TRANSLUCENT
    if (blockClass == CLASS_WATER || blockClass >= CLASS_WATER_FLOW) {
        // 水不用方塊貼圖：在取樣之前就分出去（以前每個水的片段白做一次三線性取樣和 mip 計算）
        fragColor = vec4(sceneDither(shadeWater(n, lm, blockClass), gl_FragCoord.xy), 1.0);   // 不透明的寫入：水已經把後面的畫面算進去了
        return;
    }
#endif
    // 貼圖集上的像素座標與它的導數（取樣、表面凹凸共用）
    vec2 tsize = rf_tex.xy;
#ifndef REAL_BRICK
    if (abs(tsize.x * u_TexelSize.x - 1.0) > 0.001) tsize = 1.0 / u_TexelSize;
#endif
#if !defined ALPHA_CUTOUT && !defined REAL_TRANSLUCENT
    // 鋪貼圖的面（v_Class 第 5..7 位）：貼圖中央從帶頭頂點拿（共用頂點時其他角的貼圖座標是別的面的）
    vec2 texT = ((v_Class >> 5) != 0 ? v_TexFlat : v_TexCoord) * tsize;
#else
    vec2 texT = v_TexCoord * tsize;
#endif
    vec2 texDx = dFdx(texT), texDy = dFdy(texT);
    vec2 texLo = vec2(-1e9), texHi = vec2(1e9);
#if !defined ALPHA_CUTOUT && !defined REAL_TRANSLUCENT
    // 鋪貼圖：合併過的實心面（TerrainMerge 的扇形，一個面跨好幾格）每個頂點都給貼圖的正中央（內插出來是常數），
    // 這裡照世界座標的小數部分一格一格鋪回去。鋪法 D（v_Class 第 5..7 位 − 1）：面上的座標 (a, b)（Y 面 (x, z)、Z 面 (x, y)、
    // X 面 (z, y)），第 2 位交換 a、b，第 0 位 u 反過來、第 1 位 v 反過來（原版方塊的隨機旋轉、鏡像）。貼圖的位置從中央點算
    // （只合併 16x16、對齊 16 的貼圖）；mip 層照連續的座標算，格線上不會跳；取樣不出這張貼圖。和沒合併的一模一樣
    int tileCode = v_Class >> 5;
    if (tileCode != 0) {
        vec3 wp = v_Pos + rf_camFrac.xyz;
        vec3 an = abs(n);
        vec2 ab = an.y > 0.5 ? wp.xz : (an.z > 0.5 ? wp.xy : wp.zy);
        // 代碼 1..6 = 固定的鋪法 0、1、2、3、5、6；7 = 隨機（有隨機旋轉、鏡像變體的方塊：照這格方塊的世界座標雜湊挑一種）
        int D = tileCode == 1 ? 0 : tileCode <= 4 ? tileCode - 1 : tileCode;
        if (tileCode == 7) {
            ivec3 bp = ivec3(floor(wp - n * 0.5) + round(cameraPosition - rf_camFrac.xyz));   // 這個面後面的那格方塊
            uint h = uint(bp.x) * 73856093u ^ uint(bp.y) * 19349663u ^ uint(bp.z) * 83492791u;
            h ^= h >> 13;
            h *= 0x5bd1e995u;
            h ^= h >> 15;
            D = int(h & 7u);
        }
        vec2 s = (D & 4) != 0 ? ab.yx : ab;
        if ((D & 1) != 0) s.x = -s.x;
        if ((D & 2) != 0) s.y = -s.y;
        vec2 cell = floor(texT * (1.0 / 16.0)) * 16.0;
        texT = cell + fract(s) * 16.0;
#ifdef REAL_BRICK
        {
            // 貼圖的足跡（每個像素幾個貼圖像素）直接由距離與斜看的程度算：一個像素的張角 × 距離 / cos（斜看拉長），
            // 和網格取 mip 的方式（兩個導數取大的）等價。不用 dFdx(位置)：相鄰像素打到不同的格子、不同的面時位置會跳；
            // 光線微分在貼著平面的視線上會除以零（2026-12-04：貼圖座標變 NaN，整片取到同一個顏色）
            float pix = 2.0 / (abs(gbufferProjection[1][1]) * viewHeight);
#ifdef REAL_VRS
            if (gl_ShadingRateEXT != 0) pix *= 2.0;   // 一次著色 2x2：和網格的導數一樣是兩個像素的差（sampleTexelsT 再扣回一些）
#endif
            float fp = 16.0 * length(v_Pos) * pix / max(abs(dot(n, g_brickDir)), 0.08);
            texDx = vec2(fp, 0.0);
            texDy = vec2(0.0, fp);
#if BRICK_DEBUG == 2
            texDx = vec2(0.0);   // 除錯：最細的 mip（S1MP1E_BRICK_DEBUG=2）
            texDy = vec2(0.0);
#endif
        }
#else
        texDx = dFdx(s) * 16.0;
        texDy = dFdy(s) * 16.0;
#endif
        texLo = cell + 0.5;
        texHi = cell + 15.5;
    }
#endif
    vec4 tex = sampleTexelsT(u_BlockTex, texT, texDx, texDy, texLo, texHi);
#if defined REAL_BRICK && BRICK_DEBUG == 3
    fragColor = vec4(tex.rgb, 1.0);   // 除錯：貼圖原色（S1MP1E_BRICK_DEBUG=3）
    return;
#elif defined REAL_BRICK && BRICK_DEBUG == 4
    fragColor = vec4(v_Color.rgb, 1.0);   // 除錯：頂點色（色調）
    return;
#elif defined REAL_BRICK && BRICK_DEBUG == 8
    fragColor = vec4(sampleTexelsT(u_BlockTex, texT, vec2(1.0, 0.0), vec2(0.0, 1.0), texLo, texHi).rgb, 1.0);   // 除錯：鋪好的座標、固定 mip 0
    return;
#elif defined REAL_BRICK && BRICK_DEBUG == 9
    {
        // 除錯：mip 層級分段上色（<1 紅、1-2 綠、2-3 藍、3-4 黃、>=4 白），亮度很大、曝光壓不掉
        float m = 0.5 * log2(max(dot(texDx, texDx), dot(texDy, texDy))) + rf_tex.z;
        vec3 c = m < 1.0 ? vec3(1, 0, 0) : m < 2.0 ? vec3(0, 1, 0) : m < 3.0 ? vec3(0, 0, 1) : m < 4.0 ? vec3(1, 1, 0) : vec3(1);
        fragColor = vec4(c * 60.0, 1.0);
        return;
    }
#elif defined REAL_BRICK && BRICK_DEBUG == 6
    fragColor = vec4(textureLod(u_BlockTex, v_TexFlat, 0.0).rgb, 1.0);   // 除錯：直接取精靈中央（最細的 mip）
    return;
#elif defined REAL_BRICK && BRICK_DEBUG == 7
    fragColor = vec4(u_TexelSize * 4096.0, rf_tex.x / 8192.0, 1.0);   // 除錯：u_TexelSize（貼圖集 4096 寬時 = 1）與 rf_tex
    return;
#elif defined REAL_BRICK && BRICK_DEBUG == 5
    fragColor = vec4(fract(texT / 16.0), fract(floor(texT.x / 16.0) / 7.0), 1.0);   // 除錯：貼圖座標（格內位置、哪一格）
    return;
#endif
#if defined ALPHA_CUTOUT && defined REAL_VRS && defined REAL_CUT_MASK && !defined AB_CUTCOARSE
    // 粗著色的片段（樹葉、草在 terrain.vsh 照距離 2x2 / 1x2）：顏色算一次，透明度門檻每個像素各自做——在每個像素的中心
    // （片段中心 ± 半個像素，導數是粗片段之間的差：除以寬高才是一個像素）取透明度，過門檻的像素設進 gl_SampleMask（和硬體的覆蓋 AND）。
    // 位元：Vulkan 規格的覆蓋索引 j = (fw·fh − 1) − (px + py·fw)（片段左上那個像素是最高位）。四個都沒過才整個丟掉
    if (gl_ShadingRateEXT != 0) {
        int fw = (gl_ShadingRateEXT & gl_ShadingRateFlag2HorizontalPixelsEXT) != 0 ? 2 : 1;
        int fh = (gl_ShadingRateEXT & gl_ShadingRateFlag2VerticalPixelsEXT) != 0 ? 2 : 1;
        vec2 dxp = texDx / float(fw), dyp = texDy / float(fh);
        int cm = 0;
        for (int py = 0; py < fh; py++) {
            for (int px = 0; px < fw; px++) {
                vec2 o = vec2(float(px) + 0.5 - 0.5 * float(fw), float(py) + 0.5 - 0.5 * float(fh));
                if (alphaTexelsT(u_BlockTex, texT + dxp * o.x + dyp * o.y, dxp, dyp, texLo, texHi) >= ALPHA_CUTOUT)
                    cm |= 1 << (fw * fh - 1 - (px + py * fw));
            }
        }
        if (cm == 0) discard;
        gl_SampleMask[0] = cm;
    } else {
        if (tex.a < ALPHA_CUTOUT) discard;
        gl_SampleMask[0] = -1;
    }
#elif defined ALPHA_CUTOUT
    if (tex.a < ALPHA_CUTOUT) discard;
#endif
#ifdef REAL_TRANSLUCENT
    // 岩漿（在半透明那一層）：像水一樣看得穿（shadeLava）
    if (blockClass == CLASS_LAVA) {
        fragColor = vec4(sceneDither(shadeLava(n, lm, tex.rgb), gl_FragCoord.xy), 1.0);
        return;
    }
#endif
    // 頂點 AO：我們畫地形時 Sodium 把原版平滑光照的角落陰影（× 面亮度）放在頂點顏色的 alpha（0..254，GrassTint.shade），
    // 顏色只剩生態域的色調；alpha 255 = AO 和面亮度乘在顏色裡的舊網格（剛切換、還沒重建完的區塊）。三角形內是同一種
#ifdef AB_NOAOSPLIT   // 畫面 A/B：當成舊的網格（AO 乘在顏色裡）
    const bool aoSplit = false;
#else
    bool aoSplit = v_Color.a < 0.999;
#endif
    float alpha = aoSplit ? tex.a : tex.a * v_Color.a;
    // 距離與視線方向只算一次（一個 inversesqrt），AO、高光、手上的光源共用
    float d2 = dot(v_Pos, v_Pos);
    float invDist = inversesqrt(max(d2, 1e-12));
    float dist = d2 * invDist;
    vec3 v = -v_Pos * invDist;
#ifndef REAL_TRANSLUCENT
    // 畫面光照緩衝的取樣提早發出，等它回來的時間和下面的陰影查表重疊
    vec4 sl = screenLight(dist);
    float ao = sl.x;
#ifndef AB_NOBLOCKSH2
    // 方塊光陰影 × 圓形衰減（gtao.fsh 算在反彈光緩衝的 a）：只在有方塊光、畫面光照緩衝對得上的地方讀
    if (lm.x > 0.07 && sl.w > 0.5 && rf_camFrac.w > 0.5) g_blockShadow = textureLod(RealGI, gl_FragCoord.xy * rf_screen.zw, 0.0).a;
#endif
#else
    vec4 sl = vec4(1.0, 1.0, 1.0, 0.0);
    float ao = 1.0;
#endif
#ifndef NETHER
    // 生物、玩家、盔甲架、掉落物的影子（entity_shadow.glsl：鏡頭附近每幀重畫的深度圖；只有附近有這些東西的格子才查）。
    // 在這裡（同時存活的變數還少）先查好、之後只留一個數：放在打光那段中間查，暫存器用量變高，整個地形慢 0.026 ms
    // 背光的面（葉子、草除外：它們背面也透光）不必查
    float es = foliage || dot(n, rf_lightDir.xyz) > 0.0 ? entityShadow(v_Pos + n * 0.02, dist) : 1.0;
#endif
    // 打光用的法線：近處加上貼圖的凹凸（陰影、屏幕光照的取樣照舊用幾何法線 n）
    vec3 nb = n;
#if !defined REAL_TRANSLUCENT && !defined AB_NORELIEF && !defined NETHER
    // 導數要在分支外面算（分支裡各個像素走不同的路，導數就不對）
    vec2 rt = texT;                       // 合併過的面已經照世界座標鋪好
    vec2 rdu1 = texDx, rdu2 = texDy;
    vec3 rdp1 = dFdx(v_Pos), rdp2 = dFdy(v_Pos);
    if (!foliage && dist < 26.0) nb = reliefNormal(n, 1.0 - smoothstep(12.0, 26.0, dist), rt, rdu1, rdu2, rdp1, rdp2);
#ifndef AB_NOBLOCKDIR
    // 方塊光的方向：光照等級往光源的方向一格加一級，表面上的梯度就指向光源（有方向的光照圖；梯度越陡 = 光越貼著表面來）。
    // 火把照亮的牆、地板因此看得到貼圖的凹凸（以前方塊光不看法線，火光下的石磚是平的）
    vec2 rdl = vec2(dFdx(lm.x), dFdy(lm.x));
    if (lm.x > 0.07 && !foliage && dist < 26.0) {
        vec3 c1 = cross(rdp2, n), c2 = cross(n, rdp1);
        float det = dot(rdp1, c1);
        vec3 lg = (c1 * rdl.x + c2 * rdl.y) * (15.0 / (abs(det) < 1e-9 ? 1e-9 : det));   // 每格幾級，朝光源
        float gl = length(lg), gt = min(gl, 1.0);
        vec3 bl = normalize(lg * (gt / max(gl, 1e-4)) + n * (1.05 - 0.6 * gt));
        g_blockDir = (0.30 + 0.70 * saturate(dot(nb, bl))) / (0.30 + 0.70 * max(dot(n, bl), 0.05));
    }
#endif
#endif
#if !defined REAL_LITE || defined REAL_MID
    // 彩色的方塊光（light_volume.glsl）：附近有靈魂火把、紅石、海燈籠這些時，方塊光的色相照光源（只編在完整與中間版的管線裡：
    // 範圍裡有彩色的光時 Java 換中間版，Real.terrainVariant）
    // 光照等級至少 1（Sodium 把光照座標夾在 8/256 以上，等級 0 也不是 0：lm.x 約 0.033）
    if (lm.x > 0.07) g_blockLightColour = blockLightColourAt(v_Pos, n);
#endif

    // ---- 表面顏色：原版把面的亮度（上 1.0、下 0.5、南北 0.8、東西 0.6）乘進了頂點顏色，物理光照自己會算，這裡除掉
    vec3 an = abs(n);
    float invShade = plant ? 1.0 : an.y >= max(an.x, an.z) ? (n.y > 0.0 ? 1.0 : 2.0) : (an.z >= an.x ? 1.25 : 1.0 / 0.6);   // 面亮度的倒數
    // 原版的角落陰影只壓暗間接光（天空光、反彈光、方塊光）：直射的陽光有陰影貼圖，不該被它壓暗——以前它乘在顏色裡，
    // 向陽的牆腳有一條暗帶、被陽光照到的樹冠有方格紋。和畫面空間的環境光遮蔽取比較暗的那個（同一個遮擋不要算兩次）
    float vertAO = aoSplit ? saturate(v_Color.a * (255.0 / 254.0) * invShade) : 1.0;
    ao = min(ao, vertAO);
    // 大片草地、樹林的大範圍深淺、黃綠變化：Sodium 建網格時已經乘進頂點顏色（GrassTint.java；以前在這裡每個片段取兩次噪聲）
    vec3 albedo = srgbToLinear(clamp(tex.rgb * v_Color.rgb * (aoSplit ? 1.0 : invShade), 0.0, 1.0));
#if defined REAL_PROF_UNLIT || defined AB_UNLIT   // 效能剖析：不打光（AB_UNLIT：同一場 A/B 量打光的成本）
    fragColor = vec4(albedo * 30.0, alpha);
    return;
#endif
#if defined AB_FARCHEAP && !defined NETHER && !defined END && !defined REAL_TRANSLUCENT
    // 效能探測：160 格外用最簡單的打光（天空光 + 光照圖的陽光），量「遠處用精簡版著色器」能省多少
    if (dist > 160.0) {
        vec3 lf = rf_lightDir.xyz;
        vec3 ef = skyAmbient(n, lm.y) * ao + directLightColor() * (max(dot(n, lf), 0.0) * smoothstep(0.80, 0.97, lm.y) * sl.y);
        fragColor = vec4(sceneDither(albedo / PI * ef, gl_FragCoord.xy), alpha);
        return;
    }
#endif

    // ---- 手上拿著光源：手邊的點光源（lighting.glsl 的 heldLightAt，下面打完光再加上去）

    // ---- 自發光：依貼圖亮度（螢石、岩漿整塊亮；火把、燈籠只有亮的像素；紅石的發光部位是飽和色）
    float emission = 0.0, emissionGain = 14.0;
    vec3 lavaEmit = vec3(0.0);     // 岩漿表面的發光（lava.glsl；不照「反照率 × 倍率」算）
    float lavaSmooth = -1.0;       // 岩漿表面的光滑度（熔岩光滑、殼粗糙；< 0 = 不是岩漿）
    float lavaF0 = 0.05;           // 岩漿表面的 F0（熔岩的折射率約 1.6）
    if (blockClass == CLASS_EMISSIVE) { emission = 1.0; emissionGain = 9.0; }
#if !defined REAL_TRANSLUCENT && !defined AB_NOLAVA && !defined ALPHA_CUTOUT
    // 岩漿（lava.glsl：原版貼圖的顏色、繩紋、像水面一樣起伏的光滑液面）。平常岩漿在半透明那一段畫（看得穿，shadeLava）；
    // 這裡是它還在不透明那一層時（A/B 的 opaquelava、區塊還沒重建完）：同樣的表面，只是看不穿
    else if (blockClass == CLASS_LAVA) {
        emission = 1.0;        // 標成發光的：下雨不濕、不積雪
        emissionGain = 0.0;
        float pxw = dist * rf_sky0.x / max(abs(dot(n, v)), 0.12);   // 一個像素在表面上多寬（格）
        vec3 nl;
        float lavaMod = lavaSurface(v_Pos + cameraPosition, n, pxw, nl);
        albedo = vec3(0.10, 0.05, 0.035);   // 熔岩的反照率低（幾乎都是自己發的光）
        lavaEmit = srgbToLinear(clamp(tex.rgb, 0.0, 1.0)) * (lavaMod * lavaGain(lm.y));
        nb = nl;
        lavaSmooth = 0.85;
        lavaF0 = 0.05;
        // 原版給岩漿的方塊光是滿的（15 級）：照那個打光，表面會像被火把貼著照一樣亮成米色
        lm.x *= 0.45;
    }
#endif
    // 岩漿（舊的貼圖版，AB_NOLAVA）：一整片看過去時，9 倍讓整片超過色調映射的肩部、變成一片白（看不出橘色和流紋）；4 倍保留顏色與紋路
    else if (blockClass == CLASS_LAVA) {
        // 岩漿是一千兩百度上下的黑體：亮的地方橘黃、冷的地方暗紅（亮度差好幾倍，不只是貼圖的深淺）。地獄裡一整片岩漿海佔滿畫面，
        // 太亮的話整片被色調映射推到白色、看不出流紋
        emission = 1.0;
        float hot = smoothstep(0.30, 0.78, luminance(tex.rgb));
        albedo *= mix(vec3(0.70, 0.40, 0.25), vec3(1.0, 1.45, 1.6), hot);
#ifdef NETHER
        emissionGain = 1.3;    // 再暗的話曝光跟著拉高，岩漿照亮的地獄岩整片泛白（試過 0.55）
#else
        emissionGain = 2.4;
#endif
    }
    else if (blockClass == CLASS_EMISSIVE_PART) emission = smoothstep(0.5, 0.85, luminance(tex.rgb));
    else if (blockClass == CLASS_EMISSIVE_RED) emission = smoothstep(0.62, 0.92, max(tex.r, max(tex.g, tex.b)));

#if defined NETHER
    vec3 color = albedo / PI * (dimensionAmbientAt(v_Pos.y + cameraPosition.y, n, lm.x) * PI * ao + blockLight(lm.x) * (mix(1.0, ao, 0.7) * g_blockShadow)
                                + nightVisionLight() * ao);
    color += heldLightAt(v_Pos, n, v, albedo, 0.0, vec3(0.04)) * mix(1.0, ao, 0.5);
#else
    vec3 l = rf_lightDir.xyz;
#ifndef LATE_MAT
    // ---- 材質（materialOf）：光滑度、F0；金屬的 F0 是貼圖的顏色，漫反射只留一點（貼圖的細節還看得到）
    vec4 mat = materialOf(blockClass);
    float smoothness = mat.x > 0.0 ? clamp(mat.x * (1.0 + mat.w * (luminance(tex.rgb) - 0.5)), 0.0, 0.95) : 0.0;
#ifdef AB_NOSPEC   // 效能剖析：沒有鏡面（量高光、天空反射的成本）
    smoothness = 0.0;
#endif
    vec3 f0 = vec3(mat.y);
    if (mat.y > 0.5) { f0 = albedo; albedo *= 0.25; }
    if (lavaSmooth >= 0.0) { smoothness = lavaSmooth; f0 = vec3(lavaF0); }   // 岩漿：熔岩像液面一樣光滑（F0：折射率約 1.6）
    vec3 skyRefl = vec3(0.0);
    bool reflSet = false;
#endif
    // ---- 下雨：露天、朝上的面變濕——水膜讓表面變暗、變光滑；地面低窪處（由噪聲決定）積成水坑，
    //      雨滴在上面打出漣漪，水坑倒映天空。雨停後跟著 wetness 慢慢乾。
    //      變暗多少看材質的孔隙率（Lagarde：吸了水的孔隙讓光在裡面多走幾趟、多被吸收）：泥土、沙暗很多，金屬、玻璃不變
    //      地面全乾（wetness 0）時用晴天的管線（REAL_LITE），這段整個不編進去
    float snowCov = 0.0;   // 積雪蓋住的程度（下面算；雪面閃光也用）
    float puddleG = 0.0;   // 這裡的積水（下面算；雨滴的水花只畫在硬的表面和積水上）
#ifndef REAL_LITE
    // 淋得到雨：露天（天空光照等級高）而且上方沒有樹冠、屋簷（世界尺度的天空可見度 sl.z；原版的光照等級在樹下、屋簷下還是很高）
    float rainExposed = smoothstep(0.85, 0.97, lm.y) * smoothstep(0.55, 0.8, sl.z);
    float wet = wetness * rainExposed * clamp(n.y, 0.0, 1.0);
#ifndef AB_EVENDRY
    // 雨停後不均勻地乾（2026-12-04）：曬得到太陽的地方乾得快（蒸發要的能量大多是日照），牆、樹、房子的影子裡留著濕，
    // 水坑從邊緣縮小（積水的門檻跟著濕度走）。乾的過程是指數衰減（全域的 wetness），曬到太陽的地方衰減快三倍：
    // 局部濕度 = wetness^(1 + 2·日照)——剛停雨時到處都還濕，之後陽光下的先乾。只在沒下雨、太陽夠高、有陰影貼圖時；
    // 只查陰影貼圖（雲影飄過不會又濕回來）。這段在下過雨才用的完整管線裡，晴天的管線（REAL_LITE）沒有。AB_EVENDRY = 以前
    if (wet > 0.001 && rainStrength < 0.05 && rf_sunDir.y > 0.05 && rf_held.y > 0.5) {
        float sunDry = smoothstep(0.05, 0.35, rf_sunDir.y) * (1.0 - rainStrength * 20.0);
        wet *= pow(max(wetness, 1e-4), 2.0 * sunDry * shadowVisibilityFast(v_Pos, n));
    }
#endif
    if (wet > 0.001 && emission < 0.001 && !foliage) {
        vec2 wp = v_Pos.xz + cameraPosition.xz;
        float puddle = smoothstep(0.66, 0.80, textureLod(noise2d, wp / 23.0, 0.0).r + 0.28 * wet) * wet;
        puddleG = puddle;
        albedo *= 1.0 - 0.5 * mat.z * wet;
        smoothness = max(smoothness, mix(0.60, 1.0, puddle) * wet);
        f0 = max(f0, vec3(0.02));
        vec3 nGeo = n;
        if (puddle > 0.4) {
            vec2 rip = rainRipple(wp, frameTimeCounter) * rf_climate.x;
            n = normalize(mix(n, vec3(rip.x, 1.0, rip.y), puddle));
        }
        // 地平線遮蔽（Russell 2015）：漣漪把法線推歪時，反射方向可能鑽到地面底下——那裡反射的不是天空
        vec3 r = reflect(-v, n);
        float hz = min(1.0 + dot(r, nGeo), 1.0);
        skyRefl = skyRadiance(r) * (hz * hz);
        reflSet = true;
    }
    // 牆面也會被雨淋濕（Lagarde〈Water drop 3b〉）：不會積水，只有一層水膜——多孔的材質吸水變暗，表面變得有點光滑。
    // 只有露天的面（天空光照等級高）；濕的程度是地面的一半
    // 淋濕的葉子、草（雨天最明顯的線索：一片樹林、草地都帶著水光）：葉面的蠟質上一層水，暗一點、光滑很多；
    // 反射交給下面乾表面那段（光滑度 0.55 以下用天空照度平均，不查表）
    if (foliage && wetness > 0.001) {
        float wf = wetness * rainExposed;
        albedo *= 1.0 - 0.15 * wf;
        smoothness = max(smoothness, 0.55 * wf);
    }
    float wetSide = wetness * rainExposed * 0.5 * (1.0 - abs(n.y));
    if (wetSide > 0.01 && !reflSet && emission < 0.001 && !foliage) {
        albedo *= 1.0 - 0.4 * mat.z * wetSide;
        smoothness = max(smoothness, 0.45 * wetSide);
        f0 = max(f0, vec3(0.02));
        skyRefl = skyAmbient(reflect(-v, n), 1.0) / PI;   // 粗糙的水膜：用那個方向的天空照度平均，不查表
        reflSet = true;
    }
#ifndef AB_NOSNOWCOVER
    // ---- 下雪：露天、朝上的面慢慢積一層白（rf_weather2.x：Java 照下雪的時間累積、停了慢慢融）：石頭、木頭、屋頂、樹冠、
    //      草叢都蓋上一層；剛開始一片一片（兩個尺度的噪聲當成地面的高低、風吹的堆積），積多了連成整片。雪蓋住的地方不是濕的
    float snowC = rf_weather2.x * rainExposed;
    if (snowC > 0.001 && emission < 0.001) {
        vec2 sp = v_Pos.xz + cameraPosition.xz;
        float nz = textureLod(noise2d, sp * (1.0 / 9.0), 0.0).g * 0.6 + textureLod(noise2d, sp * (1.0 / 2.3), 0.0).b * 0.4;
        float up = plant ? 0.6 : foliage ? smoothstep(0.15, 0.7, n.y) : smoothstep(0.55, 0.85, n.y);
        snowCov = smoothstep(nz * 0.85, nz * 0.85 + 0.15, snowC * 1.15) * up;
        if (snowCov > 0.0) {
            albedo = mix(albedo, vec3(0.86, 0.89, 0.93), snowCov);
            smoothness = mix(smoothness, 0.28, snowCov);
            f0 = mix(f0, vec3(0.02), snowCov);
            if (reflSet) skyRefl *= 1.0 - snowCov;
        }
    }
#endif
#if !defined AB_NOSPLASH && !defined ALPHA_CUTOUT   // 鏤空的那段（樹葉、草）不畫水花：省下程式碼（雨天鏤空 pass 慢了 0.013 ms）
    // 雨滴打在地上濺起的水花：露天朝上的面上，每個 1/4 格的小格子每 0.15 秒有機會落下一顆雨滴（雨越大越多），
    // 濺起一圈很快散開、變淡的白色水花。積水的地方有漣漪，這裡只畫乾的、濕的地面；24 格外比像素小，不畫
    // 只有硬的表面（孔隙率低：石頭、木板、磚）和有水膜、積水的地方濺得起一圈水花；草地、泥土、沙子把雨滴吸掉
    // （草葉接住雨滴，鬆軟的土只濺起一點泥）。畫面 A/B 的 AB_RINGSALL = 以前（所有朝上的露天面）
#ifdef AB_RINGSALL
    if (rf_climate.x > 0.05 && n.y > 0.7 && dist < 24.0 && rainExposed > 0.5 && !foliage && snowCov < 0.5) {
#else
    if (rf_climate.x > 0.05 && n.y > 0.7 && dist < 24.0 && rainExposed > 0.5 && !foliage && snowCov < 0.5
        && (mat.z < 0.4 || puddleG > 0.3)) {
#endif
        vec2 sw = (v_Pos.xz + cameraPosition.xz) * 4.0;
        vec2 cell = floor(sw);
        float ph = hash12(cell);
        float slotT = frameTimeCounter * 6.5 + ph;
        vec3 h = hash33(vec3(cell, floor(slotT)));
        if (h.z < 0.20 * rf_climate.x) {
            float age = fract(slotT);
            float r = length(sw - (cell + 0.25 + h.xy * 0.5));
            float splash = smoothstep(0.09, 0.0, abs(r - 0.05 - age * 0.40)) * (1.0 - age) * (1.0 - age) * (1.0 - dist * (1.0 / 24.0));
            albedo = mix(albedo, vec3(0.75, 0.78, 0.80), splash * 0.7);
            smoothness = max(smoothness, splash * 0.8);
            f0 = max(f0, vec3(0.02 * splash));
        }
    }
#endif
#endif
#if defined REAL_SHORE && !defined LATE_MAT
    {
                float sw = shoreWetness(v_Pos, mat.z);
        if (sw > 0.001 && emission < 0.001 && !foliage) {
            albedo *= 1.0 - 0.45 * mat.z * sw;
            smoothness = max(smoothness, 0.6 * sw);
            f0 = max(f0, vec3(0.02 * sw));
        }
    }
#endif
#ifndef LATE_MAT
    // 乾的光滑表面也反射天空：很光滑的查天空表；其餘的反射本來就很模糊，用那個方向的天空照度平均（skyAmbient / π）就好。
    // 玻璃、冰的反射在後面另外算
    if (!reflSet && smoothness > 0.02 && blockClass != CLASS_GLASS && blockClass != CLASS_ICE) {
        vec3 r = reflect(-v, nb);
        skyRefl = smoothness > 0.6 ? skyRadiance(r) : skyAmbient(r, 1.0) / PI;
    }
#endif
    vec3 direct = vec3(0.0);
    vec3 leafLight = vec3(0.0);   // 葉子：被擋住、其實穿過葉子透過來的直射光（照度）
    // 陰影和反彈光取樣圖樣的旋轉（sin、cos）：非葉子的片段算一次，兩邊共用
    vec2 rotCS = vec2(1.0, 0.0);
    if (!foliage && rf_held.y > 0.5) rotCS = shadowRotationCS(gl_FragCoord.xy);
    if (foliage) {
        float thick;
        float vis = foliageVisibility(n, lm, thick);
        direct = directLightColor() * vis;
        // 光每穿過一格葉子就被吸收掉一部分，各通道照反照率（葉子反射多的黃綠光也透得多，藍、紅很快被吸光）——
        // 逆光的樹冠邊緣透出黃綠色，越往裡越暗，不再是一整片黑色剪影（Photon 的作法）
        if (vis < 0.999 && thick > 0.0) leafLight = directLightColor() * exp(-thick * max(0.9 - 1.6 * albedo, vec3(0.25))) * (1.0 - vis);
    } else if (dot(n, l) > 0.0) {
        direct = directLightColor() * sunVisibilityTinted(n, lm, rotCS);
    }
    // 反彈光（反射陰影圖）：只在有陰影貼圖的幀、陰影距離內，而且只在沒被方向光直接照亮的地方算——
    // 陽光直射的面上反彈光只佔幾個百分比，看不出來，省下大半個畫面的取樣（半影裡平滑地淡出，沒有接縫）
    vec3 bounce = vec3(0.0);
#ifdef END
    bool enclosed = false;
#else
    bool enclosed = SKY_DARK(lm.y);   // 完全封閉的地方沒有被陽光照亮的表面可以反彈過來
#endif
#ifdef AB_NOBOUNCE   // 效能 A/B：量反彈光的成本
    enclosed = true;
#endif
    if (rf_held.y > 0.5 && !foliage && !enclosed) {   // 葉片上的反彈光看不出來
        vec3 lightCol = directLightColor();
        // 被直射光照到幾成（除以光三個通道的和：大氣常數 pass 算好倒數，directLightInvSum）
        float lit = dot(direct, vec3(1.0)) * directLightInvSum() * max(dot(n, l), 0.0);
        float giWeight = 1.0 - smoothstep(0.25, 0.55, lit);
#ifdef REAL_TRANSLUCENT
        // 玻璃、冰：畫面光照緩衝裡是它後面的東西，自己算
        if (giWeight > 0.0) bounce = bounceLight(v_Pos, n, l, bounceRotationCS(rotCS)) * lightCol * giWeight;
#else
        // 不透明的地形：讀 gtao.fsh 在半解析度算好的（同一個表面才算：距離對不上的那一幀沒有反彈光）
        if (giWeight > 0.0 && sl.w > 0.5) bounce = textureLod(RealGI, gl_FragCoord.xy * rf_screen.zw, 0.0).rgb * lightCol * giWeight;
#endif
    }
    // 雲影與遠景的螢幕空間陰影：雲飄過去，直射光、穿過葉子的光、和附近被照亮的表面反彈過來的光一起暗下來（反彈光的來源
    // 也在同一片雲的影子裡）。不透明的地形讀畫面光照緩衝的 sl.y（gtao.fsh 每幀算好的雲影 × 螢幕空間陰影，和環境光遮蔽同一次
    // 取樣）——直接查雲影圖的程式碼放在地形裡，光是在裡面就多花 0.006 ms（暫存器）；玻璃、冰（半透明那一段）自己查。
    // 上面判斷「被直射光照到幾成」時用的是沒乘這些的量：雲影下的牆面不會因此多算一份反彈光
#ifdef REAL_TRANSLUCENT
    float lightMul = cloudShadowAt(v_Pos);
#else
    float lightMul = sl.y;
#endif
    direct *= lightMul * es;
    bounce *= lightMul;
    leafLight *= lightMul * es;
    float skyVis = sl.z;
#if !defined REAL_LITE && !defined NETHER && !defined END
    // 鏡頭在水裡（換成完整的管線，Real.terrainFull）：水面下的東西照到的陽光先穿過上方的水、被水面聚成焦散；
    // 天空光換成水裡的散射光（water.glsl 的 underwaterLight）。天空的反射跟著拿掉（水下看不到天空）
    if (isEyeInWater == 1) {
        vec3 waterAmb;
        if (underwaterLight(v_Pos, n, lm.y, dist * rf_sky0.x, direct, bounce, leafLight, waterAmb)) {
            bounce += waterAmb;
            skyVis = 0.0;
        }
    }
#endif
#ifdef LATE_MAT   // 晴天的版本沒有雨水那段：材質到這裡才算（陰影、反彈光那一大段就不必一直留著它們的暫存器）
    // ---- 材質（materialOf）：光滑度、F0；金屬的 F0 是貼圖的顏色，漫反射只留一點（貼圖的細節還看得到）
    vec4 mat = materialOf(blockClass);
    float smoothness = mat.x > 0.0 ? clamp(mat.x * (1.0 + mat.w * (luminance(tex.rgb) - 0.5)), 0.0, 0.95) : 0.0;
#ifdef AB_NOSPEC   // 效能剖析：沒有鏡面（量高光、天空反射的成本）
    smoothness = 0.0;
#endif
    vec3 f0 = vec3(mat.y);
    if (mat.y > 0.5) { f0 = albedo; albedo *= 0.25; }
    if (lavaSmooth >= 0.0) { smoothness = lavaSmooth; f0 = vec3(lavaF0); }
#ifdef REAL_SHORE
    {
                float sw = shoreWetness(v_Pos, mat.z);   // 岸邊的濕沙（晴天也有）
        if (sw > 0.001 && emission < 0.001 && !foliage) {
            albedo *= 1.0 - 0.45 * mat.z * sw;
            smoothness = max(smoothness, 0.6 * sw);
            f0 = max(f0, vec3(0.02 * sw));
        }
    }
#endif
    vec3 skyRefl = vec3(0.0);
    const bool reflSet = false;
    // 乾的光滑表面也反射天空：很光滑的查天空表；其餘的反射本來就很模糊，用那個方向的天空照度平均（skyAmbient / π）就好。
    // 玻璃、冰的反射在後面另外算
    if (!reflSet && smoothness > 0.02 && blockClass != CLASS_GLASS && blockClass != CLASS_ICE) {
        vec3 r = reflect(-v, nb);
        skyRefl = smoothness > 0.6 ? skyRadiance(r) : skyAmbient(r, 1.0) / PI;
    }
#endif
    // 很光滑的表面（積水、磨光的石頭、黑曜石、金屬、釉陶）反射周圍的東西：讀上一幀的畫面（prevSsr）。
    // 打到東西的部分換掉天空的反射（天空那份在 shadeSurface 裡還要乘天空光照等級、天空可見度；附近東西的反射不必）
    // 只編進「完整」的不透明管線（下雨或手上拿著光源；REAL_LITE 是晴天的版本）、不編進鏤空的（樹葉、草花從來不夠光滑）：
    // 這段步進就算沒有執行，光是程式碼在裡面就讓地形多花 0.02 ms（實心 + 鏤空，同一場 A/B；暫存器用量）。
    // 晴天的磨光方塊、金屬照舊反射含雲的天空環境圖；它最重要的用途是雨天的積水
    vec4 localRefl = vec4(0.0);
#if !defined REAL_TRANSLUCENT && !defined REAL_LITE && !defined ALPHA_CUTOUT
#ifdef AB_SSRFAR   // 效能 A/B：以前（多遠的水坑都步進）
    if (smoothness > 0.6 && rf_world.y > 0.5) {
        localRefl = prevSsr(v_Pos + n * 0.05, reflect(-v, n), fract(ign(gl_FragCoord.xy) + rf_noise.x));
        skyRefl *= 1.0 - localRefl.a;
    }
#else
    // 64 格外不步進（48 格起淡出）：遠處的水坑倒影比一個像素還小，只剩天空的反射（下雨時整片地面的水坑每個片段都要走十幾步）
    if (smoothness > 0.6 && rf_world.y > 0.5 && dist < 64.0) {
        localRefl = prevSsr(v_Pos + n * 0.05, reflect(-v, n), fract(ign(gl_FragCoord.xy) + rf_noise.x));
        localRefl.a *= 1.0 - smoothstep(48.0, 64.0, dist);
        skyRefl *= 1.0 - localRefl.a;
    }
#endif
#endif
    // 漫反射有多粗糙：磨光的石頭、混凝土、金屬平滑，泥土、石頭、草地、樹葉粗糙
#ifndef ALPHA_CUTOUT
    g_rough = saturate(0.68 - 1.1 * smoothness);
#endif
#if !defined ALPHA_CUTOUT && !defined REAL_TRANSLUCENT && (!defined REAL_LITE || defined REAL_MID) && !defined AB_NOBLOCKSPEC && defined REAL_VK
    // 方塊光的高光（lighting.glsl 的 blockSpecular）：夠光滑、有方塊光、在光源資料的範圍裡才查光源在哪。被擋住的光（g_blockShadow）
    // 高光也跟著暗；附近的倒影（prevSsr）已經映出那個光源的部分不重複加
    if (lm.x > 0.07 && smoothness > 0.2 && dist < 48.0 && rf_camFrac.w > 0.5) blockSpecSource(v_Pos, n, g_blockShadow * (1.0 - localRefl.a));
#endif
    vec3 color = shadeSurface(albedo, nb, v, l, direct, bounce, skyRefl, lm, ao, smoothness, f0, foliage, v_Pos, skyVis);
#if !defined ALPHA_CUTOUT && !defined REAL_TRANSLUCENT && !defined AB_NOSPARKLE
    // 雪的閃光：雪面上一顆顆冰晶像小鏡子，朝向剛好把陽光反射進眼睛的那幾顆亮得刺眼——一個個跟著視線移動閃爍的亮點
    // 沙（石英砂粒）、寶石方塊（紫水晶、鑽石、綠寶石…：每一面都有晶面）也是一個個小鏡子：沙比較稀、比較暗（AB_SNOWSPARKLE = 以前只有雪）
#ifdef AB_SNOWSPARKLE
    const bool sandS = false, gemS = false;
#else
    bool sandS = blockClass == CLASS_SAND && n.y > 0.5, gemS = blockClass == CLASS_GEM;
#endif
    bool snowS = (blockClass == CLASS_SNOW || snowCov > 0.6) && n.y > 0.5;
    if ((snowS || sandS || gemS) && dist < 28.0 && direct.r + direct.g > 0.0) {
        // 面上的座標（頂面 xz、側面 xy / zy）切成 2.5 公分的格子，雜湊決定哪幾格有朝向隨機的小晶面
        vec3 wp = v_Pos + cameraPosition;
        vec3 an = abs(n);
        vec2 fp = an.y > 0.5 ? wp.xz : (an.z > 0.5 ? wp.xy : wp.zy);
        vec2 cell = floor(fp * 40.0);
        vec3 hs = hash33(vec3(cell, 7.0 + float(gemS) * 3.0 + an.x * 5.0));
        float density = snowS ? 0.05 : sandS ? 0.025 : 0.08;
        if (hs.z < density) {
            vec3 t1 = an.y > 0.5 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
            vec3 t2 = cross(n, t1);
            vec3 mn = normalize(n + (t1 * (hs.x - 0.5) + t2 * (hs.y - 0.5)) * 1.2);
            float g = dot(mn, normalize(v + l));
            float gain = snowS ? 45.0 : sandS ? 16.0 : 30.0;
            color += direct * (smoothstep(0.9985, 0.99995, g) * gain * (1.0 - dist * (1.0 / 28.0)));
        }
    }
#endif
#if !defined AB_LAMBERT && !defined ALPHA_CUTOUT
    // 草地的頂面（染了生態域色調的方塊）只是一個平面，真的草地是一片片直立的葉子：太陽低低地在前面時，光穿過草葉透出來，
    // 整片草地是亮的黃綠色。只有斜斜地看才有（從正上方看到的是地面）
    if (g_LdotV < -0.2 && n.y > 0.5) {
        vec3 tc = v_Color.rgb;
        if (max(tc.r, max(tc.g, tc.b)) - min(tc.r, min(tc.g, tc.b)) > 0.10) {
            float f = g_LdotV * g_LdotV;
            f *= f;
            color += albedo * vec3(1.10, 1.0, 0.75) * direct * (f * 0.6 / PI * sqr(1.0 - saturate(v.y)));
#ifndef AB_NOGRASSSHEEN
            // 草葉表面的蠟質是粗糙的介電質（n ≈ 1.47、F0 ≈ 0.035、GGX α ≈ 0.4）：迎著低低的太陽看，草地反射出一片銀白的光
            // （Vanderbilt & Grant 1985：葉片的前向反射和它不高的可見光反照率差不多大）。草地頂面的法線朝上；
            // 從 LdotV = -0.2 開始淡入（這一段的門檻），不會畫出一條邊
            {
                vec3 hh = normalize(v + l);
                float fs = 0.035 + 0.965 * pow5(1.0 - saturate(dot(v, hh)));
                color += direct * (fs * ggxDV(saturate(hh.y), max(v.y, 0.001), max(l.y, 0.001), 0.4) * max(l.y, 0.0)
                                   * smoothstep(-0.2, -0.45, g_LdotV));
            }
#endif
        }
    }
#endif
#if !defined AB_NOROUGHSPEC && !defined ALPHA_CUTOUT && !defined REAL_TRANSLUCENT
    // 粗糙的石頭、泥土、礫石、沙（光滑度 0：shadeSurface 不算鏡面）：粗糙的介電質迎著低低的太陽看，鏡面反射在掠射角比漫反射亮十倍以上
    // （F0 0.04，GGX α 0.4–0.85 照孔隙率：越鬆的越粗；Photon 的 HARDCODED_SPECULAR 也給一般方塊一點光滑度）——黃昏時迎著太陽的
    // 泥土路、石頭、沙灘泛起一層白亮的光。草地頂面在上面那段（草葉的蠟質）另外算。只在迎光看（LdotV < −0.2）時算，從那裡淡入
    if (g_LdotV < -0.2 && smoothness < 0.02) {
        vec3 tcR = v_Color.rgb;
        bool grassTop = n.y > 0.5 && max(tcR.r, max(tcR.g, tcR.b)) - min(tcR.r, min(tcR.g, tcR.b)) > 0.10;
        if (!grassTop) {
            vec3 hh = normalize(v + l);
            float nlR = saturate(dot(nb, l));
            float fsR = 0.04 + 0.96 * pow5(1.0 - saturate(dot(v, hh)));
            color += direct * (fsR * ggxDV(saturate(dot(nb, hh)), max(dot(nb, v), 0.001), max(nlR, 0.001), 0.4 + 0.45 * mat.z) * nlR
                               * smoothstep(-0.2, -0.45, g_LdotV));
        }
    }
#endif
#if !defined REAL_TRANSLUCENT && !defined REAL_LITE && !defined ALPHA_CUTOUT
    if (localRefl.a > 0.0) {
        float NdotVr = clamp(dot(n, v), 0.001, 1.0);
        color += localRefl.rgb * (localRefl.a * envSpecular(f0, 1.0 - smoothness, NdotVr) * specularAO(NdotVr, ao, 1.0 - smoothness));
    }
#endif
    color += heldLightAt(v_Pos, n, v, albedo, smoothness, f0) * mix(1.0, ao, 0.5);
    if (foliage && leafLight != vec3(0.0)) {
        // 透過來的光：和 shadeSurface 裡沒被擋住時的透光同一套（背光面的朗伯透射 + 順著光的前向散射）
        float forward = saturate(dot(-v, l));
        forward *= forward; forward *= forward; forward *= forward;   // ^8
        color += albedo / PI * leafLight * (saturate(-dot(n, l)) * 0.32 + forward * 0.85);
    }
#endif
#if !defined AB_NOHONAMI && !defined ALPHA_CUTOUT && !defined REAL_TRANSLUCENT
    // 草浪：草地（染了生態域色調的頂面）跟著陣風一片片亮暗（wind.glsl grassGust）
    if (n.y > 0.5) {
        vec3 tcH = v_Color.rgb;
        if (max(tcH.r, max(tcH.g, tcH.b)) - min(tcH.r, min(tcH.g, tcH.b)) > 0.10) color *= grassGust(v_Pos.xz + cameraPosition.xz, v);
    }
#endif
    color += albedo * emission * emissionGain + lavaEmit;

#ifdef REAL_TRANSLUCENT
    // 玻璃、冰：依菲涅耳反射天空（F0 = 0.04）；斜看時反射讓它更不透明
    float F = fresnelSchlick(clamp(dot(n, v), 0.0, 1.0), 0.04);
    vec3 refl = skyRadiance(reflect(-v, n)) * skyLightCurve(lm.y);
#if !defined NETHER && !defined END && !defined AB_NOGLASSSSR
    // 玻璃窗、冰面映出旁邊的東西（樹、對面的牆、地形），不只是天空：和水面同一套螢幕空間反射（waterReflection，含倒影那段路的
    // 空氣與霧）。正面看玻璃幾乎不反光（F0 = 0.04），斜看才明顯：64 格內、反射佔 8 % 以上（入射角大約 55 度以上）才走
    if ((blockClass == CLASS_GLASS || blockClass == CLASS_ICE) && dist < 64.0 && F > 0.08) {
        vec4 hit = waterReflection((gbufferModelView * vec4(v_Pos, 1.0)).xyz, n, reflect(-v, n), refl, F, true);
        refl = mix(refl, hit.rgb, hit.a);
    }
#endif
    float a = mix(alpha, 1.0, F);
    fragColor = vec4(sceneDither((color * alpha * (1.0 - F) + refl * F) / max(a, 0.001), gl_FragCoord.xy), a);
#else
    fragColor = vec4(sceneDither(color, gl_FragCoord.xy), alpha);
#endif
}
