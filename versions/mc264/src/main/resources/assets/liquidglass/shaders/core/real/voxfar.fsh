#version 460
#ifdef REAL_VRS
#extension GL_EXT_fragment_shading_rate : require
#endif
// S1mp1e Real 的體素遠景（real.vox.VoxFar，2026-12-12，像 Voxy）：視線在一個 LOD 區段的盒子裡一格一格走（3D DDA），打到的那一格
// 是那裡真正的方塊——方塊貼圖（照世界座標一格方塊鋪一張，遠的照像素大小取 mip，最遠是整張的平均色）、生態域的草色葉色、
// 天空光、方塊光（村莊的燈）、自發光（岩漿、螢石）、水（水深算顏色，和近處的水同一套）。寫回真正的深度（盒子面的後面：depth_less）。
// Sodium 畫的區段（它的圓柱，外擴一格）裡的格子跳過：從 Sodium 結束的地方剛好接上。
// 2026-12-13（使用者：遠景太假，要和真的渲染看起來一樣）：
//  - 粗的格子（一格好幾個方塊）照平均色畫（VoxMip：頂面、側面各一個，乘過生態域的色調），不再挑一種方塊代表整格；
//  - 只填了一部分的格子（一格寬的樹幹、樹冠的空隙、地面在格子中間）照填滿的比例讓視線穿過去（每幀換一組亂數，TAA 累積後就是平均）——
//    樹幹不再膨脹成白柱子，地表在真正的平均高度；
//  - 打光和近處的地形同一個函式（lighting.glsl 的 shadeSurface）：原版平滑光照的角落陰影（每格記一面的平均）、畫面空間的
//    環境光遮蔽與天空可見度、反彈光緩衝，接縫兩邊同一套。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#include <liquidglass:real/atmosphere.glsl>
#include <liquidglass:real/lighting.glsl>
#include <liquidglass:real/cloud_shadow.glsl>
#include <liquidglass:real/terrain_shadow.glsl>
#include <liquidglass:real/noise.glsl>
#include <liquidglass:real/water_medium.glsl>
#define REAL_WATER_FAR_SHADE
#include <liquidglass:real/water_far.glsl>
// 夜視藥水：遠景的每一處環境光都加上它
#define skyAmbient(n, s) (skyAmbient(n, s) + nightVisionLight())
uniform sampler2D RealAO;          // 上一幀的畫面光照緩衝（gtao.fsh）：r 環境光遮蔽、g 當時的距離、b 雲影 x 地形的長影 x 螢幕空間的陽光陰影、a 天空可見度
uniform sampler2D RealGI;          // 上一幀的反彈光（gtao.fsh 的輸出 1）
uniform sampler2D u_BlockTex;      // 方塊貼圖集（Sodium 這一幀用的那張）
uniform usamplerBuffer RealVoxPool;

layout(push_constant) uniform VoxPush {
    ivec4 u_CutCam;
    vec4 u_CutFrac;
    vec4 u_Far;
};

layout(location = 0) in vec3 b_Pos;
layout(location = 1) flat in uint b_Addr;
layout(location = 2) flat in vec3 b_Origin;
layout(location = 3) flat in float b_Cut;

layout(location = 0) out vec4 fragColor;
layout(depth_less) out float gl_FragDepth;

uint vw(int i) { return texelFetch(RealVoxPool, i).r; }

// 這一格所在的區段 Sodium 有沒有畫（和 Sodium 的 OcclusionCuller 同一個判斷：區段外擴一格的盒子，離它的鏡頭最近的點在圓柱裡），
// 而且 Sodium 真的能畫那個區塊（它和周圍八個都載入了：池子開頭的位元圖，VoxFar.updateCutMap；視距邊緣那一圈它不畫）
bool inSodium(ivec3 cmin, int vsI) {
    ivec3 s0 = (cmin >> 4) << 4;
    ivec3 s1 = ((cmin + ivec3(vsI - 1)) >> 4) << 4;
    vec3 lo = vec3(s0 - u_CutCam.xyz) - 1.0 - u_CutFrac.xyz;
    vec3 hi = vec3(s1 - u_CutCam.xyz) + 17.0 - u_CutFrac.xyz;
    vec3 n = clamp(vec3(0.0), lo, hi);
    float R = u_CutFrac.w;
    if (!(dot(n.xz, n.xz) < R * R && abs(n.y) < R)) return false;
#ifdef AB_VOXNOCUTMAP
    return true;
#endif
    if (u_Far.y < 0.5) return true;
    ivec2 ch = cmin.xz >> 4;
    int bi = ((ch.y & 127) << 7) | (ch.x & 127);
    return (vw(bi >> 5) & (1u << uint(bi & 31))) != 0u;
}

