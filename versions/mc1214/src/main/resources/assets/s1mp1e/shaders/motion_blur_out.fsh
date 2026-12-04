#version 150 core

// MotionBlur, pass 2: the blended history copied back over the world frame (no blending, alpha 1), before the HUD.
// Vertex shader: the shared glass.vsh with identity matrices over a clip-space quad, so vLocal is the framebuffer UV.
uniform sampler2D Sampler0;   // the history

in vec2 vLocal;
out vec4 fragColor;

void main() {
    fragColor = vec4(texture(Sampler0, vLocal).rgb, 1.0);
}
