#version 150 core

// MotionBlur, pass 1: the world frame drawn onto the history with alpha = 1 - w and blended (SRC_ALPHA,
// ONE_MINUS_SRC_ALPHA), so history = (1 - w) * current + w * history. Vertex shader: the shared glass.vsh with identity
// matrices over a clip-space quad, so vLocal is the framebuffer UV. Blend = w, the weight of the history this frame.
uniform sampler2D Sampler0;   // the main framebuffer's colour
uniform float Blend;

in vec2 vLocal;
out vec4 fragColor;

void main() {
    fragColor = vec4(texture(Sampler0, vLocal).rgb, 1.0 - Blend);
}
