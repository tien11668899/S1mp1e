#version 460
// S1mp1e Real — 反射陰影圖（反彈光用，Dachsbacher 2005）：128 x 128，沒有扭曲——每格涵蓋光源平面上 1.5 x 1.5 格的一塊地，
// 在那塊地裡均勻取 4 x 4 個點查（扭曲過的）陰影貼圖，平均起來：
//   rgb = 被光照到的那片表面的平均反照率（線性；沒有東西、半透明的點算 0——面積少，反射的光就少）
//   a   = 有東西的那些點的平均深度（0..1；全空 = 1）
// 反彈光的每個取樣代表好幾格的一塊表面：直接讀這張（雙線性）就是那一塊的平均，不會因為取樣稀疏而出現條紋。
// 每個點都是從光源看過去的第一個表面，本來就被照亮，不必再查陰影。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>
#include <liquidglass:real/shadow_space.glsl>

uniform sampler2D shadowtex1;     // 陰影深度
uniform sampler2D shadowcolor0;   // 從光源看到的表面顏色（sRGB；a = 1 不透明、0.5 半透明）

layout(location = 0) in vec2 texcoord;
layout(location = 0) out vec4 outRsm;

const float RSM_SIZE = 128.0;

void main() {
    vec2 c = texcoord * 2.0 - 1.0;   // 這格中心的（未扭曲）陰影裁切座標
    float h = 1.0 / RSM_SIZE;        // 半格寬（裁切座標）
    vec3 albedo = vec3(0.0);
    float dsum = 0.0, n = 0.0;
    for (int j = 0; j < 4; j++) {
        for (int i = 0; i < 4; i++) {
            vec2 q = c + (vec2(i, j) - 1.5) * (h * 0.5);
            ivec2 p = clamp(ivec2((distortShadow(q) * 0.5 + 0.5) * float(shadowMapResolution)), ivec2(0), ivec2(shadowMapResolution - 1));
            float d = texelFetch(shadowtex1, p, 0).r;
            if (d < 1.0) {
                dsum += d;
                n += 1.0;
                vec4 f = texelFetch(shadowcolor0, p, 0);
                if (f.a > 0.75) albedo += srgbToLinear(f.rgb);
            }
        }
    }
    outRsm = vec4(albedo / 16.0, n > 0.0 ? dsum / n : 1.0);
}
