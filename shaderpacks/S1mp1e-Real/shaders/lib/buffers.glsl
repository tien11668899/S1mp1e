// S1mp1e Real — 繪圖目標的格式與清除方式（Iris 從這段註解讀取）。
//   colortex0   HDR 場景（每像素 4 bytes）：prepare3 每幀先鋪上天空，之後前向著色直接寫入（不清除）
//   colortex3   水面資料：法線、旗標＋天空光（b = 0.125 表示手持物件，給 TAA 用）
//   colortex4   天空視角查表 256 x 128
//   colortex5   大氣常數與透射率 64 x 2
//   colortex6   眼睛適應後的曝光 1 x 1（跨幀保留）
//   colortex7   體積雲，1/4 解析度（rgb 散射光、a 不透明度；跨幀累積）
//   colortex8   體積霧與光束，1/4 解析度（同上）
//   colortex9   黑洞查表 A 768 x 768：視線與吸積盤的第一、第二個交點（末地）
//   colortex10  黑洞查表 B 768 x 768：光線逃逸後的方向、是否被視界吞沒（末地）
//   colortex11  TAA 的歷史（全解析度、每像素 4 bytes、跨幀保留）
//   shadowcolor0  從光源看到的表面顏色（反彈光用）
//   shadowcolor1  光穿過的半透明層：rgb 透光色，a = 0 表示水面
/*
const int colortex0Format = R11F_G11F_B10F;
const int colortex3Format = RGBA16;
const int colortex4Format = RGBA16F;
const int colortex5Format = RGBA16F;
const int colortex6Format = R32F;
const int colortex7Format = RGBA16F;
const int colortex8Format = RGBA16F;
const int colortex9Format = RGBA16F;
const int colortex10Format = RGBA16F;
const int colortex11Format = R11F_G11F_B10F;
const int shadowcolor0Format = RGBA8;
const int shadowcolor1Format = RGBA8;
const bool colortex0Clear = false;
const bool colortex4Clear = false;
const bool colortex5Clear = false;
const bool colortex6Clear = false;
const bool colortex7Clear = false;
const bool colortex8Clear = false;
const bool colortex9Clear = false;
const bool colortex10Clear = false;
const bool colortex11Clear = false;
const vec4 colortex3ClearColor = vec4(0.0, 0.0, 0.0, 0.0);
const vec4 shadowcolor0ClearColor = vec4(0.0, 0.0, 0.0, 0.0);
const vec4 shadowcolor1ClearColor = vec4(1.0, 1.0, 1.0, 1.0);
*/
