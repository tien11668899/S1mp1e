// S1mp1e Real 渲染器 — 每一幀的共用資料。Java 端 dev.s1mp1e.client.real.Real#writeFrame 照 std140 依序寫入，
// 兩邊的順序必須一模一樣。下面的巨集把它們換成 Iris 的名字，光影包的函式庫因此幾乎不用改就能用。
#ifndef REAL_FRAME_GLSL
#define REAL_FRAME_GLSL

layout(std140) uniform RealFrame {
    mat4 gbufferModelView;          // 以相機為原點的世界座標 → 視角空間
    mat4 gbufferModelViewInverse;
    mat4 gbufferProjection;         // 不含 TAA 抖動
    mat4 gbufferProjectionInverse;
    mat4 gbufferPreviousModelView;
    mat4 gbufferPreviousProjection;
    mat4 shadowModelView;
    mat4 shadowProjection;
    vec4 rf_camera;       // xyz 相機的世界座標
    vec4 rf_cameraPrev;   // xyz 上一幀的
    vec4 rf_sunDir;       // xyz 指向太陽（世界方向）；w = Iris 的 sunAngle（0 日出、0.25 正午、0.5 日落）
    vec4 rf_moonDir;      // xyz 指向月亮；w = 月相（0 滿月 .. 4 新月）
    vec4 rf_lightDir;     // xyz 陰影光源（白天太陽、夜裡月亮）；w = 1 太陽
    vec4 rf_screen;       // 寬、高、1/寬、1/高
    vec4 rf_time;         // x 秒（一小時循環），y 這一幀的秒數，z 幀數，w 一天裡的遊戲刻 0..24000
    vec4 rf_weather;      // x 下雨，y 地面濕度，z 雷雨，w 眼睛處的天空可見度 0..1（平滑過）
    vec4 rf_fog;          // rgb 原版的霧色（sRGB），w 原版霧的結束距離
    vec4 rf_misc;         // x 眼睛在什麼裡面（0 空氣 1 水 2 岩漿 3 細雪），y 維度（0 主世界 1 地獄 2 終界），z 第幾天，w 失明
    vec4 rf_planes;       // x 近平面，y 載入範圍（格），z 黑暗效果，w 動態模糊：上一幀的權重（0 = 不模糊）
    vec4 rf_biome;        // x 1 = 有生態域資料，y 濕度，z 溫度，w 輪替的旗標（1 這一幀沒算雲霧、2 這一幀沒算泛光：重投影過去讀上一次的）
    vec4 rf_jitter;       // xy 這一幀的 TAA 抖動（裁切空間），zw 上一幀的
    vec4 rf_lightning;    // xyz 閃電相對相機的位置，w > 0.5 正在打雷
    vec4 rf_held;         // x 手上光源的亮度（0..15），y 1 = 這一幀有陰影貼圖，z 1 = 水面反射（螢幕空間），w 泛光的強度（0 = 關）
    vec4 rf_output;       // 最後輸出（視窗）的寬、高、1/寬、1/高；世界的內部解析度 rf_screen 可以比它小（TAAU）
    mat4 rf_reproject;    // 這一幀的裁切座標（不含抖動）→ 上一幀的裁切座標（含相機的位移），TAA 一次矩陣乘法就重投影
    mat4 rf_shadowMVP;    // shadowProjection × shadowModelView（以相機為原點的座標 → 陰影裁切座標，一次乘法）
    mat4 rf_volPrev;      // 以相機為原點的座標 → 上一次算體積雲霧那一幀的裁切座標（隔幀輪流時是兩幀前）
    vec4 rf_heldLight;    // 手上的光源：rgb 顏色（線性）；w = 光照等級 + 16 × 種類（0 火焰：方塊光的顏色、會閃；1 自己的顏色；2 自己的顏色、會閃）；0 = 沒有
    vec4 rf_tex;          // 方塊貼圖集的寬、高（像素）；z = mip 偏移 log2(內部/輸出解析度)；w = 2^z（整幀不變，Java 算好，片段不必再做除法和 log2）
    // 下面都是整幀不變、片段原本要自己算的量（除法、sin、整數轉浮點在這張卡上都走特殊函數單元）
    vec4 rf_heldPos;      // xyz 手上光源的位置（以相機為原點），w 火焰的閃爍倍率
    vec4 rf_waterSun;     // xyz 折射進水裡的陽光方向（往下），w = 1 / max(-y, 0.2)
    vec4 rf_noise;        // x = fract((幀數 % 64) × 0.618…)、y = fract((幀數 % 64) × 0.754…)：每幀錯開的雜訊偏移
    mat4 rf_shadowInv;    // rf_shadowMVP 的反矩陣：陰影的裁切座標 → 以相機為原點的座標
    // 地面的雲影（cloud_shadow.glsl）：一個點沿著光線投到雲層中間高度的位置 = p.xz − p.y·K + D（p 以相機為原點），
    // 再換成雲影圖的座標。x, y = K（光的方向 xz / y），z, w = D（相機投上去的位置 − 雲影圖的中心）
    vec4 rf_cloudSh0;
    vec4 rf_cloudSh1;     // xy 正在畫的雲影圖中心的世界座標 xz（對齊到整格）、z 雲層中間的高度、w 強度（0 = 不算：太陽太低、下雨、沒有雲）
    vec4 rf_world;        // x = 頂面高度圖（RealHeightMap，世界尺度的天空遮蔽）可以讀、y = 上一幀的不透明畫面可以讀（地形的反射）、zw = 體積雲霧緩衝的大小
    mat4 rf_prevVP;       // 以這一幀相機為原點的位置 → 上一幀的裁切座標（上一幀投影 × 上一幀視角 × 相機位移）
    vec4 rf_climate;      // 生態域的降水（Real.updateClimate）：x 液態的雨（下雪、沙漠不算）、y 雪、z 雲量用的濕度（120 秒平滑）、w 極光的強度（aurora.glsl）
    // 天空 pass 整幀不變的量（以前每個天空像素各算一次）：天球座標的三列（x、y、天極；sky.glsl 的 celestialFrameNow）
    vec4 rf_cel0;
    vec4 rf_cel1;
    vec4 rf_cel2;
    vec4 rf_sky0;         // x 一個像素的張角、y 彩虹整幀不變的強度（雨剛停、太陽在天上、露天）、zw 太陽方位的單位向量
    // 鏡頭所在的那片水（Real.waterAtCamera；鏡頭不在水裡時是原版水色的介質、w = 鏡頭的高度）：
    vec4 rf_water;        // xyz 消光係數（每格：生態域的水色，和 water_medium.glsl 同一套），w 水面的世界高度
    vec4 rf_waterScat;    // xyz 散射係數，w 水面上方的天空光（0..1：露天 = 1，水底洞穴、屋簷下 = 0）
    // 實體的影子（Real.drawEntityShadows：鏡頭附近、每幀重畫的深度圖）：以相機為原點的座標 → 它的裁切座標（正交，w = 1）
    mat4 rf_entShadow;
    vec4 rf_entSh;        // x 1 = 這一幀有畫、y 涵蓋的半徑（格；最後一成五淡出）、z 1 / 解析度、w 深度偏移
    // 影子圖上哪些格子裡有會投影子的東西（16 x 16 格，第 ty·16 + tx 位元；Real.entityTiles）：其餘的地方不必查
    uvec4 rf_entTiles0;
    uvec4 rf_entTiles1;
    vec4 rf_lightVol;     // 彩色的方塊光（RealLightVolume、light_volume.glsl）：xyz 鏡頭在光色貼圖範圍裡的位置（格），w 1 = 範圍裡有彩色的光
    // 材質表（terrain.fsh 的 materialOf，方塊類別 CLASS_POLISHED 起的 12 類）：x 光滑度、y F0（> 0.5 金屬）、z 孔隙率、w 光滑度隨貼圖亮度的幅度。
    // 放在 uniform buffer：著色器裡的常數陣列用變數索引時（shaderc -O0），驅動可能把它放進每個像素的區域記憶體再初始化一次
    vec4 rf_mat[12];
    // 遠景地形（RealFar）：x 看得到的最遠距離（格；合成在這裡淡進背後的天空），y 0 = 沒有遠景、否則遠景的水從多遠開始畫（再近是真正的水），
    // z 載入範圍（格），w 載入範圍外圈往內幾格開始沉
    vec4 rf_far;
    // 遠景的高度貼圖（RealFar 的 RealFarHeight：每 4 方塊一格、世界 xz 對 2560 取餘數的環狀排列）：
    // xy 相機的世界 xz 對 2560 取餘數、z 方塊化畫到多遠（0 = 沒有）、w 海平面的 y（水面上一格的底）
    vec4 rf_far2;
    // 地形的長影（RealTerrainShadow：沿著光線方向掃過種子預測的高度圖，每個點存「影子頂端的高度」與擋光的山有多遠）：
    vec4 rf_tsh0;         // xy 相機 − 圖中心（世界 xz）、z 1 / 圖涵蓋的寬度、w 強度（0 = 沒有）
    vec4 rf_tsh1;         // xy 光源方位的單位向量 x 略過的距離（近處交給陰影貼圖）、z 那段距離裡光線升高多少、w 現在的仰角正切 − 算圖時的
    mat4 rf_aoReproject;  // 這一幀的裁切座標（不含抖動）→ 上一次算畫面光照緩衝（gtao.fsh，高幀率時隔幀算）那一幀的裁切座標
    mat4 rf_volReproject;   // 同上，上一次算體積雲霧的那一幀
    mat4 rf_bloomReproject; // 同上，上一次算泛光的那一幀
    vec4 rf_sched;        // 低頻 pass 的輪替（Real.schedule）：x 體積 pass 跑過幾次、y 畫面光照緩衝的輪替計數、z 上次更新曝光到現在的秒數、w 著色率 pass 跑過幾次
    vec4 rf_cloudSh2;     // 遠的雲影圖（±8192 格、雲影圖的 g）：xy 相機投到雲層中間的位置 − 它的中心、zw 正在畫的那張的中心（世界 xz，對齊到整格）
    vec4 rf_cloudMap;     // 雲的覆蓋圖（cloud_map.fsh 烘好的，noise.glsl 的 cloudMapAt）：世界 xz 加上 xy、乘上 z = −0.5..0.5；w 1 = 可以讀
    vec4 rf_sched2;       // x 畫面光照緩衝（gtao.fsh）的每一格平均隔幾秒重算一次、y 1 = 天空環境圖可以讀（atmo_const.fsh）、
                          // z 1 = 鏡頭的位置和上一幀一樣（只轉頭；taa_ldr.fsh 的重投影不必讀深度）
    vec4 rf_camFrac;      // xyz 相機座標的小數部分（Java 雙精度算好）：以相機為原點的位置 + 它 = 世界座標 − 相機所在的整格（大座標也準）；
                          // w 1 = 方塊光方向的貼圖可以讀（RealLightVolume：方塊光陰影、霧裡的方塊光）
    vec4 rf_weather2;     // x 積雪的程度 0..1（下雪時慢慢積、停了慢慢融；terrain.fsh）、y 夜視藥水的強度 0..1、z 自適應著色率的壓力、
                          // w 地面的反照率（雪 0.75、沙 0.38、草地 0.2；Real.writeFrame 照周圍的氣候估；0 = 還沒有，當 0.2）
    vec4 rf_night;        // 夜空的設定（RealShadersModule）：x 夜晚亮度、y 星星與銀河的亮度、z 月亮大小（真實的倍數）、
                          // w 夜空天體（0 無、1 帶環的行星、2 黑洞、3 紅超巨星、4 藍巨星）
    // 霧與天空介質自己的輪替（Real.fogThisFrame：四幀一輪時和雲分在不同幀）：
    mat4 rf_fogPrev;      // 以相機為原點的座標 → 上一次算霧那一幀的裁切座標（volumetric.fsh 的時間累積）
    mat4 rf_fogReproject; // 這一幀的裁切座標 → 上一次算霧那一幀的裁切座標（最後合成讀霧、天空介質；rf_biome.w 的 8）
    vec4 rf_invFog;       // 清晨的逆溫層霧海（Real.updateFogSea、fog.glsl）：x 霧頂的世界高度、y 霧層裡的消光（每格，0 = 沒有）、z 霧頂的半厚度；w 1 = 熔岩、火的熱場有東西（finalize.glsl 的熱浪）
    vec4 rf_dev;          // DevShot 的強制天氣（0 = 照天氣）：x 卷層雲（冰暈的測試）、y 中層雲的覆蓋；z 這一幀 TAA 由上往下存、w 歷史(1)／模糊緩衝(2) 由上往下存（perf.DirectPresent）
    vec4 rf_heatLo;       // 熔岩、火的熱場的包圍盒（光場座標，格；RealLightVolume.computeHeat）：xyz 最小角
    vec4 rf_heatHi;       //   xyz 最大角
    vec4 rf_heatRect;     //   它投到畫面上的範圍（uv，往上為正）：u0 v0 u1 v1（Real.heatVisible）
};