vec3 g_dir, g_hit, g_n;
int g_face, g_pal, g_level;
uint g_rec, g_look;
// 水（2026-12-13）：g_water = 打到的是水面（g_hit 是水面上那一點）；g_bed = 水面下找到了海床（視線直直往下走，在同一個磚裡）
bool g_water, g_bed, g_under = false;
bool g_debug = false;
vec3 g_bedHit;
uint g_bedRec, g_bedLook;
int g_bedPal, g_bedFace;

// 磚的版面見 VoxBrick.java：[0] 包圍盒、[2..4] 原點（方塊）、[5] 紀錄的起點、[7] 級數、[8..135] 遮罩、[136..199] 前綴、[200..] 調色盤、
// 紀錄每格兩個字（A：調色盤 | 天空光 | 方塊光 | 色調或頂面平均色；B：樣子）
bool voxTrace() {
    int base = int(b_Addr);
    uint bb = vw(base);
    ivec3 lo = ivec3(int(bb & 15u), int((bb >> 4u) & 15u), int((bb >> 8u) & 15u));
    ivec3 hi = ivec3(int((bb >> 12u) & 15u), int((bb >> 16u) & 15u), int((bb >> 20u) & 15u));
    int level = int(vw(base + 7) & 15u);
    int vsI = 1 << level;
    float vs = float(vsI);
    int recOff = int(vw(base + 5));
    ivec3 orgAbs = ivec3(int(vw(base + 2)), int(vw(base + 3)), int(vw(base + 4)));
    vec3 dir = g_dir;
    vec3 d = vec3(abs(dir.x) < 1e-6 ? 1e-6 : dir.x, abs(dir.y) < 1e-6 ? 1e-6 : dir.y, abs(dir.z) < 1e-6 ? 1e-6 : dir.z);
    vec3 inv = 1.0 / d;
    vec3 o = -b_Origin / vs;   // 相機（磚的格子單位）
    vec3 t0 = (vec3(lo) - o) * inv, t1 = (vec3(hi) + 1.0 - o) * inv;
    vec3 tmin = min(t0, t1), tmax = max(t0, t1);
    float tEnter = max(max(tmin.x, tmin.y), tmin.z), tExit = min(min(tmax.x, tmax.y), tmax.z);
    if (tExit <= max(tEnter, 0.0)) return false;
#ifdef AB_VOXHDRONLY
    return false;   // 探測：讀完表頭、算完進出點就丟掉（量片段本身、表頭讀取佔多少）
#endif
    int axis = (tmin.x >= tmin.y && tmin.x >= tmin.z) ? 0 : (tmin.y >= tmin.z ? 1 : 2);
    float t = max(tEnter, 0.0);
#ifdef AB_VOXPREDICT
    // 試驗（2026-12-13）：上一幀這個像素打到多遠（畫面光照緩衝的 g：半解析度、取 2x2 裡最近的）。這個磚整個在那之前：
    // 視線只是經過（多半是擦過地面上方的空氣）→ 不走；打到的那個磚從預測的位置前一點開始走。每 8 幀整條走一次（新出現的東西）；
    // 上一幀是天空的地方不預測
    if (rf_noise.z > 0.5 && ((int(gl_FragCoord.x) + 3 * int(gl_FragCoord.y) + frameCounter) & 7) != 0) {
        vec4 g4 = textureGather(RealAO, gl_FragCoord.xy * rf_screen.zw, 1);
        float dPred = min(min(g4.x, g4.y), min(g4.z, g4.w));
        if (dPred < 1.0e4) {
            if (tExit * vs < dPred * 0.8 - 2.0 * vs) return false;
            float tp = (dPred * 0.8 - vs) / vs;
            if (tp > t) {
                t = tp;
                axis = 1;
            }
        }
    }
#endif
#ifdef AB_VOXGROUP
    // 每 4x4 根柱子一組的最高點（磚的 [1]、[6]，VoxBrick）：視線在平面上一組一組走（最多 8 組），在那一組裡的最低點還高過
    // 那組最高的格子頂 → 整組跳過；全部都高過 = 只是從這個磚上方擦過（幾乎平貼地面看出去的遠景，大部分的磚都是這樣）→ 不走格子。
    // 找到第一個可能打到的組，從它開始一格一格走
    {
        uint gw0 = vw(base + 1), gw1 = vw(base + 6);
        ivec2 gl = lo.xz >> 2, gh = hi.xz >> 2;
        vec3 p0 = o + d * t;
        ivec2 gc = clamp(ivec2(floor(p0.xz * 0.25)), gl, gh);
        ivec2 gst = ivec2(d.x > 0.0 ? 1 : -1, d.z > 0.0 ? 1 : -1);
        vec2 gdel = abs(4.0 * inv.xz);
        vec2 gmx = (vec2(gc * 4) + vec2(greaterThan(d.xz, vec2(0.0))) * 4.0 - o.xz) * inv.xz;
        float tg = t;
        int gAxis = axis;
        bool cand = false;
        for (int k = 0; k < 8; k++) {
            float tNext = min(min(gmx.x, gmx.y), tExit);
            int gi = (gc.y << 2) | gc.x;
            uint val = (gi < 8 ? (gw0 >> uint(4 * gi)) : (gw1 >> uint(4 * (gi - 8)))) & 15u;
            if (val != 0u) {
                float topY = val == 15u ? float(hi.y + 1) : float(lo.y) + float(val);
                if (min(o.y + d.y * tg, o.y + d.y * tNext) < topY) {
                    cand = true;
                    break;
                }
            }
            if (tNext >= tExit) break;
            tg = tNext;
            if (gmx.x < gmx.y) { gmx.x += gdel.x; gc.x += gst.x; gAxis = 0; }
            else { gmx.y += gdel.y; gc.y += gst.y; gAxis = 2; }
            if (any(lessThan(gc, gl)) || any(greaterThan(gc, gh))) break;
        }
        if (!cand) return false;
        if (tg > t) {
            t = tg;
            axis = gAxis;
        }
    }
#endif
    ivec3 cell = clamp(ivec3(floor(o + d * (t + 1e-3))), lo, hi);
    ivec3 st = ivec3(d.x > 0.0 ? 1 : -1, d.y > 0.0 ? 1 : -1, d.z > 0.0 ? 1 : -1);
    vec3 tDelta = abs(inv);
    vec3 tMax = (vec3(cell) + vec3(greaterThan(d, vec3(0.0))) - o) * inv;
    bool cut = b_Cut > 0.5;
    // 只填一部分的格子：視線停在這裡的機率照斜度取側面看或從上面看的填滿（tan 仰角：平視 = 側面、往下看 = 上面）。
    // 亂數每幀換（rf_noise.x），同一條視線上的格子共用一個（分層取樣：TAA 累積後是平均）
    float steep = min(1.0, abs(dir.y) * inversesqrt(max(dot(dir.xz, dir.xz), 1e-8)));
#ifdef AB_VOXNODITHER
    float rnd = 0.0;
#else
    float rnd = fract(ign(gl_FragCoord.xy) + rf_noise.x);
#endif
    float sea = rf_far2.w > 1.0 ? rf_far2.w : 63.0;
    float camY = cameraPosition.y;
    // 這條視線在 Sodium 畫的範圍裡就穿過了海平面（Sodium 的水面最後才畫，這時深度裡還沒有它）：之後從水面以下打到遠景的水格子，
    // 其實是在那片水面底下——水當透明，接到後面的海床（照一般地形打光，近處的水面再照它折射、吸收）。以前畫成一道直立的水牆
    // （和跳過格子同一個判斷：穿過海平面的那一點所在的區塊 Sodium 有畫——它畫的區塊會超出圓柱半徑將近一個區塊，以前用半徑判斷，
    // 邊上那一排漏掉，遠景的水側面被近處的水面折射成一條亮線）
    bool underSodium = false;
    if (u_CutFrac.w > 0.0 && dir.y < -1e-5 && camY > sea - 0.11) {
        float tc = (sea - 0.11 - camY) / dir.y;
        underSodium = inSodium(ivec3(floor(cameraPosition + dir * tc)), 1);
    }
    g_water = false;
    g_bed = false;
    int bedSteps = 0;
#ifdef AB_VOXWCACHE
    int lastWi = -1;
    uint w = 0u;
#endif

    for (int i = 0; i < 48; i++) {
        int v = (cell.y << 8) | (cell.z << 4) | cell.x;
        const bool mOcc = true;
#ifdef AB_VOXWCACHE
        // 試驗：同一個字（同一層、相鄰兩排的 32 格）不重讀
        int wi = v >> 5;
        if (mOcc && wi != lastWi) {
            w = vw(base + 8 + wi);
            lastWi = wi;
        }
        if (!mOcc) w = 0u, lastWi = -1;
#else
        uint w = mOcc ? vw(base + 8 + (v >> 5)) : 0u;
#endif
        uint bit = 1u << uint(v & 31);
#ifdef VOX_DEBUG_CUT
        if ((w & bit) != 0u && cut && inSodium(orgAbs + cell * vsI, vsI)) {
            g_debug = true;
            g_hit = dir * (t * vs * 1.01);
            return true;
        }
#endif
        if ((w & bit) != 0u && !(cut && inSodium(orgAbs + cell * vsI, vsI))) {
            uint pw = vw(base + 136 + (v >> 6));
            uint rank = (((v >> 5) & 1) == 0 ? (pw & 0xFFFFu) : (pw >> 16u)) + uint(bitCount(w & (bit - 1u)));
            int ra = base + recOff + 2 * int(rank);
            uint rec = vw(ra);
            uint look = vw(ra + 1);
            int pal = base + 200 + int(rec & 255u) * 4;
            vec3 n = vec3(0.0);
            n[axis] = -float(st[axis]);
            if ((vw(pal + 3) & (1u << 13u)) != 0u) {
                // 水：粗的一格水比真正的水面高（一格好幾個方塊）。水面放回真的高度——海平面在這一格裡就是海平面（水的方塊頂 − 0.11），
                // 不然是這一格的頂 − 0.11——水面以上當空氣（視線繼續走），從上面看打在水面那個平面上；水面以下的水當透明（找海床）
                if (!g_water) {
                    float y0 = float(orgAbs.y + cell.y * vsI), y1 = y0 + vs;
                    float surf = (sea > y0 && sea <= y1 ? sea : y1) - 0.11;
                    float yIn = camY + dir.y * (t * vs);                       // 進入這一格的高度
                    // 容差（照距離放大）：視線剛好在兩個磚的交界穿過水面時，兩邊都要接得住（以前漏掉，一條條一像素的細縫）
                    float tol = 0.02 + 2e-5 * t * vs;
                    if (yIn > surf - tol) {
                        float tS = dir.y < -1e-5 ? (surf - camY) / dir.y / vs : 1e9;   // 打到水面平面的 t（格子單位）
                        float tOut = min(min(tMax.x, tMax.y), tMax.z);
                        tS = max(tS, t);
                        if (tS <= tOut + tol / vs) {
                            g_water = true;
                            g_rec = rec;
                            g_look = look;
                            g_pal = pal;
                            g_n = vec3(0.0, 1.0, 0.0);
                            g_face = 0;
                            g_level = level;
                            g_hit = dir * (tS * vs);
#ifndef AB_VOXBEDSEARCH
                            // 水底的顏色資料裡已經有了（每格水面記著它底下海床的平均色，VoxChunk.bedLook）：不必沿著視線往下找
                            // （往下找在原生 4K 要 0.23 ms；A/B 的 AB_VOXBEDSEARCH = 找）
                            return true;
#endif
                        }
                    } else {
                        // 從側面、水面以下打到：懸崖邊、瀑布的水的側面；或是視線先在 Sodium 的範圍裡穿過了海平面（它的水面之後才畫、
                        // 會照這一點折射）——那時這一點是在水面底下：海床沒有記在磚裡，當成深水（水色的散射、沒有天空的反射）
                        g_water = true;
                        g_under = underSodium;
                        g_rec = rec;
                        g_look = look;
                        g_pal = pal;
                        g_n = n;
                        g_face = 1;
                        g_level = level;
                        g_hit = dir * (t * vs);
                        return true;
                    }
                }
            } else {
                float covS = float((look >> 24u) & 15u) * (1.0 / 15.0), covT = float((look >> 28u) & 7u) * (1.0 / 7.0);
                bool take = true;
                if (covS < 0.999 || covT < 0.999) take = rnd < mix(covS, covT, steep);
                if (take) {
                    int face = axis == 1 ? (n.y > 0.0 ? 0 : 2) : 1;   // 0 頂、1 側、2 底
                    if (g_water) {
                        g_bed = true;
                        g_bedHit = dir * (t * vs);
                        g_bedRec = rec;
                        g_bedLook = look;
                        g_bedPal = pal;
                        g_bedFace = face;
                        return true;
                    }
                    g_rec = rec;
                    g_look = look;
                    g_pal = pal;
                    g_n = n;
                    g_face = face;
                    g_level = level;
                    g_hit = dir * (t * vs);
                    return true;
                }
            }
        }
        if (g_water && ++bedSteps > 12) return true;   // 水很深：不往下找了（照水深代碼）
        if (tMax.x < tMax.y && tMax.x < tMax.z) { t = tMax.x; tMax.x += tDelta.x; cell.x += st.x; axis = 0; }
        else if (tMax.y < tMax.z) { t = tMax.y; tMax.y += tDelta.y; cell.y += st.y; axis = 1; }
        else { t = tMax.z; tMax.z += tDelta.z; cell.z += st.z; axis = 2; }
        if (any(lessThan(cell, lo)) || any(greaterThan(cell, hi))) return g_water;
    }
    return g_water;
}

