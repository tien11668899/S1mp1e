// S1mp1e Real 渲染器 — 選項（和 Iris 版光影包 S1mp1e-Real 同名同義，方便兩邊的著色器程式共用）。
// 這一版還沒有的功能先關著：陰影貼圖、體積雲與霧、TAA、水面光學會在之後的階段接上。
#ifndef REAL_SETTINGS_GLSL
#define REAL_SETTINGS_GLSL

// ---------------------------------------------------------------- 光
#define SUN_ANGULAR_RADIUS 0.00465      // 太陽圓盤半徑（弧度，真實 0.00465）
#define BLOCKLIGHT_TEMPERATURE 2700     // 火光色溫（K）：1900 2300 2700 3200 4000

// ---------------------------------------------------------------- 天空
// 夜空的設定在遊戲裡調（RealShadersModule → frame.glsl 的 rf_night）：用到它們的地方都已經 include 了 frame.glsl
#define STARS (rf_night.y)              // 星星的亮度
#define MILKY_WAY (rf_night.y)          // 銀河的亮度
#define MOON_SCALE (rf_night.z)         // 月亮大小（1 = 真實的 0.52 度）

// ---------------------------------------------------------------- 霧
#define FOG_DENSITY 1.0                 // 霧霾濃度倍率
#define LAND_SCATTERING 1.5             // 空氣懸浮微粒的量

// ---------------------------------------------------------------- 眼睛
#define EXPOSURE_BIAS 0.0               // 曝光補償（EV）
#define NIGHT_VISIBILITY (rf_night.x)   // 夜裡眼睛的適應程度（夜晚亮度的設定）
#define PURKINJE 0.7                    // 夜視：暗處失去色彩、偏藍綠
#define LOCAL_EXPOSURE 0.35             // 局部曝光（眼睛的局部適應）：0 關，1 = 最多 ±1 EV 全做
#define LOOK_CONTRAST 1.05
#define LOOK_SATURATION 1.08

// ---------------------------------------------------------------- 引擎
const float shadowDistance = 96.0;      // 陰影貼圖涵蓋的距離（還沒有陰影貼圖時，用來決定天空光照等級接手的範圍）
const float sunPathRotation = -35.0;    // 太陽軌道的傾角（度）

#endif
