#version 460

uniform sampler2D Sampler0;

layout(push_constant) uniform BlitPush {
    vec4 u_Rect;
    vec4 u_Uv;
    vec4 u_Misc;
};

layout(location = 0) in vec2 v_Uv;
layout(location = 0) out vec4 fragColor;

void main() {
    fragColor = vec4(texture(Sampler0, v_Uv).rgb, 1.0);
}
