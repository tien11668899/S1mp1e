package dev.s1mp1e.client.minimap;

import com.seagull.liquidglass.client.mixin.GuiGraphicsExtractorAccessor;
import com.seagull.liquidglass.client.render.GlassCorners;
import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.GlassRing;
import dev.s1mp1e.client.S1mp1eHudCtx;
import dev.s1mp1e.client.hud.HudFade;
import dev.s1mp1e.client.hud.HudGlass;
import dev.s1mp1e.client.hud.HudText;
import dev.s1mp1e.client.module.MinimapModule;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrays;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.client.renderer.state.gui.GuiRenderState;

/**
 * Draws the glass minimap (docs/MINIMAP_SPEC.md "繪製" / "外觀與互動"), once per frame from the HUD pass.
 *
 * <p>Submission order is the layer order: [square: glass panel] → map → Tab-radar dots → other players (glass bead,
 * then colour) → heading beam → own marker (glass bead, then white) → [round: glass ring] → "N" and names (text is
 * composited after all shapes). Every per-frame vertex list is a persistent {@link MinimapRenderState.Quads}; per frame
 * only the handful of render-state objects the GUI API needs are created, like every other HUD element.
 *
 * <p>Coordinates: world +x east, +z south. The world→screen rotation {@code theta} is 0 for north-up; in follow mode it
 * turns the player's facing to screen-up. Map texture coordinates are world xz / N, starting from the player's
 * position taken mod N, so they stay small (exact in float) wherever the player is.
 */
public final class MinimapHud {
    private MinimapHud() {}

    private static final int MODE_MAP = 0, MODE_LENS = 1, MODE_BEAM = 2, MODE_DOT = 3;
    private static final int[] PLAYER_COLOURS = {
            0xFF0A84FF, 0xFF30D158, 0xFFFF9F0A, 0xFFFF375F, 0xFFBF5AF2, 0xFF64D2FF, 0xFFFFD60A, 0xFF5E5CE6 };
    private static final int HOSTILE = 0xFFFF453A, PASSIVE = 0xFFFFD60A, ITEM = 0xFFF2F2F7;
    private static final int MAX_DOTS = 256;
    private static final long SCAN_INTERVAL = 100_000_000L;   // radar membership: 10 Hz (positions are per frame)
    private static final long DOT_FADE_IN = 150_000_000L;
    /** More than this many blocks above/below the player: marker drawn smaller and fainter ("not on my level"). */
    private static final double HEIGHT_CUE_DY = 8.0;
    /** Radar dots further than this vertically are not drawn at all (cave mobs under a surface player). */
    private static final double RADAR_HIDE_DY = 24.0;

    private static final MinimapRenderState.Quads mapQ = new MinimapRenderState.Quads(1);
    private static final MinimapRenderState.Quads dotQ = new MinimapRenderState.Quads(MAX_DOTS);
    private static final MinimapRenderState.Quads otherLensQ = new MinimapRenderState.Quads(8);
    private static final MinimapRenderState.Quads otherInnerQ = new MinimapRenderState.Quads(8);
    private static final MinimapRenderState.Quads beamQ = new MinimapRenderState.Quads(1);
    private static final MinimapRenderState.Quads selfLensQ = new MinimapRenderState.Quads(1);
    private static final MinimapRenderState.Quads selfInnerQ = new MinimapRenderState.Quads(1);

    // frame state
    private static long lastFrame;
    private static double frameEma;
    private static double logPpb = Double.NaN;      // eased zoom, log(pixels per block)
    private static float beamAngle = Float.NaN;
    private static float tabAlpha;

    // per-frame geometry (render thread only)
    private static float cx, cy, mapHalf, ppb;
    private static double theta, cosT, sinT, baseX, baseZ;
    private static int texSize;
    private static float u, v;

    // ---- 3D（Minimap3D）：這一幀 HUD 是不是立體、它的相機，和「立體 ↔ 壓平」的緩動（1 = 立體）----
    private static final Minimap3D.Camera HUD_CAM = new Minimap3D.Camera();
    private static boolean use3d;
    private static Minimap3D.Camera cam3d;
    private static double k3d = Double.NaN;
    /** 按住放大鍵的緩動（0 = 角落，1 = 畫面中間的大地圖）。 */
    private static float enlargeK;

    /** 這一幀小地圖（含下方資訊列）在螢幕上占的範圍：遊戲畫面裡的路徑點名牌不畫在它上面。 */
    private static float hudX0, hudY0, hudX1, hudY1;
    private static long hudAt;

    /** 這個矩形和小地圖（最近 0.1 秒內畫過的）重疊嗎。 */
    public static boolean overlapsHud(float x0, float y0, float x1, float y1) {
        if (System.nanoTime() - hudAt > 100_000_000L) return false;
        return x1 > hudX0 && x0 < hudX1 && y1 > hudY0 && y0 < hudY1;
    }
    /** 2D 的標記位置以這一點為中心（HUD = 玩家；全螢幕 = 畫面中心）。 */
    private static double viewCX, viewCZ;

    // radar membership (10 Hz)
    private static final Entity[] radar = new Entity[MAX_DOTS];
    private static final byte[] radarKind = new byte[MAX_DOTS];
    private static int radarCount;
    private static final Entity[] scanBuf = new Entity[1024];
    private static final double[] scanDist = new double[1024];
    private static final byte[] scanKind = new byte[1024];
    private static final int[] scanIdx = new int[1024];
    private static Int2LongOpenHashMap seen = new Int2LongOpenHashMap();
    private static Int2LongOpenHashMap seenNext = new Int2LongOpenHashMap();
    private static long lastScan;

    /** Free the texture and forget radar state. */
    public static void release() {
        MinimapData.release();
        Minimap3D.release();
        k3d = Double.NaN;
        java.util.Arrays.fill(radar, null);
        radarCount = 0;
        seen.clear();
        logPpb = Double.NaN;
        beamAngle = Float.NaN;
    }

    public static int clampX(MinimapModule m) {
        int w = Minecraft.getInstance().getWindow().getGuiScaledWidth();
        return Math.max(0, Math.min(m.posX.intValue, w - m.size.intValue));
    }

    public static int clampY(MinimapModule m) {
        int h = Minecraft.getInstance().getWindow().getGuiScaledHeight();
        return Math.max(0, Math.min(m.posY.intValue, h - m.size.intValue));
    }

    // ------------------------------------------------------------------------------------------------ frame

    public static void render(MinimapModule m, S1mp1eHudCtx c) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        ClientLevel level = mc.level;
        if (p == null || level == null) return;
        GuiGraphicsExtractor g = c.g();
        float fade = HudFade.alpha;

        long now = System.nanoTime();
        double dt = lastFrame == 0L ? 1.0 / 60.0 : Math.min(0.25, (now - lastFrame) / 1e9);
        long frameNs = lastFrame == 0L ? 0L : now - lastFrame;
        lastFrame = now;

        // 按住放大鍵：從角落平滑長大到畫面中間（iOS 的 0.35 s 彈簧感：指數趨近，放開一樣平滑縮回）
        enlargeK += ((MinimapModule.enlargeHeld ? 1.0F : 0.0F) - enlargeK) * (float) (1.0 - Math.exp(-dt * 11.0));
        if (Math.abs(enlargeK - (MinimapModule.enlargeHeld ? 1F : 0F)) < 0.002F) enlargeK = MinimapModule.enlargeHeld ? 1F : 0F;
        float big = enlargeK * enlargeK * (3F - 2F * enlargeK);
        int gw = mc.getWindow().getGuiScaledWidth(), gh = mc.getWindow().getGuiScaledHeight();
        float size0 = m.size.intValue, size1 = Math.max(size0, Math.round(Math.min(gw, gh) * 0.66F));
        int size = Math.round(Mth.lerp(big, size0, size1));
        float r = size * 0.5F;
        cx = Mth.lerp(big, clampX(m) + size0 * 0.5F, gw * 0.5F);
        cy = Mth.lerp(big, clampY(m) + size0 * 0.5F, gh * 0.5F);
        float x0 = cx - r, y0 = cy - r;
        hudX0 = x0 - 2F;
        hudY0 = y0 - 2F;
        hudX1 = cx + r + 2F;
        hudY1 = cy + r + 2F;
        hudAt = System.nanoTime();
        boolean square = MinimapModule.SQUARE.equals(m.shape.modeValue);
        float bezelT = Math.max(3.0F, size * 0.045F);
        float bezelA = (float) m.bezel.doubleValue;

        if (!(GlassPipeline.ensureReady() && GlassPipeline.minimapUsable())) {
            placeholder(g, c.font(), m, x0, y0, size, square, bezelT, bezelA, "小地圖需要", "OpenGL 圖形");
            return;
        }
        if (level.dimensionType().hasCeiling()) {
            MinimapData.release();
            placeholder(g, c.font(), m, x0, y0, size, square, bezelT, bezelA, "這個維度", "不顯示地圖");
            return;
        }
        if (!MinimapData.ensure(mc)) return;

