#version 460
// S1mp1e Real — 蓋滿畫面的三角形（三個頂點、不用頂點緩衝）。深度放在最遠處（反轉深度 = 0）：
// 天空 pass 靠深度測試只畫在沒有東西的像素上，其他 pass 沒有深度附件，不受影響。
// texcoord 和取樣貼圖用的座標一致（兩種後端都是：uv 0 = 記憶體的第 0 列），查表與合成都用它定位，不用 gl_FragCoord。

layout(location = 0) out vec2 texcoord;

void main() {
    vec2 uv = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2);
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
#else
    gl_Position = vec4(uv * 2.0 - 1.0, -1.0, 1.0);
#endif
    texcoord = uv;
}
