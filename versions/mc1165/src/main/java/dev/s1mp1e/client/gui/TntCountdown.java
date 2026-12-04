package dev.s1mp1e.client.gui;

import dev.s1mp1e.client.module.TntCountdownModule;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.util.ArrayList;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.TntEntity;
import net.minecraft.text.Text;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Matrix4f;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.Vector4f;
import net.minecraft.world.RaycastContext;

/**
 * {@link TntCountdownModule}: a liquid-glass plate above every lit TNT the player can see, with the seconds left on the
 * fuse ("2.4"). The text turns red over the last two seconds and the plate breathes, faster near the end.
 *
 * <p>Placed like the glass name tags ({@link NameTagGlass}): this frame's camera is kept at {@code WorldRenderer.render}
 * HEAD ({@link #camera}), and at the HUD stage ({@link #render}) each TNT's top is projected to GUI space and the label
 * drawn over it at the size a name tag has there (with a legible floor and a cap), in the name tags' own refracting glass
 * plate ({@link NameTagGlass#glassPlate}: same padding, corner and scrim), so the two read as one family.
 *
 * <p><b>Fair play.</b> No label through walls: a TNT only gets one while a line from the camera reaches its centre or
 * its top without hitting a block, so it never tells you about TNT you could not see. The fuse is the game's own synced
 * value. Labels fade in and out (~120 ms) instead of popping when the TNT comes into or leaves sight.
 *
 * <p>1.16.5 uses Mojang's own {@link Matrix4f}/{@link Vector4f} (JOML came in 1.19.3); the fuse counting down is {@code getFuseTimer} (before 1.17 {@code getFuse} is the starting value).
 */
public final class TntCountdown {
    private TntCountdown() {
    }

    /** Labels beyond this are left out (name tags stop at a similar range). */
    private static final double RANGE_SQ = 48.0 * 48.0;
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
    /** A name tag's plate in font px (the text + 1 wide, 10 tall) and its glass height (grown 10 % top and bottom). */
    private static final float PLATE_PAD = 1F, PLATE_H = 10F, GLASS_H = 12F;
    private static final float FADE_S = 0.12F;
    private static final int WHITE = 0xFFFFFF;

    private static boolean haveCamera;
    private static Matrix4f VIEW_PROJ = new Matrix4f();
    private static float focal;
    private static double camX, camY, camZ;
    private static boolean reported;
    /** The entity the raycast is made for (there is no ShapeContext-only RaycastContext constructor before 1.21). */
    private static Entity viewer;

    /** One TNT's label: its fade and last projection, kept by entity id. */
    private static final class Label {
        float alpha;
        boolean seen;
        float sx, sy, ts, depth, secs;
    }

    private static final Int2ObjectOpenHashMap<Label> LABELS = new Int2ObjectOpenHashMap<>();
    private static final ArrayList<Label> DRAW = new ArrayList<>();
    private static long lastNanos;

    /**
     * {@code WorldRenderer.render} HEAD: keep this frame's camera. {@code viewRotation} is the {@code MatrixStack}'s matrix
     * there: 1.16.5 rotates that stack by the camera's pitch and yaw before rendering the world (the name tags get the
     * rotation baked into each label's pose instead).
     */
    public static void camera(Matrix4f projection, Matrix4f viewRotation, Vec3d pos) {
        if (!TntCountdownModule.active() || projection == null || viewRotation == null || pos == null) {
            haveCamera = false;
            return;
        }
        VIEW_PROJ = projection.copy();   // 1.16.5 Matrix4f has no load()
        VIEW_PROJ.multiply(viewRotation);
        Vector4f f = new Vector4f(0F, 1F, 0F, 0F);   // the projection's m11 (this math library has no getter for it)
        f.transform(projection);
        focal = f.getY();
        camX = pos.x;
        camY = pos.y;
        camZ = pos.z;
        haveCamera = true;
    }

