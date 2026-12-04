#version 120

// MotionBlur, pass 2: the blended history copied back over the world frame (no blending, alpha 1), before the GUI.
// Vertex shader: motion_blur.vsh.

uniform sampler2D InSampler;

varying vec2 texCoord;

void main() {
    gl_FragColor = vec4(texture2D(InSampler, texCoord).rgb, 1.0);
}
