#version 460
// S1mp1e Real — 閃電的放電通道（換掉原版 rendertype_lightning 的片段著色器，頂點著色器照用原版的）。
// 原版的閃電是好幾層長條疊起來（加法混合、透明度 0.3），顏色只有 0.45 的灰藍；在 HDR 場景裡換成物理亮度：
// 各層疊滿的中心約 60（大氣頂端的太陽 = 100，和光影包一樣），白天也看得清楚，夜裡亮到刺眼。
// 距離霧交給渲染器最後合成的空氣透視。
#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>

layout(location = 0) in float sphericalVertexDistance;
layout(location = 1) in float cylindricalVertexDistance;
layout(location = 2) in vec4 vertexColor;

layout(location = 0) out vec4 fragColor;

void main() {
    vec4 color = vertexColor * ColorModulator;
    fragColor = vec4(vec3(0.80, 0.86, 1.0) * (color.rgb / 0.45) * 50.0, color.a);
}
