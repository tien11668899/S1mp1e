#version 120

// GlassCape (dev.s1mp1e.client.cape.GlassCape), 1.15.2 (GL 2.1, GLSL 120): the cape strip, 16 segments x 2 triangles,
// sent as one immediate-mode triangle list. gl_Vertex is camera-relative world space, gl_Normal the row's outward
// normal (world orientation), gl_MultiTexCoord0 the cape uv (u across, v down). No fixed-function matrix is read.

uniform mat4 ViewProj;
uniform mat4 ViewRot;

varying vec2 vUv;       // u across the cape, v down it
varying vec3 vNormal;   // view space
varying vec3 vView;     // view-space position

void main() {
    vec4 p = vec4(gl_Vertex.xyz, 1.0);
    gl_Position = ViewProj * p;
    vUv = gl_MultiTexCoord0.xy;
    vNormal = mat3(ViewRot) * gl_Normal;
    vView = (ViewRot * p).xyz;
}
