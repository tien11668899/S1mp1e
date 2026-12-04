package dev.s1mp1e.o.glass.hook;

import dev.s1mp1e.o.client.module.TntCountdownModule;
import dev.s1mp1e.o.event.EventPriority;
import dev.s1mp1e.o.event.RenderGameOverlayEvent;
import dev.s1mp1e.o.event.SubscribeEvent;
import dev.s1mp1e.o.glass.render.GlassCorners;
import dev.s1mp1e.o.glass.render.GlassProgram;
import dev.s1mp1e.o.glass.render.GlassRenderer;
import dev.s1mp1e.o.glass.render.SceneCapture;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.options.ServerListEntry;
import net.minecraft.client.render.TextRenderer;
import net.minecraft.client.render.Window;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.PrimedTntEntity;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

/**
 * {@link TntCountdownModule}: a liquid-glass plate above every lit TNT the player can see, with the seconds left on the
 * fuse ("2.4"). The text turns red over the last two seconds and the plate breathes, faster near the end.
 *
 * <p>Like the glass name tags ({@link NameTagGlass}): {@link #capture}, at {@code PrimedTntRenderer.render} HEAD (the
 * camera's model-view still current, the TNT given relative to the render origin), projects the TNT's top to GUI pixels
 * through the live GL matrices (first or third person, view bobbing included); {@link #onHud} (HUD {@code Pre(ALL)},
 * with the name tags) draws the recorded labels at the size a name tag has there (with a legible floor and a cap) on
 * 1.8.9's own name-tag plate: the vanilla plate (the text + 1 each side, 9 tall), real glass at 0.92 with the name
 * tags' corner, far first.
 *
 * <p><b>The fuse on 1.8.9.</b> The server never sends a TNT's fuse: the client spawns every primed TNT with vanilla's 80
 * ticks and removes it itself when that runs out. A server whose TNT goes off sooner would leave the label counting
 * when the TNT explodes, so the fuse is calibrated per server: when a TNT this class was following disappears before
 * 80 ticks, its age then is that server's fuse, used for every later TNT there; one that lives the full 80 ticks puts it
 * back to vanilla. The age is the entity's own tick count, refreshed every HUD frame so an off-screen TNT's is current.
 *
 * <p><b>Fair play.</b> Only TNT the game renders within 48 blocks, and only while a line from the eye reaches its
 * centre or its top without hitting a block (the name tags' own occlusion test), so it never tells you about TNT you
 * could not see. Labels fade in and out (~120 ms); an exploded TNT's label is dropped at once.
 */
public final class TntCountdown {

    public TntCountdown() {}

    /** World units per font pixel (a name tag's scale); the label is anchored to the TNT's top face (its box is 0.98). */
    private static final float FONT_UNIT = 0.025F;
    private static final double TOP_Y = 0.98;
    /** At name-tag size the label's centre sits half a block over the top, like a name tag over a head. */
    private static final float LIFT_BLOCKS = 0.5F;
    /** Text scale limits (GUI px per font px) and the gap a floored label keeps above the block. */
    private static final float MIN_TS = 0.7F, MAX_TS = 2.0F, GAP_PX = 2F;
    /** 1.8.9's name-tag plate in font px: the text + 1 each side, 9 tall (y -1 .. 8). */
    private static final float PLATE_PAD = 1F, PLATE_H = 9F;
    private static final double RANGE_SQ = 48.0 * 48.0;
    private static final float FADE_S = 0.12F;
    private static final int WHITE = 0xFFFFFF;
    /** Vanilla's fuse, which the client counts down whatever the server does. */
    private static final int VANILLA_FUSE = 80;

    private static final FloatBuffer MV = BufferUtils.createFloatBuffer(16), PR = BufferUtils.createFloatBuffer(16);
    /** HUD passes so far: a capture made during the world render belongs to the next HUD pass. */
    private static int frame;
    private static long lastNanos;
    /** Learned fuse (ticks) per server address ("" = single player), when it is shorter than vanilla's. */
    private static final Map<String, Integer> FUSE = new HashMap<String, Integer>();

    /** One TNT's label: its fade, last projection and age, kept by entity id. */
    private static final class Label {
        final int id;
        float alpha;
        int captured = -1;
        int age = -1;
        float sx, sy, ts, depth, secs;
        Label(int id) { this.id = id; }
    }

    private static final Map<Integer, Label> LABELS = new HashMap<Integer, Label>();
    private static final List<Label> DRAW = new ArrayList<Label>();

    private static String server() {
        ServerListEntry d = Minecraft.getInstance().getCurrentServerEntry();
        return d == null || d.ip == null ? "" : d.ip.toLowerCase();
    }