vec3 unpack565(uint t) {
    return vec3(float(t >> 11u) * (1.0 / 31.0), float((t >> 5u) & 63u) * (1.0 / 63.0), float(t & 31u) * (1.0 / 31.0));
}

// 一面的貼圖顏色（sRGB，還沒乘色調）：照世界座標一格方塊鋪一張（側面上緣是方塊的上緣），照這個像素蓋住幾個貼圖像素取 mip，
// 取樣不出這張貼圖（遠的取整張的平均：mip 4 的那一個像素）
vec3 faceTexture(uint pe, int face, float dist) {
    vec2 cell = vec2(float(pe & 0xFFFu), float((pe >> 12u) & 0xFFFu)) * 16.0;
    vec3 wp = g_hit + rf_camFrac.xyz;
    vec2 ab = face != 1 ? wp.xz : (abs(g_n.z) > 0.5 ? wp.xy : wp.zy);
    vec2 f = fract(ab);
    if (face == 1) f.y = 1.0 - f.y;
    float pix = 2.0 / (abs(gbufferProjection[1][1]) * viewHeight);
    float fp = 16.0 * dist * pix / max(abs(dot(g_n, g_dir)), 0.08);
    float lod = clamp(log2(max(fp, 1e-3)) + rf_tex.z, 0.0, 4.0);
    // 越粗的 mip 離貼圖邊越遠（不混到旁邊的貼圖）；mip 4 = 整張的平均，取中心
    float m = min(exp2(floor(lod)) * 0.5 + 0.5, 8.0);
    vec2 q = clamp(cell + f * 16.0, cell + m, cell + 16.0 - m);
    return textureLod(u_BlockTex, q / rf_tex.xy, lod).rgb;
}