        // ---- data: adaptive per-frame budget (spec §7.3) ----
        if (frameNs > 0) frameEma = frameEma == 0 ? frameNs : frameEma * 0.95 + frameNs * 0.05;
        long budget = mc.isPaused() ? 1_000_000L : (frameNs > frameEma * 1.25 ? 100_000L : 250_000L);
        long procT0 = System.nanoTime();
        MinimapData.process(mc, budget);
        long procNs = System.nanoTime() - procT0;
        texSize = MinimapData.size();

        // ---- view ----
        float pt = c.delta().getGameTimeDeltaPartialTick(true);
        double px = Mth.lerp(pt, p.xo, p.getX()), pz = Mth.lerp(pt, p.zo, p.getZ()), py = Mth.lerp(pt, p.yo, p.getY());
        float yaw = Mth.rotLerp(pt, p.yRotO, p.getYRot());
        double fx = -Math.sin(Math.toRadians(yaw)), fz = Math.cos(Math.toRadians(yaw));
        boolean follow = MinimapModule.FOLLOW.equals(m.orientation.modeValue);
        theta = follow ? -Math.PI / 2 - Math.atan2(fz, fx) : 0.0;
        cosT = Math.cos(theta);
        sinT = Math.sin(theta);

        double targetPpb = MinimapModule.ppbOf(m.zoom.modeValue);
        double targetLog = Math.log(targetPpb);
        logPpb = Double.isNaN(logPpb) ? targetLog : logPpb + (targetLog - logPpb) * (1.0 - Math.exp(-dt * 12.0));
        if (Math.abs(logPpb - targetLog) < 1e-4) logPpb = targetLog;
        ppb = (float) Math.exp(logPpb);

        baseX = Math.floorMod((long) Math.floor(px), (long) texSize) + (px - Math.floor(px));
        baseZ = Math.floorMod((long) Math.floor(pz), (long) texSize) + (pz - Math.floor(pz));
        mapHalf = square ? r - bezelT : r - bezelT + 0.75F;
        viewCX = px;
        viewCZ = pz;
        float markerD = 9.0F * dev.s1mp1e.client.Clamps.clamp(size / 96.0F, 0.8F, 1.25F);
        float markerR = markerD * 0.5F;

        GuiRenderState rs = ((GuiGraphicsExtractorAccessor) g).liquidglass$guiRenderState();
        TextureSetup ts = TextureSetup.singleTexture(MinimapData.view(), MinimapData.sampler());
        // the Apple palette is already soft: the lift toward white is for the vanilla colours only
        int soft = m.soft.boolValue && !MinimapModule.APPLE.equals(m.style.modeValue) ? 2 : 0;

