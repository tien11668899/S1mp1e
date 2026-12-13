#version 460
// 2D 地圖蓋進背景：環狀顏色貼圖 + 未知地方的深色底（和 minimap.fsh 的地圖模式同一套像素風取樣），給玻璃面板折射用。

uniform sampler2D Sampler0;

layout(push_constant) uniform BlitPush {
    vec4 u_Rect;
    vec4 u_Uv;
    vec4 u_Misc;
};

layout(location = 0) in vec2 v_Uv;
layout(location = 0) out vec4 fragColor;

vec4 sampleMap(vec2 uv) {
    vec2 size = vec2(textureSize(Sampler0, 0));
    vec2 px = uv * size;
    vec2 fw = max(fwidth(px), vec2(1e-4));
    vec2 f = fract(px - 0.5);
    vec2 i = floor(px - 0.5);
    vec2 blend = clamp((f - 0.5) / fw + 0.5, 0.0, 1.0);
    return texture(Sampler0, (i + 0.5 + blend) / size);
}

void main() {
    vec2 uv = mix(u_Uv.xy, u_Uv.zw, v_Uv);
    vec4 t = sampleMap(uv);
    vec3 rgb = t.rgb + vec3(0.055, 0.058, 0.074) * (1.0 - t.a);
    if (u_Misc.y > 0.0) {
        vec2 wp = uv * u_Misc.x;
        vec2 d = abs(fract(wp / 16.0 + 0.5) - 0.5) * 16.0;
        vec2 fw = max(fwidth(wp), vec2(1e-4));
        rgb = mix(rgb, vec3(1.0), (1.0 - smoothstep(0.5, 1.5, min(d.x / fw.x, d.y / fw.y))) * u_Misc.y);
    }
    fragColor = vec4(rgb, 1.0);
}