// ---------------------------------------------------------------- Iris 的名字
#define cameraPosition (rf_camera.xyz)
#define previousCameraPosition (rf_cameraPrev.xyz)
#define sunPosition (mat3(gbufferModelView) * rf_sunDir.xyz)
#define moonPosition (mat3(gbufferModelView) * rf_moonDir.xyz)
#define shadowLightPosition (mat3(gbufferModelView) * rf_lightDir.xyz)
#define sunAngle (rf_sunDir.w)
#define moonPhase (int(rf_moonDir.w + 0.5))
#define viewWidth (rf_screen.x)
#define viewHeight (rf_screen.y)
#define frameTimeCounter (rf_time.x)
#define frameTime (rf_time.y)
#define frameCounter (int(rf_time.z))
#define worldTime (int(rf_time.w))
#define worldDay (int(rf_misc.z))
#define rainStrength (rf_weather.x)
#define wetness (rf_weather.y)
#define eyeBrightnessSmooth (ivec2(0, int(rf_weather.w * 240.0)))
#define fogColor (rf_fog.rgb)
#define isEyeInWater (int(rf_misc.x + 0.5))
#define blindness (rf_misc.w)
#define near (rf_planes.x)
#define far (rf_planes.y)
// 看得到的最遠距離：有遠景地形時比載入範圍（far）遠得多；地形邊緣的淡出、水面反射的長度照這個
#define farVisible (rf_far.x)
#define darknessFactor (rf_planes.z)
#define biomeValid (rf_biome.x)
#define biomeHumidity (rf_biome.y)
#define biomeTemperature (rf_biome.z)
#define taaJitterX (rf_jitter.x)
#define taaJitterY (rf_jitter.y)
#define lightningBoltPosition (rf_lightning)
#define heldBlockLightValue (int(rf_held.x + 0.5))
#define heldBlockLightValue2 0

