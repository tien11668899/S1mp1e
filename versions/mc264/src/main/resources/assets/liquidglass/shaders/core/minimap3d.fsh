#version 330
#extension GL_ARB_separate_shader_objects : require

// 3D 小地圖（dev.s1mp1e.client.minimap.Minimap3D）：小地圖框裡的地形畫成方塊柱的立體模型。
//
// 不重畫世界：每個畫素從相機射一條線，在「每格一根方塊柱」的高度場上一格一格往前走（2D DDA），碰到柱子的頂面或
// 側面就停，用那一格的原色加上面的光影上色。資料都是小地圖本來就有的（客戶端已載入的地表，見 MinimapData）：
//   Sampler0  顏色環狀貼圖（RGBA8，2D 小地圖用的那張，含坡度明暗；壓平時頂面用它，和 2D 一模一樣）
//   Sampler1  地形環狀貼圖（RGBA16_UNORM，同樣的環狀位址）：R 高度+32768、G 原色 r|g<<8、B 原色 b|旗標<<8、A 已知
//   Sampler2  每幀的相機參數（RGBA32F，8 x 列；第幾列 = 哪個畫面：0 HUD、1 全螢幕）
//
// 26.x 的 GUI 會合併繪製、沒有每個元素自己的 uniform：所以相機放在參數貼圖裡，四邊形只帶
//   UV = 元素內 0..1 座標 + 4 * 整數槽位（同 minimap.fsh）：kU = 圓角代碼 0..63 + 64 * 列，kV = 旗標
//   kV 旗標：bit0 圓角正方形（否則圓形）、bit1 柔和色調（原版色板往白混 15 %）、bit2 不畫外形遮罩（全螢幕的矩形）、
//            bit3 區塊格線、bit4 用分塊最高點跳過空白（全螢幕地圖：參數貼圖第 2 列起每 16 x 16 格一塊的頂面高度）
//   參數 P7.w = 高度比例（一格 = 2^lod 方塊時 1/2^lod，HUD 是 1）
//   vColor.a = 元素不透明度
//
// 座標：方塊座標相對於「錨點」（Java 端選的整數方塊，通常是玩家腳下那格），所以數字都很小、float 精確；
// 那一格在貼圖裡的位置 = (錨點貼圖座標 + 相對格) & (N - 1)。

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

uniform sampler2D Sampler0;
uniform sampler2D Sampler1;
uniform sampler2D Sampler2;

layout(location = 0) in vec2 vLocal;
layout(location = 1) in vec4 vColor;
layout(location = 0) out vec4 fragColor;

const vec3  UNKNOWN_RGB = vec3(0.075, 0.08, 0.095);
const float UNKNOWN_A   = 0.55;
const vec3  SOFT_TARGET = vec3(0.94, 0.95, 0.97);
const float SOFT_AMOUNT = 0.15;
const int   MAX_STEPS   = 512;

float slot(float x) { return floor((x + 1.5) / 4.0); }

