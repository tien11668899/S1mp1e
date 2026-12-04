#version 150 core

// MotionBlur, pass 2: the blended history copied back over the world frame (no blending, alpha 1), before the GUI.
// Vertex shader: the shared glass.vsh, fed a full-screen quad in clip space with identity matrices (MotionBlur).

uniform sampler2D Sampler0;   // the history

in vec2 vLocal;               // 0..1 across the screen, y-up like the framebuffer
out vec4 fragColor;

void main() {
    fragColor = vec4(texture(Sampler0, vLocal).rgb, 1.0);
}
