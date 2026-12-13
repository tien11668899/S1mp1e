package dev.s1mp1e.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import dev.s1mp1e.client.gui.ios.IosSpec;
import dev.s1mp1e.client.gui.ios.PullDownMenu;
import dev.s1mp1e.client.minimap.MinimapHud;
import dev.s1mp1e.client.minimap.WorldView;
import dev.s1mp1e.client.module.MinimapModule;
import dev.s1mp1e.client.waypoint.Waypoint;
import dev.s1mp1e.client.waypoint.Waypoints;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * 全螢幕地圖（M）：探索過的地方都在（{@code minimap.MapStore} 存在硬碟），2D 或 3D（左上角的選單切換）。
 *
 * <p>滑鼠（使用者 2026-12-01：「我們現在做的小地圖的滑鼠交互是屎」——照 Xaero 世界地圖和 Slate 3D 地圖的行為重做）：
 * <ul>
 *   <li>2D：左鍵（或右鍵、中鍵）拖曳平移，放開還會順著慣性滑一段；滾輪往游標那一點縮放（Ctrl 微調）；雙擊平滑飛過去。</li>
 *   <li>3D：左鍵拖曳旋轉（左右）和傾斜（上下）；右鍵或中鍵拖曳平移；滾輪往游標那一點推近／拉遠；雙擊飛過去。</li>
 *   <li>右鍵點一下（沒拖）：在那裡建路徑點、設為家、放臨時點、複製座標、匯出 PNG；點在路徑點上可以編輯、刪除。</li>
 *   <li>鍵盤：WASD／方向鍵平移、Q／E 旋轉、R／F 傾斜、N 轉回北方、H 或 Home 回到自己、＋／－ 縮放、G 區塊格線、
 *       M／Esc 關閉。</li>
 * </ul>
 * 左下角是游標那一點的座標，右下角比例尺。看的位置、縮放、2D／3D 在下次打開時照舊。遊戲在背後繼續跑（不是暫停畫面）。
 */
public final class MinimapScreen extends Screen {
    /** 看的位置跨開啟保留。 */
    private static final WorldView VIEW = new WorldView();
    private static boolean initialised, follow = true;
    private static double logPpb = Math.log(1.0);
    private static double tYaw, tPitch = Math.toRadians(52.0), tLogDist = Math.log(180.0);

    private static final double MIN_PPB = 0.045, MAX_PPB = 8.0;
    private static final double MIN_DIST = 40.0, MAX_DIST = 2600.0;

    private double targetLogPpb = logPpb;
    // 平移慣性（2D，方塊／秒）
    private double velX, velZ;
    // 飛過去
    private boolean flying;
    private double flyFromX, flyFromZ, flyToX, flyToZ;
    private long flyStart;
    // 往游標縮放：那一點的世界座標固定在游標下
    private boolean zoomAnchored;
    private double anchorWX, anchorWZ, anchorSX, anchorSY;
    // 拖曳
    private int dragBtn = -1;
    private double dragLastX, dragLastY, dragStartX, dragStartY;
    private boolean dragMoved;
    private long dragLastT;
    // 選單
    private PullDownMenu viewMenu, ctxMenu;
    private double[] ctxWorld;
    private Waypoint ctxWaypoint;
    private Runnable[] ctxActions;
    // 外觀
    private long openedAt, closingAt, lastFrame;
    private double[] cursor;
    private float capX0, capY0, capX1, capY1;   // 左上角的 2D／3D 按鈕
    /** 左下、右下兩個面板（路徑點名字避開它們）。 */
    private final float[] chipRects = new float[8];
    private String toast;
    private long toastAt;
    // 游標下的生態域（換格才重查）
    private long biomeKey = Long.MIN_VALUE;
    private String biomeText;

    public MinimapScreen() { super(Component.literal("地圖")); }

