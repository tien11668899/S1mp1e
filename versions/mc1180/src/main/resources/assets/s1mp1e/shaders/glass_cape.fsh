#version 150

// GlassCape: the cape as S1mp1e liquid glass in the world. InSampler is this frame's finished world (the player's body
// included), copied just before this draw; the glass bends it along the surface normal (more toward the rim and at
// grazing angles, like a lens), splits it a little by colour, frosts it lightly, and lights the rim and the folds.
// Two-sided: the normal is turned to face the viewer. 1.18.2 raw-GL port (GLSL 150, plain uniforms): OpenGL screen orientation,
// so screen uv = gl_FragCoord / Screen.xy and view-space +y is uv +y.

uniform mat4 ViewProj;
uniform mat4 ViewRot;
uniform vec4 Params;   // x: width px (10), y: length px (16 x length), z: refraction, w: unused
uniform vec4 Tint;     // rgb + strength
uniform vec4 Screen;   // xy: the main target's size in pixels (our own, not the Globals block)
uniform vec4 Pos[34];
uniform vec4 Nrm[17];

uniform sampler2D InSampler;

in vec2 vUv;
in vec3 vNormal;
in vec3 vView;
out vec4 fragColor;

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
    vec2 uv = gl_FragCoord.xy / Screen.xy;
    float bend = Params.z * (0.012 + 0.030 * rim + 0.020 * (1.0 - facing));
    vec2 off = n.xy * bend * vec2(Screen.y / Screen.x, 1.0);

    // a little dispersion, as the GUI glass
    vec3 col = vec3(grab(uv + off * 1.07).r, grab(uv + off).g, grab(uv + off * 0.93).b);
    // light frost: a ring of taps around the refracted point
    vec2 f = 2.2 / Screen.xy;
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