        // ---- 3D：相機對準玩家腳下，從面向（北方朝上時從南邊）往下傾；在屋頂／地底下時平滑壓平成正上方往下看 ----
        use3d = MinimapModule.VIEW_3D.equals(m.view.modeValue) && GlassPipeline.minimapUsable() && LandRenderer.usable()
                && MinimapData.view() != null;
        MapTarget hudImage = null;
        if (use3d) {
            int surface = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    Mth.floor(px), Mth.floor(pz));
            boolean under = py < surface - 1.5;
            double want = under ? 0.0 : 1.0;
            k3d = Double.isNaN(k3d) ? want : k3d + (want - k3d) * (1.0 - Math.exp(-dt * 6.0));
            if (Math.abs(k3d - want) < 1e-3) k3d = want;
            Minimap3D.Camera cam = HUD_CAM;
            // 錨點對齊 512（區塊格線才對得齊），相機相對它
            long abx = Math.floorDiv((long) Math.floor(px), 512L) * 512L, abz = Math.floorDiv((long) Math.floor(pz), 512L) * 512L;
            cam.anchor(abx, abz, 512);
            cam.tx = px - abx;
            cam.ty = py;
            cam.tz = pz - abz;
            double tilt = Math.toRadians(m.tilt.doubleValue);
            double ease = k3d * k3d * (3.0 - 2.0 * k3d);
            double pitch = tilt + (Math.PI / 2 - tilt) * (1.0 - ease);
            if (follow) cam.orient(fx, fz, pitch);
            else cam.orient(0.0, -1.0, pitch);
            cam.halfW = cam.halfH = mapHalf / ppb;
            cam.tanHalf = 0.0;
            cam.heightK = ease;
            cam.refY = Math.floor(py);
            cam3d = cam;
            cellB = 1.0;
            cellYs = 1.0;
            half3dX = half3dY = mapHalf;
            // 離屏：2 倍超取樣、最多每 8 毫秒畫一次（每秒 125 次夠順，不跟著 240 fps 燒）
            LandRenderer.View lv = LandRenderer.HUD;
            long nowNs = System.nanoTime();
            if (!lv.drawnOnce || nowNs - lv.drawnAt > 8_000_000L) {
                double gs = mc.getWindow().getGuiScale();
                int px3 = Math.max(16, Math.min(1024, (int) Math.round(mapHalf * 2.0 * gs * 2.0)));
                LandRenderer.Params lp = HUD_PARAMS;
                lp.pxPerBlock = ppb * gs * 2.0;
                lp.chunkGrid = m.chunkGrid.boolValue ? 0.35F : 0F;
                lp.bgR = 0.075F; lp.bgG = 0.08F; lp.bgB = 0.095F; lp.bgA = 0.55F;
                LandRenderer.draw(lv, cam, px3, px3, mc.gameRenderer.mainRenderTarget().getColorTexture().getFormat(), lp);
            }
            if (lv.drawnOnce && lv.target.colorView != null) hudImage = lv.target;
            else use3d = false;
        } else {
            k3d = Double.NaN;
        }

        // [square] glass panel first; the map covers all of it but the bezel band
        if (square) HudGlass.glassTile(g, Math.round(x0), Math.round(y0), Math.round(x0) + size, Math.round(y0) + size, bezelA);

        // ---- map ----
        int cornerCode = 0;
        if (square) {
            float corner = Math.max(1.5F, GlassCorners.HOTBAR_RADIUS - bezelT);   // concentric with the panel's corner
            cornerCode = Math.round(dev.s1mp1e.client.Clamps.clamp(corner / mapHalf, 0.0F, 1.0F) * 63.0F);
        }
        mapQ.reset();
        int a = alpha(fade);
        boolean grid = m.chunkGrid.boolValue;
        if (use3d) {
            quadImage(mapQ, -mapHalf, -mapHalf, mapHalf, mapHalf, cornerCode, square ? 1 : 0, a);
            rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), imageTexture(hudImage.colorView), g.pose(), mapQ));
        } else {
            int kMap = MODE_MAP * 8 + (square ? 1 : 0) + soft + (grid ? 4 : 0);
            mapVertex(-mapHalf, -mapHalf, 0, 0, cornerCode, kMap, a);
            mapVertex(-mapHalf, mapHalf, 0, 1, cornerCode, kMap, a);
            mapVertex(mapHalf, mapHalf, 1, 1, cornerCode, kMap, a);
            mapVertex(mapHalf, -mapHalf, 1, 0, cornerCode, kMap, a);
            rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), mapQ));
        }

        boolean ownWorld = mc.hasSingleplayerServer();
        float limit = mapHalf - markerR - 1.0F;

        // ---- Tab radar: mobs and items, own world only ----
        boolean wantRadar = ownWorld && m.radar.boolValue && mc.options.keyPlayerList.isDown();
        tabAlpha += ((wantRadar ? 1F : 0F) - tabAlpha) * (float) (1.0 - Math.exp(-dt * 10.0));
        if (tabAlpha < 0.01F && !wantRadar) tabAlpha = 0F;
        if (tabAlpha > 0F && ownWorld && m.radar.boolValue) {
            double radius = mapHalf * Math.sqrt(2.0) / ppb + 8.0;
            if (now - lastScan > SCAN_INTERVAL || radarCount == 0 && lastScan == 0L) { scan(level, p, px, pz, radius, now); lastScan = now; }
            dotQ.reset();
            for (int i = 0; i < radarCount; i++) {
                Entity e = radar[i];
                if (e == null || e.isRemoved()) continue;
                float[] s = screenOf(Mth.lerp(pt, e.xo, e.getX()), Mth.lerp(pt, e.yo, e.getY()), Mth.lerp(pt, e.zo, e.getZ()));
                float sx = s[0], sy = s[1];
                if (!inside(sx, sy, mapHalf - 2.5F, square)) continue;          // radar dots never pin to the edge
                double dy = Math.abs(Mth.lerp(pt, e.yo, e.getY()) - py);
                if (dy > RADAR_HIDE_DY) continue;                                   // moved off the level since the scan
                long first = seen.get(e.getId());
                float in = first == 0L ? 1F : dev.s1mp1e.client.Clamps.clamp((now - first) / (float) DOT_FADE_IN, 0F, 1F);
                byte kind = radarKind[i];
                boolean otherLevel = dy > HEIGHT_CUE_DY;                            // same cue as other players
                float dr = (kind == 2 ? 1.6F : 2.1F) * (otherLevel ? 0.8F : 1F);
                int colour = kind == 0 ? HOSTILE : kind == 1 ? PASSIVE : ITEM;
                dot(dotQ, cx + sx, cy + sy, dr + 0.6F, colour, tabAlpha * in * fade * (otherLevel ? 0.45F : 1F), false);
            }
            if (!dotQ.isEmpty()) rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), dotQ));
        } else if (radarCount > 0 && tabAlpha == 0F) {
            java.util.Arrays.fill(radar, 0, radarCount, null);
            radarCount = 0;
            lastScan = 0L;
        }

        // ---- 路徑點：2D 是圓點加一個字，3D 是插在地上的圖釘；地圖外的貼在外框內緣 ----
        if (m.waypointsOnMap.boolValue) waypointMarkers(g, rs, ts, c.font(), square, limit, limit, markerR, fade, false);

        // ---- other players, own world only ----
        int otherCount = 0;
        float[] namesX = NAME_X, namesY = NAME_Y;
        if (ownWorld && m.players.boolValue) {
            otherLensQ.reset();
            otherInnerQ.reset();
            List<AbstractClientPlayer> players = level.players();
            for (int i = 0; i < players.size() && otherCount < NAME_CAP; i++) {
                AbstractClientPlayer op = players.get(i);
                if (op == p || op.isRemoved() || op.isSpectator() && !p.isSpectator()) continue;
                float[] s = screenOf(Mth.lerp(pt, op.xo, op.getX()), Mth.lerp(pt, op.yo, op.getY()), Mth.lerp(pt, op.zo, op.getZ()));
                float sx = s[0], sy = s[1];
                boolean out = !inside(sx, sy, limit, square);
                if (out) { float[] cl = clampToEdge(sx, sy, limit, square); sx = cl[0]; sy = cl[1]; }
                float scale = out ? 0.8F : 1F;
                double dy = Mth.lerp(pt, op.yo, op.getY()) - py;
                boolean otherLevel = Math.abs(dy) > HEIGHT_CUE_DY;
                float innerR = 2.5F * dev.s1mp1e.client.Clamps.clamp(markerD / 9.0F, 0.8F, 1.25F) * scale * (otherLevel ? 0.8F : 1F);
                int colour = PLAYER_COLOURS[Math.floorMod(op.getUUID().hashCode(), PLAYER_COLOURS.length)];
                lens(otherLensQ, cx + sx, cy + sy, markerR * scale, soft, fade);
                dot(otherInnerQ, cx + sx, cy + sy, innerR + 0.5F, colour, fade * (otherLevel ? 0.65F : 1F), true);
                if (m.names.boolValue) {
                    NAME_P[otherCount] = op;
                    namesX[otherCount] = cx + sx;
                    namesY[otherCount] = cy + sy + markerR * scale + 1.5F;
                }
                otherCount++;
            }
            if (!otherLensQ.isEmpty()) {
                rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), otherLensQ));
                rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), otherInnerQ));
            }
        }

        // ---- heading beam (north-up only), then the own marker ----
        if (!follow) {
            float target = use3d ? (float) cam3d.screenAngle(fx, fz) : (float) Math.atan2(fx, -fz);
            if (Float.isNaN(beamAngle)) beamAngle = target;
            float diff = (float) Mth.wrapDegrees(Math.toDegrees(target - beamAngle));
            beamAngle += (float) Math.toRadians(diff) * (float) (1.0 - Math.exp(-dt * 20.0));
            float reach = markerR + markerD * 3.0F;
            float ca = (float) Math.cos(beamAngle), sa = (float) Math.sin(beamAngle);
            int k = MODE_BEAM * 8;
            int col = (Math.round(0.45F * fade * 255F) << 24) | 0xFFFFFF;
            beamQ.reset();
            beamVertex(-reach, -reach, ca, sa, 0, 0, k, col);
            beamVertex(-reach, reach, ca, sa, 0, 1, k, col);
            beamVertex(reach, reach, ca, sa, 1, 1, k, col);
            beamVertex(reach, -reach, ca, sa, 1, 0, k, col);
            rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), beamQ));
        } else {
            beamAngle = Float.NaN;
        }
        selfLensQ.reset();
        selfInnerQ.reset();
        lens(selfLensQ, cx, cy, markerR, soft, fade);
        dot(selfInnerQ, cx, cy, 2.5F * dev.s1mp1e.client.Clamps.clamp(markerD / 9.0F, 0.8F, 1.25F) + 0.5F, 0xFFFFFFFF, fade, false);
        rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), selfLensQ));
        rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), selfInnerQ));

        // [round] the glass ring goes over the map edge, hiding the seam
        if (!square) GlassRing.glass(g, cx, cy, r, bezelT, bezelA * fade, 0, 0.45F);

        // ---- 外框上的方位：N 有底色，E／S／W 是淡一點的小字（3D：世界的方向投影到螢幕上）----
        float onR = r - bezelT * 0.5F;
        if (m.cardinals.boolValue) {
            cardinal(g, c.font(), square, onR, 1.0, 0.0, "E", fade);
            cardinal(g, c.font(), square, onR, 0.0, 1.0, "S", fade);
            cardinal(g, c.font(), square, onR, -1.0, 0.0, "W", fade);
        }
        float[] nd = screenDir(0.0, -1.0);
        northLabel(g, c.font(), square, onR, nd[0], nd[1]);

        // ---- 小地圖下方：座標、生態域、面向（貼近螢幕底部時改到上方）----
        infoLines(g, c.font(), m, level, p, px, py, pz, yaw, r, gh, fade);

        // ---- names ----
        if (m.names.boolValue) {
            Font font = c.font();
            for (int i = 0; i < otherCount; i++) {
                Player op = NAME_P[i];
                if (op == null) continue;
                String name = op.getGameProfile().name();
                float sc = 0.6F;
                g.pose().pushMatrix();
                try {
                    g.pose().translate(namesX[i], namesY[i]);
                    g.pose().scale(sc, sc);
                    HudText.draw(g, name, -font.width(name) / 2F, 0, 0xFFFFFFFF, true);
                } finally {
                    g.pose().popMatrix();
                }
                NAME_P[i] = null;
            }
        }
        if (MinimapData.STATS) MinimapData.recordHud(System.nanoTime() - now - procNs);
    }

    // ------------------------------------------------------------------------------------------------ full screen

    private static final Minimap3D.Camera FULL_CAM = new Minimap3D.Camera();
    /** 2D 地圖貼圖座標的換算：一格貼圖 = uvCell 方塊（HUD 1；全螢幕縮遠時 2^lod）。 */
    private static double uvCell = 1.0;

    /** 2D：每像素幾格 → 用哪一層解析度（一格 = 1、2、4、8 方塊）。 */
    private static int lodForPpb(double ppb) {
        return ppb >= 0.5 ? 0 : ppb >= 0.25 ? 1 : ppb >= 0.125 ? 2 : 3;
    }

    /** 3D：相機多遠 → 用哪一層解析度。 */
    private static int lodForDist(double dist) {
        return dist <= 320 ? 0 : dist <= 720 ? 1 : dist <= 1600 ? 2 : 3;
    }

    /**
     * 全螢幕地圖（M，{@link dev.s1mp1e.client.gui.MinimapScreen}）：探索過的地方（{@link MapStore} → {@link MapView}），
     * 2D 北方朝上，或 3D（透視相機繞著畫面中心，和 HUD 的立體小地圖同一支著色器）。畫在玻璃面板 (x0, y0)–(x1, y1) 裡；
     * 自己（玻璃珠 + 朝向光束，拉開時貼在邊上）、路徑點（名稱寫在下面）、自己的世界裡其他玩家與雷達。
     *
     * @return 游標下的世界座標 {x, y, z}（y 是 NaN：那裡沒探索過；3D 時游標指到天空則整個 null），畫不了也是 null
     */
    public static double[] renderWorldMap(GuiGraphicsExtractor g, Font font, float x0, float y0, float x1, float y1,
                                          WorldView v, float fade, float pt, int mouseX, int mouseY) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        ClientLevel level = mc.level;
        MinimapModule m = MinimapModule.get();
        if (p == null || level == null || m == null) return null;
        float bezelA = (float) m.bezel.doubleValue;
        float bezelT = 6.0F;
        HudGlass.glassTile(g, Math.round(x0), Math.round(y0), Math.round(x1), Math.round(y1), bezelA * fade);
        cx = (x0 + x1) * 0.5F;
        cy = (y0 + y1) * 0.5F;
        float hx = (x1 - x0) * 0.5F - bezelT, hy = (y1 - y0) * 0.5F - bezelT;
        // 沒探索過的地方：深色、幾乎不透明的底（後面的遊戲畫面不會透出來）
        int bgA = Math.round(0.88F * 255F * dev.s1mp1e.client.Clamps.clamp(fade, 0F, 1F));
        HudGlass.roundRect(g, Math.round(cx - hx), Math.round(cy - hy), Math.round(cx + hx), Math.round(cy + hy),
                Math.max(2.0F, GlassCorners.HOTBAR_RADIUS * 2.0F - bezelT), (bgA << 24) | 0x0E0F13);
        wpLimX = hx;
        wpLimY = hy;
        if (!(GlassPipeline.ensureReady() && GlassPipeline.minimapUsable()) || level.dimensionType().hasCeiling()) {
            String msg = level.dimensionType().hasCeiling() ? "這個維度不顯示地圖" : "地圖需要 OpenGL 圖形";
            HudText.draw(g, msg, cx - font.width(msg) / 2F, cy - font.lineHeight / 2F, 0xE6FFFFFF, false);
            return null;
        }
        MapStore.ensureContext(mc);
        if (!MinimapData.ensure(mc)) return null;
        MinimapData.process(mc, 1_000_000L);   // 地圖開著世界還在跑：照樣算新區塊（也寫進存檔）
        if (!MapView.ensure()) return null;
        boolean want3d = v.is3d && GlassPipeline.minimapUsable() && LandRenderer.usable();
        MapView.update(want3d ? lodForDist(v.dist) : lodForPpb(v.ppb), v.centerX, v.centerZ, want3d ? 1_500_000L : 4_000_000L);
        int b = 1 << MapView.lod();
        texSize = MapView.N;
        v.lod = MapView.lod();

        long now = System.nanoTime();
        double px = Mth.lerp(pt, p.xo, p.getX()), pz = Mth.lerp(pt, p.zo, p.getZ()), py = Mth.lerp(pt, p.yo, p.getY());
        float yaw = Mth.rotLerp(pt, p.yRotO, p.getYRot());
        float fx = (float) -Math.sin(Math.toRadians(yaw)), fz = (float) Math.cos(Math.toRadians(yaw));

        GuiRenderState rs = ((GuiGraphicsExtractorAccessor) g).liquidglass$guiRenderState();
        TextureSetup ts = TextureSetup.singleTexture(MapView.colourView(), MinimapData.sampler());
        int soft = m.soft.boolValue && !MinimapModule.APPLE.equals(m.style.modeValue) ? 2 : 0;
        float corner = Math.max(2.0F, GlassCorners.HOTBAR_RADIUS * 2.0F - bezelT);
        int cornerCode = Math.round(dev.s1mp1e.client.Clamps.clamp(corner / Math.min(hx, hy), 0.0F, 1.0F) * 63.0F);
        int a = alpha(fade);
        mapQ.reset();
        mapHalf = Math.min(hx, hy);
        viewCX = v.centerX;
        viewCZ = v.centerZ;
        theta = 0.0;
        cosT = 1.0;
        sinT = 0.0;
        ppb = (float) v.ppb;
        uvCell = b;
        baseX = Math.floorMod((long) Math.floor(v.centerX / b), (long) texSize) + (v.centerX / b - Math.floor(v.centerX / b));
        baseZ = Math.floorMod((long) Math.floor(v.centerZ / b), (long) texSize) + (v.centerZ / b - Math.floor(v.centerZ / b));

        Minimap3D.Camera cam = FULL_CAM;
        MapTarget image3d = null;
        use3d = false;
        if (want3d) {
            use3d = true;
            long atx = Math.floorDiv((long) Math.floor(v.centerX), 512L) * 512L, atz = Math.floorDiv((long) Math.floor(v.centerZ), 512L) * 512L;
            cam.anchor(atx, atz, 512);
            cam.tx = v.centerX - atx;
            cam.ty = v.groundY;
            cam.tz = v.centerZ - atz;
            cam.orient(Math.sin(v.yaw), -Math.cos(v.yaw), v.pitch);
            cam.tanHalf = Math.tan(Math.toRadians(21.0));
            cam.camDist = v.dist;
            cam.aspect = hx / Math.max(1F, hy);
            cam.heightK = 1.0;
            cam.yScale = 1.0;
            cam.refY = v.groundY;
            cam.top = 340.0;
            cam.min = -80.0;
            cam3d = cam;
            cellB = 1.0;
            cellYs = 1.0;
            half3dX = hx;
            half3dY = hy;
            // 離屏：地圖的實際像素（上限約 8 百萬），每幀畫
            double gs = mc.getWindow().getGuiScale();
            double wpx = hx * 2.0 * gs, hpx = hy * 2.0 * gs;
            double scale = Math.min(1.0, Math.sqrt(8.3e6 / (wpx * hpx)));
            LandRenderer.Params lp = FULL_PARAMS;
            lp.viewDist = dev.s1mp1e.client.Clamps.clamp(v.dist * 5.0, 900.0, 12000.0);
            lp.detail = Math.max(1.0, hpx * scale / 1080.0);
            lp.chunkGrid = v.grid ? 0.45F : 0F;
            lp.bgR = 0x0E / 255F; lp.bgG = 0x0F / 255F; lp.bgB = 0x13 / 255F; lp.bgA = 1F;
            lp.hazeR = 0x0E / 255F; lp.hazeG = 0x0F / 255F; lp.hazeB = 0x13 / 255F;
            lp.hazeStart = lp.viewDist * 0.5;
            lp.hazeLen = lp.viewDist * 0.5;
            int tw = Math.max(16, (int) Math.round(wpx * scale)), th = Math.max(16, (int) Math.round(hpx * scale));
            LandRenderer.draw(LandRenderer.FULL, cam, tw, th, mc.gameRenderer.mainRenderTarget().getColorTexture().getFormat(), lp);
            if (LandRenderer.FULL.drawnOnce && LandRenderer.FULL.target.colorView != null) image3d = LandRenderer.FULL.target;
            else use3d = false;
        }
        if (use3d) {
            quadImage(mapQ, -hx, -hy, hx, hy, cornerCode, 1, a);
            rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), imageTexture(image3d.colorView), g.pose(), mapQ));
        } else {
            use3d = false;
            int kMap = MODE_MAP * 8 + 1 + soft + (v.grid ? 4 : 0);
            mapVertex(-hx, -hy, 0, 0, cornerCode, kMap, a);
            mapVertex(-hx, hy, 0, 1, cornerCode, kMap, a);
            mapVertex(hx, hy, 1, 1, cornerCode, kMap, a);
            mapVertex(hx, -hy, 1, 0, cornerCode, kMap, a);
            rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), mapQ));
        }
        // 玻璃面板的背景：把地圖蓋進主畫面（之後這一塊會被地圖自己的 GUI 元素蓋掉）；淡入那一瞬間先用遊戲世界
        if (fade > 0.97F) {
            double gs = mc.getWindow().getGuiScale();
            int rx = (int) Math.round((cx - hx) * gs), ry = (int) Math.round((cy - hy) * gs);
            int rw = (int) Math.round(hx * 2 * gs), rh = (int) Math.round(hy * 2 * gs);
            if (use3d) {
                MapBackdrop.request3d(image3d, rx, ry, rw, rh);
            } else {
                // 2D：地圖左上、右下兩個角的貼圖座標（矩形是正的，中間線性內插）
                mapUv(-hx, -hy);
                float uTL = MinimapHud.u, vTL = MinimapHud.v;
                mapUv(hx, hy);
                MapBackdrop.request2d(MapView.colourView(), MinimapData.sampler(), rx, ry, rw, rh,
                        uTL, MinimapHud.v, MinimapHud.u, vTL, texSize, v.grid ? 0.4F : 0F);
            }
        }

        boolean ownWorld = mc.hasSingleplayerServer();
        float markerD = 10.0F, markerR = markerD * 0.5F;
        float limX = hx - markerR - 1.0F, limY = hy - markerR - 1.0F;

        // ---- 雷達（自己的世界）：全螢幕地圖一直顯示 ----
        if (ownWorld && m.radar.boolValue && v.ppb > 0.2) {
            double radius = Math.sqrt(hx * hx + hy * hy) / Math.max(0.05, v.ppb) + 8.0;
            if (now - lastScan > SCAN_INTERVAL || lastScan == 0L) { scan(level, p, v.centerX, v.centerZ, radius, now); lastScan = now; }
            dotQ.reset();
            for (int i = 0; i < radarCount; i++) {
                Entity e = radar[i];
                if (e == null || e.isRemoved()) continue;
                float[] s = screenOf(Mth.lerp(pt, e.xo, e.getX()), Mth.lerp(pt, e.yo, e.getY()), Mth.lerp(pt, e.zo, e.getZ()));
                if (Math.abs(s[0]) > hx - 3.0F || Math.abs(s[1]) > hy - 3.0F) continue;
                double dy = Math.abs(Mth.lerp(pt, e.yo, e.getY()) - py);
                if (dy > RADAR_HIDE_DY) continue;
                byte kind = radarKind[i];
                boolean otherLevel = dy > HEIGHT_CUE_DY;
                float dr = (kind == 2 ? 1.8F : 2.4F) * (otherLevel ? 0.8F : 1F);
                int colour = kind == 0 ? HOSTILE : kind == 1 ? PASSIVE : ITEM;
                dot(dotQ, cx + s[0], cy + s[1], dr + 0.6F, colour, fade * (otherLevel ? 0.45F : 1F), false);
            }
            if (!dotQ.isEmpty()) rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), dotQ));
        }

        // ---- 路徑點（名稱寫在下面）----
        if (m.waypointsOnMap.boolValue) waypointMarkers(g, rs, ts, font, true, limX, limY, markerR, fade, true);

        // ---- 其他玩家（自己的世界），都寫名字 ----
        int otherCount = 0;
        if (ownWorld && m.players.boolValue) {
            otherLensQ.reset();
            otherInnerQ.reset();
            List<AbstractClientPlayer> players = level.players();
            for (int i = 0; i < players.size() && otherCount < NAME_CAP; i++) {
                AbstractClientPlayer op = players.get(i);
                if (op == p || op.isRemoved() || op.isSpectator() && !p.isSpectator()) continue;
                float[] s = screenOf(Mth.lerp(pt, op.xo, op.getX()), Mth.lerp(pt, op.yo, op.getY()), Mth.lerp(pt, op.zo, op.getZ()));
                float sx = dev.s1mp1e.client.Clamps.clamp(s[0], -limX, limX), sy = dev.s1mp1e.client.Clamps.clamp(s[1], -limY, limY);
                boolean out = sx != s[0] || sy != s[1];
                float scale = out ? 0.8F : 1F;
                int colour = PLAYER_COLOURS[Math.floorMod(op.getUUID().hashCode(), PLAYER_COLOURS.length)];
                lens(otherLensQ, cx + sx, cy + sy, markerR * scale, soft, fade);
                dot(otherInnerQ, cx + sx, cy + sy, 2.8F * scale + 0.5F, colour, fade, true);
                NAME_P[otherCount] = op;
                NAME_X[otherCount] = cx + sx;
                NAME_Y[otherCount] = cy + sy + markerR * scale + 1.5F;
                otherCount++;
            }
            if (!otherLensQ.isEmpty()) {
                rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), otherLensQ));
                rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), otherInnerQ));
            }
        }

        // ---- 自己：玻璃珠 + 朝向光束；拉開到畫面外時貼在邊上 ----
        float[] me = screenOf(px, py, pz);
        float mx = dev.s1mp1e.client.Clamps.clamp(me[0], -limX, limX), my = dev.s1mp1e.client.Clamps.clamp(me[1], -limY, limY);
        boolean pinned = mx != me[0] || my != me[1];
        float beam = want3d ? (float) cam.screenAngle(fx, fz) : (float) Math.atan2(fx, -fz);
        float reach = markerR + markerD * 3.0F;
        float ca = (float) Math.cos(beam), sa = (float) Math.sin(beam);
        int col = (Math.round(0.45F * fade * (pinned ? 0.5F : 1F) * 255F) << 24) | 0xFFFFFF;
        float ocx = cx, ocy = cy;
        cx = ocx + mx;   // beamVertex / lensVertex are relative to (cx, cy)
        cy = ocy + my;
        beamQ.reset();
        beamVertex(-reach, -reach, ca, sa, 0, 0, MODE_BEAM * 8, col);
        beamVertex(-reach, reach, ca, sa, 0, 1, MODE_BEAM * 8, col);
        beamVertex(reach, reach, ca, sa, 1, 1, MODE_BEAM * 8, col);
        beamVertex(reach, -reach, ca, sa, 1, 0, MODE_BEAM * 8, col);
        rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), beamQ));
        cx = ocx;
        cy = ocy;
        selfLensQ.reset();
        selfInnerQ.reset();
        lens(selfLensQ, cx + mx, cy + my, markerR, soft, fade);
        dot(selfInnerQ, cx + mx, cy + my, 2.8F + 0.5F, 0xFFFFFFFF, fade, false);
        rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), selfLensQ));
        rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), selfInnerQ));

        // ---- 名字 ----
        for (int i = 0; i < otherCount; i++) {
            Player op = NAME_P[i];
            if (op == null) continue;
            String name = op.getGameProfile().name();
            g.pose().pushMatrix();
            try {
                g.pose().translate(NAME_X[i], NAME_Y[i]);
                g.pose().scale(0.75F, 0.75F);
                HudText.draw(g, name, -font.width(name) / 2F, 0, 0xFFFFFFFF, true);
            } finally {
                g.pose().popMatrix();
            }
            NAME_P[i] = null;
        }

        // ---- N：北方在畫面上的方向，貼在面板邊上（2D 永遠在正上方）----
        float[] nd = screenDir(0.0, -1.0);
        float k = Math.min((hx - 2F) / Math.max(1e-4F, Math.abs(nd[0])), (hy - 2F) / Math.max(1e-4F, Math.abs(nd[1])));
        float nx = cx + nd[0] * k, ny = cy + nd[1] * k;
        nx = dev.s1mp1e.client.Clamps.clamp(nx, x0 + bezelT * 0.5F + 4F, x1 - bezelT * 0.5F - 4F);
        ny = dev.s1mp1e.client.Clamps.clamp(ny, y0 + bezelT * 0.5F + 0.5F, y1 - bezelT * 0.5F - 4F);
        HudText.draw(g, "N", nx - font.width("N") / 2F + 0.5F, ny - font.lineHeight / 2F + 1F, 0xFFFFFFFF, true);   // 沒有底色，只有 N

        // ---- 游標下的世界座標 ----
        uvCell = 1.0;
        if (mouseX < x0 || mouseX > x1 || mouseY < y0 || mouseY > y1) return null;
        if (!want3d) {
            double wx = v.centerX + (mouseX - cx) / v.ppb, wz = v.centerZ + (mouseY - cy) / v.ppb;
            int h = MapView.heightAt(Mth.floor(wx), Mth.floor(wz));
            return new double[] { wx, h == Integer.MIN_VALUE ? Double.NaN : h + 1.0, wz };
        }
        return pick3d(cam, (mouseX - cx) / hx, -(mouseY - cy) / hy, 1);
    }

    /**
     * 3D：游標那一點的視線在探索過的地形上第一個碰到的地方（CPU 一步一步走，用 {@link MapView#heightAt}）；沒探索過的
     * 地方是相機對準高度的平面。nx、ny：元素內 -1..1（y 往上）。
     */
    private static double[] pick3d(Minimap3D.Camera cam, double nx, double ny, int b) {
        double dx = cam.fx + cam.rx * nx * cam.tanHalf * cam.aspect + cam.ux * ny * cam.tanHalf;
        double dy = cam.fy + cam.ry * nx * cam.tanHalf * cam.aspect + cam.uy * ny * cam.tanHalf;
        double dz = cam.fz + cam.rz * nx * cam.tanHalf * cam.aspect + cam.uz * ny * cam.tanHalf;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        dx /= len; dy /= len; dz /= len;
        if (dy > -1e-4) return null;
        double ox = cam.tx - cam.fx * cam.camDist, oy = cam.ty - cam.fy * cam.camDist, oz = cam.tz - cam.fz * cam.camDist;
        double t = oy > cam.top ? (oy - cam.top) / -dy : 0.0;   // 先跳到所有地形的上方
        double ys = cam.yScale;
        for (int i = 0; i < 6000; i++) {
            double x = ox + dx * t, y = oy + dy * t, z = oz + dz * t;
            int wx = (int) Math.floor((cam.ax + x) * b), wz = (int) Math.floor((cam.az + z) * b);
            int h = MapView.heightAt(wx, wz);
            double top = h == Integer.MIN_VALUE ? cam.refY : (h + 1.0) * ys;
            if (y <= top) return new double[] { (cam.ax + x) * b, h == Integer.MIN_VALUE ? Double.NaN : h + 1.0, (cam.az + z) * b };
            if (y < cam.min) return null;
            t += 0.3 + t * 0.002;
        }
        return null;
    }

    /** 探索過的地表高度（方塊；沒有就 Integer.MIN_VALUE）。 */
    public static int groundAt(int wx, int wz) {
        return MapView.heightAt(wx, wz);
    }

    /** 探索過的地圖顏色（2D 的 ABGR，沒探索過 = 0 透明）：匯出 PNG 用。 */
    public static int colourAt(int wx, int wz) {
        MapStore.Region r = MapStore.loaded(Math.floorDiv(wx >> 4, MapStore.REGION_CHUNKS), Math.floorDiv(wz >> 4, MapStore.REGION_CHUNKS));
        if (r == null) return 0;
        int ci = Math.floorMod(wz >> 4, MapStore.REGION_CHUNKS) * MapStore.REGION_CHUNKS + Math.floorMod(wx >> 4, MapStore.REGION_CHUNKS);
        int[] c = r.colour[ci];
        return c == null ? 0 : c[(wz & 15) * 16 + (wx & 15)];
    }

    /** 全螢幕地圖關掉：放掉它的貼圖（2048 x 2048 的兩張，約 48 MB 顯示記憶體）。 */
    public static void closeWorldMap() {
        MapView.release();
    }

    /** 全螢幕地圖的 3D 相機（畫面拿來把世界座標投影到螢幕：右鍵選單、雙擊飛過去）。 */
    public static float[] worldToScreen(double wx, double wy, double wz) {
        float[] s = screenOf(wx, wy, wz);
        return new float[] { cx + s[0], cy + s[1] };
    }

    // ------------------------------------------------------------------------------------------------ 路徑點

    private static final MinimapRenderState.Quads wpQ = new MinimapRenderState.Quads(16);
    /** 全螢幕地圖的名字不超出這個半寬／半高（從地圖中心算）。 */
    private static float wpLimX, wpLimY;
    /** 名字不寫在這些矩形上（x0, y0, x1, y1 一組；全螢幕地圖下方的面板，畫面每幀設）。 */
    private static float[] labelExclude = new float[0];

    public static void setLabelExclusions(float[] rects) { labelExclude = rects == null ? new float[0] : rects; }

    /** 這一點的生態域名稱（那個區塊有載入才有；沒有就 null）。 */
    public static String biomeName(ClientLevel level, double x, double y, double z) {
        int bx = Mth.floor(x), bz = Mth.floor(z);
        if (level == null || !level.hasChunk(bx >> 4, bz >> 4)) return null;
        try {
            var holder = level.getBiome(net.minecraft.core.BlockPos.containing(x, y, z));
            return holder.unwrapKey().map(k -> net.minecraft.network.chat.Component.translatable(
                    "biome." + k.identifier().getNamespace() + "." + k.identifier().getPath()).getString()).orElse(null);
        } catch (Throwable t) {
            return null;
        }
    }
    private static final float[] LABEL_BOX = new float[4 * 96];
    private static final int WP_CAP = 96;
    private static final dev.s1mp1e.client.waypoint.Waypoint[] WP = new dev.s1mp1e.client.waypoint.Waypoint[WP_CAP];
    private static final float[] WP_X = new float[WP_CAP], WP_Y = new float[WP_CAP], WP_S = new float[WP_CAP];

    /**
     * 這個維度的路徑點畫到地圖上（目前的 2D 旋轉或 3D 相機）：彩色圓點 + 白邊，中間一個字；3D 時圓點在一根細棍頂端，
     * 棍子插在路徑點的地面上。地圖外的貼在外框內緣（縮小、沒有棍子）。{@code labels}：全螢幕時名稱寫在下面。
     * {@code square} 時用 (limX, limY) 的矩形，否則半徑 limX 的圓。
     */
    private static void waypointMarkers(GuiGraphicsExtractor g, GuiRenderState rs, TextureSetup ts, Font font, boolean square,
                                        float limX, float limY, float markerR, float fade, boolean labels) {
        List<dev.s1mp1e.client.waypoint.Waypoint> list = dev.s1mp1e.client.waypoint.Waypoints.here();
        if (list.isEmpty()) return;
        wpQ.reset();
        int n = 0;
        int stickA = Math.round(0.85F * 255F * dev.s1mp1e.client.Clamps.clamp(fade, 0F, 1F));
        for (int i = 0; i < list.size() && n < WP_CAP; i++) {
            dev.s1mp1e.client.waypoint.Waypoint w = list.get(i);
            if (!w.visible) continue;
            float[] s = screenOf(w.x + 0.5, w.y, w.z + 0.5);
            float bx = s[0], by = s[1];
            boolean out = square ? Math.abs(bx) > limX || Math.abs(by) > limY : bx * bx + by * by > limX * limX;
            float hx = bx, hy = by, scale = 1F;
            if (out) {
                if (square) { hx = dev.s1mp1e.client.Clamps.clamp(bx, -limX, limX); hy = dev.s1mp1e.client.Clamps.clamp(by, -limY, limY); }
                else { float[] cl = clampToEdge(bx, by, limX, false); hx = cl[0]; hy = cl[1]; }
                scale = 0.8F;
            } else if (use3d) {
                // 圖釘：頂端在地面上方 3 格的投影；棍子從地面畫到頂端
                float[] t = screenOf(w.x + 0.5, w.y + 3.0, w.z + 0.5);
                hx = t[0];
                hy = t[1];
                if (stickA > 8 && Math.abs(hy - by) >= 1F) {
                    int x = Math.round(cx + hx);
                    g.fill(x, Math.round(cy + Math.min(hy, by)), x + 1, Math.round(cy + Math.max(hy, by)), (stickA << 24) | 0xF2F2F7);
                }
            }
            dot(wpQ, cx + hx, cy + hy, markerR * 0.95F * scale + 0.5F, w.colour, fade * (out ? 0.8F : 1F), true);
            WP[n] = w;
            WP_X[n] = cx + hx;
            WP_Y[n] = cy + hy;
            WP_S[n] = scale;
            n++;
        }
        if (!wpQ.isEmpty()) rs.addGuiElement(new MinimapRenderState(GlassPipeline.minimap(), ts, g.pose(), wpQ));
        int ta = Math.round(255F * dev.s1mp1e.client.Clamps.clamp(fade, 0F, 1F));
        if (ta < 8) { java.util.Arrays.fill(WP, 0, n, null); return; }
        int boxes = 0;
        for (int i = 0; i < n; i++) {
            dev.s1mp1e.client.waypoint.Waypoint w = WP[i];
            float sc = 0.55F * WP_S[i];
            // 標記裡的圖示（路徑點設定選的；沒選時照以前：名稱的第一個字）：佔圓點直徑的六成多
            dev.s1mp1e.client.waypoint.WaypointIcons.drawMark(g, w, WP_X[i], WP_Y[i], (markerR * 0.95F * WP_S[i] + 0.5F) * 2F * 0.64F,
                    (ta << 24) | 0xFFFFFF, font, sc);
            if (labels) {
                // 名字：不超出地圖面板；和前面已經寫的名字疊到就先不寫（靠近時一個一個看得到，不會糊成一團）
                String label = w.name;
                float lw = font.width(label) * 0.75F, lh = font.lineHeight * 0.75F;
                float lx = dev.s1mp1e.client.Clamps.clamp(WP_X[i], cx - wpLimX + lw / 2F + 2F, cx + wpLimX - lw / 2F - 2F);
                float ly = Math.min(WP_Y[i] + markerR * WP_S[i] + 1.5F, cy + wpLimY - lh - 2F);
                float bx0 = lx - lw / 2F - 1F, by0 = ly - 1F, bx1 = lx + lw / 2F + 1F, by1 = ly + lh + 1F;
                boolean clash = false;
                for (int k = 0; k < boxes && !clash; k++)
                    clash = bx1 > LABEL_BOX[k * 4] && bx0 < LABEL_BOX[k * 4 + 2] && by1 > LABEL_BOX[k * 4 + 1] && by0 < LABEL_BOX[k * 4 + 3];
                for (int k = 0; k + 3 < labelExclude.length && !clash; k += 4)   // 畫面上的面板（座標、比例尺）
                    clash = bx1 > labelExclude[k] && bx0 < labelExclude[k + 2] && by1 > labelExclude[k + 1] && by0 < labelExclude[k + 3];
                if (!clash && boxes < LABEL_BOX.length / 4) {
                    LABEL_BOX[boxes * 4] = bx0;
                    LABEL_BOX[boxes * 4 + 1] = by0;
                    LABEL_BOX[boxes * 4 + 2] = bx1;
                    LABEL_BOX[boxes * 4 + 3] = by1;
                    boxes++;
                    g.pose().pushMatrix();
                    try {
                        g.pose().translate(lx, ly);
                        g.pose().scale(0.75F, 0.75F);
                        HudText.draw(g, label, -font.width(label) / 2F, 0, (ta << 24) | 0xFFFFFF, true);
                    } finally {
                        g.pose().popMatrix();
                    }
                }
            }
            WP[i] = null;
        }
    }

    /** Half the side, in blocks, of the area the map texture holds around the player (the loaded window). */
    public static double loadedHalfBlocks() {
        return MinimapData.hasTexture() ? MinimapData.size() * 0.5 - 16.0 : 256.0;
    }

    private static final int NAME_CAP = 64;
    private static final Player[] NAME_P = new Player[NAME_CAP];
    private static final float[] NAME_X = new float[NAME_CAP], NAME_Y = new float[NAME_CAP];

    // ------------------------------------------------------------------------------------------------ geometry

    private static final float[] SCREEN = new float[2];

    /**
     * 世界座標（絕對）→ 相對地圖中心的螢幕位置（GUI px）。3D 時用相機投影（高度也算進去），2D 時照旋轉。Returns a
     * shared array.
     */
    private static float[] screenOf(double wx, double wy, double wz) {
        if (use3d && cam3d != null) {
            // 全螢幕地圖縮遠時一格 = cellB 方塊（高度也縮成 cellYs），相機在格子座標裡
            double[] s = cam3d.project(wx / cellB, wy * cellYs, wz / cellB);
            if (s[2] <= 0.0) { SCREEN[0] = SCREEN[1] = 1e6F; return SCREEN; }   // 在相機後面
            SCREEN[0] = (float) (s[0] * half3dX);
            SCREEN[1] = (float) (s[1] * half3dY);
            return SCREEN;
        }
        return toScreen(wx - viewCX, wz - viewCZ);
    }

    /** 3D 投影的換算：一格幾方塊、高度比例、元素的半寬／半高（HUD 是 1、1、mapHalf、mapHalf）。 */
    private static double cellB = 1.0, cellYs = 1.0;
    private static float half3dX, half3dY;

    private static final LandRenderer.Params HUD_PARAMS = new LandRenderer.Params(), FULL_PARAMS = new LandRenderer.Params();

    /** 3D 地圖的離屏畫面貼成一塊（著色器 minimap.fsh 的 mode 5：整張貼圖 + 圓角／圓形遮罩）；貼圖的 v 往上，所以上緣的 v = 1。 */
    private static void quadImage(MinimapRenderState.Quads q, float ox0, float oy0, float ox1, float oy1, int kU, int flags, int a) {
        int kV = 5 * 8 + flags;
        int colour = (a << 24) | 0xFFFFFF;
        q.vertex(cx + ox0, cy + oy0, 0F + 4F * kU, 1F + 4F * kV, colour);
        q.vertex(cx + ox0, cy + oy1, 0F + 4F * kU, 0F + 4F * kV, colour);
        q.vertex(cx + ox1, cy + oy1, 1F + 4F * kU, 0F + 4F * kV, colour);
        q.vertex(cx + ox1, cy + oy0, 1F + 4F * kU, 1F + 4F * kV, colour);
    }

    /** 離屏畫面的貼圖設定（線性內插、夾在邊上）。 */
    private static TextureSetup imageTexture(com.mojang.renderpearl.api.textures.GpuTextureView view) {
        return TextureSetup.singleTexture(view,
                com.mojang.blaze3d.systems.RenderSystem.getSamplerCache().getClampToEdge(com.mojang.renderpearl.api.textures.FilterMode.LINEAR));
    }

    /** 3D 地圖的四邊形：UV = 元素內 0..1 + 4 * 槽位（kU = 圓角代碼 + 64 * 參數列，kV = 旗標），顏色只帶不透明度。 */
    private static void quad3d(MinimapRenderState.Quads q, float ox0, float oy0, float ox1, float oy1, int kU, int kV, int a) {
        int colour = (a << 24) | 0xFFFFFF;
        q.vertex(cx + ox0, cy + oy0, 0F + 4F * kU, 0F + 4F * kV, colour);
        q.vertex(cx + ox0, cy + oy1, 0F + 4F * kU, 1F + 4F * kV, colour);
        q.vertex(cx + ox1, cy + oy1, 1F + 4F * kU, 1F + 4F * kV, colour);
        q.vertex(cx + ox1, cy + oy0, 1F + 4F * kU, 0F + 4F * kV, colour);
    }

    /** 3D 管線的三張貼圖：顏色、地形、相機參數（後兩張不內插）。 */
    private static TextureSetup textures3d() {
        return new TextureSetup(MinimapData.view(), MinimapData.terrainView(), Minimap3D.view(),
                MinimapData.sampler(), MinimapData.nearestSampler(), MinimapData.nearestSampler());
    }

    /** World offset (east, south) → screen offset from the map centre, GUI px. Returns a shared array. */
    private static float[] toScreen(double dx, double dz) {
        SCREEN[0] = (float) ((cosT * dx - sinT * dz) * ppb);
        SCREEN[1] = (float) ((sinT * dx + cosT * dz) * ppb);
        return SCREEN;
    }

    /** Map texture coordinates of the screen offset (sx, sy) from the map centre, into {@link #u}/{@link #v}. */
    private static void mapUv(float sx, float sy) {
        double dx = (cosT * sx + sinT * sy) / ppb / uvCell;
        double dz = (-sinT * sx + cosT * sy) / ppb / uvCell;
        u = (float) ((baseX + dx) / texSize);
        v = (float) ((baseZ + dz) / texSize);
    }

    private static boolean inside(float sx, float sy, float lim, boolean square) {
        return square ? Math.abs(sx) <= lim && Math.abs(sy) <= lim : sx * sx + sy * sy <= lim * lim;
    }

    private static final float[] CLAMPED = new float[2];

    private static float[] clampToEdge(float sx, float sy, float lim, boolean square) {
        if (square) {
            CLAMPED[0] = dev.s1mp1e.client.Clamps.clamp(sx, -lim, lim);
            CLAMPED[1] = dev.s1mp1e.client.Clamps.clamp(sy, -lim, lim);
        } else {
            float len = (float) Math.sqrt(sx * sx + sy * sy);
            float k = len > 1e-4F ? lim / len : 0F;
            CLAMPED[0] = sx * k;
            CLAMPED[1] = sy * k;
        }
        return CLAMPED;
    }

    private static int alpha(float fade) { return Math.round(dev.s1mp1e.client.Clamps.clamp(fade, 0F, 1F) * 255F); }

    // ------------------------------------------------------------------------------------------------ quads

    /** Map-mode vertex: UV = map coordinates + slots, colour = (a, localX, localY, 0). */
    private static void mapVertex(float ox, float oy, int lx, int ly, int kU, int kV, int a) {
        mapUv(ox, oy);
        mapQ.vertex(cx + ox, cy + oy, u + 4F * kU, v + 4F * kV, (a << 24) | ((lx * 255) << 16) | ((ly * 255) << 8));
    }

    /** A glass bead centred at (x, y) with glass radius {@code glassR}; the quad adds the shader's shadow band. */
    private static void lens(MinimapRenderState.Quads q, float x, float y, float glassR, int soft, float fade) {
        float h = glassR / 0.78F;
        int k = MODE_LENS * 8 + soft;
        int a = alpha(fade);
        lensVertex(q, x, y, -h, -h, 0, 0, k, a);
        lensVertex(q, x, y, -h, h, 0, 1, k, a);
        lensVertex(q, x, y, h, h, 1, 1, k, a);
        lensVertex(q, x, y, h, -h, 1, 0, k, a);
    }

    private static void lensVertex(MinimapRenderState.Quads q, float x, float y, float ox, float oy, int lx, int ly, int k, int a) {
        mapUv(x + ox - cx, y + oy - cy);
        q.vertex(x + ox, y + oy, u, v + 4F * k, (a << 24) | ((lx * 255) << 16) | ((ly * 255) << 8));
    }

    /** A flat circle of radius {@code half} - 1 px (the shader keeps one pixel for AA) at (x, y). */
    private static void dot(MinimapRenderState.Quads q, float x, float y, float half, int argb, float alpha, boolean whiteEdge) {
        int a = Math.round(((argb >>> 24) & 0xFF) * dev.s1mp1e.client.Clamps.clamp(alpha, 0F, 1F));
        if (a <= 1) return;
        int colour = (a << 24) | (argb & 0xFFFFFF);
        int k = MODE_DOT * 8 + (whiteEdge ? 1 : 0);
        q.vertex(x - half, y - half, 0F, 0F + 4F * k, colour);
        q.vertex(x - half, y + half, 0F, 1F + 4F * k, colour);
        q.vertex(x + half, y + half, 1F, 1F + 4F * k, colour);
        q.vertex(x + half, y - half, 1F, 0F + 4F * k, colour);
    }

    /** Beam corner (lx, ly) rotated by the heading so local up points along it; UV = local 0..1 + slot. */
    private static void beamVertex(float lx, float ly, float ca, float sa, int ux, int uy, int k, int colour) {
        float x = lx * ca - ly * sa, y = lx * sa + ly * ca;
        beamQ.vertex(cx + x, cy + y, ux, uy + 4F * k, colour);
    }

    // ------------------------------------------------------------------------------------------------ radar scan

    /** Radar membership: entities within {@code radius} blocks, nearest {@link #MAX_DOTS}. Kinds 0 hostile, 1 other mob, 2 item. */
    private static void scan(ClientLevel level, Player self, double px, double pz, double radius, long now) {
        int count = 0;
        double r2 = radius * radius;
        for (Entity e : level.entitiesForRendering()) {
            if (count >= scanBuf.length) break;
            if (e == self || e instanceof Player || e instanceof ArmorStand || e.isRemoved()) continue;
            byte kind;
            if (e instanceof ItemEntity) kind = 2;
            else if (e instanceof Enemy) kind = 0;
            else if (e instanceof LivingEntity) kind = 1;
            else continue;
            double dx = e.getX() - px, dz = e.getZ() - pz, d2 = dx * dx + dz * dz;
            if (d2 > r2) continue;
            // only what is roughly on the player's level: no cave mobs under a surface player (or vice versa)
            if (Math.abs(e.getY() - self.getY()) > RADAR_HIDE_DY) continue;
            scanBuf[count] = e;
            scanDist[count] = d2;
            scanKind[count] = kind;
            scanIdx[count] = count;
            count++;
        }
        if (count > MAX_DOTS) IntArrays.quickSort(scanIdx, 0, count, (x, y) -> Double.compare(scanDist[x], scanDist[y]));
        int keep = Math.min(count, MAX_DOTS);
        seenNext.clear();
        for (int i = 0; i < keep; i++) {
            Entity e = scanBuf[scanIdx[i]];
            radar[i] = e;
            radarKind[i] = scanKind[scanIdx[i]];
            long t = seen.get(e.getId());
            seenNext.put(e.getId(), t == 0L ? now : t);
        }
        for (int i = keep; i < radarCount; i++) radar[i] = null;
        java.util.Arrays.fill(scanBuf, 0, count, null);
        radarCount = keep;
        Int2LongOpenHashMap swap = seen;
        seen = seenNext;
        seenNext = swap;
    }

    // ------------------------------------------------------------------------------------------------ chrome

    private static final float[] DIR = new float[2];

    /** 世界裡的水平方向 (dx, dz) 在螢幕上的單位方向（+y 往下）。Returns a shared array. */
    private static float[] screenDir(double dx, double dz) {
        if (use3d && cam3d != null) {
            double a = cam3d.screenAngle(dx, dz);
            DIR[0] = (float) Math.sin(a);
            DIR[1] = (float) -Math.cos(a);
        } else {
            DIR[0] = (float) (cosT * dx - sinT * dz);
            DIR[1] = (float) (sinT * dx + cosT * dz);
        }
        return DIR;
    }

    /** 外框上的一個方位字（E／S／W）：沒有底色、淡一點，沿著外框的形狀。 */
    private static void cardinal(GuiGraphicsExtractor g, Font font, boolean square, float onRadius, double dx, double dz,
                                 String letter, float fade) {
        float[] d = screenDir(dx, dz);
        float lx, ly;
        if (square) {
            float k = onRadius / Math.max(Math.abs(d[0]), Math.abs(d[1]));
            lx = d[0] * k;
            ly = d[1] * k;
        } else {
            lx = d[0] * onRadius;
            ly = d[1] * onRadius;
        }
        float sc = 0.6F;
        int a = Math.round(0xCC * dev.s1mp1e.client.Clamps.clamp(fade, 0F, 1F));
        if (a < 8) return;
        g.pose().pushMatrix();
        try {
            g.pose().translate(cx + lx, cy + ly);
            g.pose().scale(sc, sc);
            HudText.draw(g, letter, -font.width(letter) / 2F + 0.5F, -font.lineHeight / 2F + 1F, (a << 24) | 0xFFFFFF, true);
        } finally {
            g.pose().popMatrix();
        }
    }

    // ---- 資訊列：生態域名稱只在換格時重查 ----
    private static long biomeAt = Long.MIN_VALUE;
    private static String biomeName = "";
    private static final String[] COMPASS8 = { "北", "東北", "東", "東南", "南", "西南", "西", "西北" };

    /** 小地圖下方的小字：座標、生態域、面向（8 方位 + 角度，0° = 北、順時針）。太靠近螢幕底部時畫在上方。 */
    private static void infoLines(GuiGraphicsExtractor g, Font font, MinimapModule m, ClientLevel level, LocalPlayer p,
                                  double px, double py, double pz, float yaw, float r, int gh, float fade) {
        int n = 0;
        String l0 = null, l1 = null, l2 = null;
        if (m.showCoords.boolValue) l0 = String.format(java.util.Locale.ROOT, "X %d   Y %d   Z %d", Mth.floor(px), Mth.floor(py), Mth.floor(pz));
        if (m.showBiome.boolValue) {
            long key = net.minecraft.core.BlockPos.asLong(Mth.floor(px), Mth.floor(py), Mth.floor(pz));
            if (key != biomeAt) {
                biomeAt = key;
                try {
                    var holder = level.getBiome(net.minecraft.core.BlockPos.containing(px, py, pz));
                    biomeName = holder.unwrapKey().map(k -> net.minecraft.network.chat.Component.translatable(
                            "biome." + k.identifier().getNamespace() + "." + k.identifier().getPath()).getString()).orElse("");
                } catch (Throwable t) {
                    biomeName = "";
                }
            }
            if (!biomeName.isEmpty()) l1 = biomeName;
        }
        if (m.showFacing.boolValue) {
            double bearing = Mth.positiveModulo(yaw + 180.0, 360.0);
            l2 = COMPASS8[(int) Math.round(bearing / 45.0) % 8] + "  " + Math.round(bearing) + "°";
        }
        String[] lines = { l0, l1, l2 };
        for (String s : lines) if (s != null) n++;
        if (n == 0) return;
        float sc = 0.75F, lh = font.lineHeight * sc + 1.5F;
        float total = n * lh;
        float y = cy + r + 3.0F;
        if (y + total > gh - 2.0F) y = cy - r - 3.0F - total;   // 底部放不下：畫在地圖上方
        // 資訊列也算小地圖的範圍（路徑點名牌避開）
        float infoW = 0F;
        for (String s : lines) if (s != null) infoW = Math.max(infoW, font.width(s) * sc);
        hudX0 = Math.min(hudX0, cx - infoW / 2F - 2F);
        hudX1 = Math.max(hudX1, cx + infoW / 2F + 2F);
        hudY0 = Math.min(hudY0, y - 2F);
        hudY1 = Math.max(hudY1, y + total + 2F);
        int a = Math.round(255F * dev.s1mp1e.client.Clamps.clamp(fade, 0F, 1F));
        if (a < 8) return;
        for (String s : lines) {
            if (s == null) continue;
            g.pose().pushMatrix();
            try {
                g.pose().translate(cx, y);
                g.pose().scale(sc, sc);
                HudText.draw(g, s, -font.width(s) / 2F, 0, (a << 24) | 0xFFFFFF, true);
            } finally {
                g.pose().popMatrix();
            }
            y += lh;
        }
    }

    /** A small dark chip with "N" on the bezel, where world north points on screen ((nx, ny): that direction, unit). */
    private static void northLabel(GuiGraphicsExtractor g, Font font, boolean square, float onRadius, float nx, float ny) {
        float lx, ly;
        if (square) {
            float k = onRadius / Math.max(Math.abs(nx), Math.abs(ny));
            lx = nx * k;
            ly = ny * k;
        } else {
            lx = nx * onRadius;
            ly = ny * onRadius;
        }
        // 使用者 2026-12-01：「N 太醜了 不用放背景直接一個 N」——沒有底色，只比 E／S／W 大一點、全白（帶陰影才讀得清）
        float x = cx + lx, y = cy + ly;
        float sc = 0.75F;
        g.pose().pushMatrix();
        try {
            g.pose().translate(x, y);
            g.pose().scale(sc, sc);
            HudText.draw(g, "N", -font.width("N") / 2F + 0.5F, -font.lineHeight / 2F + 1F, 0xFFFFFFFF, true);
        } finally {
            g.pose().popMatrix();
        }
    }

    /** Bezel + dark disc + two text lines, for ceiling dimensions or when the GPU path is unavailable. */
    private static void placeholder(GuiGraphicsExtractor g, Font font, MinimapModule m, float x0, float y0, int size,
                                    boolean square, float bezelT, float bezelA, String line1, String line2) {
        float r = size * 0.5F;
        float ccx = x0 + r, ccy = y0 + r;
        int ix0 = Math.round(x0), iy0 = Math.round(y0);
        if (square) {
            HudGlass.glassTile(g, ix0, iy0, ix0 + size, iy0 + size, bezelA);
            int in = Math.round(bezelT);
            HudGlass.roundRect(g, ix0 + in, iy0 + in, ix0 + size - in, iy0 + size - in,
                    Math.max(1.5F, GlassCorners.HOTBAR_RADIUS - bezelT), 0xA0141418);
        } else {
            int in = Math.round(bezelT) - 1;
            HudGlass.roundRect(g, ix0 + in, iy0 + in, ix0 + size - in, iy0 + size - in, r, 0xA0141418);
            if (!GlassRing.glass(g, ccx, ccy, r, bezelT, bezelA * HudFade.alpha, 0, 0.45F))
                HudGlass.glassBox(g, ix0, iy0, ix0 + size, iy0 + size, bezelA);
        }
        float sc = 0.75F;
        g.pose().pushMatrix();
        try {
            g.pose().translate(ccx, ccy);
            g.pose().scale(sc, sc);
            float lh = font.lineHeight + 1;
            HudText.draw(g, line1, -font.width(line1) / 2F, -lh, 0xE6FFFFFF, false);
            HudText.draw(g, line2, -font.width(line2) / 2F, 1, 0xE6FFFFFF, false);
        } finally {
            g.pose().popMatrix();
        }
    }
}
