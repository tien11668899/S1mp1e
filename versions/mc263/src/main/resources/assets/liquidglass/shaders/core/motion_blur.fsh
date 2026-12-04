#version 330
#extension GL_ARB_separate_shader_objects : require

// MotionBlur, pass 1: the world frame drawn onto the history with alpha = 1 - w and blended (SRC_ALPHA,
// ONE_MINUS_SRC_ALPHA), so history = (1 - w) * current + w * history. Vertex shader: vanilla core/screenquad.
// Blend.x = w, the weight of the history this frame.

uniform sampler2D InSampler;

layout(std140) uniform MotionBlur {
    vec4 Blend;
};

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

void main() {
    fragColor = vec4(texture(InSampler, texCoord).rgb, 1.0 - Blend.x);
}
