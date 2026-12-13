#version 330
#extension GL_ARB_separate_shader_objects : require

// MotionBlur, pass 2: the blended history copied back over the world frame (no blending, alpha 1), before the GUI.
// Vertex shader: vanilla core/screenquad.

uniform sampler2D InSampler;

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

void main() {
    fragColor = vec4(texture(InSampler, texCoord).rgb, 1.0);
}
