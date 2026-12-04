#version 460
// S1mp1e Real — 遠景地形的片段著色器：天空光 + 太陽（雲影、遠山的長影），輸出 HDR 輻射亮度。霧與空氣透視由最後合成做（距離是真的）。
// 近的遠景（v_Voxel.x > 0）：視線在一格一格的方塊柱之間走幾步（高度貼圖 RealFarHeight），畫出真正的方塊面——頂面、側面、樹冠、
// 照真正的海底高度的海岸線，和載入的地形接得起來。遠的（方塊比兩個像素小）：同樣的方塊表面平均起來的樣子（三種面的可見面積加權）。
// 水面：和近處的水同一套（深水的顏色、波浪的坡度分布、菲涅耳反射的天空、太陽的光帶）。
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
// 夜視藥水：遠景的每一處環境光都加上它（巨集裡同名的函式不會再展開，指的就是 lighting.glsl 那個）
#define skyAmbient(n, s) (skyAmbient(n, s) + nightVisionLight())
uniform sampler2D RealAO;          // 上一幀的畫面光照緩衝（gtao.fsh）：b = 雲影 x 地形的長影 x 螢幕空間的陽光陰影、g = 當時的距離
uniform sampler2D RealFarHeight;   // 最細一級的高度（R = (y + 128) x 64 / 65535，水的地方是水底；G = 樹冠高度，格 x 4 / 63）

layout(location = 0) in vec3 v_Pos;
layout(location = 1) in vec4 v_Color;
layout(location = 2) in vec3 v_Normal;
layout(location = 3) in vec2 v_Voxel;

layout(location = 0) out vec4 fragColor;

// 遠景這一點的方向光乘數：讀上一幀在畫面同一個位置算好的（雲影 x 山的長影，時間累積過）；剛露出來的地方（距離對不上）直接算
float farShadow(float d, vec3 pos) {
    if (rf_noise.z > 0.5) {
        vec4 a = textureLod(RealAO, gl_FragCoord.xy * rf_screen.zw, 0.0);
        if (abs(a.g - d) < 0.25 * d + 1.0) return a.b;
    }
    return cloudShadowFar(pos) * terrainShadowAt(pos);
}

vec4 farHash(vec2 p) {   // 每格四個亂數（不用 sin）
    vec4 q = fract(p.xyxy * vec4(0.1031, 0.1030, 0.0973, 0.1099));
    q += dot(q, q.wzxy + 33.33);
    return fract((q.xxyz + q.yzzw) * q.zywx);
}

// 一根方塊柱（c = 世界 xz 的整數格，對 2560 取餘數的座標）頂端的高度（絕對 y）。mat：0 地面、1 水面、2 樹葉、3 樹縫裡的地面；
// depth：水深（水面）、樹林多密（樹縫）；soft：沒切成整格之前的高度（算遮蔽用）
float farColumn(vec2 c, out float mat, out float depth, out float soft) {
    c -= 2560.0 * floor(c * (1.0 / 2560.0));
    vec2 t = textureLod(RealFarHeight, (c + 0.5) * (0.25 / 640.0) + 0.5 / 640.0, 0.0).rg;
    float g = t.r * (65535.0 / 64.0) - 128.0;
    float h = floor(g + 0.5);
    mat = 0.0;
    depth = 0.0;
    soft = g;
    if (h < rf_far2.w - 0.5) {            // 地面在海平面下：水面
        mat = 1.0;
        depth = rf_far2.w - g;
        return rf_far2.w - 0.11;
    }
    if (t.g > 0.02) {                     // 樹林：5 x 5 格一棵樹（有沒有樹看平均樹冠高度 = 覆蓋率），位置、大小、高度每棵不同
        float can = t.g * 15.75, cover = min(can * 0.2, 1.0);
        vec2 k = floor(c * 0.2);
        vec4 r = farHash(k);
        vec2 d = c + 0.5 - (k * 5.0 + 1.6 + r.xy * 1.8);
        float q = dot(d, d), R = 1.8 + r.z * 1.0;
        h = floor(g - can + 0.5);         // 地面（g 含樹冠墊高的平均）
        if (q < R * R && fract(r.x * 7.31 + r.w * 3.17) < cover) {
            mat = 2.0;
            h += floor(max(can / max(cover, 0.35), 3.5) + 0.6 + r.w * 2.2 - q * 0.32);
            soft = h;                     // 樹冠的頂（下面四格是樹葉，再下面是樹幹與暗處）
        } else {
            mat = 3.0;
            depth = cover;                // 樹縫裡有多暗
        }
    }
    return h;
}

