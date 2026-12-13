#version 460
#ifdef REAL_VRS
#extension GL_EXT_fragment_shading_rate : require
#endif
// S1mp1e Real — Sodium 地形的頂點著色器（換掉 Sodium 的 block_layer_opaque.vsh）。
// 頂點格式、push constant 的排列和 Sodium 0.9.2 一樣（頂點解碼直接用 Sodium 自己的 chunk_vertex.glsl）；
// 輸出以相機為原點的世界座標，給片段著色器算法線與光照。方塊類別（RealBlockClass）從材質值的高位拿：樹葉和草花隨風擺動。
#include <sodium:globals.glsl>
#include <sodium:chunk_vertex.glsl>
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/wind.glsl>

layout(push_constant) uniform RealSodiumPush {
    vec3 u_RegionOffset;
    int u_CurrentTime;
    uint u_RegionID;
};

layout(location = 0) out vec4 v_Color;      // 生態域色調 × 頂點 AO × 原版的面亮度
layout(location = 1) out vec2 v_TexCoord;
layout(location = 2) out vec2 v_Light;      // 方塊光、天空光（光照等級 / 16）
layout(location = 3) out vec3 v_Pos;        // 以相機為原點的世界座標
layout(location = 4) flat out int v_Class;  // 方塊類別
#if !defined ALPHA_CUTOUT && !defined REAL_TRANSLUCENT
// 鋪貼圖的實心面（TerrainMerge）：貼圖中央的座標從帶頭頂點拿（flat，三角形的第一個頂點）。共用頂點（IndexedOpaque）讓不同貼圖的
// 相鄰面共用角上的頂點：那些頂點的貼圖座標是別的面的（或 0），內插出來的 v_TexCoord 不能用；舊的網格四個角一樣，結果相同
layout(location = 5) flat out vec2 v_TexFlat;
#endif
#ifdef REAL_TRANSLUCENT
#include <liquidglass:real/common.glsl>
#include <liquidglass:real/water_medium.glsl>
// 這片水的消光與散射（照生態域的水色）：每個頂點算一次（裡面有十個左右的 log2、exp2、除法），不必每個片段算
layout(location = 5) out vec3 v_WaterExt;
layout(location = 6) out vec3 v_WaterScat;
#endif

void main() {
#ifdef AB_VSNULL
    // 效能探測：頂點著色器什麼都不讀、什麼都不算（每個三角形都在裁切範圍外）——剩下的時間 = 讀索引、啟動頂點著色器、圖元組裝與剔除，
    // 和三角形數成正比的那一部分。和 AB_CULLALL（照常讀頂點、算頂點再丟掉）的差 = 頂點本身的成本（共用頂點能省的那部分）
    gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
    v_Pos = vec3(0.0); v_Class = 0; v_Color = vec4(0.0); v_TexCoord = vec2(0.0); v_Light = vec2(0.0);
#ifdef REAL_TRANSLUCENT
    v_WaterExt = vec3(1.0); v_WaterScat = vec3(0.0);
#endif
    return;
#endif
    _vert_init();
    // 區域裡的第幾個區塊（打包方式見 Sodium 的 LocalSectionIndex）
    uvec3 rel = (uvec3(_draw_id) >> uvec3(5u, 0u, 2u)) & uvec3(7u, 3u, 7u);
    vec3 position = _vert_position + u_RegionOffset + vec3(rel) * 16.0;
#ifdef SODIUM_CAMERA_OFFSET
    // Sodium 0.9.3 起 u_RegionOffset 只到相機所在的整數格，相機在格子裡的小數位移在 u_Globals 的 u_CameraOffset（SodiumCompat）
    position -= u_CameraOffset;
#endif
    int blockClass = int(_material_params >> 3u);
#if defined AB_NOPLANTS || defined AB_NOLEAVES   // 效能 A/B：這一類方塊整個不畫，量它們佔多少
#ifdef AB_NOPLANTS
    bool skipAb = blockClass == CLASS_PLANTS || blockClass == CLASS_TALL_TOP;
#else
    bool skipAb = blockClass == CLASS_LEAVES;
#endif
    if (skipAb) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        v_Pos = vec3(0.0); v_Class = blockClass; v_Color = vec4(0.0); v_TexCoord = vec2(0.0); v_Light = vec2(0.0);
#ifdef REAL_TRANSLUCENT
        v_WaterExt = vec3(1.0); v_WaterScat = vec3(0.0);
#endif
        return;
    }
