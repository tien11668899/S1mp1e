// S1mp1e Real — 玩家選項與引擎指令（Iris 從原始碼讀取；中括號裡是遊戲內可選的值）。
// 注意：shaders.properties 與 block.properties 必須是純 ASCII，Iris 的預處理器遇到中文會讓整份設定失效。

// ---------------------------------------------------------------- 光與陰影
#define SHADOW_FILTER 2                 // [1 2 3] 軟陰影的取樣數：4 / 8 / 12
#define SUN_ANGULAR_RADIUS 0.00465      // [0.00465 0.008 0.012] 太陽圓盤半徑（弧度，真實 0.00465）
#define COLORED_SHADOWS                 // 染色玻璃的彩色透光，水下的吸收與焦散
#define GI_BOUNCE                       // 陽光／月光的一次反彈（色彩溢出）
#define GI_SAMPLES 6                    // [4 6 9 12] 每個頂點的反彈取樣數
#define BLOCKLIGHT_TEMPERATURE 2700     // [1900 2300 2700 3200 4000] 火光色溫（K）
//#define NORMAL_MAPPING                // labPBR 材質包的法線貼圖
//#define SPECULAR_MAPPING              // labPBR 材質包的光滑度／金屬／自發光
#define WAVING_PLANTS                   // 樹葉與植物隨風擺動

// ---------------------------------------------------------------- 天空
#define STARS 1.0                       // [0.0 0.5 1.0 1.5 2.0] 星星的亮度
#define MILKY_WAY 1.0                   // [0.0 0.5 1.0 1.5 2.0] 銀河的亮度
#define MOON_SCALE 4.0                  // [1.0 2.0 3.0 4.0 6.0 8.0] 月亮大小（1 = 真實的 0.52 度，在廣角畫面上只有十幾個像素）

// ---------------------------------------------------------------- 雲與霧
#define VOLUMETRIC_CLOUDS               // 體積雲
#define CLOUD_STEPS 10                  // [6 8 10 14 18] 每條視線穿過雲層的步數
#define VOLUMETRIC_FOG                  // 體積霧與光束
#define FOG_STEPS 6                     // [4 6 8 12]
#define FOG_DENSITY 1.0                 // [0.5 0.75 1.0 1.5 2.0] 霧霾濃度倍率
#define LAND_SCATTERING 1.5             // [0.0 0.5 1.0 1.5 2.0 3.0] 空氣懸浮微粒的量：遠景的朦朧、陽光穿過遮擋物的光束
#define CIRRUS                          // 高空卷雲

// ---------------------------------------------------------------- 水
#define WATER_WAVES                     // 水面波浪
#define WATER_REFLECTIONS 1             // [0 1] 0 = 只反射天空，1 = 螢幕空間反射

// ---------------------------------------------------------------- 末地
#define BLACK_HOLE                      // 末地天空的黑洞
#define BH_DOPPLER 0.5                  // [0.0 0.25 0.5 0.75 1.0] 吸積盤的相對論束射：0 = 電影版（兩側等亮），1 = 完整物理

// ---------------------------------------------------------------- 畫面
#define TAA                             // 時間抗鋸齒：邊緣平滑、畫面穩定
#define SHARPEN 0.25                    // [0.0 0.1 0.2 0.25 0.3 0.4 0.5] TAA 之後的銳化

// ---------------------------------------------------------------- 眼睛
#define EXPOSURE_BIAS 0.0               // [-2.0 -1.5 -1.0 -0.5 0.0 0.5 1.0 1.5 2.0] 曝光補償（EV）
#define NIGHT_VISIBILITY 1.0            // [0.5 1.0 1.5 2.0] 夜裡眼睛的適應程度
#define PURKINJE 0.7                    // [0.0 0.35 0.7 1.0] 夜視：暗處失去色彩、偏藍綠
#define LOOK_CONTRAST 1.05              // [1.0 1.05 1.1 1.15 1.2]
#define LOOK_SATURATION 1.08            // [0.9 1.0 1.04 1.08 1.12 1.16 1.2]

// ---------------------------------------------------------------- 開發用（不在選項畫面裡）
#define DEBUG_VIEW 0                    // [0 1] 1 = 只顯示反彈光

// ---------------------------------------------------------------- 引擎
const int shadowMapResolution = 2048;       // [1024 1536 2048 3072 4096]
const float shadowDistance = 96.0;          // [64.0 80.0 96.0 128.0 160.0 192.0]
const float shadowDistanceRenderMul = 1.0;
const bool shadowHardwareFiltering1 = true; // shadowtex1（不透明）用硬體比較取樣
const bool shadowtex0Mipmap = true;         // 反彈光用縮小層取大範圍的平均位置與顏色
const bool shadowcolor0Mipmap = true;
const float sunPathRotation = -35.0;        // [-45.0 -40.0 -35.0 -30.0 -25.0 -20.0 -10.0 0.0]
const float eyeBrightnessHalflife = 4.0;
const float ambientOcclusionLevel = 1.0;
const float wetnessHalflife = 300.0;
const float drynessHalflife = 150.0;
