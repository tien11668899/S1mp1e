#version 460
// S1mp1e 3D 地圖：顏色已經烘好光照；這裡只加區塊格線（fwidth 抗鋸齒，太密會自己淡掉）和遠處的霧。

layout(std140) uniform MapLand {
    mat4 u_ViewProj;
    vec4 u_Eye;
    vec4 u_Ref;
    vec4 u_Haze;
    vec4 u_Grid;
};

layout(location = 0) in vec3 v_Color;
layout(location = 1) in vec3 v_Pos;
layout(location = 2) in vec2 v_World;

layout(location = 0) out vec4 fragColor;

float gridLines(vec2 at, float every) {
    vec2 g = at / every;
    vec2 w = max(fwidth(g), vec2(1e-5));
    vec2 a = abs(fract(g - 0.5) - 0.5) / w;
    float mark = 1.0 - min(min(a.x, a.y), 1.0);
    return mark * clamp(1.0 - max(w.x, w.y) * 5.0, 0.0, 1.0);
}

void main() {
    vec3 c = v_Color;
    if (u_Ref.w > 0.0) c = mix(c, u_Grid.rgb, gridLines(v_World, 16.0) * u_Ref.w);
    if (u_Grid.w > 0.0) c = mix(c, u_Grid.rgb, gridLines(v_World, 512.0) * u_Grid.w);
    if (u_Ref.z > 0.0) {
        float h = clamp((length(v_Pos) - u_Ref.y) * u_Ref.z, 0.0, 1.0);
        c = mix(c, u_Haze.rgb, h * h * (3.0 - 2.0 * h));
    }
    fragColor = vec4(c, 1.0);
}
