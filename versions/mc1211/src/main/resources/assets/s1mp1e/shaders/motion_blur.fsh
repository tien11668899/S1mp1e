#version 150 core

// MotionBlur, pass 1: the world frame drawn onto the history with alpha = 1 - w and blended (SRC_ALPHA,
// ONE_MINUS_SRC_ALPHA), so history = (1 - w) * current + w * history. Vertex shader: the shared glass.vsh, fed one
// full-screen triangle in clip space with identity matrices (MotionBlur). Blend = w, the weight of the history this
// frame. The history and the world frame are the same size, so each fragment reads its own texel (no filtering).

uniform sampler2D Sampler0;   // the main framebuffer's colour attachment
uniform float Blend;

out vec4 fragColor;

void main() {
    fragColor = vec4(texelFetch(Sampler0, ivec2(gl_FragCoord.xy), 0).rgb, 1.0 - Blend);
}
