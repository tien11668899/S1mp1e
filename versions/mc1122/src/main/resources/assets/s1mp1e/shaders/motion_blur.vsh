#version 120

// MotionBlur (1.12.2 / OpenGL 2.1): both passes draw one triangle that covers the viewport, given straight in clip
// space (-1,-1) (3,-1) (-1,3), so no matrix is read or touched. The texture coordinate is the position mapped to 0..1:
// the source and the target have the same size, so every fragment reads its own texel.

varying vec2 texCoord;

void main() {
    texCoord    = gl_Vertex.xy * 0.5 + 0.5;
    gl_Position = vec4(gl_Vertex.xy, 0.0, 1.0);
}