// 這一點的畫面光照緩衝（和 terrain.fsh 的 screenLight 同一個規則）：讀上一幀在畫面同一個位置算好的，距離對得上才算。
// 回傳 (環境光遮蔽, 方向光的乘數, 天空可見度, 反彈光可以讀)；方向光的乘數對不上時直接算（雲影 x 山的長影）
vec4 screenLightFar(float d, vec3 pos) {
    if (rf_noise.z > 0.5) {
        vec4 a = textureLod(RealAO, gl_FragCoord.xy * rf_screen.zw, 0.0);
        float diff = abs(a.g - d);
        bool sameSurf = diff < 0.06 * d + 0.25;
        if (diff < 0.25 * d + 1.0) return vec4(sameSurf ? mix(1.0, a.r, rf_jitter.z) : 1.0, a.b, a.a, sameSurf ? 1.0 : 0.0);
    }
    return vec4(1.0, cloudShadowFar(pos) * terrainShadowAt(pos), 1.0, 0.0);
}

// 水面下那一格海床的反照率（線性）：平均色的格子讀平均色，第 0 級取貼圖整張的平均（水裡看不清楚紋理）× 色調
vec3 bedAlbedo() {
    vec3 tint = unpack565(g_bedRec >> 16u);
    vec3 tex;
    if ((g_bedLook & 0x80000000u) != 0u) {
        tex = g_bedFace == 0 ? tint : unpack565(g_bedLook & 0xFFFFu);
    } else {
        uint pe = vw(g_bedPal + min(g_bedFace, 2));
        vec2 c = vec2(float(pe & 0xFFFu), float((pe >> 12u) & 0xFFFu)) * 16.0 + 8.0;
        tex = textureLod(u_BlockTex, c / rf_tex.xy, 4.0).rgb;
        if ((pe & (1u << 24u)) != 0u) tex *= tint;
    }
    return srgbToLinear(tex);
}