// 視線在方塊柱之間走（DDA）。p = 平滑表面上的這一點（以相機為原點）、d 視線方向、n 平滑的法線。
// 回傳有沒有打到；fn 面的法線、hp 打到的點（以相機為原點）、mat / depth / soft 同 farColumn、cell 那一格
bool farTrace(vec3 p, vec3 d, vec3 n, float sink, float margin, out vec3 fn, out vec3 hp, out float mat, out float depth, out float soft, out vec2 cell) {
    float ny = max(n.y, 0.25);
    float k = max(-dot(d, n) / ny, 0.06);                       // 視線往表面靠近的速度
    float back = min((0.6 + 0.5 * (abs(n.x) + abs(n.z)) / ny + margin) / k, 7.0);
    vec3 q = p - d * back;
    vec2 w = q.xz + rf_far2.xy;
    float y = q.y + cameraPosition.y + sink;                     // 絕對高度
    vec2 dh = vec2(abs(d.x) < 1e-4 ? 1e-4 : d.x, abs(d.z) < 1e-4 ? 1e-4 : d.z);
    vec2 inv = 1.0 / dh, st = sign(dh), dt = abs(inv);
    cell = floor(w);
    vec2 tm = (cell + max(st, 0.0) - w) * inv;
    float t = 0.0;
    fn = vec3(0.0, 1.0, 0.0);
#ifdef AB_FAROLD   // 效能 A/B：以前（每一步讀完高度才算下一格，十一次讀取一個接一個等）
    for (int i = 0; i < 11; i++) {
        float h = farColumn(cell, mat, depth, soft);
        if (y + d.y * t <= h) {                                  // 從側面撞進這一根
            hp = q + d * t;
            return true;
        }
        float te = min(tm.x, tm.y);
        if (y + d.y * te <= h) {                                 // 在這一根的頂面上
            t = (h - y) / d.y;
            fn = vec3(0.0, 1.0, 0.0);
            hp = q + d * t;
            return true;
        }
        t = te;
        if (tm.x < tm.y) { cell.x += st.x; tm.x += dt.x; fn = vec3(-st.x, 0.0, 0.0); }
        else { cell.y += st.y; tm.y += dt.y; fn = vec3(0.0, 0.0, -st.y); }
    }
#else
    // 走過哪幾格只看視線、不看高度：測這一格的時候先把下一格的高度讀出來（讀取的延遲和這一格的判斷重疊），結果和以前一模一樣
    float matN, depN, softN;
    float hN = farColumn(cell, matN, depN, softN);
    for (int i = 0; i < 11; i++) {
        float h = hN;
        mat = matN;
        depth = depN;
        soft = softN;
        float te = min(tm.x, tm.y);
        vec2 nextCell = cell, nextTm = tm;
        vec3 nextFn;
        if (tm.x < tm.y) { nextCell.x += st.x; nextTm.x += dt.x; nextFn = vec3(-st.x, 0.0, 0.0); }
        else { nextCell.y += st.y; nextTm.y += dt.y; nextFn = vec3(0.0, 0.0, -st.y); }
        if (i < 10) hN = farColumn(nextCell, matN, depN, softN);
        if (y + d.y * t <= h) {                                  // 從側面撞進這一根
            hp = q + d * t;
            return true;
        }
        if (y + d.y * te <= h) {                                 // 在這一根的頂面上
            t = (h - y) / d.y;
            fn = vec3(0.0, 1.0, 0.0);
            hp = q + d * t;
            return true;
        }
        t = te;
        cell = nextCell;
        tm = nextTm;
        fn = nextFn;
    }
#endif
    hp = p;
    return false;
}

