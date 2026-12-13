#version 330
#extension GL_ARB_separate_shader_objects : require

// Full-screen triangle (vanilla core/screenquad): no vertex buffer, three vertices.
layout(location = 0) out vec2 texCoord;

void main() {
    vec2 uv = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2);
    gl_Position = vec4(uv * vec2(2.0, 2.0) + vec2(-1.0, -1.0), 0.0, 1.0);
    texCoord = uv;
}
