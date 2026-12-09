#version 330
#extension GL_ARB_separate_shader_objects : require

// Bind groups must match GlassPipeline: GLOBALS + MATRICES_PROJECTION + SAMPLER0.
layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};
layout(std140) uniform Projection {
    mat4 ProjMat;
};

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;

layout(location = 0) out vec2 vLocal;   // element-local coord 0..1 across the quad
layout(location = 1) out vec4 vColor;
// the quad's padding around the element, as a fraction of the element per axis: QuadState puts the element at UV 0..1
// and the padded corners at -pad/w and 1 + pad/w, so every corner gives the same value (0 = no padding)
layout(location = 2) flat out vec2 vPad;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    vLocal = UV0;
    vColor = Color;
    vPad = vec2(UV0.x < 0.5 ? -UV0.x : UV0.x - 1.0, UV0.y < 0.5 ? -UV0.y : UV0.y - 1.0);
}
