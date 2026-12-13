#version 460
// S1mp1e 地圖：把離屏畫好的地圖（3D）或 2D 地圖蓋到畫面上一塊矩形，讓地圖上的玻璃面板折射到地圖（玻璃取樣的背景是 GUI 畫之前的
// 主畫面，地圖本來不在裡面）。在 GUI 開始畫、抓背景之前執行，蓋上去的部分之後會被地圖自己的 GUI 元素蓋掉，所以看不到。

layout(push_constant) uniform BlitPush {
    vec4 u_Rect;    // NDC：x0, y0, x1, y1
    vec4 u_Uv;      // 2D：貼圖座標 (左, 下, 右, 上)；3D：不用（整張）
    vec4 u_Misc;    // x 環狀貼圖大小，y 區塊格線強度（0 = 沒有），zw 不用
};

layout(location = 0) out vec2 v_Uv;

void main() {
    vec2 q = vec2(float(gl_VertexIndex & 1), float(gl_VertexIndex >> 1));
    gl_Position = vec4(mix(u_Rect.xy, u_Rect.zw, q), 0.0, 1.0);
    v_Uv = q;
}
