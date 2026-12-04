#version 120

// MotionBlur's full-screen passes (GL 2.1 / GLSL 120). 26.x draws them with vanilla's core/screenquad; here the quad
// arrives already in clip space (-1..1) through glVertex, so no fixed-function matrix is read or changed. The fragment
// shaders find their texel from gl_FragCoord.

void main() {
    gl_Position = vec4(gl_Vertex.xy, 0.0, 1.0);
}
