package dev.s1mp1e.client.waypoint;

import dev.s1mp1e.client.hud.HudGlass;
import dev.s1mp1e.client.hud.HudText;
import dev.s1mp1e.client.module.MinimapModule;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * 遊戲畫面裡的路徑點（Xaero 的「世界中的路徑點」的行為）：每個看得見的路徑點在它的位置上方一個彩色圓點，下面一片
 * 名牌寫名稱和距離。隔著牆也看得到（那是自己標的位置，不是別人的資訊）；很近（4 格內）時淡掉，不擋視線。
 *
 * <p>做法和 TNT 倒數一樣：世界渲染開頭記下這一幀的相機（{@link #camera}），HUD 階段（名牌之後、快捷欄之前）投影上去畫。
 * 字的大小固定（GUI 縮放），遠近都讀得清；遠的先畫、近的蓋在上面。
 */
public final class WaypointRender {
    private WaypointRender() {}

    private static final Matrix4f VIEW_PROJ = new Matrix4f();
    private static final Vector4f TMP = new Vector4f();
    private static boolean haveCamera;
    private static double camX, camY, camZ;

    private static final class Mark {
        Waypoint w;
        float sx, sy, depth, alpha;
        double dist;
    }

    private static final List<Mark> MARKS = new ArrayList<Mark>();
    private static final List<Mark> POOL = new ArrayList<Mark>();

    /** {@code LevelRenderer.render} 開頭：這一幀的相機。 */
    public static void camera(CameraRenderState cam) {
        if (cam == null || cam.projectionMatrix == null || cam.viewRotationMatrix == null) { haveCamera = false; return; }
        VIEW_PROJ.set(cam.projectionMatrix).mul(cam.viewRotationMatrix);
        camX = cam.pos.x;
        camY = cam.pos.y;
        camZ = cam.pos.z;
        haveCamera = true;
    }

    /** HUD 階段：投影、由遠到近畫。 */
    public static void render(GuiGraphicsExtractor g) {
        MinimapModule m = MinimapModule.get();
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (m == null || !m.enabled || !m.waypointsInWorld.boolValue || !haveCamera || p == null || mc.level == null) return;
        List<Waypoint> list = Waypoints.here();
        if (list.isEmpty()) return;
        try {
            int gw = g.guiWidth(), gh = g.guiHeight();
            POOL.addAll(MARKS);
            MARKS.clear();
            for (Waypoint w : list) {
                if (!w.visible) continue;
                double dx = w.x + 0.5 - camX, dy = w.y + 1.2 - camY, dz = w.z + 0.5 - camZ;
                Vector4f v = VIEW_PROJ.transform(TMP.set((float) dx, (float) dy, (float) dz, 1F));
                if (v.w <= 0.05F) continue;                               // 在背後
                float sx = (v.x / v.w * 0.5F + 0.5F) * gw;
                float sy = (1F - (v.y / v.w * 0.5F + 0.5F)) * gh;
                if (sx < -40F || sy < -40F || sx > gw + 40F || sy > gh + 40F) continue;
                double dist = w.distanceTo(p.getX(), p.getY(), p.getZ());
                float alpha = (float) Math.max(0.0, Math.min(1.0, (dist - 3.0) / 3.0));   // 4 格內淡掉
                if (alpha <= 0.01F) continue;
                Mark k = POOL.isEmpty() ? new Mark() : POOL.remove(POOL.size() - 1);
                k.w = w;
                k.sx = sx;
                k.sy = sy;
                k.depth = v.w;
                k.dist = dist;
                k.alpha = alpha;
                MARKS.add(k);
            }
            if (MARKS.isEmpty()) return;
            MARKS.sort((a, b) -> Float.compare(b.depth, a.depth));
            Font font = mc.font;
            for (Mark k : MARKS) draw(g, font, k);
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("waypoints in world", t);
        }
    }

    private static void draw(GuiGraphicsExtractor g, Font font, Mark k) {
        Waypoint w = k.w;
        int a = Math.round(k.alpha * 255F);
        // 圓點：白邊 + 彩色，中間一個字
        float r = 5.0F;
        // 名牌的位置先算好：圓點或名牌會蓋到小地圖（含下方資訊列）就整個不畫
        String label = w.name + "  " + Waypoint.distanceText(k.dist);
        float ls = 0.75F;
        float tw = font.width(label) * ls, th = font.lineHeight * ls;
        float ly = k.sy + r + 3.0F;
        int bx0 = Math.round(k.sx - tw / 2F - 3F), by0 = Math.round(ly - 1.5F);
        int bx1 = Math.round(k.sx + tw / 2F + 3F), by1 = Math.round(ly + th + 0.5F);
        if (dev.s1mp1e.client.minimap.MinimapHud.overlapsHud(k.sx - r - 1F, k.sy - r - 1F, k.sx + r + 1F, k.sy + r + 1F)
                || dev.s1mp1e.client.minimap.MinimapHud.overlapsHud(bx0, by0, bx1, by1)) return;
        int x0 = Math.round(k.sx - r), y0 = Math.round(k.sy - r);
        HudGlass.roundRect(g, x0 - 1, y0 - 1, x0 + Math.round(2 * r) + 1, y0 + Math.round(2 * r) + 1, r + 1F, (Math.round(a * 0.9F) << 24) | 0xFFFFFF);
        HudGlass.roundRect(g, x0, y0, x0 + Math.round(2 * r), y0 + Math.round(2 * r), r, (a << 24) | (w.colour & 0xFFFFFF));
        // 圓點裡的圖示（路徑點設定選的；沒選時名稱的第一個字、家是房子、死亡點是骷髏）
        WaypointIcons.drawMark(g, w, k.sx, k.sy, 2F * r * 0.66F, (a << 24) | 0xFFFFFF, font, 0.62F);
        // 名牌：名稱 · 距離，深色半透明的圓角底
        HudGlass.roundRect(g, bx0, by0, bx1, by1, (by1 - by0) / 2F, (Math.round(a * 0.55F) << 24) | 0x1C1C1E);
        g.pose().pushMatrix();
        try {
            g.pose().translate(k.sx - tw / 2F, ly);
            g.pose().scale(ls, ls);
            HudText.draw(g, label, 0, 0, (a << 24) | 0xFFFFFF, false);
        } finally {
            g.pose().popMatrix();
        }
    }
}