    /** {@code PrimedTntRenderer.render} HEAD: project the TNT's top through this frame's camera and keep it. */
    public static void capture(PrimedTntEntity tnt, double x, double y, double z, float tickDelta) {
        if (!TntCountdownModule.active() || tnt == null) return;
        try {
            Minecraft mc = Minecraft.getInstance();
            Entity cam = mc.getCamera();
            if (mc.world == null || cam == null) return;
            int id = tnt.getNetworkId();
            if (x * x + y * y + z * z > RANGE_SQ) {
                LABELS.remove(id);   // out of range: stop following it
                return;
            }
            Label l = LABELS.get(id);
            if (l == null) {
                l = new Label(id);
                LABELS.put(id, l);
            }
            l.age = tnt.ticks;
            MV.clear();
            PR.clear();
            GlStateManager.getFloat(GL11.GL_MODELVIEW_MATRIX, MV);
            GlStateManager.getFloat(GL11.GL_PROJECTION_MATRIX, PR);
            if (PR.get(11) > -0.5F) return;   // orthographic: an entity drawn inside a GUI, not the world pass
            float px = (float) x, py = (float) (y + TOP_Y), pz = (float) z;
            float ex = MV.get(0) * px + MV.get(4) * py + MV.get(8) * pz + MV.get(12);
            float ey = MV.get(1) * px + MV.get(5) * py + MV.get(9) * pz + MV.get(13);
            float ez = MV.get(2) * px + MV.get(6) * py + MV.get(10) * pz + MV.get(14);
            float ew = MV.get(3) * px + MV.get(7) * py + MV.get(11) * pz + MV.get(15);
            float clipX = PR.get(0) * ex + PR.get(4) * ey + PR.get(8) * ez + PR.get(12) * ew;
            float clipY = PR.get(1) * ex + PR.get(5) * ey + PR.get(9) * ez + PR.get(13) * ew;
            float clipW = PR.get(3) * ex + PR.get(7) * ey + PR.get(11) * ez + PR.get(15) * ew;
            if (clipW <= 0.05F) return;   // behind the eye
            Window win = new Window(mc);
            int gw = win.getWidth(), gh = win.getHeight();
            float sx = (clipX / clipW * 0.5F + 0.5F) * gw, sy = (1F - (clipY / clipW * 0.5F + 0.5F)) * gh;
            if (sx < -64F || sy < -64F || sx > gw + 64F || sy > gh + 96F) return;
            double wx = tnt.prevX + (tnt.x - tnt.prevX) * tickDelta;
            double wy = tnt.prevY + (tnt.y - tnt.prevY) * tickDelta;
            double wz = tnt.prevZ + (tnt.z - tnt.prevZ) * tickDelta;
            double cx = cam.prevX + (cam.x - cam.prevX) * tickDelta;
            double cy = cam.prevY + (cam.y - cam.prevY) * tickDelta + cam.getEyeHeight();
            double cz = cam.prevZ + (cam.z - cam.prevZ) * tickDelta;
            Vec3d eye = new Vec3d(cx, cy, cz);
            if (!clear(mc, eye, new Vec3d(wx, wy + 0.49, wz)) && !clear(mc, eye, new Vec3d(wx, wy + 0.95, wz))) return;
            Integer learned = FUSE.get(server());
            int fuse = learned != null ? learned : VANILLA_FUSE;
            l.sx = sx;
            l.sy = sy;
            l.depth = clipW;
            l.ts = FONT_UNIT * PR.get(5) * gh * 0.5F / clipW;   // GUI pixels per font pixel, as a name tag there
            l.secs = Math.max(0F, fuse - (tnt.ticks + tickDelta)) / 20F;
            l.captured = frame;
        } catch (Throwable ignored) {
            // decoration: a failure only loses this frame's label
        }
    }

    /** The name tags' occlusion test: nothing solid between the eye and the point. */
    private static boolean clear(Minecraft mc, Vec3d eye, Vec3d target) {
        HitResult hit = mc.world.rayTrace(eye, target);
        return hit == null || hit.type == HitResult.Type.MISS || hit.facePos == null
                || hit.facePos.squaredDistanceTo(target) < 0.01;
    }

    /** A followed TNT is gone: its last age calibrates this server's fuse (see the class note). */
    private static void learn(Label l) {
        if (l.age < 5) return;   // never really followed
        String key = server();
        if (l.age >= VANILLA_FUSE - 2) FUSE.remove(key);   // lived the vanilla fuse: the server's is not shorter
        else FUSE.put(key, l.age);
    }

    /** HUD pass, right after the glass HUD's world-only backdrop grab, with the name tags. */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onHud(RenderGameOverlayEvent.Pre e) {
        if (e.type != RenderGameOverlayEvent.ElementType.ALL) return;
        try {
            render();
        } catch (Throwable ignored) {
            // decoration on top of the HUD pass: a failure only loses this frame's labels
        }
    }

