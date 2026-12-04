#version 150

// GlassCape (dev.s1mp1e.client.cape.GlassCape), 1.18.2 (raw GL): the cape strip, 16 segments x 2 triangles, built from the uniform
// arrays by gl_VertexID (an empty vertex array). Pos holds each row's left (u = 0) and right (u = 1) corner, camera-relative
// world space; Nrm each row's outward normal (world orientation).

uniform mat4 ViewProj;
uniform mat4 ViewRot;
uniform vec4 Params;   // x: width px (10), y: length px (16 x length), z: refraction, w: unused
uniform vec4 Tint;     // rgb + strength
uniform vec4 Screen;   // xy: the main target's size in pixels
uniform vec4 Pos[34];
uniform vec4 Nrm[17];

out vec2 vUv;       // u across the cape, v down it
out vec3 vNormal;   // view space
out vec3 vView;     // view-space position

const int SEGS = 16;

void main() {
    int seg = gl_VertexID / 6;
    int c = gl_VertexID - seg * 6;
    // (top-left, top-right, bottom-left), (bottom-left, top-right, bottom-right)
    int row = seg + ((c == 2 || c == 3 || c == 5) ? 1 : 0);
    int col = (c == 1 || c == 4 || c == 5) ? 1 : 0;
    vec3 p = Pos[row * 2 + col].xyz;
    gl_Position = ViewProj * vec4(p, 1.0);
    vUv = vec2(float(col), float(row) / float(SEGS));
    vNormal = mat3(ViewRot) * Nrm[row].xyz;
    vView = (ViewRot * vec4(p, 1.0)).xyz;
}
