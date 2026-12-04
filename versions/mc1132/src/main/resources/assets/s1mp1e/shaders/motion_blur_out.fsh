#version 120

// MotionBlur, pass 2: the blended history copied back over the world frame (no blending, alpha 1), before the GUI.
// Vertex shader: motion_blur.vsh.

uniform sampler2D Sampler0;    // the history
uniform vec2      ScreenSize;  // its size in px

void main() {
    gl_FragColor = vec4(texture2D(Sampler0, gl_FragCoord.xy / ScreenSize).rgb, 1.0);
}
