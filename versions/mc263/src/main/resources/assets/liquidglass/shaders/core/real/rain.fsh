#version 460
// S1mp1e Real — 雨絲、雪片（rain.vsh）的形狀：雨是一條橫向高斯、兩端淡出的水線；雪是柔邊的圓片。
#include <liquidglass:real/settings.glsl>
#include <liquidglass:real/frame.glsl>
#include <liquidglass:real/common.glsl>

layout(location = 0) in vec3 v_Quad;
layout(location = 1) in vec4 v_Light;

layout(location = 0) out vec4 fragColor;

void main() {
    float a;
    if (v_Quad.z < 0.5) {
        float q = v_Quad.x, along = v_Quad.y;
        a = exp(-q * q) * smoothstep(0.0, 0.35, along) * smoothstep(1.0, 0.65, along);
    } else {
        a = 1.0 - smoothstep(0.45, 1.0, length(v_Quad.xy));
    }
    a *= v_Light.a;
    if (a < 0.003) discard;
    fragColor = vec4(v_Light.rgb, a);
}
