#version 460
// S1mp1e 3D 地圖：磚塊網格的頂點著色器（LandMesher）。每個頂點帶這一級的高度與顏色，和下一級較粗的；依離眼睛的距離平滑變成後者，
// 較粗的磚塊換上來時形狀剛好一樣，不會跳動。座標 = 相對原點（整數方塊，LandRenderer 的錨點）的方塊，y 是絕對高度。

layout(std140) uniform MapLand {
    mat4 u_ViewProj;
    vec4 u_Eye;        // xyz 眼睛（相對原點），w 高度係數（0 = 壓平到 u_Ref.x）
    vec4 u_Ref;        // x 壓平的高度，y 霧開始的距離，z 1/霧的長度（0 = 沒有霧），w 區塊格線的強度
    vec4 u_Haze;       // rgb 霧的顏色
    vec4 u_Grid;       // rgb 格線顏色，w 區域（512 格）格線的強度
};

layout(push_constant) uniform LandPush {
    vec4 u_Tile;       // xyz 磚塊左上角（相對原點，y = 0），w 不用
    vec4 u_Morph;      // x 過渡開始的距離，y 1/過渡的長度（0 = 不過渡）
};

layout(location = 0) in ivec4 Position;   // x、高度 x8、z、過渡後的高度 x8（方塊）
layout(location = 1) in vec4 Color;
layout(location = 2) in vec4 Color2;

layout(location = 0) out vec3 v_Color;
layout(location = 1) out vec3 v_Pos;      // 相對眼睛
layout(location = 2) out vec2 v_World;    // 相對原點的方塊座標（原點是 512 的倍數，格線對得齊）

void main() {
    vec2 xz = vec2(Position.xz) + u_Tile.xz;
    float y0 = float(Position.y) * 0.125, y1 = float(Position.w) * 0.125;
    float yEye = u_Eye.y;
    float k = 0.0;
    if (u_Morph.y > 0.0) {
        float d = length(vec3(xz - u_Eye.xz, y0 - yEye));
        k = clamp((d - u_Morph.x) * u_Morph.y, 0.0, 1.0);
    }
    float y = mix(y0, y1, k);
    y = u_Ref.x + (y - u_Ref.x) * u_Eye.w;
    vec3 p = vec3(xz.x, y, xz.y);
    gl_Position = u_ViewProj * vec4(p, 1.0);
    v_Color = mix(Color.rgb, Color2.rgb, k);
    v_Pos = p - u_Eye.xyz;
    v_World = xz;
}