// 更遠的樹林（方塊比像素小、樹還有幾個像素）：視線在 5 x 5 格一棵的樹之間走（位置、大小和 farColumn 同一套，換段時樹不會跳），
// 樹冠是橢球。can：這裡平均的樹冠高度。打到回傳 true：cn 法線、rel 在樹冠上的高低（-1 底 .. 1 頂）、rr 這棵樹的亂數
bool farCrowns(vec3 p, vec3 d, vec3 n, float can, out vec3 cn, out float rel, out vec4 rr) {
    float ny = max(n.y, 0.3);
    vec2 g = -n.xz / ny;
    float cover = min(can * 0.2, 1.0);
    float treeH = max(can / max(cover, 0.35), 3.5) + 1.7;
    float back = min((treeH + 1.5 - can) / max(-dot(d, n) / ny, 0.05), 22.0);
    vec3 q = p - d * back;
    vec2 w = q.xz + rf_far2.xy;
    vec2 dh = vec2(abs(d.x) < 1e-4 ? 1e-4 : d.x, abs(d.z) < 1e-4 ? 1e-4 : d.z);
    vec2 inv = 1.0 / dh, st = sign(dh), dt = abs(inv) * 5.0;
    vec2 c = floor(w * 0.2);
    vec2 tm = ((c + max(st, 0.0)) * 5.0 - w) * inv;
    float gy = p.y - can;                                        // 腳下的地面
    cn = vec3(0.0, 1.0, 0.0);
    rel = 0.0;
    rr = vec4(0.5);
    for (int i = 0; i < 8; i++) {
        vec4 r = farHash(c - 512.0 * floor(c * (1.0 / 512.0)));
        if (fract(r.x * 7.31 + r.w * 3.17) < cover) {
            vec2 ctr = c * 5.0 + 1.6 + r.xy * 1.8 - rf_far2.xy;
            float R = 2.2 + r.z * 0.9, sy = R * 0.4;             // 垂直半徑 2.5
            vec3 o = vec3(q.x - ctr.x, (q.y - (gy + dot(g, ctr - p.xz) + treeH + (r.w - 0.5) * 2.2 - 2.1)) * sy, q.z - ctr.y);
            vec3 v = vec3(d.x, d.y * sy, d.z);
            float A = dot(v, v), B = dot(o, v), D = B * B - A * (dot(o, o) - R * R);
            if (D > 0.0) {
                vec3 h = o + v * ((-B - sqrt(D)) / A);
                cn = normalize(vec3(h.x, h.y * sy, h.z));
                rel = h.y / R;
                rr = r;
                return true;
            }
        }
        if (tm.x < tm.y) { c.x += st.x; tm.x += dt.x; }
        else { c.y += st.y; tm.y += dt.y; }
    }
    return false;
}

// 地面的側面顏色：草地的方塊側面是泥土（頂上一圈草），其餘（沙、石頭、雪、陶土）和頂面一樣
vec3 farSide(vec3 top) {
    float grass = smoothstep(-0.03, 0.02, top.g - top.r) * smoothstep(0.02, 0.06, top.g - top.b);
    return mix(top * 0.92, mix(vec3(0.21, 0.115, 0.06), top, 0.42), grass);   // 草圈、草叢蓋住四成
}

// 草地迎著低低的太陽看：光穿過草葉透出黃綠色（和近處的草地同一個式子，terrain.fsh）。回傳乘在直射光上的係數
vec3 grassGlow(vec3 top, vec3 v, vec3 l) {
    float f = saturate(-dot(v, l));
    f *= f; f *= f;
    float grass = smoothstep(-0.03, 0.02, top.g - top.r) * smoothstep(0.02, 0.06, top.g - top.b);
    return vec3(1.10, 1.0, 0.75) * (f * 0.6 * grass * sqr(1.0 - saturate(v.y)));
}

