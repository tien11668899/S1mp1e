#version 150 core

// MotionBlur, pass 1: the world frame drawn onto the history with alpha = 1 - w and blended (SRC_ALPHA,
// ONE_MINUS_SRC_ALPHA), so history = (1 - w) * current + w * history. Vertex shader: the shared glass.vsh, fed a
// full-screen quad in clip space with identity matrices (MotionBlur). Blend.x = w, the weight of the history this frame.

uniform sampler2D Sampler0;   // the main framebuffer's colour attachment
uniform vec4 Blend;

in vec2 vLocal;               // 0..1 across the screen, y-up like the framebuffer
out vec4 fragColor;

void main() {
    fragColor = vec4(texture(Sampler0, vLocal).rgb, 1.0 - Blend.x);
}
