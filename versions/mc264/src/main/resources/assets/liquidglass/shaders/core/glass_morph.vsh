#version 330
#extension GL_ARB_separate_shader_objects : require

// MorphGlass (com.seagull.liquidglass.client.render.MorphGlass): the iOS 26 button -> menu glass. One rectangle (two
// triangles, six vertices) built from the uniform block by gl_VertexIndex, no vertex buffer. Quad is in framebuffer
// pixels with OpenGL's orientation (y counts up from the bottom), the same space gl_FragCoord uses in the fragment shader.

layout(std140) uniform Globals {
    ivec3 CameraBlockPos;
    float GlintAlpha;
    vec3 CameraOffset;
    float GameTime;
    vec2 ScreenSize;
    int MenuBlurRadius;
    int UseRgss;
};

layout(std140) uniform GlassMorph {
    vec4 Quad;      // x0, y0, x1, y1 (framebuffer px, y up)
    vec4 ShapeA;    // the menu: centre x, centre y, half width, half height (px)
    vec4 ShapeB;    // the trigger
    vec4 Corner;    // x: menu corner (px), y: trigger corner (px), z: merge radius (px), w: px per pt
    vec4 Refr;      // x: inner refraction amount (pt), y: inner refraction height (pt), z: blur mix, w: blur edge drop
    vec4 BlurDist;  // x: blur distance 0 (pt), y: blur distance 1 (pt), z: clamp, w: unused
    vec4 Face;      // x: a = k s, y: b = k (1 - s), z: offset, w: face opacity
    vec4 Shadow;    // x: offset down (pt), y: 1 / softness radius (1 / pt), z: shadow alpha, w: unused
    vec4 Light;     // x: material p (0 trigger look .. 1 menu look), y: curvature, z: band height (pt), w: global light angle
    vec4 Vib;       // x: a, y: b, z: offset, w: clamp
    vec4 Misc;      // x: opacity, y: highlight strength, z: unused, w: unused
};

const vec2 CORNERS[6] = vec2[6](vec2(0.0, 0.0), vec2(1.0, 0.0), vec2(0.0, 1.0), vec2(0.0, 1.0), vec2(1.0, 0.0), vec2(1.0, 1.0));

void main() {
    vec2 c = CORNERS[gl_VertexIndex];
    vec2 px = mix(Quad.xy, Quad.zw, c);
    gl_Position = vec4(px / ScreenSize * 2.0 - 1.0, 0.0, 1.0);
}