    private static void render() {
        int f = frame++;
        if (!TntCountdownModule.active()) {
            if (!LABELS.isEmpty()) LABELS.clear();
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.world == null) {
            LABELS.clear();
            return;
        }
        if (LABELS.isEmpty()) return;
        long now = System.nanoTime();
        float dt = lastNanos == 0L ? 0F : Math.min(0.1F, (now - lastNanos) / 1.0e9F);
        lastNanos = now;
        float step = dt / FADE_S;

        DRAW.clear();
        Iterator<Label> it = LABELS.values().iterator();
        while (it.hasNext()) {
            Label l = it.next();
            Entity e = mc.world.getEntity(l.id);
            if (!(e instanceof PrimedTntEntity) || e.removed) {   // exploded or gone: the explosion takes over, no fade
                learn(l);
                it.remove();
                continue;
            }
            l.age = e.ticks;   // current even while the TNT is off screen (no capture)
            boolean show = l.captured == f;
            l.alpha = show ? Math.min(1F, l.alpha + step) : Math.max(0F, l.alpha - step);
            if (l.alpha > 0.004F) DRAW.add(l);
        }
        if (DRAW.isEmpty()) return;
        Collections.sort(DRAW, new Comparator<Label>() {
            @Override public int compare(Label a, Label b) { return Float.compare(b.depth, a.depth); }   // far first
        });
        boolean glass = SceneCapture.hasBackdrop() && GlassProgram.ensureReady() && GlassProgram.usable();
        boolean dim = mc.screen != null;
        if (dim) GlassProgram.setShadowScale(0f);
        try {
            float time = (now % 60000000000L) / 1.0e9F;
            for (int i = 0; i < DRAW.size(); i++) draw(mc.textRenderer, DRAW.get(i), time, glass);
        } finally {
            if (dim) GlassProgram.setShadowScale(1f);
            GlStateManager.color4f(1f, 1f, 1f, 1f);
        }
    }

    private static void draw(TextRenderer font, Label l, float time, boolean glass) {
        float secs = l.secs;
        int tenths = (int) Math.ceil(secs * 10F - 1e-3F);
        String str = (tenths / 10) + "." + (tenths % 10);
        // the last two seconds turn the text toward the warning colour
        float warn = secs >= 2F ? 0F : 1F - secs / 2F;
        int rgb = mix(WHITE, TntCountdownModule.warnColour() & 0xFFFFFF, warn * warn);
        // a slow breath, quicker over the last two seconds
        float pulse = TntCountdownModule.pulse() ? 1F + 0.05F * (0.5F - 0.5F * (float) Math.cos(time * Math.PI * 2.0 * (1.0 + 2.0 * warn))) : 1F;

        // size: the name tag's, kept between the floor and the cap; the centre stays put while the label breathes
        float bs = Math.max(MIN_TS, Math.min(MAX_TS, l.ts));
        float ppb = l.ts / FONT_UNIT;   // GUI px per block at the TNT
        float cy = l.sy - Math.max(LIFT_BLOCKS * ppb, PLATE_H * bs * 0.5F + GAP_PX);
        float ts = bs * pulse;

        // the vanilla plate around the text, as the glass name tags draw it
        float tw = font.getWidth(str) * ts;
        float x0 = l.sx - tw * 0.5F - PLATE_PAD * ts, x1 = l.sx + tw * 0.5F + PLATE_PAD * ts;
        float y0 = cy - PLATE_H * ts * 0.5F, y1 = cy + PLATE_H * ts * 0.5F;
        float w = x1 - x0, h = y1 - y0;
        if (glass) {
            GlassRenderer.glass(x0, y0, x1, y1, GlassRenderer.PAD_PANEL, GlassCorners.cornerKnob(w, h), 0f,
                    0.92f * l.alpha, GlassRenderer.FROST_PANEL);
        } else {
            GlassRenderer.roundRect(x0, y0, x1, y1, Math.min(w, h) * 0.3f, (Math.round(0x66 * l.alpha) << 24) | 0x101014);
        }

        int a = Math.round(255F * l.alpha);
        if (a < 8) return;
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translatef(l.sx - tw * 0.5F, y0 + ts, 0f);   // the text sits 1 unit under the plate's top
            GlStateManager.scalef(ts, ts, 1f);
            GlStateManager.enableBlend();
            font.draw(str, 0, 0, (a << 24) | rgb, false);
        } finally {
            GlStateManager.popMatrix();
        }
    }

    private static int mix(int a, int b, float t) {
        if (t <= 0F) return a;
        if (t >= 1F) return b;
        int r = Math.round(((a >> 16) & 0xFF) + (((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)) * t);
        int gr = Math.round(((a >> 8) & 0xFF) + (((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)) * t);
        int bl = Math.round((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * t);
        return (r << 16) | (gr << 8) | bl;
    }
}
