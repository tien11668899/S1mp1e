package dev.s1mp1e.client.minimap;

/**
 * 全螢幕地圖現在看哪裡（{@link dev.s1mp1e.client.gui.MinimapScreen} 管它、{@link MinimapHud#renderWorldMap} 照它畫）：
 * 中心點；2D 的縮放；3D 的相機（繞著中心轉的方位、俯角、距離、中心的地面高度）。
 */
public final class WorldView {
    public boolean is3d;
    public boolean grid;
    /** 畫面中心（世界方塊座標）。 */
    public double centerX, centerZ;
    /** 2D：每 GUI 像素幾格的倒數（像素／格）。 */
    public double ppb = 1.0;
    /** 3D：相機看向的方位（0 = 往北看，順時針為正）、俯角（弧度）、到中心的距離（格）、中心的地面高度。 */
    public double yaw, pitch = Math.toRadians(52.0), dist = 180.0, groundY = 64.0;
    /** 這一幀用的解析度（一格 = 2^lod 方塊），畫完才知道。 */
    public int lod;
}
