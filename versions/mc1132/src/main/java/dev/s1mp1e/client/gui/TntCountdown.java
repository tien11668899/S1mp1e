package dev.s1mp1e.client.gui;

import com.mojang.blaze3d.platform.GlStateManager;
import dev.s1mp1e.client.module.TntCountdownModule;
import dev.s1mp1e.glass.compat.Mc1132;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.util.ArrayList;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.TntEntity;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.opengl.GL11;

/**
 * {@link TntCountdownModule}: a liquid-glass plate above every lit TNT the player can see, with the seconds left on the
 * fuse ("2.4"). The text turns red over the last two seconds and the plate breathes, faster near the end.
 *
 * <p><b>1.13.2 placement.</b> The camera here is fixed-function GL: {@code translate(0, 0, 0.05)} (or the third-person
 * distance), the pitch / yaw rotation, then {@code translate(0, -eyeHeight, 0)}, with every entity offset from the
 * view entity's feet. So the label is placed where the TNT renderer actually draws: {@link #capture}, at
 * {@code TntEntityRenderer.render} HEAD, projects the TNT's top through the live model-view and projection (first or
 * third person, view bobbing included); {@link #render}, at the HUD stage, draws the recorded labels over it at the
 * size a name tag has there (with a legible floor and a cap) in the name tags' own glass plate
 * ({@link NameTagGlass#glassPlate}), far first.
 *
 * <p><b>Fair play.</b> Only TNT the game is rendering gets a label, and only while a line from the camera reaches its
 * centre or its top without hitting a block, so it never tells you about TNT you could not see. The fuse is the
 * game's own ({@code getRemainingFuse}, the counting-down timer). Labels fade in and out (~120 ms); an exploded TNT's
 * label is dropped at once.
 */
public final class TntCountdown {
    private TntCountdown() {
    }

    /** World units per font pixel (a name tag's scale); the label is anchored to the TNT's top face (its box is 0.98). */
    private static final float FONT_UNIT = 0.025F;
    private static final double TOP_Y = 0.98;
    /** At name-tag size the label's centre sits half a block over the top, like a name tag over a head. */
    private static final float LIFT_BLOCKS = 0.5F;
    /**
     * Text scale limits (GUI px per font px): a far label keeps a legible floor instead of shrinking to a few pixels
     * like a name tag would, and a TNT right in front of you doesn't get a giant one. A floored label rises so it always
     * clears the block by {@link #GAP_PX}.
     */
    private static final float MIN_TS = 0.7F, MAX_TS = 2.0F, GAP_PX = 2F;
    /** 1.13.2's name-tag plate in font px (the text + 1 each side, 9 tall) and its glass height (grown 10 % each way). */
    private static final float PLATE_PAD = 2F, PLATE_H = 9F, GLASS_H = 10.8F;
    /** Labels beyond this are left out (name tags stop at a similar range). */
    private static final double RANGE_SQ = 48.0 * 48.0;
    private static final float FADE_S = 0.12F;
    private static final int WHITE = 0xFFFFFF;

    private static final float[] MV = new float[16], PJ = new float[16];
    private static boolean reported;
    /** HUD passes so far: a capture made during the world render belongs to the next HUD pass. */
    private static int frame;

    /** One TNT's label: its fade, last projection and world position (for the line-of-sight test), kept by entity id. */
    private static final class Label {
        final int id;
        float alpha;
        int captured = -1;
        float sx, sy, ts, depth, secs;
        double wx, wy, wz;
        Label(int id) { this.id = id; }
    }

    private static final Int2ObjectOpenHashMap<Label> LABELS = new Int2ObjectOpenHashMap<>();
    private static final ArrayList<Label> DRAW = new ArrayList<>();
    private static long lastNanos;

    /**
     * {@code TntEntityRenderer.render} HEAD: {@code (x, y, z)} is the TNT relative to the render origin, under this
     * frame's camera model-view. Project its top through the live GL matrices and keep it for the HUD pass.
     */
    public static void capture(TntEntity tnt, double x, double y, double z, float tickDelta) {
        if (!TntCountdownModule.active() || tnt == null) return;
        try {
            Label l = LABELS.get(tnt.getEntityId());
            if (l == null) {
                l = new Label(tnt.getEntityId());
                LABELS.put(l.id, l);
            }
            l.captured = -1;
            if (x * x + y * y + z * z > RANGE_SQ) return;
            GL11.glGetFloatv(GL11.GL_MODELVIEW_MATRIX, MV);
            GL11.glGetFloatv(GL11.GL_PROJECTION_MATRIX, PJ);
            float px = (float) x, py = (float) (y + TOP_Y), pz = (float) z;
            float ex = MV[0] * px + MV[4] * py + MV[8] * pz + MV[12];
            float ey = MV[1] * px + MV[5] * py + MV[9] * pz + MV[13];
            float ez = MV[2] * px + MV[6] * py + MV[10] * pz + MV[14];
            float ew = MV[3] * px + MV[7] * py + MV[11] * pz + MV[15];
            float cx = PJ[0] * ex + PJ[4] * ey + PJ[8] * ez + PJ[12] * ew;
            float cy = PJ[1] * ex + PJ[5] * ey + PJ[9] * ez + PJ[13] * ew;
            float cw = PJ[3] * ex + PJ[7] * ey + PJ[11] * ez + PJ[15] * ew;
            if (cw <= 0.05F) return;   // behind the camera
            int gw = Mc1132.scaledW(), gh = Mc1132.scaledH();
            float sx = (cx / cw * 0.5F + 0.5F) * gw, sy = (1F - (cy / cw * 0.5F + 0.5F)) * gh;
            if (sx < -64F || sy < -64F || sx > gw + 64F || sy > gh + 96F) return;
            l.sx = sx;
            l.sy = sy;
            l.depth = cw;
            l.ts = FONT_UNIT * PJ[5] * gh * 0.5F / cw;   // GUI pixels per font pixel, as a name tag at that distance
            l.secs = Math.max(0F, tnt.getRemainingFuse() - tickDelta) / 20F;
            l.wx = tnt.prevX + (tnt.x - tnt.prevX) * tickDelta;
            l.wy = tnt.prevY + (tnt.y - tnt.prevY) * tickDelta;
            l.wz = tnt.prevZ + (tnt.z - tnt.prevZ) * tickDelta;
            l.captured = frame;
        } catch (Throwable t) {
            report(t);
        }
    }

