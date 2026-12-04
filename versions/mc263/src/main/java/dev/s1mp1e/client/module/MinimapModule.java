package dev.s1mp1e.client.module;

import dev.s1mp1e.client.HudBounds;
import dev.s1mp1e.client.HudRenderer;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.S1mp1eHudCtx;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.minimap.MinimapHud;
import net.minecraft.client.Minecraft;

/**
 * Glass minimap (docs/MINIMAP_SPEC.md). The module only owns the settings and the HUD-editor bounds; the data layer is
 * {@code minimap.MinimapData} and the drawing {@link MinimapHud}.
 *
 * <p>Fair-play scope (see the spec): terrain the client already has, the player's own marker everywhere; other players
 * and the Tab radar (mobs, items) only in a world this client hosts. No caves, no ceiling dimensions.
 */
public final class MinimapModule extends Module implements HudBounds, HudRenderer {

    public static final String ROUND = "Round", SQUARE = "Rounded square";
    public static final String FOLLOW = "Follow facing", NORTH_UP = "North up";
    public static final String CLOSE = "Close", MEDIUM = "Medium", FAR = "Far";
    /** 縮放的每一段（近 → 遠）：快捷鍵一次走一段，平滑過渡。舊設定檔的 Close / Medium / Far 照樣有效。 */
    public static final String CLOSEST = "Closest", CLOSER = "Closer", FARTHER = "Farther", FARTHEST = "Farthest";
    public static final String[] ZOOMS = { CLOSEST, CLOSER, CLOSE, MEDIUM, FAR, FARTHER, FARTHEST };
    private static final double[] ZOOM_PPB = { 4.0, 3.0, 2.0, 1.0, 0.5, 0.35, 0.25 };

    /** 這一段縮放的每格像素數。 */
    public static double ppbOf(String zoom) {
        for (int i = 0; i < ZOOMS.length; i++) if (ZOOMS[i].equals(zoom)) return ZOOM_PPB[i];
        return 1.0;
    }
    public static final String APPLE = "Apple", CLASSIC = "Classic";

    public static final String VIEW_3D = "3D", VIEW_2D = "2D";
    // 3D：地形畫成傾斜的方塊柱模型（minimap.Minimap3D）；在屋頂／地底下自動壓平成 2D
    public final Setting view        = add(Setting.mode("Map view", VIEW_3D, VIEW_3D, VIEW_2D));
    // 全螢幕地圖（M）的 2D／3D：地圖左上角的選單切換，存在這裡（下次打開照舊）
    public final Setting worldMapView = add(Setting.mode("World map view", VIEW_3D, VIEW_3D, VIEW_2D));
    public final Setting tilt        = add(Setting.number("Tilt", 52.0D, 30.0D, 80.0D));
    public final Setting shape       = add(Setting.mode("Shape", ROUND, ROUND, SQUARE));
    public final Setting orientation = add(Setting.mode("Orientation", FOLLOW, FOLLOW, NORTH_UP));
    public final Setting zoom        = add(Setting.mode("Zoom", MEDIUM, ZOOMS));
    public final Setting size        = add(Setting.integer("Size", 96, 64, 160));
    // Apple: the clean Apple-Maps palette with smooth hill shading. Classic: the vanilla map item (Soft colours applies to it).
    public final Setting style       = add(Setting.mode("Map style", APPLE, APPLE, CLASSIC));
    public final Setting soft        = add(Setting.bool("Soft colours", true));
    public final Setting bezel       = add(Setting.number("Bezel opacity", 0.85D, 0.20D, 1.00D));
    public final Setting players     = add(Setting.bool("Show players", true));
    public final Setting names       = add(Setting.bool("Player names", false));
    public final Setting radar       = add(Setting.bool("Tab radar", true));
    // 小地圖下方的資訊、外框上的四方位、區塊格線
    public final Setting showCoords  = add(Setting.bool("Show coordinates", true));
    public final Setting showBiome   = add(Setting.bool("Show biome", true));
    public final Setting showFacing  = add(Setting.bool("Show facing", true));
    public final Setting cardinals   = add(Setting.bool("Cardinal letters", true));
    public final Setting chunkGrid   = add(Setting.bool("Chunk grid", false));
    // M opens the full-screen map (gui.MinimapScreen); SDL scancode on 26.3 (16 = M), 0 = off
    public final Setting fullscreenKey = add(Setting.key("Fullscreen key", 16));
    // 遊戲中的快捷鍵（SDL 掃描碼，0 = 不用）：= 放大、- 縮小、按住 Z 暫時放大到畫面中間、G 區塊格線
    public final Setting zoomInKey   = add(Setting.key("Zoom in key", 46));
    public final Setting zoomOutKey  = add(Setting.key("Zoom out key", 45));
    public final Setting enlargeKey  = add(Setting.key("Enlarge key", 29));
    public final Setting gridKey     = add(Setting.key("Chunk grid key", 10));
    // 路徑點（waypoint.Waypoints）：地圖上、遊戲畫面裡顯示；B 新增（開管理畫面改名）、N 快速臨時點、U 管理畫面
    public final Setting waypointsOnMap   = add(Setting.bool("Waypoints on map", true));
    public final Setting waypointsInWorld = add(Setting.bool("In-world waypoints", true));
    public final Setting newWaypointKey   = add(Setting.key("New waypoint key", 5));
    public final Setting tempWaypointKey  = add(Setting.key("Temporary waypoint key", 17));
    public final Setting waypointsKey     = add(Setting.key("Waypoints key", 24));
    // Default X past any screen width: the HUD clamps it to the right edge, so the map starts top-right everywhere.
    public final Setting posX        = add(Setting.integer("X", 4000, 0, 4000));
    public final Setting posY        = add(Setting.integer("Y", 4, 0, 4000));

