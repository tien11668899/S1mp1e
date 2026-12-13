#version 330
#extension GL_ARB_separate_shader_objects : require

// GlassLuma (com.seagull.liquidglass.client.render.GlassLuma): pixel i of the 64 x 1 target = the luma behind glass-group
// member i (GlassGroups' table in the LiquidLight block), nine taps across it as the glass's own igLuma takes them, from
// the backdrop that glass refracted this frame. Textures are stored bottom row first (GlassPipeline.screenY): v = 1 - y/H.

layout(std140) uniform Globals {
    ivec3 CameraBlockPos;
    float GlintAlpha;
    vec3 CameraOffset;
    float GameTime;
    vec2 ScreenSize;
    int MenuBlurRadius;
    int UseRgss;
};

layout(std140) uniform LiquidLight {
    vec4 GlobalLight;
    vec4 GlassGroupCount;
    vec4 GlassGroupBox[64];
    vec4 GlassGroupMeta[64];
    vec4 GlassGroupLook[64];
};

uniform sampler2D Sampler0;

layout(location = 0) out vec4 fragColor;

void main() {
    int i = int(gl_FragCoord.x);
    int n = int(GlassGroupCount.x + 0.5);
    if (i >= n || i >= 64) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }
    vec4 b = GlassGroupBox[i];
    float s = 0.0;
    for (int j = -1; j <= 1; j++) {
        for (int k = -1; k <= 1; k++) {
            vec2 p = b.xy + vec2(float(k), float(j)) * b.zw * 0.66;
            vec2 uv = vec2(p.x / ScreenSize.x, 1.0 - p.y / ScreenSize.y);
            s += dot(texture(Sampler0, uv).rgb, vec3(0.2126, 0.7152, 0.0722));
        }
    }
    fragColor = vec4(clamp(s / 9.0, 0.0, 1.0), 0.0, 0.0, 1.0);
}
