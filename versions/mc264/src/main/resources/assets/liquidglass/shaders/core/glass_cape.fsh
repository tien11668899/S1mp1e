#version 330
#extension GL_ARB_separate_shader_objects : require

// GlassCape: the cape as S1mp1e liquid glass in the world. InSampler is this frame's finished world (the player's body
// included), copied just before this draw; the glass bends it along the surface normal (more toward the rim and at
// grazing angles, like a lens), splits it a little by colour, frosts it lightly, and lights the rim and the folds.
// Two-sided: the normal is turned to face the viewer. 26.3 keeps OpenGL's screen orientation on both backends
// (GlassPipeline.screenY), so screen uv = gl_FragCoord / ScreenSize and view-space +y is uv +y.

layout(std140) uniform Globals {
    ivec3 CameraBlockPos;
    float GlintAlpha;
    vec3 CameraOffset;
    float GameTime;
    vec2 ScreenSize;
    int MenuBlurRadius;
    int UseRgss;
};

layout(std140) uniform GlassCape {
    mat4 ViewProj;
    mat4 ViewRot;
    vec4 Params;   // x: width px (10), y: length px (16 x length), z: refraction, w: unused
    vec4 Tint;     // rgb + strength
    vec4 Pos[34];
    vec4 Nrm[17];
};

uniform sampler2D InSampler;

layout(location = 0) in vec2 vUv;
layout(location = 1) in vec3 vNormal;
layout(location = 2) in vec3 vView;
layout(location = 0) out vec4 fragColor;

const float CORNER = 3.0;   // corner radius, cape pixels

vec3 grab(vec2 uv) {
    return texture(InSampler, clamp(uv, vec2(0.001), vec2(0.999))).rgb;
}

void main() {
    vec3 v = normalize(-vView);
    vec3 n = normalize(vNormal);
    if (dot(n, v) < 0.0) n = -n;   // both sides face the viewer
    // no animated swell: the glass moves only when the cloth does, so a cape at rest is still
    float facing = clamp(dot(n, v), 0.0, 1.0);

    // distance inside a rounded rectangle in cape pixels (10 x 16, 3 px corners, like the glass panels' rounded
    // corners): the corners are cut by it, and the rim is about 1.5 px wide along it
    vec2 hs = Params.xy * 0.5;   // half size ("half" is reserved in GLSL)
    vec2 q = abs(vUv * Params.xy - hs) - (hs - vec2(CORNER));
    float edge = -(length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - CORNER);
    if (edge < -1.0) discard;
    float rim = 1.0 - smoothstep(0.0, 1.6, edge);
    // anti-aliased silhouette: fade the outermost screen pixel
    float coverage = clamp(edge / max(fwidth(edge), 1.0e-4), 0.0, 1.0);

    // refraction: the surface bends what is behind it, more toward the rim and at grazing angles
    vec2 uv = gl_FragCoord.xy / ScreenSize;
    float bend = Params.z * (0.012 + 0.030 * rim + 0.020 * (1.0 - facing));
    vec2 off = n.xy * bend * vec2(ScreenSize.y / ScreenSize.x, 1.0);

    // a little dispersion, as the GUI glass
    vec3 col = vec3(grab(uv + off * 1.07).r, grab(uv + off).g, grab(uv + off * 0.93).b);
    // light frost: a ring of taps around the refracted point
    vec2 f = 2.2 / ScreenSize;
    vec3 frost = grab(uv + off + vec2(f.x, 0.0)) + grab(uv + off - vec2(f.x, 0.0))
               + grab(uv + off + vec2(0.0, f.y)) + grab(uv + off - vec2(0.0, f.y))
               + grab(uv + off + f * 0.7) + grab(uv + off - f * 0.7)
               + grab(uv + off + vec2(f.x, -f.y) * 0.7) + grab(uv + off + vec2(-f.x, f.y) * 0.7);
    col = mix(col, frost * 0.125, 0.45);

    // tint (clear by default)
    col = mix(col, Tint.rgb, Tint.a * 0.85);

    // light: a faint lift, a Fresnel edge, the bright rim, and a sheen on the folds from a light above
    float fres = pow(1.0 - facing, 3.0);
    vec3 l = normalize(vec3(-0.35, 0.85, 0.40));
    float spec = pow(max(dot(reflect(-v, n), l), 0.0), 28.0);
    col = col * 0.96 + vec3(0.035);
    col += vec3(0.16) * fres + vec3(0.30) * rim + vec3(0.28) * spec;

    fragColor = vec4(min(col, vec3(1.0)), coverage);
}