    /** HUD stage, before the HUD modules (with the name tags): project and draw the labels, far first. */
    public static void render(MatrixStack matrices) {
        if (!TntCountdownModule.active()) {
            if (!LABELS.isEmpty()) LABELS.clear();
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        ClientWorld level = mc.world;
        if (level == null || !haveCamera) return;
        try {
            long now = net.minecraft.util.Util.getMeasuringTimeNano();
            float dt = lastNanos == 0L ? 0F : Math.min(0.1F, (now - lastNanos) / 1.0e9F);
            lastNanos = now;
            float step = dt / FADE_S;
            float pt = mc.getTickDelta();
            viewer = mc.getCameraEntity() != null ? mc.getCameraEntity() : mc.player;
            if (viewer == null) return;
            int gw = mc.getWindow().getScaledWidth(), gh = mc.getWindow().getScaledHeight();
            Vec3d eye = new Vec3d(camX, camY, camZ);

            for (Label l : LABELS.values()) l.seen = false;
            for (Entity e : level.getEntities()) {
                if (!(e instanceof TntEntity) || !e.isAlive()) continue;
                TntEntity tnt = (TntEntity) e;
                Vec3d p = new Vec3d(MathHelper.lerp(pt, tnt.prevX, tnt.getX()), MathHelper.lerp(pt, tnt.prevY, tnt.getY()),
                        MathHelper.lerp(pt, tnt.prevZ, tnt.getZ()));
                double dx = p.x - camX, dy = p.y - camY, dz = p.z - camZ;
                if (dx * dx + dy * dy + dz * dz > RANGE_SQ) continue;
                Label l = LABELS.get(tnt.getEntityId());
                if (l == null) {
                    l = new Label();
                    LABELS.put(tnt.getEntityId(), l);
                }
                l.seen = true;
                boolean show = project(l, dx, dy + TOP_Y, dz, gw, gh) && visible(level, eye, p);
                l.secs = Math.max(0F, tnt.getFuseTimer() - pt) / 20F;
                l.alpha = show ? Math.min(1F, l.alpha + step) : Math.max(0F, l.alpha - step);
            }

            DRAW.clear();
            ObjectIterator<Label> it = LABELS.values().iterator();
            while (it.hasNext()) {
                Label l = it.next();
                if (!l.seen) {   // exploded or gone: the explosion takes over, no fade
                    it.remove();
                    continue;
                }
                if (l.alpha > 0.004F) DRAW.add(l);
            }
            if (DRAW.isEmpty()) return;
            DRAW.sort((a, b) -> Float.compare(b.depth, a.depth));
            TextRenderer font = mc.textRenderer;
            float time = (now % 60_000_000_000L) / 1.0e9F;
            for (int i = 0; i < DRAW.size(); i++) draw(matrices, font, DRAW.get(i), time);
        } catch (Throwable t) {
            if (!reported) {
                reported = true;
                System.out.println("[S1mp1e] TNT countdown failed: " + t);
            }
        }
    }

    /**
     * Camera-relative anchor (the TNT's top centre) → GUI position, name-tag font scale and depth; false when behind the
     * camera or off screen.
     */
    private static boolean project(Label l, double dx, double dy, double dz, int gw, int gh) {
        Vector4f v = new Vector4f((float) dx, (float) dy, (float) dz, 1F);
        v.transform(VIEW_PROJ);
        float w = v.getW();
        if (w <= 0.05F) return false;
        float sx = (v.getX() / w * 0.5F + 0.5F) * gw;
        float sy = (1F - (v.getY() / w * 0.5F + 0.5F)) * gh;
        if (sx < -64F || sy < -64F || sx > gw + 64F || sy > gh + 96F) return false;
        l.sx = sx;
        l.sy = sy;
        l.depth = w;
        l.ts = FONT_UNIT * focal * gh * 0.5F / w;   // GUI pixels per font pixel, as a name tag at that distance
        return true;
    }

    /** A line from the camera reaches the TNT's centre or its top without a block in between. */
    private static boolean visible(ClientWorld level, Vec3d eye, Vec3d feet) {
        return clear(level, eye, feet.add(0.0, 0.49, 0.0)) || clear(level, eye, feet.add(0.0, 0.95, 0.0));
    }

    private static boolean clear(ClientWorld level, Vec3d eye, Vec3d target) {
        HitResult hit = level.raycast(new RaycastContext(eye, target, RaycastContext.ShapeType.VISUAL,
                RaycastContext.FluidHandling.NONE, viewer));
        return hit.getType() == HitResult.Type.MISS || hit.getPos().squaredDistanceTo(target) < 0.01;
    }

    private static void draw(MatrixStack matrices, TextRenderer font, Label l, float time) {
        float secs = l.secs;
        int tenths = (int) Math.ceil(secs * 10F - 1e-3F);
        String str = (tenths / 10) + "." + (tenths % 10);
        // the last two seconds turn the text toward the warning colour
        float warn = secs >= 2F ? 0F : 1F - secs / 2F;
        int rgb = mix(WHITE, TntCountdownModule.warnColour() & 0xFFFFFF, warn * warn);
        // a slow breath, quicker over the last two seconds
        float pulse = TntCountdownModule.pulse() ? 1F + 0.05F * (0.5F - 0.5F * (float) Math.cos(time * Math.PI * 2.0 * (1.0 + 2.0 * warn))) : 1F;

        // size: the name tag's, kept between the floor and the cap; the centre stays put while the label breathes
        float base = Math.max(MIN_TS, Math.min(MAX_TS, l.ts));
        float ppb = l.ts / FONT_UNIT;   // GUI px per block at the TNT
        float cy = l.sy - Math.max(LIFT_BLOCKS * ppb, GLASS_H * base * 0.5F + GAP_PX);
        float ts = base * pulse;

        Text text = NameTagFont.guiText(str, base);   // sharper PingFang tier when drawn above GUI size
        float tw = font.getWidth(text) * ts, th = GlassFont.height() * ts;
        // a name tag's own plate around the text, in the name tags' glass (same padding, corner and scrim)
        float pw = tw + PLATE_PAD * ts, ph = PLATE_H * ts;
        NameTagGlass.glassPlate(l.sx - pw * 0.5F, cy - ph * 0.5F, l.sx + pw * 0.5F, cy + ph * 0.5F, l.alpha);

        int a = Math.round(255F * l.alpha);
        if (a < 8) return;
        matrices.push();
        try {
            matrices.translate(l.sx - tw * 0.5F, cy - th * 0.5F, 0F);   // centred on the plate, as a name tag's text
            matrices.scale(ts, ts, 1F);
            font.draw(matrices, text, 0F, 0F, (a << 24) | rgb);
        } finally {
            matrices.pop();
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