    @Override protected void init() {
        if (openedAt == 0L) openedAt = System.nanoTime();
        MinimapModule m = MinimapModule.get();
        if (m != null) {
            VIEW.is3d = MinimapModule.VIEW_3D.equals(m.worldMapView.modeValue);
            VIEW.grid = m.chunkGrid.boolValue;
        }
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null && (!initialised || follow)) {
            VIEW.centerX = p.getX();
            VIEW.centerZ = p.getZ();
            VIEW.groundY = p.getY();
            if (!initialised) {
                // 3D 一開始從玩家背後看
                tYaw = Math.toRadians(p.getYRot() + 180.0);
                VIEW.yaw = tYaw;
            }
            initialised = true;
        }
        targetLogPpb = logPpb;
    }

    @Override public boolean isPauseScreen() { return false; }

    // ---- 版面 ----
    private float x0() { return 12F; }
    private float y0() { return 12F; }
    private float x1() { return width - 12F; }
    private float y1() { return height - 12F; }
    private float cxs() { return (x0() + x1()) * 0.5F; }
    private float cys() { return (y0() + y1()) * 0.5F; }

    private float fade(long now) {
        float in = dev.s1mp1e.client.Clamps.clamp((now - openedAt) / 160_000_000F, 0F, 1F);
        float out = closingAt == 0L ? 1F : 1F - dev.s1mp1e.client.Clamps.clamp((now - closingAt) / 120_000_000F, 0F, 1F);
        float t = Math.min(in, out);
        return t * t * (3F - 2F * t);
    }

    // ================================================================================================ 每幀

    @Override
    public void extractRenderState(GuiGraphicsExtractor g) {
        int mouseX = g.mouseX(); int mouseY = g.mouseY(); float delta = g.partialTicks();
        long now = System.nanoTime();
        if (closingAt != 0L && now - closingAt > 120_000_000L) { super.onClose(); return; }
        double dt = lastFrame == 0L ? 1.0 / 60.0 : Math.min(0.1, (now - lastFrame) / 1e9);
        lastFrame = now;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) { super.onClose(); return; }

        keys(mc, dt);
        animate(p, dt, delta);

        float fade = fade(now);
        MinimapHud.setLabelExclusions(chipRects);   // 路徑點名字不寫在下方的面板上（上一幀的位置）
        cursor = MinimapHud.renderWorldMap(g, font, x0(), y0(), x1(), y1(), VIEW, fade, delta, mouseX, mouseY);

        chrome(g, fade, mouseX, mouseY);
        if (viewMenu != null) {
            viewMenu.render(g, mouseX, mouseY);
            if (!viewMenu.visible()) viewMenu = null;
        }
        if (ctxMenu != null) {
            ctxMenu.render(g, mouseX, mouseY);
            if (!ctxMenu.visible()) ctxMenu = null;
        }
    }

    /** 跟著玩家、飛過去、慣性、縮放與 3D 相機的緩動。 */
    private void animate(LocalPlayer p, double dt, float pt) {
        double px = Mth.lerp(pt, p.xo, p.getX()), pz = Mth.lerp(pt, p.zo, p.getZ());
        if (follow && dragBtn < 0 && !flying) {
            VIEW.centerX = px;
            VIEW.centerZ = pz;
        }
        if (flying) {
            double t = dev.s1mp1e.client.Clamps.clamp((System.nanoTime() - flyStart) / 450_000_000.0, 0.0, 1.0);
            double e = t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;   // ease-in-out
            VIEW.centerX = Mth.lerp(e, flyFromX, flyToX);
            VIEW.centerZ = Mth.lerp(e, flyFromZ, flyToZ);
            if (t >= 1.0) flying = false;
        }
        // 2D 慣性
        if (!VIEW.is3d && dragBtn < 0 && !flying && (Math.abs(velX) > 1e-3 || Math.abs(velZ) > 1e-3)) {
            VIEW.centerX += velX * dt;
            VIEW.centerZ += velZ * dt;
            double k = Math.exp(-dt * 5.5);
            velX *= k;
            velZ *= k;
            if (Math.hypot(velX, velZ) * VIEW.ppb < 4.0) velX = velZ = 0.0;
        }
        // 2D 縮放：往游標那一點
        double before = Math.exp(logPpb);
        logPpb += (targetLogPpb - logPpb) * (1.0 - Math.exp(-dt * 14.0));
        if (Math.abs(targetLogPpb - logPpb) < 1e-4) { logPpb = targetLogPpb; zoomAnchored = false; }
        VIEW.ppb = Math.exp(logPpb);
        if (zoomAnchored && !VIEW.is3d && VIEW.ppb != before) {
            VIEW.centerX = anchorWX - (anchorSX - cxs()) / VIEW.ppb;
            VIEW.centerZ = anchorWZ - (anchorSY - cys()) / VIEW.ppb;
        }
        // 3D 相機
        double rk = 1.0 - Math.exp(-dt * 18.0);
        VIEW.yaw += wrap(tYaw - VIEW.yaw) * rk;
        VIEW.pitch += (tPitch - VIEW.pitch) * rk;
        double ld = Math.log(VIEW.dist);
        ld += (tLogDist - ld) * (1.0 - Math.exp(-dt * 12.0));
        VIEW.dist = Math.exp(ld);
        // 中心的地面高度：探索過就用那裡的地表，否則玩家的高度（慢慢跟，不會跳）
        int h = groundAt(VIEW.centerX, VIEW.centerZ);
        double want = h == Integer.MIN_VALUE ? p.getY() : h;
        VIEW.groundY += (want - VIEW.groundY) * (1.0 - Math.exp(-dt * 6.0));
    }

    private static double wrap(double a) {
        while (a > Math.PI) a -= 2 * Math.PI;
        while (a < -Math.PI) a += 2 * Math.PI;
        return a;
    }

    private static int groundAt(double x, double z) {
        return MinimapHud.groundAt(Mth.floor(x), Mth.floor(z));
    }

    /** 一直按著的鍵：平移、旋轉、傾斜（速度跟著看的範圍）。 */
    private void keys(Minecraft mc, double dt) {
        if (ctxMenu != null || viewMenu != null) return;
        double fwd = 0, side = 0, rot = 0, tilt = 0;
        if (down(InputConstants.KEY_W) || down(InputConstants.KEY_UP)) fwd += 1;
        if (down(InputConstants.KEY_S) || down(InputConstants.KEY_DOWN)) fwd -= 1;
        if (down(InputConstants.KEY_D) || down(InputConstants.KEY_RIGHT)) side += 1;
        if (down(InputConstants.KEY_A) || down(InputConstants.KEY_LEFT)) side -= 1;
        if (VIEW.is3d) {
            if (down(InputConstants.KEY_E)) rot += 1;
            if (down(InputConstants.KEY_Q)) rot -= 1;
            if (down(InputConstants.KEY_R)) tilt += 1;
            if (down(InputConstants.KEY_F)) tilt -= 1;
        }
        if (fwd != 0 || side != 0) {
            follow = false;
            flying = false;
            if (VIEW.is3d) {
                double speed = VIEW.dist * 1.1 * dt;
                double fx = Math.sin(VIEW.yaw), fz = -Math.cos(VIEW.yaw);
                VIEW.centerX += (fx * fwd - fz * side) * speed;
                VIEW.centerZ += (fz * fwd + fx * side) * speed;
            } else {
                double speed = 420.0 / VIEW.ppb * dt;
                VIEW.centerX += side * speed;
                VIEW.centerZ -= fwd * speed;
            }
        }
        if (rot != 0) tYaw += rot * Math.toRadians(110.0) * dt;
        if (tilt != 0) tPitch = dev.s1mp1e.client.Clamps.clamp(tPitch + tilt * Math.toRadians(60.0) * dt, Math.toRadians(22.0), Math.toRadians(89.0));
    }

    private static boolean down(int key) {
        return InputConstants.isKeyDown(key);
    }

    // ================================================================================================ 介面

    /** 左上 2D／3D 按鈕、左下游標座標、右下比例尺、提示、通知。 */
    private void chrome(GuiGraphicsExtractor g, float fade, int mouseX, int mouseY) {
        if (fade < 0.02F) return;
        float fh = GlassWidgets.fontH();
        // ---- 左上：2D／3D（下拉選單）----
        String label = VIEW.is3d ? "立體 3D" : "平面 2D";
        float cw = GlassWidgets.strW(label) + 30F, ch = 20F;
        capX0 = x0() + 12F;
        capY0 = y0() + 12F;
        capX1 = capX0 + cw;
        capY1 = capY0 + ch;
        if (viewMenu == null || !viewMenu.coversTrigger()) {
            boolean hover = mouseX >= capX0 && mouseX <= capX1 && mouseY >= capY0 && mouseY <= capY1;
            GlassWidgets.panel(g, capX0, capY0, capX1, capY1, fade, ch / 2F, 0.30F);
            if (hover) GlassWidgets.fillRound(g, capX0, capY0, capX1, capY1, ((int) (fade * 0.08F * 255F) << 24) | 0xFFFFFF, ch / 2F);
            paintCapLabel(g, (capX0 + capX1) / 2F, (capY0 + capY1) / 2F, 1F, fade);
        }

        // ---- 左下：游標那一點 ----
        String where;
        if (cursor != null) {
            where = Double.isNaN(cursor[1])
                    ? String.format(java.util.Locale.ROOT, "X %d   Z %d", Mth.floor(cursor[0]), Mth.floor(cursor[2]))
                    : String.format(java.util.Locale.ROOT, "X %d   Y %d   Z %d", Mth.floor(cursor[0]), (int) Math.round(cursor[1]), Mth.floor(cursor[2]));
            // 游標那一格載入著（看得到的範圍）時，加上生態域
            long bk = ((long) Mth.floor(cursor[0]) << 32) | (Mth.floor(cursor[2]) & 0xFFFFFFFFL);
            if (bk != biomeKey) {
                biomeKey = bk;
                double y = Double.isNaN(cursor[1]) ? VIEW.groundY : cursor[1];
                biomeText = MinimapHud.biomeName(Minecraft.getInstance().level, cursor[0], y, cursor[2]);
            }
            if (biomeText != null && !biomeText.isEmpty()) where += "   " + biomeText;
        } else {
            where = String.format(java.util.Locale.ROOT, "X %d   Z %d", Mth.floor(VIEW.centerX), Mth.floor(VIEW.centerZ));
        }
        String hint = VIEW.is3d ? "左鍵拖曳旋轉 · 右鍵拖曳平移 · 滾輪縮放 · 雙擊飛過去 · 右鍵選單 · H 回到自己"
                                : "拖曳移動 · 滾輪縮放 · 雙擊飛過去 · 右鍵選單 · H 回到自己";
        float bx0 = x0() + 12F, by1 = y1() - 12F;
        float bw = Math.max(GlassWidgets.strW(where), GlassWidgets.strW(hint) * 0.75F) + 20F, bh = fh * 2F + 12F;
        GlassWidgets.panel(g, bx0, by1 - bh, bx0 + bw, by1, fade, 10F, 0.35F);
        chipRects[0] = bx0 - 2F; chipRects[1] = by1 - bh - 2F; chipRects[2] = bx0 + bw + 2F; chipRects[3] = by1 + 2F;
        GlassFont.draw(g, where, bx0 + 10F, by1 - bh + 5F, 0xFFFFFF, fade, false);
        g.pose().pushMatrix();
        try {
            g.pose().translate(bx0 + 10F, by1 - bh + 6F + fh);
            g.pose().scale(0.75F, 0.75F);
            GlassFont.draw(g, hint, 0F, 0F, IosSpec.SECONDARY_LABEL & 0xFFFFFF, fade * 0.8F, false);
        } finally {
            g.pose().popMatrix();
        }

        // ---- 右下：比例尺（3D 是畫面中心那一點的比例）----
        double pxPerBlock = VIEW.is3d
                ? (y1() - y0()) * 0.5 / (VIEW.dist * Math.tan(Math.toRadians(21.0)))
                : VIEW.ppb;
        double[] nice = { 1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000 };
        double blocks = nice[nice.length - 1];
        for (double n : nice) if (n * pxPerBlock >= 40.0) { blocks = n; break; }
        float len = (float) (blocks * pxPerBlock);
        String sl = blocks >= 1000 ? (blocks / 1000 == Math.floor(blocks / 1000) ? (int) (blocks / 1000) + " 公里" : blocks / 1000 + " 公里")
                : (int) blocks + " 格";
        float sw = Math.max(len, GlassWidgets.strW(sl)) + 24F;
        float sx1 = x1() - 12F, sy1 = y1() - 12F, sx0 = sx1 - sw, sy0 = sy1 - (fh + 16F);
        GlassWidgets.panel(g, sx0, sy0, sx1, sy1, fade, 10F, 0.35F);
        chipRects[4] = sx0 - 2F; chipRects[5] = sy0 - 2F; chipRects[6] = sx1 + 2F; chipRects[7] = sy1 + 2F;
        GlassFont.draw(g, sl, sx1 - 12F - GlassWidgets.strW(sl), sy0 + 4F, 0xFFFFFF, fade, false);
        int la = Math.round(fade * 230F);
        float ly = sy1 - 6F, lx1 = sx1 - 12F, lx0 = lx1 - len;
        GlassWidgets.fill(g, lx0, ly - 1F, lx1, ly, (la << 24) | 0xFFFFFF);
        GlassWidgets.fill(g, lx0, ly - 4F, lx0 + 1F, ly, (la << 24) | 0xFFFFFF);
        GlassWidgets.fill(g, lx1 - 1F, ly - 4F, lx1, ly, (la << 24) | 0xFFFFFF);

        // ---- 通知（匯出、複製座標…）----
        if (toast != null) {
            float t = (System.nanoTime() - toastAt) / 1e9F;
            float ta = fade * dev.s1mp1e.client.Clamps.clamp(t * 6F, 0F, 1F) * dev.s1mp1e.client.Clamps.clamp((2.6F - t) * 3F, 0F, 1F);
            if (ta <= 0.01F && t > 1F) toast = null;
            else {
                float tw = GlassWidgets.strW(toast) + 28F;
                float tx0 = cxs() - tw / 2F, ty0 = y0() + 12F;
                GlassWidgets.panel(g, tx0, ty0, tx0 + tw, ty0 + 22F, ta, 11F, 0.35F);
                GlassFont.draw(g, toast, tx0 + 14F, ty0 + 11F - fh / 2F, 0xFFFFFF, ta, false);
            }
        }
    }

    /** 2D／3D 按鈕的字和往下的箭頭（選單長出來時由選單的形變來畫）。 */
    private void paintCapLabel(GuiGraphicsExtractor g, float cx, float cy, float k, float a) {
        String label = VIEW.is3d ? "立體 3D" : "平面 2D";
        float fh = GlassWidgets.fontH();
        float tw = GlassWidgets.strW(label);
        g.pose().pushMatrix();
        try {
            g.pose().translate(cx, cy);
            g.pose().scale(k, k);
            GlassFont.draw(g, label, -tw / 2F - 6F, -fh / 2F, 0xFFFFFF, a, false);
            float cw = 7F, chh = 4.5F, ax = tw / 2F + 2F;
            com.seagull.liquidglass.client.render.SfIcons.drawGlyph(g, "chevron.down", ax, -chh / 2F, ax + cw, chh / 2F,
                    Math.round(a * 200F) << 24 | 0xFFFFFF);
        } finally {
            g.pose().popMatrix();
        }
    }

    private void showToast(String s) {
        toast = s;
        toastAt = System.nanoTime();
    }

    // ================================================================================================ 選單

    private void openViewMenu() {
        MinimapModule m = MinimapModule.get();
        String[] labels = {
                "平面 2D",
                "立體 3D",
                "回到自己",
                (VIEW.grid ? "✓ " : "") + "區塊格線",
                (m != null && m.waypointsOnMap.boolValue ? "✓ " : "") + "顯示路徑點",
                "路徑點列表…" };
        viewMenu = new PullDownMenu(labels, VIEW.is3d ? 1 : 0, i -> {
            switch (i) {
                case 0 -> setView(false);
                case 1 -> setView(true);
                case 2 -> recenter();
                case 3 -> toggleGrid();
                case 4 -> { if (m != null) { m.waypointsOnMap.boolValue = !m.waypointsOnMap.boolValue; dev.s1mp1e.client.S1mp1eConfig.save(); } }
                case 5 -> Minecraft.getInstance().gui.setScreen(new WaypointScreen(this, null));
                default -> {}
            }
        }, capX0, capY0, capX1, capY1, this::paintCapLabel, width, height);
    }

    private void setView(boolean is3d) {
        VIEW.is3d = is3d;
        MinimapModule m = MinimapModule.get();
        if (m != null) {
            m.worldMapView.modeValue = is3d ? MinimapModule.VIEW_3D : MinimapModule.VIEW_2D;
            dev.s1mp1e.client.S1mp1eConfig.save();
        }
        velX = velZ = 0;
        zoomAnchored = false;
        if (is3d) {
            // 3D 的距離接著 2D 的縮放（看到差不多大的範圍）
            double span = (y1() - y0()) / VIEW.ppb;
            tLogDist = Math.log(dev.s1mp1e.client.Clamps.clamp(span * 0.5 / Math.tan(Math.toRadians(21.0)), MIN_DIST, MAX_DIST));
        } else {
            double span = 2.0 * VIEW.dist * Math.tan(Math.toRadians(21.0));
            targetLogPpb = logPpb = Math.log(dev.s1mp1e.client.Clamps.clamp((y1() - y0()) / span, MIN_PPB, MAX_PPB));
        }
    }

    private void toggleGrid() {
        VIEW.grid = !VIEW.grid;
        MinimapModule m = MinimapModule.get();
        if (m != null) { m.chunkGrid.boolValue = VIEW.grid; dev.s1mp1e.client.S1mp1eConfig.save(); }
    }

    /** 右鍵選單：在游標那一點（點在路徑點上時多「編輯」「刪除」）。 */
    private void openContextMenu(double mx, double my) {
        if (cursor == null) return;
        ctxWorld = cursor.clone();
        ctxWaypoint = waypointNear(mx, my);
        LocalPlayer p = Minecraft.getInstance().player;
        int x = Mth.floor(ctxWorld[0]), z = Mth.floor(ctxWorld[2]);
        int y = Double.isNaN(ctxWorld[1]) ? (p != null ? p.getBlockY() : 64) : (int) Math.round(ctxWorld[1]);
        java.util.List<String> labels = new java.util.ArrayList<>();
        java.util.List<Runnable> acts = new java.util.ArrayList<>();
        Waypoint w = ctxWaypoint;
        if (w != null) {
            labels.add("編輯「" + w.name + "」…");
            acts.add(() -> Minecraft.getInstance().gui.setScreen(new WaypointScreen(this, w)));
            if (w.kind != Waypoint.Kind.HOME) {
                labels.add("把「" + w.name + "」設為家");
                acts.add(() -> { Waypoints.makeHome(w); showToast("已設為家"); });
            }
            labels.add("刪除「" + w.name + "」");
            acts.add(() -> { Waypoints.remove(w); showToast("已刪除"); });
        }
        labels.add("在這裡新增路徑點");
        acts.add(() -> {
            int n = 1;
            for (Waypoint o : Waypoints.here()) if (o.kind == Waypoint.Kind.NORMAL) n++;
            Waypoint nw = Waypoints.add("路徑點 " + n, x, y, z, Waypoint.Kind.NORMAL);
            if (nw != null) Minecraft.getInstance().gui.setScreen(new WaypointScreen(this, nw));
        });
        labels.add("把這裡設為家");
        acts.add(() -> { Waypoints.setHome(x, y, z); showToast("已把這裡設為家"); });
        labels.add("在這裡放臨時點");
        acts.add(() -> { Waypoints.addTempAt(x, y, z); showToast("已放臨時點"); });
        labels.add("複製座標");
        acts.add(() -> {
            Minecraft.getInstance().keyboardHandler.setClipboard(x + " " + y + " " + z);
            showToast("已複製 " + x + " " + y + " " + z);
        });
        labels.add("匯出地圖 PNG");
        acts.add(this::exportPng);
        ctxActions = acts.toArray(new Runnable[0]);
        float fx = (float) mx, fy = (float) my;
        ctxMenu = new PullDownMenu(labels.toArray(new String[0]), -1, i -> {
            if (i >= 0 && i < ctxActions.length) ctxActions[i].run();
        }, fx, fy, fx + 1F, fy + 1F, null, width, height);
    }

    /** 游標附近（8 GUI px 內）的路徑點。 */
    private Waypoint waypointNear(double mx, double my) {
        Waypoint best = null;
        double bestD = 8.0 * 8.0;
        for (Waypoint w : Waypoints.here()) {
            if (!w.visible) continue;
            float[] s = MinimapHud.worldToScreen(w.x + 0.5, VIEW.is3d ? w.y + 3.0 : w.y, w.z + 0.5);
            double d = (s[0] - mx) * (s[0] - mx) + (s[1] - my) * (s[1] - my);
            if (d < bestD) { bestD = d; best = w; }
        }
        return best;
    }

    /** 把畫面看得到的範圍（探索過的部分）存成 PNG，放在截圖資料夾。 */
    private void exportPng() {
        Minecraft mc = Minecraft.getInstance();
        try {
            double span = VIEW.is3d ? 2.0 * VIEW.dist * Math.tan(Math.toRadians(21.0)) * (x1() - x0()) / (y1() - y0())
                                    : (x1() - x0()) / VIEW.ppb;
            double spanZ = VIEW.is3d ? 2.0 * VIEW.dist * Math.tan(Math.toRadians(21.0)) : (y1() - y0()) / VIEW.ppb;
            int step = 1;
            while (span / step > 4096 || spanZ / step > 4096) step *= 2;
            int w = Math.max(16, (int) (span / step)), h = Math.max(16, (int) (spanZ / step));
            int wx0 = Mth.floor(VIEW.centerX - span / 2), wz0 = Mth.floor(VIEW.centerZ - spanZ / 2);
            NativeImage img = new NativeImage(w, h, true);
            try {
                for (int j = 0; j < h; j++)
                    for (int i = 0; i < w; i++)
                        img.setPixelABGR(i, j, MinimapHud.colourAt(wx0 + i * step, wz0 + j * step));
                Path dir = mc.gameDirectory.toPath().resolve("screenshots");
                java.nio.file.Files.createDirectories(dir);
                Path file = dir.resolve("map_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH.mm.ss")) + ".png");
                img.writeToFile(file);
                showToast("已匯出 " + file.getFileName());
            } finally {
                img.close();
            }
        } catch (Throwable t) {
            showToast("匯出失敗：" + t.getClass().getSimpleName());
        }
    }

    // ================================================================================================ 輸入

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mx = event.x(), my = event.y();
        int button = dev.s1mp1e.client.KeyCodes.legacyButton(event.button());   // SDL：左 1、右 3 → 0、1
        if (ctxMenu != null && ctxMenu.visible() && !ctxMenu.closing()) return ctxMenu.mouseClicked(mx, my);
        if (viewMenu != null && viewMenu.visible() && !viewMenu.closing()) return viewMenu.mouseClicked(mx, my);
        if (mx >= capX0 && mx <= capX1 && my >= capY0 && my <= capY1 && button == 0) {
            openViewMenu();
            return true;
        }
        if (button == 0 && doubleClick && cursor != null) {
            flyTo(cursor[0], cursor[2]);
            return true;
        }
        dragBtn = button;
        dragLastX = dragStartX = mx;
        dragLastY = dragStartY = my;
        dragLastT = System.nanoTime();
        dragMoved = false;
        velX = velZ = 0;
        flying = false;
        return true;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (dragBtn < 0) return super.mouseDragged(event, dx, dy);
        double mx = event.x(), my = event.y();
        double ddx = mx - dragLastX, ddy = my - dragLastY;
        if (!dragMoved && Math.hypot(mx - dragStartX, my - dragStartY) > 3.0) dragMoved = true;
        long now = System.nanoTime();
        double sec = Math.max(1e-3, (now - dragLastT) / 1e9);
        if (VIEW.is3d && dragBtn == 0) {
            // 旋轉、傾斜
            tYaw += ddx * 0.0085;
            tPitch = dev.s1mp1e.client.Clamps.clamp(tPitch + ddy * 0.0065, Math.toRadians(22.0), Math.toRadians(89.0));
        } else if (VIEW.is3d) {
            // 平移：沿著地面，速度跟距離
            follow = false;
            double k = VIEW.dist * 2.0 * Math.tan(Math.toRadians(21.0)) / Math.max(1.0, (y1() - y0()));
            double fx = Math.sin(VIEW.yaw), fz = -Math.cos(VIEW.yaw);
            double sp = 1.0 / Math.max(0.35, Math.sin(VIEW.pitch));
            VIEW.centerX += (-ddx * -fz + ddy * fx * sp) * k;
            VIEW.centerZ += (-ddx * fx + ddy * fz * sp) * k;
        } else {
            follow = false;
            zoomAnchored = false;
            double bx = -ddx / VIEW.ppb, bz = -ddy / VIEW.ppb;
            VIEW.centerX += bx;
            VIEW.centerZ += bz;
            // 慣性：最近一小段的速度（平滑）
            velX = velX * 0.5 + bx / sec * 0.5;
            velZ = velZ * 0.5 + bz / sec * 0.5;
        }
        dragLastX = mx;
        dragLastY = my;
        dragLastT = now;
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (dragBtn == dev.s1mp1e.client.KeyCodes.legacyButton(event.button())) {
            if (dragBtn == 1 && !dragMoved) openContextMenu(event.x(), event.y());
            // 放開前停了一下：不要慣性
            if (System.nanoTime() - dragLastT > 60_000_000L) velX = velZ = 0;
            dragBtn = -1;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double scrollX, double scrollY) {
        if (ctxMenu != null || viewMenu != null) return true;
        boolean fine = down(InputConstants.KEY_LCONTROL) || down(InputConstants.KEY_RCONTROL);
        if (VIEW.is3d) {
            double old = Math.exp(tLogDist);
            tLogDist = dev.s1mp1e.client.Clamps.clamp(tLogDist - scrollY * (fine ? 0.05 : 0.18), Math.log(MIN_DIST), Math.log(MAX_DIST));
            double now = Math.exp(tLogDist);
            // 往游標那一點推近：中心朝它移動同樣的比例
            if (cursor != null) {
                follow = false;
                double k = 1.0 - now / old;
                VIEW.centerX += (cursor[0] - VIEW.centerX) * k;
                VIEW.centerZ += (cursor[2] - VIEW.centerZ) * k;
            }
        } else {
            if (cursor != null) {
                follow = follow && Math.hypot(mx - cxs(), my - cys()) < 2.0;
                zoomAnchored = true;
                anchorWX = cursor[0];
                anchorWZ = cursor[2];
                anchorSX = mx;
                anchorSY = my;
            }
            targetLogPpb = dev.s1mp1e.client.Clamps.clamp(targetLogPpb + scrollY * (fine ? 0.06 : 0.25), Math.log(MIN_PPB), Math.log(MAX_PPB));
        }
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int k = event.key();
        if (ctxMenu != null && ctxMenu.visible() && event.isEscape()) { ctxMenu.close(); return true; }
        if (viewMenu != null && viewMenu.visible() && event.isEscape()) { viewMenu.close(); return true; }
        MinimapModule m = MinimapModule.get();
        if (m != null && m.fullscreenKey.intValue > 0 && k == m.fullscreenKey.intValue) { onClose(); return true; }
        if (k == InputConstants.KEY_H || k == InputConstants.KEY_HOME || k == InputConstants.KEY_C) { recenter(); return true; }
        if (k == InputConstants.KEY_N && VIEW.is3d) { tYaw = Math.round(tYaw / (2 * Math.PI)) * 2 * Math.PI; return true; }
        if (k == InputConstants.KEY_G) { toggleGrid(); return true; }
        if (k == InputConstants.KEY_EQUALS || k == InputConstants.KEY_ADD) { zoomStep(1); return true; }
        if (k == InputConstants.KEY_MINUS) { zoomStep(-1); return true; }
        return super.keyPressed(event);   // Esc closes through onClose
    }

    private void zoomStep(int dir) {
        if (VIEW.is3d) tLogDist = dev.s1mp1e.client.Clamps.clamp(tLogDist - dir * 0.35, Math.log(MIN_DIST), Math.log(MAX_DIST));
        else { zoomAnchored = false; targetLogPpb = dev.s1mp1e.client.Clamps.clamp(targetLogPpb + dir * 0.4, Math.log(MIN_PPB), Math.log(MAX_PPB)); }
    }

    /** 回到自己（平滑飛回，之後跟著玩家）。 */
    private void recenter() {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p == null) return;
        flyTo(p.getX(), p.getZ());
        follow = true;
    }

    private void flyTo(double x, double z) {
        flyFromX = VIEW.centerX;
        flyFromZ = VIEW.centerZ;
        flyToX = x;
        flyToZ = z;
        flyStart = System.nanoTime();
        flying = true;
        velX = velZ = 0;
        zoomAnchored = false;
        follow = false;
    }

    @Override
    public void onClose() {
        if (closingAt != 0L) return;
        logPpb = targetLogPpb;
        closingAt = System.nanoTime();
    }

    @Override
    public void removed() {
        dev.s1mp1e.client.minimap.MinimapHud.closeWorldMap();
        super.removed();
    }

    // ---- 測試（DevShot）----
    /** DevShot：真實滑鼠事件的路徑（SDL 的左鍵 1、右鍵 3）。 */
    public void devClick(int sdlButton, double x, double y) {
        net.minecraft.client.input.MouseButtonEvent e = new net.minecraft.client.input.MouseButtonEvent(x, y,
                new net.minecraft.client.input.MouseButtonInfo(sdlButton, 0));
        mouseClicked(e, false);
        mouseReleased(e);
    }

    /** DevShot：按住某鍵拖曳 (dx, dy)。 */
    public void devDrag(int sdlButton, double x, double y, double dx, double dy) {
        net.minecraft.client.input.MouseButtonEvent e = new net.minecraft.client.input.MouseButtonEvent(x, y,
                new net.minecraft.client.input.MouseButtonInfo(sdlButton, 0));
        mouseClicked(e, false);
        net.minecraft.client.input.MouseButtonEvent moved = new net.minecraft.client.input.MouseButtonEvent(x + dx, y + dy,
                new net.minecraft.client.input.MouseButtonInfo(sdlButton, 0));
        mouseDragged(moved, dx, dy);
        net.minecraft.client.input.MouseButtonEvent up = new net.minecraft.client.input.MouseButtonEvent(x + dx, y + dy,
                new net.minecraft.client.input.MouseButtonInfo(sdlButton, 0));
        mouseReleased(up);
    }

    public double[] devCapsuleCenter() { return new double[] {(capX0 + capX1) / 2.0, (capY0 + capY1) / 2.0}; }
    public double[] devViewRow(int i) { return viewMenu == null ? null : viewMenu.rowCenter(i); }
    public boolean devViewMenuOpen() { return viewMenu != null && viewMenu.visible(); }
    public boolean devCtxOpen() { return ctxMenu != null && ctxMenu.visible(); }
    public boolean devIs3d() { return VIEW.is3d; }
    public double devYaw() { return tYaw; }
    public double devPitch() { return tPitch; }

    public static void devView(boolean is3d, double yawDeg, double pitchDeg, double dist) {
        VIEW.is3d = is3d;
        tYaw = VIEW.yaw = Math.toRadians(yawDeg);
        tPitch = VIEW.pitch = Math.toRadians(pitchDeg);
        tLogDist = Math.log(dist);
        VIEW.dist = dist;
    }

    public void devContextMenu() {
        openContextMenu(cxs() + 30, cys() + 20);
    }

    public void devViewMenu() {
        openViewMenu();
    }
}
