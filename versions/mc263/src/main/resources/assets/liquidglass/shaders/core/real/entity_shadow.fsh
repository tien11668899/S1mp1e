#version 460
// S1mp1e Real — 實體的陰影貼圖：只寫深度。鏤空的貼圖（ALPHA_CUTOUT：蜘蛛的腳、雞的翅膀、盔甲的縫）照透明度挖洞
#if !defined SHADOW_SKIP && defined ALPHA_CUTOUT
uniform sampler2D Sampler0;
layout(location = 0) in vec2 v_Uv;
#endif

void main() {
#if !defined SHADOW_SKIP && defined ALPHA_CUTOUT
    if (texture(Sampler0, v_Uv).a < ALPHA_CUTOUT) discard;
#endif
}