    /** HUD stage, before the HUD modules (with the name tags): fade and draw the labels captured this frame, far first. */
    public static void render() {
        int f = frame++;
        if (!TntCountdownModule.active()) {
            if (!LABELS.isEmpty()) LABELS.clear();
            return;
        }
        MinecraftClient mc = Mc1132.mc();
        ClientWorld level = mc.world;
        if (level == null || LABELS.isEmpty()) return;
        try {
            long now = System.nanoTime();
            float dt = lastNanos == 0L ? 0F : Math.min(0.1F, (now - lastNanos) / 1.0e9F);
            lastNanos = now;
            float step = dt / FADE_S;
            Entity viewer = mc.getCameraEntity() != null ? mc.getCameraEntity() : mc.player;
            Vec3d eye = viewer != null ? viewer.getCameraPosVec(mc.method_12143()) : null;

            DRAW.clear();
            ObjectIterator<Label> it = LABELS.values().iterator();
            while (it.hasNext()) {
                Label l = it.next();
                Entity e = level.getEntityById(l.id);
                if (!(e instanceof TntEntity) || !e.isAlive()) {   // exploded or gone: the explosion takes over, no fade
                    it.remove();
                    continue;
                }
                boolean show = l.captured == f && eye != null && visible(level, eye, l.wx, l.wy, l.wz);
                l.alpha = show ? Math.min(1F, l.alpha + step) : Math.max(0F, l.alpha - step);
                if (l.alpha > 0.004F) DRAW.add(l);
                else if (l.captured != f) it.remove();   // out of view and faded: the next capture brings it back
            }
            if (DRAW.isEmpty()) return;
            DRAW.sort((a, b) -> Float.compare(b.depth, a.depth));
            TextRenderer base = mc.textRenderer;
            float time = (now % 60_000_000_000L) / 1.0e9F;
            for (int i = 0; i < DRAW.size(); i++) draw(base, DRAW.get(i), time);
        } catch (Throwable t) {
            report(t);
        }
    }

    /** A line from the camera reaches the TNT's centre or its top without a block in between. */
    private static boolean visible(ClientWorld level, Vec3d eye, double x, double y, double z) {
        return clear(level, eye, new Vec3d(x, y + 0.49, z)) || clear(level, eye, new Vec3d(x, y + 0.95, z));
    }

    private static boolean clear(ClientWorld level, Vec3d eye, Vec3d target) {
        BlockHitResult hit = level.rayTrace(eye, target);   // null when nothing is in the way
        return hit == null || hit.type == BlockHitResult.Type.MISS || hit.pos == null
                || hit.pos.squaredDistanceTo(target) < 0.01;
    }

    private static void draw(TextRenderer base, Label l, float time) {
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
        float cy = l.sy - Math.max(LIFT_BLOCKS * ppb, GLASS_H * bs * 0.5F + GAP_PX);
        float ts = bs * pulse;

        TextRenderer font = NameTagFont.guiRenderer(base, bs);   // sharper PingFang tier when drawn above GUI size
        float tw = font.getStringWidth(str) * ts, th = GlassFont.height() * ts;
        // a name tag's own plate around the text, in the name tags' glass (same padding, corner and scrim)
        float pw = tw + PLATE_PAD * ts, ph = PLATE_H * ts;
        NameTagGlass.glassPlate(l.sx - pw * 0.5F, cy - ph * 0.5F, l.sx + pw * 0.5F, cy + ph * 0.5F, l.alpha);

        int a = Math.round(255F * l.alpha);
        if (a < 8) return;
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translate(l.sx - tw * 0.5F, cy - th * 0.5F, 0F);   // centred on the plate, as a name tag's text
            GlStateManager.scale(ts, ts, 1F);
            font.method_18355(str, 0F, 0F, (a << 24) | rgb);   // draw, no shadow
        } finally {
            GlStateManager.popMatrix();
        }
    }

    private static void report(Throwable t) {
        if (reported) return;
        reported = true;
        System.out.println("[S1mp1e] TNT countdown failed: " + t);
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
