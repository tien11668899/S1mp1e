#version 460
// S1mp1e Real — 末地黑洞的方向快取（IterationT 的步進，見 end_iterationt.glsl）。每個像素是一個方向
// （以黑洞為中心，橫軸沿著吸積盤、縱軸越靠近盤面越密），走完原作的 50 步，記下吸積盤與光子環的光、
// 背景剩下的比例、光線被彎了多少。每幀只畫 1/16 的列（剪裁矩形），混合模式把新結果以 a 的權重平均進舊值；
// 每次重算的起點偏移都不同（黃金比例數列），平均起來就是原作靠 TAA 累積出來的樣子。進入末地的第一幀整張直接寫（BH_FIRST）。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#define BH_LUT_PASS
#include <liquidglass:real/end_iterationt.glsl>

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outLight;   // rgb 吸積盤與光子環的光（原作的單位），a 混合權重
layout(location = 1) out vec4 outBend;    // r 背景剩下的比例，gb 偏折（旋轉向量，弧度），a 混合權重

void main() {
#ifdef BH_FIRST
    const float weight = 1.0;
#else
    const float weight = 0.3;
#endif
#ifdef END
    vec3 L = rf_lightDir.xyz;
#else
    // 主世界夜空的黑洞（sky.glsl）：快取算在「黑洞座標」裡——黑洞固定在末地光源的方向，天空的方向查表前先轉進來
    vec3 L = IT_BH_DIR;
#endif
    mat3 fr = itBhFrame(L);
    vec2 a = itCacheAngles(texcoord);
    vec3 eu, ev;
    vec3 d = itCacheDir(a, fr, eu, ev);
    float jitter = fract(ign(gl_FragCoord.xy) + float(frameCounter >> 4) * 0.61803399);
    vec3 light, escape;
    float T;
    bool seen = itMarch(d, L, jitter, light, T, escape);
    outLight = vec4(light, weight);
    outBend = vec4(seen ? T : 0.0, seen ? itBendEncode(d, escape, eu, ev) : vec2(0.0), weight);
}
