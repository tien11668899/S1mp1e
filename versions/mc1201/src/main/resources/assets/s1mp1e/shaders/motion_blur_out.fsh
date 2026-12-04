#version 150 core

// MotionBlur, pass 2: the blended history copied back over the world frame (no blending, alpha 1), before the HUD.
// Vertex shader: the shared glass.vsh with identity matrices (MotionBlur). Same size as the frame: a texel each.

uniform sampler2D Sampler0;   // the history (RGBA16F)

out vec4 fragColor;

void main() {
    fragColor = vec4(texelFetch(Sampler0, ivec2(gl_FragCoord.xy), 0).rgb, 1.0);
}
