#version 460
// S1mp1e 原版的內部解析度（real.VanillaScale）：內部解析度的世界 → 主畫面。Catmull-Rom 用 5 次雙線性取樣（角上那四個權重很小，省掉）。

uniform sampler2D InSampler;

layout(std140) uniform VanillaScale {
    vec4 u_Src;   // xy 內部大小、zw 1 / 大小
    vec4 u_Dst;   // xy 主畫面大小、zw 1 / 大小
};

layout(location = 0) out vec4 fragColor;

void main() {
    vec2 uv = gl_FragCoord.xy * u_Dst.zw;
    vec2 pos = uv * u_Src.xy;
    vec2 c = floor(pos - 0.5) + 0.5;
    vec2 f = pos - c;
    vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
    vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
    vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
    vec2 w3 = f * f * (-0.5 + 0.5 * f);
    vec2 w12 = w1 + w2;
    vec2 inv = u_Src.zw;
    vec2 tc0 = (c - 1.0) * inv, tc3 = (c + 2.0) * inv, tc12 = (c + w2 / w12) * inv;
    vec3 r = textureLod(InSampler, vec2(tc12.x, tc0.y), 0.0).rgb * (w12.x * w0.y)
           + textureLod(InSampler, vec2(tc0.x, tc12.y), 0.0).rgb * (w0.x * w12.y)
           + textureLod(InSampler, tc12, 0.0).rgb * (w12.x * w12.y)
           + textureLod(InSampler, vec2(tc3.x, tc12.y), 0.0).rgb * (w3.x * w12.y)
           + textureLod(InSampler, vec2(tc12.x, tc3.y), 0.0).rgb * (w12.x * w3.y);
    float wsum = w12.x * w0.y + w0.x * w12.y + w12.x * w12.y + w3.x * w12.y + w12.x * w3.y;
    fragColor = vec4(clamp(r / wsum, vec3(0.0), vec3(1.0)), 1.0);
}
