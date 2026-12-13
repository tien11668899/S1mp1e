#version 330
#extension GL_ARB_separate_shader_objects : require

// One direction of a separable Gaussian (the iOS material blur, CAFilter gaussianBlur). SIGMA (in texels of this
// texture) and BLUR_DIR (0 = x, 1 = y) are shader defines, one compiled pipeline per pair. Taps are paired so each
// bilinear fetch covers two texels.
uniform sampler2D InSampler;

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

void main() {
    vec2 t = 1.0 / vec2(textureSize(InSampler, 0));
    vec2 dir = BLUR_DIR == 0 ? vec2(t.x, 0.0) : vec2(0.0, t.y);
    float s2 = 2.0 * float(SIGMA) * float(SIGMA);
    int r = int(ceil(float(SIGMA) * 3.0));
    vec3 sum = texture(InSampler, texCoord).rgb;
    float wsum = 1.0;
    for (int i = 1; i <= r; i += 2) {
        float wa = exp(-float(i * i) / s2);
        float wb = exp(-float((i + 1) * (i + 1)) / s2);
        float w = wa + wb;
        float o = (float(i) * wa + float(i + 1) * wb) / w;
        sum += (texture(InSampler, texCoord + dir * o).rgb + texture(InSampler, texCoord - dir * o).rgb) * w;
        wsum += 2.0 * w;
    }
    fragColor = vec4(sum / wsum, 1.0);
}
