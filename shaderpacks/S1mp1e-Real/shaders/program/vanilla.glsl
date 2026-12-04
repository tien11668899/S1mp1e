// S1mp1e Real — 原版畫的天空（天空圓頂、太陽、月亮、星星）與方塊雲。
// 這些全部由光影自己算（物理大氣、程序化星空與月相、體積雲），所以原版的繪製直接移出畫面，不產生任何像素。

#ifdef VERTEX
void main() { gl_Position = vec4(2.0, 2.0, 2.0, 1.0); }
#endif

#ifdef FRAGMENT
/* RENDERTARGETS: 0 */
layout(location = 0) out vec4 outColor;
void main() { discard; }
#endif
