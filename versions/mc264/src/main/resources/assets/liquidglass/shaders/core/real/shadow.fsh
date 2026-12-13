#version 460
// S1mp1e Real — 陰影貼圖的片段：深度（光柵化自己寫）＋ 表面顏色（輸出 0，RGBA8）。
//   不透明：rgb = 表面顏色（sRGB 值，反彈光讀的時候轉線性），a = 1
//   半透明（REAL_SHADOW_TRANSLUCENT：染色玻璃、冰、蜂蜜……）：rgb = 透過去的光的顏色，a = 0.5（標記：擋光但透色）
// 樹葉、柵欄這類鏤空的方塊照貼圖的透明度挖洞，影子才有葉縫。
uniform sampler2D u_BlockTex;
layout(location = 0) in vec2 v_TexCoord;
layout(location = 1) in vec3 v_Color;
layout(location = 2) flat in float v_Lod;   // 合併過的面取整張貼圖的平均（shadow.vsh）
layout(location = 3) flat in vec2 v_TexFlat;
layout(location = 0) out vec4 outFlux;

void main() {
    vec4 tex = textureLod(u_BlockTex, v_Lod > 0.5 ? v_TexFlat : v_TexCoord, v_Lod);
#if defined REAL_SHADOW_TRANSLUCENT
    if (tex.a < 0.1) discard;
    vec3 base = tex.rgb * v_Color;
    // 顏色越濃擋掉越多（和光影包一樣的經驗式）
    outFlux = vec4(mix(vec3(1.0), base, clamp(tex.a * 1.4, 0.0, 1.0)) * (1.0 - 0.25 * tex.a), 0.5);
#else
#ifdef REAL_SHADOW_CUTOUT
    if (tex.a < 0.5) discard;
#endif
    outFlux = vec4(tex.rgb * v_Color, 1.0);
#endif
}