// 草地迎著低低的太陽看：光穿過草葉透出黃綠色（和近處的草地同一個式子）。回傳乘在直射光上的係數
vec3 grassGlow(vec3 top, vec3 v, vec3 l) {
    float f = saturate(-dot(v, l));
    f *= f; f *= f;
    float grass = smoothstep(-0.03, 0.02, top.g - top.r) * smoothstep(0.02, 0.06, top.g - top.b);
    return vec3(1.10, 1.0, 0.75) * (f * 0.6 * grass * sqr(1.0 - saturate(v.y)));
}

void main() {
#if defined REAL_VK
    // 輔助的像素（2x2 裡湊數、結果不會寫出的那幾個）：這個著色器沒有用到導數，不必跟著走格子
    if (gl_HelperInvocation) {
        fragColor = vec4(0.0);
        return;
    }
#endif
#ifdef AB_VOXEMPTY
    discard;                       // 探測：只有頂點、光柵化、早期深度測試
#endif
#ifdef AB_VOXCUTSKIP
    if (b_Cut > 0.5) discard;      // 探測：碰到 Sodium 圓柱的磚佔多少
#endif
#ifdef AB_VOXL0SKIP
    if ((vw(int(b_Addr) + 7) & 15u) == 0u) discard;   // 探測：第 0 級的磚佔多少
#endif
    g_dir = normalize(b_Pos);
    if (!voxTrace()) discard;
    vec4 clip = gbufferProjection * (gbufferModelView * vec4(g_hit, 1.0));
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    gl_FragDepth = clip.z / clip.w;
#else
    gl_FragDepth = clip.z / clip.w * 0.5 + 0.5;
#endif
#ifdef VOX_DEBUG_CUT
    if (g_debug) {
        fragColor = vec4(40.0, 0.0, 40.0, 1.0);
        return;
    }
#endif
#ifdef VOX_DEBUG_WATER
    // 除錯：遠景的水照它走的路上色（水面 = 綠、從側面／水面下打到 = 洋紅、近處水面底下的深水 = 紅），陸地照常
    if (g_water) {
        fragColor = vec4(g_under ? vec3(40.0, 0.0, 0.0) : g_face == 1 ? vec3(40.0, 0.0, 40.0) : vec3(0.0, 20.0, 0.0), 1.0);
        return;
    }
#endif
#ifdef AB_VOXFLAT
    // 探測：走完格子就停（不打光、不取貼圖、不算水）——量「走格子」本身佔多少
    fragColor = vec4(vec3(0.20, 0.25, 0.15) * (g_face == 0 ? 1.0 : 0.7), 1.0);
    return;
#endif
    float dist = length(g_hit);
    vec3 l = rf_lightDir.xyz;
    uint flags = vw(g_pal + 3);
    float skyLevel = float((g_rec >> 8u) & 15u);
    vec3 tint = unpack565(g_rec >> 16u);
    vec3 color;
    if (g_water) {
        // 水：生態域的水色；水面下找到海床就用它的顏色與真的水深，沒找到照水深代碼（代碼 / 2 的平方格）、沙
        float depth;
        vec3 bedAlb = vec3(0.70, 0.61, 0.46);
        if (g_bed) {
            depth = max(g_hit.y - g_bedHit.y, 0.0);
            bedAlb = bedAlbedo();
        } else {
            float code = float((g_rec >> 12u) & 15u);
            depth = sqr(code * 0.5);
            // 這格水面底下海床的平均色（資料裡記好的；沒有就是沙）
            if ((g_look & 0x80000000u) != 0u) bedAlb = srgbToLinear(unpack565(g_look & 0xFFFFu));
        }
#ifdef AB_VOXWATERFLAT
        color = vec3(0.02, 0.05, 0.08) * (1.0 + depth * 0.01);   // 探測：遠處的水不算光（量水面著色佔多少）
#else
        if (g_under) {
            // 在近處水面底下：只有水裡的散射（近處的水面照它折射；以前在這裡畫成一道亮的水牆）
            vec3 extU, scatU;
            waterMedium(tint, extU, scatU);
            color = (skyIrradianceUp() + directLightColor() * max(rf_lightDir.y, 0.0)) * (0.25 / PI) * (scatU / extU);
        } else {
            color = farWaterBed(g_hit, g_dir, depth, tint, cloudShadowFar(g_hit) * terrainShadowAt(g_hit), bedAlb);
        }
#endif
        color = nightRod(color);
    } else {
        float blkLevel = float((g_rec >> 12u) & 15u);
        int face = g_face;
        bool avgCol = (g_look & 0x80000000u) != 0u;
        bool lava = (flags & (1u << 14u)) != 0u;
        vec3 albedo;
        if (lava) {
            albedo = vec3(0.80, 0.30, 0.06);                              // 岩漿（沒有方塊貼圖）
        } else {
            vec3 tex;
            if (avgCol) {
                // 粗的格子：平均色（頂面在色調欄、側面在樣子的低 16 位）
                vec3 top = tint;
                tex = face == 0 ? top : unpack565(g_look & 0xFFFFu);
                // 草地的坡（一格好幾個方塊）：側面其實是一階一階的草頂與泥土側面——側面混一部分頂面的顏色
                if (face == 1 && (flags & (1u << 15u)) != 0u) tex = mix(tex, top, g_level >= 2 ? 0.6 : 0.45);
            } else {
                uint pe = vw(g_pal + face);
                tex = faceTexture(pe, face, dist);
                if ((pe & (1u << 24u)) != 0u) tex *= tint;
                // 舊資料的粗體素（沒有平均色）：草方塊的側面混一半頂面的顏色
                if (face == 1 && g_level > 0 && (flags & (1u << 15u)) != 0u) {
                    uint pt = vw(g_pal);
                    vec3 top = faceTexture(pt, 0, dist) * tint;
                    tex = mix(tex, top, g_level >= 2 ? 0.6 : 0.45);
                }
            }
            albedo = srgbToLinear(tex);
        }
        bool leaves = (flags & (1u << 12u)) != 0u;
        // ---- 打光：和近處的地形同一個函式（shadeSurface）。光照等級照 Sodium 的光照座標（(等級 + 0.5) / 15）
        vec2 lm = clamp((vec2(blkLevel, skyLevel) + 0.5) * (1.0 / 15.0), 0.0, 1.0);
        vec4 sl = screenLightFar(dist, g_hit);
        // 原版平滑光照的角落陰影（這一面的平均；遠處好幾格的平均）和畫面空間的環境光遮蔽取暗的
        float aoRec = float(face == 0 ? ((g_look >> 16u) & 15u) : ((g_look >> 20u) & 15u)) * (1.0 / 15.0);
        if (face == 2) aoRec *= 0.7;
        float ao = min(sl.x, aoRec);
        vec3 direct = directLightColor() * sl.y;
        vec3 bounce = vec3(0.0);
        if (rf_held.y > 0.5 && sl.w > 0.5 && !leaves) {
            float lit = dot(direct, vec3(1.0)) * directLightInvSum() * max(dot(g_n, l), 0.0);
            float giWeight = 1.0 - smoothstep(0.25, 0.55, lit);
            if (giWeight > 0.0) bounce = textureLod(RealGI, gl_FragCoord.xy * rf_screen.zw, 0.0).rgb * directLightColor() * giWeight * sl.y;
        }
        g_rough = 0.68;
#ifdef AB_VOXOLDLIGHT
        // 探測：以前的遠景打光（自己的簡化式子；量 shadeSurface 多花多少）
        {
            float shO = sl.y * smoothstep(0.45, 0.85, lm.y);
            vec3 difO = directLightColor() * shO;
            float ndlO = dot(g_n, l);
            vec3 bounceO = albedo * difO * (max(l.y, 0.0) * (0.30 - 0.22 * g_n.y));
            float nlrO = max(ndlO, 0.0);
            vec3 eO = (skyAmbient(g_n, lm.y) + bounceO) * ao + difO * (nlrO * roughDiffuse(nlrO, max(-dot(g_n, g_dir), 0.0), -dot(l, g_dir), 0.68));
            if (leaves) {
                float fO = clamp(dot(g_dir, l), 0.0, 1.0);
                fO *= fO; fO *= fO; fO *= fO;
                eO += difO * (max(-ndlO, 0.0) * 0.32 + fO * 0.85);
            }
            if (lm.x > 0.07) eO += blockLight(lm.x) * 0.8;
            color = nightRod(albedo / PI * eO);
        }
#else
        color = shadeSurface(albedo, g_n, -g_dir, l, direct, bounce, vec3(0.0), lm, ao, 0.0, vec3(0.04), leaves, g_hit, sl.z);
#endif
#ifndef AB_LAMBERT
        if (g_face == 0 && !leaves) color += albedo / PI * (direct * smoothstep(0.55, 0.92, lm.y)) * grassGlow(albedo, -g_dir, l);
#endif
        // 自發光（岩漿、螢石、海燈籠…）
        float em = float((flags >> 8u) & 15u) * (1.0 / 15.0);
        if (em > 0.0) color += albedo * (em * (lava ? 6.0 : 2.5));
#if !defined AB_NOROUGHSPEC && !defined AB_LAMBERT
        // 迎著低低的太陽看：粗糙介電質的鏡面反射（和舊的遠景、近處的地形同一個式子）
        if (dot(g_dir, l) > 0.2) {
            vec3 vF = -g_dir, hF = normalize(vF + l);
            float nlF = max(dot(g_n, l), 0.0);
            float fsF = 0.04 + 0.96 * pow5(1.0 - saturate(dot(vF, hF)));
            color += direct * smoothstep(0.55, 0.92, lm.y) * (fsF * ggxDV(saturate(dot(g_n, hF)), max(dot(g_n, vF), 0.001), max(nlF, 0.001), 0.6) * nlF
                            * smoothstep(0.2, 0.45, dot(g_dir, l)));
        }
#endif
    }
    // 夾住：一個像素的太陽閃光（或怪值、NaN）會被泛光暈成一團發光的點
    color = min(max(color, vec3(0.0)), vec3(300.0));
    fragColor = vec4(sceneDither(color, gl_FragCoord.xy), 1.0);
}