float sdRoundBox(vec2 p, vec2 hs, float r) {
    vec2 q = abs(p) - (hs - vec2(r));
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

// ---------------------------------------------------------------- 參數
int   gRow;
ivec2 gAnchor;     // 錨點在貼圖裡的座標
int   gMask;       // N - 1
vec3  gT;          // 相機對準的點（相對錨點）
float gHeightK;    // 1 = 立體，0 = 壓平（地底、轉場）
vec3  gF, gR, gU;  // 相機的前、右、上
float gTanHalf;    // 0 = 正交，否則透視的半視角正切（垂直）
float gHalfW, gHalfH;   // 正交：元素半寬／半高對應幾格
float gTop, gMin, gRefY, gCamDist;
vec4  gWin;        // 已載入的範圍（相對錨點的格，含 min、不含 max）
vec3  gSun;
float gYScale;     // 高度比例

vec4 P(int i) { return texelFetch(Sampler2, ivec2(i, gRow), 0); }

void loadParams() {
    vec4 p0 = P(0), p1 = P(1), p2 = P(2), p3 = P(3), p4 = P(4), p5 = P(5), p6 = P(6), p7 = P(7);
    gAnchor = ivec2(p0.xy);
    gMask = int(p0.z) - 1;
    gT = p1.xyz;  gHeightK = p1.w;
    gF = p2.xyz;  gTanHalf = p2.w;
    gR = p3.xyz;  gHalfW = p3.w;
    gU = p4.xyz;  gHalfH = p4.w;
    gTop = p5.x;  gMin = p5.y;  gRefY = p5.z;  gCamDist = p5.w;
    gWin = p6;
    gSun = normalize(p7.xyz);
    gYScale = p7.w > 0.0 ? p7.w : 1.0;
}

// 這一格所在的 16 x 16 塊的頂面最高點（全螢幕地圖；參數貼圖第 2 列起，環狀位址）
float tileTop(ivec2 c) {
    ivec2 t = ivec2((gAnchor.x + c.x) & gMask, (gAnchor.y + c.y) & gMask) >> 4;
    return texelFetch(Sampler2, ivec2(t.x, 2 + t.y), 0).r;
}

// ---------------------------------------------------------------- 地形
struct Cell {
    bool  known;
    float top;     // 頂面的 y（已套用壓平）
    vec3  base;    // 原色
    bool  water;
    ivec2 texel;
};

Cell cellAt(ivec2 c) {
    Cell r;
    r.texel = ivec2((gAnchor.x + c.x) & gMask, (gAnchor.y + c.y) & gMask);
    bool inWin = c.x >= int(gWin.x) && c.y >= int(gWin.y) && c.x < int(gWin.z) && c.y < int(gWin.w);
    vec4 t = inWin ? texelFetch(Sampler1, r.texel, 0) : vec4(0.0);
    r.known = t.a > 0.5;
    float h = floor(t.r * 65535.0 + 0.5) - 32768.0;
    float g = floor(t.g * 65535.0 + 0.5);
    float b = floor(t.b * 65535.0 + 0.5);
    r.base = vec3(mod(g, 256.0), floor(g / 256.0), mod(b, 256.0)) / 255.0;
    r.water = mod(floor(b / 256.0), 2.0) > 0.5;
    float solidTop = (h + (r.water ? 0.9 : 1.0)) * gYScale;
    r.top = r.known ? mix(gRefY, solidTop, gHeightK) : gRefY;
    return r;
}

// ---------------------------------------------------------------- 主程式
void main() {
    float kV = slot(vLocal.y);
    float kU = slot(vLocal.x);
    vec2 local = vec2(vLocal.x - 4.0 * kU, vLocal.y - 4.0 * kV);
    int ku = int(kU);
    gRow = ku / 64;
    float cornerCode = float(ku - gRow * 64);
    int flags = int(kV);
    bool square = (flags & 1) != 0;
    bool soft = (flags & 2) != 0;
    bool noMask = (flags & 4) != 0;
    bool grid = (flags & 8) != 0;
    bool tiles = (flags & 16) != 0;

    // 外形遮罩（和 2D 小地圖同一個做法）
    vec2 fwl = max(fwidth(local), vec2(1e-5));
    vec2 elemPx = 1.0 / fwl;
    vec2 halfPx = elemPx * 0.5;
    vec2 p = (local - 0.5) * elemPx;
    float aa = 1.0;
    float cov = 1.0;
    if (!noMask) {
        vec2 inner = halfPx - vec2(aa);
        float d = square ? sdRoundBox(p, inner, min(inner.x, inner.y) * clamp(cornerCode / 63.0, 0.0, 1.0))
                         : length(p) - min(inner.x, inner.y);
        cov = 1.0 - smoothstep(-aa, aa, d);
        if (cov <= 0.001) discard;
    }

    loadParams();

    // 這個畫素的射線（相對錨點的方塊座標）
    vec2 s = (local - 0.5) * 2.0;
    s.y = -s.y;                                   // 螢幕上方 = +
    vec3 ro, rd;
    if (gTanHalf <= 0.0) {
        ro = gT + gR * (s.x * gHalfW) + gU * (s.y * gHalfH);
        rd = gF;
    } else {
        float aspect = halfPx.x / max(halfPx.y, 1.0);
        ro = gT - gF * gCamDist;
        rd = normalize(gF + gR * (s.x * gTanHalf * aspect) + gU * (s.y * gTanHalf));
    }

    vec3 outRgb = UNKNOWN_RGB;
    float outA = UNKNOWN_A;

    if (rd.y < -1e-4) {
        // 往後退到所有地形的上方（正交）或從相機往前推到那個高度（透視）
        float startY = gTop + 1.0;
        float tOffset = 0.0;                     // 透視：起點離相機多遠（算像素大小用）
        if (gTanHalf <= 0.0 || ro.y > startY) {
            float k = (ro.y - startY) / (-rd.y);
            ro += rd * k;
            tOffset = k;
        }

        ivec2 cell = ivec2(floor(ro.xz));
        ivec2 stp = ivec2(rd.x >= 0.0 ? 1 : -1, rd.z >= 0.0 ? 1 : -1);
        vec2 inv = 1.0 / max(abs(rd.xz), vec2(1e-6));
        vec2 nextT = vec2(rd.x >= 0.0 ? float(cell.x + 1) - ro.x : ro.x - float(cell.x),
                          rd.z >= 0.0 ? float(cell.y + 1) - ro.z : ro.z - float(cell.y)) * inv;
        float t = 0.0;
        int axis = -1;
        float prevTop = startY;
        bool hit = false;
        bool topHit = true;
        float hitT = 0.0;
        Cell c = cellAt(cell);
        for (int i = 0; i < MAX_STEPS; i++) {
            float yIn = ro.y + rd.y * t;
            if (tiles) {
                // 整塊（16 x 16 格）的最高點都在射線下面：直接跳到這一塊的出口，從那裡重新開始一格一格走
                ivec2 inTile = ivec2((gAnchor.x + cell.x) & 15, (gAnchor.y + cell.y) & 15);
                ivec2 tMin = cell - inTile;
                float ex = rd.x >= 0.0 ? float(tMin.x + 16) - ro.x : ro.x - float(tMin.x);
                float ez = rd.z >= 0.0 ? float(tMin.y + 16) - ro.z : ro.z - float(tMin.y);
                float tTile = min(ex * inv.x, ez * inv.y);
                float tt = tileTop(cell);
                if (yIn > tt && ro.y + rd.y * tTile > tt) {
                    t = tTile + 1e-3;
                    if (ro.y + rd.y * t < gMin - 1.0) break;
                    vec3 q = ro + rd * t;
                    cell = ivec2(floor(q.xz));
                    nextT = vec2(rd.x >= 0.0 ? float(cell.x + 1) - ro.x : ro.x - float(cell.x),
                                 rd.z >= 0.0 ? float(cell.y + 1) - ro.z : ro.z - float(cell.y)) * inv;
                    axis = ex * inv.x < ez * inv.y ? 0 : 1;
                    prevTop = ro.y + rd.y * t;
                    continue;
                }
            }
            c = cellAt(cell);
            float tExit = min(nextT.x, nextT.y);
            float yOut = ro.y + rd.y * tExit;
            if (yIn <= c.top) {                  // 從側面撞進這一根柱子
                hit = true; topHit = axis < 0; hitT = t;
                break;
            }
            if (yOut <= c.top) {                 // 在這一格裡落到頂面
                hit = true; topHit = true; hitT = (c.top - ro.y) / rd.y;
                break;
            }
            if (yOut < gMin - 1.0) break;        // 已經低於所有地形：沒撞到（不會發生在已知區域）
            prevTop = c.top;
            if (nextT.x < nextT.y) { t = nextT.x; nextT.x += inv.x; cell.x += stp.x; axis = 0; }
            else                    { t = nextT.y; nextT.y += inv.y; cell.y += stp.y; axis = 1; }
        }

        if (hit) {
            vec3 hp = ro + rd * hitT;
            if (!c.known) {
                outRgb = UNKNOWN_RGB;
                outA = UNKNOWN_A;
            } else {
                vec3 base = c.base;
                // 壓平時頂面用 2D 小地圖的顏色（含坡度明暗），立體時用原色加光影
                vec3 flat2d = texelFetch(Sampler0, c.texel, 0).rgb;
                float light;
                if (topHit) {
                    vec2 f = fract(hp.xz);
                    float hC = c.top;
                    float eT = cellAt(cell + ivec2(1, 0)).top, wT = cellAt(cell + ivec2(-1, 0)).top;
                    float sT = cellAt(cell + ivec2(0, 1)).top, nT = cellAt(cell + ivec2(0, -1)).top;
                    // 比自己高的鄰格：靠近那一邊的頂面變暗（環境光遮蔽）
                    float ao = 1.0;
                    ao -= 0.20 * smoothstep(0.45, 1.0, f.x) * clamp(eT - hC, 0.0, 1.5);
                    ao -= 0.20 * smoothstep(0.55, 0.0, f.x) * clamp(wT - hC, 0.0, 1.5);
                    ao -= 0.20 * smoothstep(0.45, 1.0, f.y) * clamp(sT - hC, 0.0, 1.5);
                    ao -= 0.20 * smoothstep(0.55, 0.0, f.y) * clamp(nT - hC, 0.0, 1.5);
                    // 比自己低的鄰格：那一邊的頂面邊緣亮一點（方塊的倒角感）
                    float rim = 0.0;
                    rim += smoothstep(0.86, 1.0, f.x) * step(eT, hC - 0.5);
                    rim += smoothstep(0.14, 0.0, f.x) * step(wT, hC - 0.5);
                    rim += smoothstep(0.86, 1.0, f.y) * step(sT, hC - 0.5);
                    rim += smoothstep(0.14, 0.0, f.y) * step(nT, hC - 0.5);
                    light = clamp(ao, 0.45, 1.0) * (0.97 + 0.03 * max(gSun.y, 0.0)) + 0.07 * min(rim, 1.0);
                    if (c.water) light = 1.0 + 0.04 * (1.0 - abs(f.x - 0.5) * 2.0);
                    vec3 lit = base * light;
                    outRgb = mix(flat2d, lit, gHeightK);
                } else {
                    vec3 n = axis == 0 ? vec3(-float(stp.x), 0.0, 0.0) : vec3(0.0, 0.0, -float(stp.y));
                    float ndl = max(dot(n, gSun), 0.0);
                    light = 0.56 + 0.30 * ndl;
                    // 側面越下面越暗（落差的底部）
                    float v = clamp((hp.y - prevTop) / max(c.top - prevTop, 1.0), 0.0, 1.0);
                    light *= 0.80 + 0.20 * v;
                    // 側面頂端一條細亮線：方塊的稜
                    light += 0.06 * smoothstep(c.top - 0.12, c.top, hp.y);
                    outRgb = base * light;
                }
                if (grid && topHit) {
                    // 區塊格線（頂面上）：一個實體像素寬；正交時每像素幾格是定值，透視時看距離
                    vec2 wp = vec2(gAnchor) + hp.xz;
                    vec2 dist = abs(fract(wp / 16.0 + 0.5) - 0.5) * 16.0;
                    float pxBlocks = gTanHalf <= 0.0 ? 2.0 * gHalfW / elemPx.x
                                                     : (tOffset + hitT) * 2.0 * gTanHalf / elemPx.y;
                    float lw = max(pxBlocks, 0.03);
                    float l = 1.0 - smoothstep(0.5 * lw, 1.5 * lw, min(dist.x, dist.y));
                    outRgb = mix(outRgb, vec3(1.0), l * 0.40);
                }
                if (soft) outRgb = mix(outRgb, SOFT_TARGET, SOFT_AMOUNT);
                outA = 1.0;
            }
        }
    }

    fragColor = vec4(outRgb, outA * cov * vColor.a) * ColorModulator;
}