#endif
#ifdef AB_DEGEN
    // 效能探測（次像素三角形剔除值不值得做）：64 格外每隔一個四邊形丟到裁切範圍外——頂點著色器照跑，之後的圖元組裝、
    // 設定、光柵化省掉。B 比 A 快很多 → 瓶頸在頂點著色器之後（網格著色器的次像素剔除有用）；差不多 → 卡在頂點讀取／著色
    if (dot(position, position) > 64.0 * 64.0 && ((gl_VertexIndex >> 2) & 1) == 1) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        v_Pos = vec3(0.0); v_Class = blockClass; v_Color = vec4(0.0); v_TexCoord = vec2(0.0); v_Light = vec2(0.0);
#ifdef REAL_TRANSLUCENT
        v_WaterExt = vec3(1.0); v_WaterScat = vec3(0.0);
#endif
        return;
    }
#endif
    float amp = windAmplitude(blockClass, _vert_tex_diffuse_coord_bias);
    // 遠處的擺動不到一個像素（96 格外 0.035 格的擺幅 < 0.5 像素）：64 到 96 格之間淡掉，之外不算（省下三個 sin）
    if (amp > 0.0) {
        float d2 = dot(position, position);
        if (d2 < 96.0 * 96.0) position += windOffset(position + cameraPosition, amp * (1.0 - smoothstep(64.0, 96.0, sqrt(d2))));
    }
    v_Pos = position;
    v_Class = blockClass;
#if !defined ALPHA_CUTOUT && !defined REAL_TRANSLUCENT
    // 合併過的實心面（TerrainMerge）：材質值的低 3 位不是實心方塊的 1（mipmap 開、沒有透明度門檻），是貼圖「鋪法」的代碼。
    // v_Class 的第 5..7 位放代碼（0 → 1，其餘照舊；0 = 沒合併），terrain.fsh 照世界座標鋪貼圖
    {
        uint mlo = _material_params & 7u;
        if (mlo != 1u) v_Class |= int(mlo == 0u ? 1u : mlo) << 5;
    }
#endif
    // 先乘模型視圖再乘投影（兩次矩陣乘向量 = 32 次乘加）；寫成 P * MV * v 會變成每個頂點先做一次 4x4 矩陣相乘（64 次）
    gl_Position = u_ProjectionMatrix * (u_ModelViewMatrix * vec4(position, 1.0));