    private static MinimapModule instance;
    private long disabledSince;

    public MinimapModule() { super("Minimap", "HUD"); instance = this; }

    public static MinimapModule get() { return instance; }

    @Override public void onEnable() { disabledSince = 0L; }

    @Override public void onDisable() { disabledSince = System.nanoTime(); }

    /** Client tick: free the texture once the switch-off fade is over, or when the world is gone. */
    public static void tick() {
        MinimapModule m = instance;
        if (m == null) return;
        dev.s1mp1e.client.waypoint.Waypoints.tick(Minecraft.getInstance());   // 換世界載入、死亡點、走到的臨時點
        dev.s1mp1e.client.minimap.MapStore.tick(Minecraft.getInstance());     // 離開世界時把探索過的地圖存好
        boolean off = !m.enabled && m.disabledSince != 0L && System.nanoTime() - m.disabledSince > 1_000_000_000L;
        pollFullscreen(Minecraft.getInstance(), m);
        pollKeys(Minecraft.getInstance(), m);
        if (off || Minecraft.getInstance().level == null) MinimapHud.release();
    }

    /** 按住放大鍵中（MinimapHud 讀它，平滑放大到畫面中間）。 */
    public static boolean enlargeHeld;
    /** 測試用（DevShot）：當作放大鍵一直按著。 */
    public static boolean devEnlarge;
    private static boolean inWas, outWas, gridWas, newWpWas, tempWas, listWas;

    /**
     * 小地圖的快捷鍵，每個遊戲刻看一次（沒開畫面、視窗在前景時才動作）：縮放一次走一段（存起來，下次開還是這一段），
     * 放大鍵按住才放大，格線鍵切換一次；路徑點：新增（開管理畫面改名字）、快速臨時點、管理畫面。
     * 「按下」是看實際的按鍵狀態（畫面開著也追蹤），所以在畫面裡按住、關掉畫面時不會又觸發一次。
     */
    private static void pollKeys(Minecraft mc, MinimapModule m) {
        boolean active = m.enabled && mc.isWindowActive() && mc.player != null;
        boolean live = active && mc.gui.screen() == null;
        boolean in = active && down(m.zoomInKey), out = active && down(m.zoomOutKey), grid = active && down(m.gridKey);
        boolean newWp = active && down(m.newWaypointKey), temp = active && down(m.tempWaypointKey), list = active && down(m.waypointsKey);
        enlargeHeld = live && down(m.enlargeKey) || devEnlarge && m.enabled;
        if (live && in && !inWas) stepZoom(m, -1);
        if (live && out && !outWas) stepZoom(m, 1);
        if (live && grid && !gridWas) {
            m.chunkGrid.boolValue = !m.chunkGrid.boolValue;
            dev.s1mp1e.client.S1mp1eConfig.save();
        }
        if (live && newWp && !newWpWas) {
            dev.s1mp1e.client.waypoint.Waypoint w = dev.s1mp1e.client.waypoint.Waypoints.addHere(mc);
            if (w != null) mc.gui.setScreen(new dev.s1mp1e.client.gui.WaypointScreen(null, w));
        }
        if (live && temp && !tempWas) dev.s1mp1e.client.waypoint.Waypoints.addTemp(mc);
        if (live && list && !listWas) mc.gui.setScreen(new dev.s1mp1e.client.gui.WaypointScreen(null, null));
        inWas = in;
        outWas = out;
        gridWas = grid;
        newWpWas = newWp;
        tempWas = temp;
        listWas = list;
    }

    private static boolean down(Setting key) {
        int k = key.intValue;
        return k > 0 && com.mojang.blaze3d.platform.InputConstants.isKeyDown(k);
    }

    /** 往近（-1）或往遠（+1）一段。 */
    public static void stepZoom(MinimapModule m, int dir) {
        int i = 0;
        for (int j = 0; j < ZOOMS.length; j++) if (ZOOMS[j].equals(m.zoom.modeValue)) i = j;
        int k = Math.max(0, Math.min(ZOOMS.length - 1, i + dir));
        if (k == i) return;
        m.zoom.modeValue = ZOOMS[k];
        dev.s1mp1e.client.S1mp1eConfig.save();
    }

    private static boolean fullWasDown, fullArmed;

    /**
     * Full-screen map key edge, polled every client tick: opens the map in a world with no screen open. Armed only after
     * the key has been released, so the press that closed the map (or typed an M into chat) does not reopen it.
     */
    private static void pollFullscreen(Minecraft mc, MinimapModule m) {
        int k = m.fullscreenKey.intValue;
        boolean down = k > 0 && m.enabled && mc.isWindowActive() && com.mojang.blaze3d.platform.InputConstants.isKeyDown(k);
        if (!down) fullArmed = true;
        if (fullArmed && down && !fullWasDown && mc.gui.screen() == null && mc.player != null && mc.level != null) {
            fullArmed = false;
            mc.gui.setScreen(new dev.s1mp1e.client.gui.MinimapScreen());
        }
        fullWasDown = down;
    }

    @Override
    public void renderHud(S1mp1eHudCtx c) {
        MinimapHud.render(this, c);
    }

    // ---- HudBounds (the HUD editor drags the clamped, on-screen position) ----
    public int hudX() { return MinimapHud.clampX(this); }
    public int hudY() { return MinimapHud.clampY(this); }
    public void hudSetPos(int x, int y) { posX.setInt(x); posY.setInt(y); }
    public int hudW() { return size.intValue; }
    public int hudH() { return size.intValue; }
    public void hudResetPos() { posX.reset(); posY.reset(); }
    public String hudLabel() { return name; }
}
