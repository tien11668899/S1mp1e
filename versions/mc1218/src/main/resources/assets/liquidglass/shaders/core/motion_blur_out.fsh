#version 150

// MotionBlur, pass 2: the blended history copied back over the world frame (no blending, alpha 1), before the GUI.
// Vertex shader: vanilla core/blit_screen (1.21.6-1.21.8).

uniform sampler2D InSampler;

in vec2 texCoord;
out vec4 fragColor;

void main() {
    fragColor = vec4(texture(InSampler, texCoord).rgb, 1.0);
}
