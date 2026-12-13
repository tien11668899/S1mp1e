#version 330
#extension GL_ARB_separate_shader_objects : require

// GlassLuma: one quad over the 64 x 1 luma target, from gl_VertexIndex (no vertex buffer).
const vec2 CORNERS[6] = vec2[6](vec2(-1.0, -1.0), vec2(1.0, -1.0), vec2(-1.0, 1.0), vec2(-1.0, 1.0), vec2(1.0, -1.0), vec2(1.0, 1.0));

void main() {
    gl_Position = vec4(CORNERS[gl_VertexIndex], 0.0, 1.0);
}