// 方塊表面平均起來的樣子（方塊比像素小的遠處）：三種面（頂、x 側、z 側）照「看得到的投影面積」加權——頂面是 n.y · v.y、
// 側面是 |n.x| · v.x……，背向視線的側面擋掉一部分頂面。頂面被自己旁邊背光的台階遮住的陽光同一個道理
vec3 farMacro(vec3 n, vec3 v, vec3 top, vec3 side, float sh, float occ) {
    vec3 l = rf_lightDir.xyz;
    float wx = n.x * v.x, wz = n.z * v.z;
    float wt = max(n.y * v.y + min(wx, 0.0) + min(wz, 0.0), 0.0);
    wx = max(wx, 0.0);
    wz = max(wz, 0.0);
    float inv = 1.0 / max(wt + wx + wz, 1e-4);
    float lt = max(l.y, 0.0) * clamp(1.0 + (min(n.x * l.x, 0.0) + min(n.z * l.z, 0.0)) / max(n.y * l.y, 1e-3), 0.0, 1.0);
    vec2 sg = vec2(n.x < 0.0 ? -1.0 : 1.0, n.z < 0.0 ? -1.0 : 1.0);
    vec3 sun = directLightColor() * sh;
    vec3 bounce = top * sun * (max(dot(n, l), 0.0) * 0.30);
#ifndef AB_LAMBERT   // 和近處一樣的粗糙漫反射（common.glsl 的 roughDiffuse）：三種面各有各的角度
    float lv = dot(l, v), lx = max(sg.x * l.x, 0.0), lz = max(sg.y * l.z, 0.0);
    lt *= roughDiffuse(max(l.y, 0.0), max(v.y, 0.0), lv, 0.68);
    lx *= roughDiffuse(lx, max(sg.x * v.x, 0.0), lv, 0.68);
    lz *= roughDiffuse(lz, max(sg.y * v.z, 0.0), lv, 0.68);
#else
    float lx = max(sg.x * l.x, 0.0), lz = max(sg.y * l.z, 0.0);
#endif
    vec3 et = skyAmbient(vec3(0.0, 1.0, 0.0), 1.0) * occ + sun * lt;
#ifndef AB_LAMBERT
    et += sun * grassGlow(top, v, l);
#endif
    vec3 ex = (skyAmbient(vec3(sg.x, 0.0, 0.0), 1.0) + bounce) * occ + sun * lx;
    vec3 ez = (skyAmbient(vec3(0.0, 0.0, sg.y), 1.0) + bounce) * occ + sun * lz;
    return (top * (et * wt) + side * (ex * wx + ez * wz)) * (inv / PI);
}

