#version 120

// GlassCape (dev.s1mp1e.o.client.cape.GlassCape), 1.8.9 Ornithe (GL 2.1, GLSL 120): the cape strip, 16 segments x 2 triangles,
// sent as one immediate-mode triangle list from inside the world pass (GameRenderer.render(IFJ), before the hand). GL's
// own modelview (the camera's rotation and the view bob) and projection are the world's there, so they place the strip
// as they place the entities. gl_Vertex is world space relative to the render origin (the view entity's feet), gl_Normal the row's outward normal (world
// orientation), gl_MultiTexCoord0 the cape uv (u across, v down).

varying vec2 vUv;       // u across the cape, v down it
varying vec3 vNormal;   // view space
varying vec3 vView;     // view-space position

void main() {
    gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
    vUv = gl_MultiTexCoord0.xy;
    vNormal = gl_NormalMatrix * gl_Normal;
    vView = (gl_ModelViewMatrix * gl_Vertex).xyz;
}
