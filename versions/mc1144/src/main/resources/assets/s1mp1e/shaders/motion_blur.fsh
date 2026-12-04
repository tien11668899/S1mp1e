#version 120

// MotionBlur, pass 1: the world frame drawn onto the history with alpha = 1 - w and blended (SRC_ALPHA,
// ONE_MINUS_SRC_ALPHA), so history = (1 - w) * current + w * history. Vertex shader: motion_blur.vsh.
// Blend = w, the weight of the history this frame.

uniform sampler2D Sampler0;    // the main framebuffer's colour
uniform vec2      ScreenSize;  // its size in px (the history has the same size)
uniform float     Blend;

void main() {
    gl_FragColor = vec4(texture2D(Sampler0, gl_FragCoord.xy / ScreenSize).rgb, 1.0 - Blend);
}