void main() {
#if !defined AB_FAROLD && defined REAL_VK   // OpenGL 那條路的版本低於 4.50，沒有 gl_HelperInvocation
    // 輔助的像素（2x2 裡湊數、結果不會寫出的那幾個）：這個著色器沒有用到導數（只有 textureLod），不必跟著走完追蹤、樹冠的迴圈
    // ——細長的遠景三角形大多一個像素只蓋到一兩個，四個裡常有兩三個是輔助的
    if (gl_HelperInvocation) {
        fragColor = vec4(0.0);
        return;
    }
#endif
#ifndef FAR_SOLID   // 整塊在載入範圍外的磚塊（FAR_SOLID）不必丟
    // 載入範圍裡面有真正的地形：外圈往內 48 格起丟掉（真地形還在；再裡面一定有真地形）
    float dxz = dot(v_Pos.xz, v_Pos.xz);
    float inner = rf_far.z - rf_far.w;
    if (dxz < inner * inner) discard;
#endif
    float dist = length(v_Pos);
    vec3 dirW = v_Pos / dist;
    vec3 n = normalize(v_Normal);
    vec3 l = rf_lightDir.xyz;
    // 一次著色蓋 2x2 個像素時，屬性可能在三角形外面取值（外插）：夾回範圍（不夾的話海岸邊的 a 超過 1，水深變負數，吸收變成放大——一個個發紅光的點）
    vec4 vcol = clamp(v_Color, vec4(0.0), vec4(1.0));
    float a = vcol.a;
    float canopy = clamp(a * (1.0 / 0.094), 0.0, 1.0) * (1.0 - smoothstep(0.12, 0.17, a));   // 樹林（a = 0..0.094）
    float built = smoothstep(0.14, 0.19, a) * (1.0 - smoothstep(0.40, 0.56, a));              // 建築（a = 0.204）
    // 岸邊的三角形：陸地那一側的顏色混進了水那個角的水色——照 a 估水的份量，把它扣掉（樹林、建築的 a 不算）
    float wmix = clamp((a - 0.115) * 1.35, 0.0, 0.62) * (1.0 - built);
    vec3 albedo = srgbToLinear(max((vcol.rgb - wmix * vec3(0.247, 0.463, 0.894)) / (1.0 - wmix), vec3(0.02)));
    // 從陸地頂端拉到水面的三角形：下半的顏色混到了水色，換成岸邊的沙土
    albedo = mix(albedo, mix(vec3(0.145, 0.135, 0.122), vec3(0.20, 0.175, 0.13), smoothstep(0.6, 0.9, n.y)), smoothstep(0.24, 0.50, a));
    float vox = v_Voxel.x;
#ifdef AB_NOVOX   // 效能 / 畫面 A/B：不切成方塊
    vox = 0.0;
#endif
    vec3 waterTint = mix(vec3(0.247, 0.463, 0.894), vcol.rgb, smoothstep(0.45, 0.63, a));
    vec3 voxel = vec3(0.0);
    if (vox > 0.004) {
        // 高度貼圖對得上這一點的表面嗎（還沒上傳、正在換）：差太多就用平均的樣子。差一點（粗的網格、過渡中）：沿著視線移到真正的高度
        vec2 t0 = textureLod(RealFarHeight, (v_Pos.xz + rf_far2.xy) * (0.25 / 640.0) + 0.5 / 640.0, 0.0).rg;
        float g0 = t0.r * (65535.0 / 64.0) - 128.0;
        float y0 = v_Pos.y + cameraPosition.y + v_Voxel.y;
        float off = max(g0, rf_far2.w) - y0;
        vox *= 1.0 - smoothstep(9.0, 13.0, abs(off));
        if (vox > 0.004) {
            vec3 fn = vec3(0.0, 1.0, 0.0), hp = v_Pos;
            float mat = 0.0, depth = 0.0, soft = y0;
            vec2 cell = vec2(0.0);
            float ny = max(n.y, 0.25);
            float kk = max(-dot(dirW, n) / ny, 0.06);
            vec3 p1 = v_Pos - dirW * clamp(off / kk, -24.0, 24.0);
            bool hit = false;
            // 平的地方（深水、平原）：視線斜得很、走很多格也只會碰到頂面——直接就是腳下這一格
            bool flatHere = n.y > 0.9985 && t0.g < 0.03;
            if (!flatHere) hit = farTrace(p1, dirW, n, v_Voxel.y, t0.g > 0.03 ? 3.5 : 0.0, fn, hp, mat, depth, soft, cell);
            if (!hit) {
                hp = p1;
                cell = floor(hp.xz + rf_far2.xy);
                fn = vec3(0.0, 1.0, 0.0);
                float top = farColumn(cell, mat, depth, soft);
                if (flatHere == false) soft = y0;
            }
            if (mat == 1.0) {
#ifndef FAR_SOLID
                if (dxz < rf_far.y * rf_far.y) discard;   // 載入範圍裡的水是真正的水（不然真正的水會把這裡當成水底）
#endif
                voxel = farWater(hp, dirW, depth, waterTint, cloudShadowFar(hp) * terrainShadowAt(hp));
            } else {
                vec2 wc = cell - 2560.0 * floor(cell * (1.0 / 2560.0));
                vec4 r = farHash(wc);
                vec3 top = albedo, c;
                float occ = 1.0, back = 0.0;
                if (mat == 2.0) {
                    vec4 rt = farHash(floor(wc * 0.2));
                    c = top * (0.86 + rt.z * 0.30) * (0.88 + r.x * 0.24);      // 每棵樹、每片葉子的深淺
                    c.r *= 0.94 + rt.x * 0.14;
                    float rel = hp.y + cameraPosition.y + v_Voxel.y - soft;     // 離樹冠頂幾格（負的）
                    occ = clamp(0.95 + rel * 0.13, 0.35, 1.0);                  // 樹冠越下面越暗
                    if (fn.y < 0.5) occ *= 0.85;
                    float trunk = smoothstep(-3.4, -4.4, rel);
                    c = mix(c, vec3(0.050, 0.038, 0.026), trunk * 0.8);         // 樹冠底下：樹幹、陰影
                    back = 1.0 - trunk;
                } else if (mat == 3.0) {
                    c = fn.y > 0.5 ? top : farSide(top);                        // 樹縫裡的地面：樹越密越暗
                    c *= 0.93 + r.y * 0.14;
                    occ = mix(1.0, 0.38, depth * depth);
                } else {
                    float rock = smoothstep(0.70, 0.45, n.y) * (1.0 - built);   // 陡坡：露出岩石（種子資料的顏色已經分過，補上內插出來的）
                    vec3 tc = mix(top, vec3(0.145, 0.135, 0.122), rock * 0.85);
                    c = fn.y > 0.5 ? tc : mix(farSide(tc), tc * 0.92, built);
                    c *= 0.93 + r.y * 0.14;
                    occ = fn.y > 0.5 ? 1.0 : 0.88;
                }
                float ndl = dot(fn, l);
                float sh = farShadow(dist, v_Pos);
                // 旁邊的台階、樹冠投下的小影子：往光源走一格多、三格看一眼
                if (sh > 0.0 && ndl > 0.0 && l.y < 0.88 && !flatHere) {   // 太陽高時影子不到半格：不必看

                    float lh = inversesqrt(max(dot(l.xz, l.xz), 1e-4));
                    vec2 u = l.xz * lh;
                    float tanE = l.y * lh, hy = hp.y + cameraPosition.y + v_Voxel.y + fn.y * 0.05;
                    vec2 b = hp.xz + fn.xz * 0.05 + rf_far2.xy;
                    float m2, d2, s2;
                    float o1 = farColumn(floor(b + u * 1.3), m2, d2, s2) - (hy + tanE * 1.3);
                    float o2 = farColumn(floor(b + u * 3.1), m2, d2, s2) - (hy + tanE * 3.1);
                    sh *= 1.0 - clamp(max(o1, o2) * 2.0, 0.0, 1.0) * 0.9;
                }
                vec3 dif = directLightColor() * sh;
                // 附近照到太陽的地面反彈上來的光（近處用反射陰影圖，這裡用這片坡的平均照度估）：背光的側面不會黑成一片
                vec3 bounce = top * dif * (max(dot(n, l), 0.0) * (0.30 - 0.22 * fn.y));
#ifdef AB_LAMBERT
                vec3 e = (skyAmbient(fn, 1.0) + bounce) * occ + dif * max(ndl, 0.0);
#else
                float nlr = max(ndl, 0.0);
                vec3 e = (skyAmbient(fn, 1.0) + bounce) * occ + dif * (nlr * roughDiffuse(nlr, max(-dot(fn, dirW), 0.0), -dot(l, dirW), 0.68));
                if (fn.y > 0.5 && mat != 2.0) e += dif * grassGlow(c, -dirW, l);
#endif
                if (back > 0.0) {                                               // 樹葉透光（和近處的樹葉一樣）
                    float f = clamp(dot(dirW, l), 0.0, 1.0);
                    f *= f; f *= f; f *= f;
                    e += dif * ((max(-ndl, 0.0) * 0.32 + f * 0.85) * back);
                }
                voxel = c / PI * e;
#if !defined AB_NOROUGHSPEC && !defined AB_LAMBERT
                // 迎著低低的太陽看：粗糙介電質的鏡面反射（和近處的地形同一個式子，terrain.fsh；遠處的方塊比像素小，α 取中間的 0.6）。
                // 不加的話近處的泥土、石頭泛白，到了載入範圍的邊上突然變暗
                if (dot(dirW, l) > 0.2) {
                    vec3 vF = -dirW, hF = normalize(vF + l);
                    float nlF = max(ndl, 0.0);
                    float fsF = 0.04 + 0.96 * pow5(1.0 - saturate(dot(vF, hF)));
                    voxel += dif * (fsF * ggxDV(saturate(dot(fn, hF)), max(dot(fn, vF), 0.001), max(nlF, 0.001), 0.6) * nlF
                                    * smoothstep(0.2, 0.45, dot(dirW, l)));
                }
#endif
            }
        }
    }
    vec3 color = voxel;
    if (vox < 0.996) {
        // 海岸線：陸地與水的內插界線在三角形裡是直線；用世界座標的噪聲把門檻前後推。水只在海平面的高度（不會沿著陡坡爬上去）
        float coast = 0.31 + (textureLod(noise2d, (v_Pos.xz + cameraPosition.xz) * (1.0 / 21.0), 0.0).g - 0.5) * 0.40;
        float above = v_Pos.y + cameraPosition.y + v_Voxel.y - rf_far2.w;
        vec3 macro;
        if ((a > coast && above < 0.9) || (a > 0.60 && n.y > 0.93)) {
#ifndef FAR_SOLID
            if (dxz < rf_far.y * rf_far.y) discard;
#endif
            float wd = log(1.0 / max((a - 0.627) / 0.373, 0.008)) * (1.0 / 0.22);   // a → 水深
            macro = farWater(v_Pos, dirW, wd, waterTint, cloudShadowFar(v_Pos) * terrainShadowAt(v_Pos));
        } else {
            // 陡坡：露出岩石（高度圖的懸崖是拉長的三角形，塗草色會變成一片片綠色的簾子）
            float cliff = smoothstep(0.80, 0.52, n.y) * (1.0 - built) * (1.0 - canopy);
            vec3 top = mix(albedo, vec3(0.145, 0.135, 0.122), cliff * 0.85);
            vec3 side = mix(mix(farSide(top), top * 0.92, built), top * 0.80, canopy);
            // 兩種尺度的斑駁（世界座標的噪聲）：遠處的山坡不會是一片平的塑膠；近的用細的、遠的細的淡掉
            vec2 wp = v_Pos.xz + cameraPosition.xz;
            float big = textureLod(noise2d, wp * (1.0 / 340.0), 0.0).r - 0.5;
            float small = textureLod(noise2d, wp * (1.0 / 37.0), 0.0).g - 0.5;
            float k = 1.0 + big * 0.34 + small * 0.42 * (1.0 - smoothstep(300.0, 1400.0, dist));
            float sh = farShadow(dist, v_Pos);
            // 坡度大的地方有點遮蔽（谷底、陡坡的天空可見度少）；樹林：樹冠之間的縫暗
            float occ = mix(0.72, 1.0, smoothstep(0.2, 0.95, n.y)) * mix(1.0, 0.74, canopy);
            macro = farMacro(n, -dirW, top * k, side * k, sh * mix(1.0, 0.84, canopy), occ);
#ifndef AB_NOCROWN   // 效能 / 畫面 A/B：遠方的樹林沒有一棵棵的樹
            float cw = smoothstep(0.06, 0.40, canopy) * (1.0 - smoothstep(1700.0, 2500.0, dist));
            if (cw > 0.01) {
                vec3 cn;
                float rel;
                vec4 cr;
                bool hit = farCrowns(v_Pos, dirW, n, canopy * 8.0, cn, rel, cr);
                vec3 dif = directLightColor() * sh, cc;
                if (hit) {
                    vec3 leaf = top * k * (0.92 + cr.z * 0.34);                 // 每棵樹的深淺、偏黃偏綠
                    leaf.r *= 0.94 + cr.x * 0.14;
                    float nl = dot(cn, l), f = clamp(dot(dirW, l), 0.0, 1.0);
                    f *= f; f *= f; f *= f;
                    cc = leaf / PI * (skyAmbient(cn, 1.0) * clamp(0.66 + rel * 0.36, 0.28, 1.0) + dif * (max(nl, 0.0) + max(-nl, 0.0) * 0.20 + f * 0.5));
                } else {
                    cc = top * k * (0.8 / PI) * (skyAmbient(vec3(0.0, 1.0, 0.0), 1.0) * 0.40 + dif * (max(l.y, 0.0) * 0.30));   // 樹縫
                }
                macro = mix(macro, cc, cw);
            }
#endif
        }
        color = mix(macro, voxel, vox);
    }
    // 夾住：遠處一個像素的太陽閃光（或退化三角形算出的怪值、NaN）會被泛光暈成一團發光的紅點
    color = min(max(color, vec3(0.0)), vec3(300.0));
    // 遠景只有天然的光：夜裡整個經過 nightRod（和近處的地形一樣褪色）
    fragColor = vec4(sceneDither(nightRod(color), gl_FragCoord.xy), 1.0);
}
