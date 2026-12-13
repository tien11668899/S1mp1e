#version 330
#extension GL_ARB_separate_shader_objects : require

// Downsample for the iOS material blur (CoreMaterial recipes blur a backdrop captured at 1/4 scale). Four bilinear
// taps one source texel off the centre of the destination texel: with FACTOR 4 that averages the whole 4x4 block,
// with FACTOR 2 it averages a 4x4 neighbourhood of the 2x2 block (a slightly wider box, fine before a Gaussian).
uniform sampler2D InSampler;

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

void main() {
    vec2 t = 1.0 / vec2(textureSize(InSampler, 0));
    vec4 c = texture(InSampler, texCoord + t * vec2(-1.0, -1.0));
    c += texture(InSampler, texCoord + t * vec2(1.0, -1.0));
    c += texture(InSampler, texCoord + t * vec2(-1.0, 1.0));
    c += texture(InSampler, texCoord + t * vec2(1.0, 1.0));
    fragColor = vec4(c.rgb * 0.25, 1.0);
}