// ---------------------------------------------------------------- 空間轉換
// 螢幕 uv ＋ 深度 → 視角空間。26.3 用反轉深度（近 = 1、遠 = 0）；投影矩陣本身已經包含這件事，照常反推即可
vec3 screenToView(vec2 uv, float depth) {
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    vec4 p = gbufferProjectionInverse * vec4(uv * 2.0 - 1.0, depth, 1.0);
#else
    vec4 p = gbufferProjectionInverse * vec4(vec3(uv, depth) * 2.0 - 1.0, 1.0);
#endif
    return p.xyz / p.w;
}
vec3 viewToScreen(vec3 viewPos) {
    vec4 c = gbufferProjection * vec4(viewPos, 1.0);
    vec3 n = c.xyz / c.w;
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    return vec3(n.xy * 0.5 + 0.5, n.z);
#else
    return n * 0.5 + 0.5;
#endif
}
// 天空（沒有東西）的深度值
const float SKY_DEPTH = 0.0;
bool isSkyDepth(float d) { return d <= 0.0; }

vec3 viewToPlayer(vec3 viewPos) { return mat3(gbufferModelViewInverse) * viewPos + gbufferModelViewInverse[3].xyz; }
vec3 viewDirToWorld(vec3 v) { return mat3(gbufferModelViewInverse) * v; }

float realSaturate(float x) { return clamp(x, 0.0, 1.0); }
float humidity() { return biomeValid > 0.5 ? realSaturate(biomeHumidity) : 0.5; }
float temperature() { return biomeValid > 0.5 ? biomeTemperature : 0.7; }

// 一個螢幕像素的張角（弧度）
float pixelAngle() { return 2.0 / (abs(gbufferProjection[1][1]) * viewHeight); }

#endif