#ifdef REAL_VRS
    // 可變著色率（RealVrs）：遠處一個貼圖像素不到一個螢幕像素，一次著色給 2x2 個像素就夠（TAA 的抖動會補回來）；
    // 距離依畫面：貼圖像素（1/16 格）在螢幕上多大 = 焦距（像素）/ 16 / 距離
    {
        float focal = abs(gbufferProjection[1][1]) * rf_screen.y * 0.5 * (1.0 / 16.0);
        // 自適應著色率（Real.vrsPressure，rf_weather2.z）：顯示卡跟不上目標幀率時，粗著色的距離最多拉近到一半多
        // 1 以上（超載，最多 1.5）放寬得慢：0.55 → 0.45
        focal *= 1.0 - 0.45 * min(rf_weather2.z, 1.0) - 0.2 * max(rf_weather2.z - 1.0, 0.0);
        float dv = sqrt(dot(position, position));
#if defined ALPHA_CUTOUT && defined REAL_CUT_MASK && !defined AB_CUTCOARSE
        // 樹葉、草：粗著色的片段裡每個像素各自做透明度門檻（terrain.fsh 寫 gl_SampleMask），邊緣照樣逐像素——和實心的地形同一個距離。
        // AB_CUTCOARSE = 以前（整塊一起丟，要 60 格外才 2x2）
        gl_PrimitiveShadingRateEXT = dv * 0.45 > focal ? (gl_ShadingRateFlag2VerticalPixelsEXT | gl_ShadingRateFlag2HorizontalPixelsEXT)
                                   : dv * 0.65 > focal ? gl_ShadingRateFlag2VerticalPixelsEXT : 0;
#elif defined ALPHA_CUTOUT
        // 樹葉、草：alpha 測試在粗像素上做，邊緣會變方；要更遠（貼圖像素不到三分之一個像素）才一次給 2x2
        gl_PrimitiveShadingRateEXT = dv * 0.30 > focal ? (gl_ShadingRateFlag2VerticalPixelsEXT | gl_ShadingRateFlag2HorizontalPixelsEXT) : 0;
#elif defined REAL_TRANSLUCENT && !defined AB_WATERVRS
        // 水面、岩漿：沒有貼圖的細節（顏色來自倒影、折射、波紋，都被波紋和粗糙度糊開），每個片段卻要走螢幕空間反射（十幾步）：
        // 40 格（照 4K 的焦距換算）外上下兩個像素一次、80 格外 2x2；近處照舊逐像素。倒影裡的東西是直的（樹、柱子），先減垂直的
        if (blockClass == CLASS_WATER || blockClass >= CLASS_WATER_FLOW || blockClass == CLASS_LAVA) {
            float fw = focal * (1.0 / 120.0);   // 4K、70 度視角時是 1
            gl_PrimitiveShadingRateEXT = dv > 80.0 * fw ? (gl_ShadingRateFlag2VerticalPixelsEXT | gl_ShadingRateFlag2HorizontalPixelsEXT)
                                       : dv > 40.0 * fw ? gl_ShadingRateFlag2VerticalPixelsEXT : 0;
#ifndef AB_UWWATERFULL
            // 鏡頭在水裡：從下面看的水面整片被波浪扭曲、隔著水的霧，2x2 一次著色看不出來；每個片段卻要走全反射的螢幕空間反射
            // （斯涅爾窗外整片）或窗裡的折射查找。AB_UWWATERFULL = 以前（近處逐像素：水下基準 translucent 0.032 → 0.223 ms）
            if (isEyeInWater == 1 && blockClass != CLASS_LAVA) gl_PrimitiveShadingRateEXT = gl_ShadingRateFlag2VerticalPixelsEXT | gl_ShadingRateFlag2HorizontalPixelsEXT;
#endif
        } else {
            gl_PrimitiveShadingRateEXT = dv * 0.45 > focal ? (gl_ShadingRateFlag2VerticalPixelsEXT | gl_ShadingRateFlag2HorizontalPixelsEXT)
                                       : dv * 0.65 > focal ? gl_ShadingRateFlag2VerticalPixelsEXT : 0;
        }
#else
        gl_PrimitiveShadingRateEXT = dv * 0.45 > focal ? (gl_ShadingRateFlag2VerticalPixelsEXT | gl_ShadingRateFlag2HorizontalPixelsEXT)
                                   : dv * 0.65 > focal ? gl_ShadingRateFlag2VerticalPixelsEXT : 0;
#endif
    }
#endif
#ifdef REAL_TRANSLUCENT
    waterMedium(_vert_color.rgb, v_WaterExt, v_WaterScat);
#endif
    v_Color = _vert_color;
    v_TexCoord = (_vert_tex_diffuse_coord_bias * u_TexCoordShrink) + _vert_tex_diffuse_coord;
#if !defined ALPHA_CUTOUT && !defined REAL_TRANSLUCENT
    v_TexFlat = v_TexCoord;
#endif
    v_Light = _vert_tex_light_coord;
#if defined AB_CULLALL || defined AB_VSPOSONLY
    // 效能探測：所有三角形在頂點著色器之後都被丟掉（整個在裁切範圍外），讀頂點、算頂點、寫輸出照做——地形 pass 剩下的
    // 時間 = 頂點那一側的成本（剩下的部分是光柵化與片段）。kAb 執行時一定是 1，編譯器不知道，頂點的計算不會被當成沒用的刪掉。
    // AB_VSPOSONLY：再把位置以外的輸出換成常數（不讀顏色、貼圖座標、光照）——和 AB_CULLALL 的差 = 讀那些屬性、寫輸出的成本
    float kAb = step(-1e30, rf_noise.x);
    gl_Position = mix(gl_Position, vec4(2.0, 2.0, 2.0, 1.0), kAb);
#ifdef AB_VSPOSONLY
    v_Color = vec4(1.0); v_TexCoord = vec2(0.5); v_Light = vec2(1.0); v_Class = 0;
#endif
#endif
}
