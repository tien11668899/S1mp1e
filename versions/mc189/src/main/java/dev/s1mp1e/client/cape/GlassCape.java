package dev.s1mp1e.client.cape;

import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.ModuleManager;
import dev.s1mp1e.client.module.GlassCapeModule;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.entity.Entity;
import net.minecraft.util.MathHelper;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;

/**
 * {@link GlassCapeModule}'s cape: cloth simulated on the CPU, drawn as liquid glass right after the world.
 *
 * <p><b>Cloth.</b> A chain of {@link #ROWS} points hangs from the top of the player's back (the vanilla cape's spot:
 * shoulder height, just behind the body). Each point is integrated with Verlet at a fixed 120 Hz (gravity, damping);
 * then the chain is pulled back to its length (follow-the-leader from the anchor) and kept behind the back plane,
 * leaning out a little with depth, and within the shoulders' width, and a bending pass smooths out kinks. Each step
 * takes the shoulders (the player's interpolated position and body yaw) at that step's own moment, and frames between
 * steps draw the last two states blended, so walking trails the cape behind, turning swings it, falling lifts it and
 * sneaking tips it back without ripples. The strip is the vanilla cape's 10 x 16 px, along the body's right vector.
 *
 * <p><b>Glass.</b> At Forge's {@code RenderWorldLastEvent}, after the translucent pass and just before the hand, the
 * frame's world (with the player's own body in it) is copied, then the strip is drawn into the main target,
 * depth-tested against the world (no depth write, both sides) with
 * {@code glass_cape.vsh/.fsh}: the copy refracted along the surface normal, more toward the rim and at grazing angles,
 * with a little dispersion and frost, a bright rim and a Fresnel edge. The strip goes out as one immediate-mode
 * triangle list (16 segments x 2 triangles), the way the other glass on this version draws its quads.
 *
 * <p>1.8.9 (Forge, MCP names) port of the 26.3 class (from the 1.12.2 port). No matrix stack: the strip is drawn at
 * {@code RenderWorldLastEvent} ({@code EntityRenderer.renderWorldPass}, right before the hand), where GL's own
 * modelview (the eye offset, the camera's rotation and the view bob) and projection are still the world's, so the
 * vertex shader places it with {@code gl_ModelViewProjectionMatrix} as the entities are placed, from positions
 * relative to the render origin (the view entity's interpolated feet). The frame's game time is the change in
 * {@code ticksExisted + partialTicks} (the clock the positions are interpolated with; 1.8.9 has no frame-delta
 * getter; the partial tick comes with the event). The rest as on the GL 2.1 line, on LWJGL 2: our own GLSL 120
 * program off the classpath, our own scene texture filled with {@code glCopyTexSubImage2D} from the main target's
 * framebuffer ({@code framebufferObject}, bound through {@code OpenGlHelper}), vanilla's alpha test off for the draw,
 * and every GL state the draw touches read first and put back exactly as it was, so vanilla's {@code GlStateManager}
 * caches stay true. Positions are fields; there is no elytra and no swimming pose yet.
 *
 * <p>Only the local player, in third person, and not while the Dragon Wings, an elytra, invisibility, swimming,
 * gliding, sleeping or spectating own the back. Render thread only.
 */
public final class GlassCape {
    private GlassCape() {
    }

    /** Segments down the cape (rows = segments + 1); the shaders share these sizes. */
    static final int SEGS = 16;
    private static final int ROWS = SEGS + 1;
    /** The vanilla cape: 10 x 16 px on the player model (0.9375 blocks per 16 px). */
    private static final double WIDTH = 10.0D / 16.0D * 0.9375D;
    private static final double LENGTH = 16.0D / 16.0D * 0.9375D;
    private static final double STEP = 1.0D / 120.0D;
    /** The player's own gravity (0.08 blocks / tick²), so a fall doesn't leave the cape floating behind. */
    private static final double GRAVITY = 32.0D;      // blocks / s²
    /** Velocity kept per step = linear air drag of 3 / s. */
    private static final double DAMP = 0.975D;
    private static final double OUT_LEAN = 0.012D;    // how far each row leans out from the back plane
    /** Sideways room: almost none (a one-chain strip shears if it can swing sideways). */
    private static final double SIDE = 0.05D;
    /** The highest a point may lift: about 80° from hanging straight, so a fall or a dash never throws it over the head. */
    private static final double LIFT_COS = 0.17D;
    /** Bending stiffness: each step pulls every inner point this far toward the middle of its neighbours. */
    private static final double BEND = 0.6D;
    /** At most this many steps in one frame (a long hitch drops the rest rather than catching up). */
    private static final int MAX_STEPS = 12;
    /** Substeps keep the shoulders' move per substep under this fraction of a segment, up to MAX_SUB per step. */
    private static final double SUB_FRAC = 0.3D;
    private static final double MAX_SUB = 32.0D;

    // ---- cloth (world space) ----
    private static final double[] X = new double[ROWS], Y = new double[ROWS], Z = new double[ROWS];
    private static final double[] PX = new double[ROWS], PY = new double[ROWS], PZ = new double[ROWS];
    /** The state one step earlier: frames between two steps are drawn between it and the current state. */
    private static final double[] QX = new double[ROWS], QY = new double[ROWS], QZ = new double[ROWS];
    /** What this frame draws: the last two states blended, hung from this frame's shoulders. */
    private static final double[] DX = new double[ROWS], DY = new double[ROWS], DZ = new double[ROWS];
    private static boolean hanging;
    /** The anchors the previous and the current state were stepped with. */
    private static double qax, qay, qaz, cax, cay, caz;
    /** The last frame's anchor and body yaw: each step's anchor is taken at the step's own moment between frames. */
    private static double lax, lay, laz, lyaw;
    /** Time since the current state's step. */
    private static double acc;
    /** The last substep's length: Verlet carries velocity as a displacement, rescaled when the substep changes. */
    private static double hPrev = STEP;
    private static boolean lastCrouch;
    private static Object lastWorld, lastPlayer;
    /** The last frame was inside a teleport's one-tick slide (see run). */
    private static boolean wasSliding;
    /** The last frame's game time in ticks (ticksExisted + partial tick). */
    private static double lastGameT;

    // ---- this frame's camera position (the strip is sent relative to it) ----
    private static double camX, camY, camZ;

    // ---- GL ----
    private static boolean failed;
    /** {@code GL_FRAMEBUFFER_BINDING}: the same enum for GL 3.0, ARB and EXT framebuffer objects. */
    private static final int GL_FRAMEBUFFER_BINDING = 0x8CA6;
    private static int program, scene, sw, sh;
    private static int uParams, uTint, uScreen, uSampler;
    /** Each row's outward normal this frame (world orientation). */
    private static final float[] NX = new float[ROWS], NY = new float[ROWS], NZ = new float[ROWS];
    private static final IntBuffer VIEWPORT = BufferUtils.createIntBuffer(16);

    /** Forge: {@code RenderWorldLastEvent} (registered in {@code S1mp1eGlass}), after the world and before the hand. */
    public static final class Hook {
        @SubscribeEvent
        public void onWorldLast(RenderWorldLastEvent e) {
            render(e.partialTicks);
        }
    }

    /** The partial tick of the frame being drawn (handed in with the event). */
    private static float framePt;

    /** {@code RenderWorldLastEvent}, before the hand: step the cloth and draw it over the finished world. */
    public static void render(float partialTicks) {
        if (failed || !GlassCapeModule.active()) return;
        framePt = partialTicks;
        try {
            run();
        } catch (Throwable t) {
            failed = true;   // once per session: the module stays on but draws nothing
            release();
            System.out.println("[S1mp1e] glass cape unavailable: " + t);
        }
    }

    /** Drop the scene copy and let the cloth hang fresh next time (module off, a failure). */
    public static void release() {
        if (!Minecraft.getMinecraft().isCallingFromMinecraftThread()) {
            Minecraft.getMinecraft().addScheduledTask(GlassCape::release);
            return;
        }
        if (scene != 0) GL11.glDeleteTextures(scene);
        scene = 0;
        sw = 0;
        sh = 0;
        hanging = false;
    }

    /** The vanilla cape feature stands down on the local player while the glass cape owns the back (no render states on this version). */
    public static boolean replacesCapeOn(AbstractClientPlayer player) {
        if (!GlassCapeModule.active() || player == null) return false;
        EntityPlayerSP p = Minecraft.getMinecraft().thePlayer;
        return p != null && player == p && !wingsOn();
    }

    private static boolean wingsOn() {
        Module wings = ModuleManager.byName("DragonWings");
        return wings != null && wings.enabled;
    }

    private static boolean shows(Minecraft mc, EntityPlayerSP p) {
        if (mc.gameSettings.thirdPersonView == 0 || mc.getRenderViewEntity() != p) return false;
        if (p.isInvisible() || p.isPlayerSleeping() || p.isSpectator()) return false;   // (no elytra or swimming in 1.8.9)
        return !wingsOn();
    }

    private static void run() {
        Minecraft mc = Minecraft.getMinecraft();
        EntityPlayerSP p = mc.thePlayer;
        if (p == null || mc.theWorld == null) return;
        float pt = framePt;
        // the frame's game time, from the clock the positions are interpolated with: ticks lived plus the partial tick
        // (1.8.9 has no frame-delta getter); a new player entity (a respawn) or a clock going back hangs the cape fresh
        double gameT = p.ticksExisted + pt;
        double dtRaw = p == lastPlayer && gameT >= lastGameT ? (gameT - lastGameT) * 0.05D : 0.0D;
        double dt = Math.min(dtRaw, 0.1D);
        if (mc.theWorld != lastWorld || p != lastPlayer || gameT < lastGameT) {
            lastWorld = mc.theWorld;
            hanging = false;
        }
        lastPlayer = p;
        lastGameT = gameT;
        if (!shows(mc, p)) {
            hanging = false;   // hang fresh when it shows again
            return;
        }
        // ---- the body frame this frame ----
        // where the renderer draws the body: lastTickPos lerped, the body yaw (renderYawOffset) lerped the short way
        double feetX = p.lastTickPosX + (p.posX - p.lastTickPosX) * pt;
        double feetY = p.lastTickPosY + (p.posY - p.lastTickPosY) * pt;
        double feetZ = p.lastTickPosZ + (p.posZ - p.lastTickPosZ) * pt;
        double yaw = p.prevRenderYawOffset + MathHelper.wrapAngleTo180_double(p.renderYawOffset - p.prevRenderYawOffset) * pt;
        // a teleport: 1.8's client keeps the old lastTickPos for the rest of that tick, so the body slides to the new
        // spot over up to 50 ms. The cape hangs straight from the sliding shoulders until the tick catches up, and once
        // more on the frame after (the slide's last stretch is covered in one frame: dragged, the cloth whipped back)
        double tmx = p.posX - p.lastTickPosX, tmy = p.posY - p.lastTickPosY, tmz = p.posZ - p.lastTickPosZ;
        boolean sliding = tmx * tmx + tmy * tmy + tmz * tmz > 16.0D;
        boolean teleporting = sliding || wasSliding;
        wasSliding = sliding;
        double yr = Math.toRadians(yaw);
        double fx = -Math.sin(yr), fz = Math.cos(yr);   // forward
        double rx = -fz, rz = fx;                       // right
        double s = 1.0D;   // 1.8.9: players have no scale attribute
        boolean crouch = p.isSneaking();
        double shoulder = (crouch ? 1.12D : 1.40D) * s;
        double back = (crouch ? 0.30D : 0.15D) * s;
        double nax = feetX - fx * back, nay = feetY + shoulder, naz = feetZ - fz * back;
        double seg = LENGTH * GlassCapeModule.lengthScale() * s / SEGS;

        // ---- cloth ----
        // Fixed 120 Hz steps. Each step takes the shoulders where they were at that step's own moment (between the
        // last frame and this one), so the cloth never sees the anchor speed up or stall with the frame rate; frames
        // between steps draw the last two states blended (one step behind), so the shape never stutters.
        double jx = nax - lax, jy = nay - lay, jz = naz - laz;
        if (!hanging || teleporting || jx * jx + jy * jy + jz * jz > 16.0D) {
            hang(nax, nay, naz, fx, fz, seg);
            System.arraycopy(X, 0, QX, 0, ROWS);
            System.arraycopy(Y, 0, QY, 0, ROWS);
            System.arraycopy(Z, 0, QZ, 0, ROWS);
            qax = cax = nax;
            qay = cay = nay;
            qaz = caz = naz;
            hanging = true;
            acc = 0.0D;
        } else {
            if (crouch != lastCrouch) {
                // a pose change, not motion: the shoulders drop and move back at once, and the cape goes with them
                double db = back - (lastCrouch ? 0.30D : 0.15D) * s, dy = shoulder - (lastCrouch ? 1.12D : 1.40D) * s;
                carry(-fx * db, dy, -fz * db);
            }
            if (dtRaw > dt + 1.0E-6D) {
                // a hitch longer than the clamp: the shoulders' move beyond dt is carried rigidly, not felt as speed
                // (the cloth took a 3.8-block lunge in one clamped 0.1 s frame as 38 blocks/s and folded on landing)
                double ex = 1.0D - dt / dtRaw;
                carry((nax - lax) * ex, (nay - lay) * ex, (naz - laz) * ex);
            }
            acc += dt;
            int n = (int) Math.floor(acc / STEP);
            if (n > MAX_STEPS) {
                acc -= (n - MAX_STEPS) * STEP;
                n = MAX_STEPS;
            }
            for (int k = 1; k <= n; k++) {
                // where between the last frame (0) and this one (1) this step's moment falls
                double a = dt > 0.0D ? MathHelper.clamp_double(1.0D - (acc - k * STEP) / dt, 0.0D, 1.0D) : 1.0D;
                double ky = Math.toRadians(lyaw + a * MathHelper.wrapAngleTo180_double(yaw - lyaw));
                double kfx = -Math.sin(ky), kfz = Math.cos(ky);
                System.arraycopy(X, 0, QX, 0, ROWS);
                System.arraycopy(Y, 0, QY, 0, ROWS);
                System.arraycopy(Z, 0, QZ, 0, ROWS);
                qax = cax;
                qay = cay;
                qaz = caz;
                double tx = lax + (nax - lax) * a, ty = lay + (nay - lay) * a, tz = laz + (naz - laz) * a;
                // split the step so the shoulders move at most SUB_FRAC of a segment per substep
                double mx = tx - cax, my = ty - cay, mz = tz - caz;
                int m = (int) MathHelper.clamp_double(Math.ceil(Math.sqrt(mx * mx + my * my + mz * mz) / (SUB_FRAC * seg)), 1.0D, MAX_SUB);
                for (int j = 1; j <= m; j++) {
                    double t = (double) j / m;
                    step(cax + mx * t, cay + my * t, caz + mz * t, kfx, kfz, -kfz, kfx, seg, STEP / m);
                }
                cax = tx;
                cay = ty;
                caz = tz;
            }
            acc -= n * STEP;
        }
        lax = nax;
        lay = nay;
        laz = naz;
        lyaw = yaw;
        lastCrouch = crouch;

        // the last two states blended, each as an offset from its own anchor, hung from this frame's shoulders
        double al = MathHelper.clamp_double(acc / STEP, 0.0D, 1.0D);
        for (int i = 0; i < ROWS; i++) {
            DX[i] = nax + (QX[i] - qax) * (1.0D - al) + (X[i] - cax) * al;
            DY[i] = nay + (QY[i] - qay) * (1.0D - al) + (Y[i] - cay) * al;
            DZ[i] = naz + (QZ[i] - qaz) * (1.0D - al) + (Z[i] - caz) * al;
        }
        // the render origin: the view entity's interpolated feet (the modelview holds the eye offset and the rotation)
        Entity cam = mc.getRenderViewEntity();
        camX = cam.lastTickPosX + (cam.posX - cam.lastTickPosX) * pt;
        camY = cam.lastTickPosY + (cam.posY - cam.lastTickPosY) * pt;
        camZ = cam.lastTickPosZ + (cam.posZ - cam.lastTickPosZ) * pt;
        if (trace != null) trace(nax, nay, naz, yaw, fx, fz, rx, rz, dt);
        draw(mc, rx, rz, WIDTH * s * 0.5D);
    }

    // ---- test trace (DevShot cape mode): per frame, the drawn chain's normal angles and the bottom's offset ----
    private static java.io.PrintWriter trace;
    private static String traceTag = "";

    public static void traceTo(java.io.PrintWriter w) {
        trace = w;
    }

    public static void traceTag(String tag) {
        traceTag = tag;
    }

    private static void trace(double nax, double nay, double naz, double yaw, double fx, double fz, double rx, double rz, double dt) {
        StringBuilder b = new StringBuilder(256);
        b.append(System.nanoTime()).append(',').append(traceTag).append(',')
                .append(String.format(Locale.ROOT, "%.5f,%.4f,%.4f,%.4f,%.2f", dt, nax, nay, naz, yaw));
        for (int i = 0; i < ROWS; i++) {
            int a = Math.max(0, Math.min(i - 1, ROWS - 3)), c = Math.min(ROWS - 1, Math.max(i + 1, 2));
            double tf = (DX[c] - DX[a]) * fx + (DZ[c] - DZ[a]) * fz, ty = DY[c] - DY[a];
            b.append(String.format(Locale.ROOT, ",%.2f", Math.toDegrees(Math.atan2(tf, -ty))));
        }
        double ox = DX[ROWS - 1] - nax, oy = DY[ROWS - 1] - nay, oz = DZ[ROWS - 1] - naz;
        b.append(String.format(Locale.ROOT, ",%.4f,%.4f,%.4f", ox * fx + oz * fz, oy, ox * rx + oz * rz));
        trace.println(b);
    }

    private static void hang(double x, double y, double z, double fx, double fz, double seg) {
        for (int i = 0; i < ROWS; i++) {
            X[i] = x - fx * OUT_LEAN * i;
            Y[i] = y - seg * i;
            Z[i] = z - fz * OUT_LEAN * i;
            PX[i] = X[i];
            PY[i] = Y[i];
            PZ[i] = Z[i];
        }
        hPrev = STEP;
    }

    /** Move the whole cloth, both states and their anchors, rigidly (velocities unchanged). */
    private static void carry(double x, double y, double z) {
        for (int i = 0; i < ROWS; i++) {
            X[i] += x;
            Y[i] += y;
            Z[i] += z;
            PX[i] += x;
            PY[i] += y;
            PZ[i] += z;
            QX[i] += x;
            QY[i] += y;
            QZ[i] += z;
        }
        cax += x;
        cay += y;
        caz += z;
        qax += x;
        qay += y;
        qaz += z;
        lax += x;
        lay += y;
        laz += z;
    }

    /** One Verlet substep of h seconds (the drag and the bending scaled to h), then the constraints. */
    private static void step(double x, double y, double z, double fx, double fz, double rx, double rz, double seg, double h) {
        double keep = Math.pow(DAMP, h / STEP) * (h / hPrev), g = GRAVITY * h * h;
        for (int i = 1; i < ROWS; i++) {
            double vx = (X[i] - PX[i]) * keep, vy = (Y[i] - PY[i]) * keep, vz = (Z[i] - PZ[i]) * keep;
            PX[i] = X[i];
            PY[i] = Y[i];
            PZ[i] = Z[i];
            X[i] += vx;
            Y[i] += vy - g;
            Z[i] += vz;
        }
        hPrev = h;
        constrain(x, y, z, fx, fz, rx, rz, seg);
        // bending: smooth out kinks (the midpoint of two neighbours already satisfies the back plane, the side limit
        // and the lift cone, all convex), then restore the lengths
        double bend = 1.0D - Math.pow(1.0D - BEND, h / STEP);
        for (int i = 1; i < ROWS - 1; i++) {
            X[i] += bend * ((X[i - 1] + X[i + 1]) * 0.5D - X[i]);
            Y[i] += bend * ((Y[i - 1] + Y[i + 1]) * 0.5D - Y[i]);
            Z[i] += bend * ((Z[i - 1] + Z[i + 1]) * 0.5D - Z[i]);
        }
        constrain(x, y, z, fx, fz, rx, rz, seg);
    }

    /** Length (from the anchor down), behind the back (leaning out with depth), within the shoulders. */
    private static void constrain(double x, double y, double z, double fx, double fz, double rx, double rz, double seg) {
        X[0] = x;
        Y[0] = y;
        Z[0] = z;
        PX[0] = x;
        PY[0] = y;
        PZ[0] = z;
        for (int it = 0; it < 3; it++) {
            for (int i = 1; i < ROWS; i++) {
                double dx = X[i] - X[i - 1], dy = Y[i] - Y[i - 1], dz = Z[i] - Z[i - 1];
                double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (d < 1.0E-6D) {
                    dx = 0.0D;
                    dy = -1.0D;
                    dz = 0.0D;
                    d = 1.0D;
                }
                double k = seg / d;
                X[i] = X[i - 1] + dx * k;
                Y[i] = Y[i - 1] + dy * k;
                Z[i] = Z[i - 1] + dz * k;
                double ux = X[i] - x, uy = Y[i] - y, uz = Z[i] - z;
                double maxUp = -LIFT_COS * Math.sqrt(ux * ux + uy * uy + uz * uz);
                if (uy > maxUp) Y[i] = y + maxUp;   // lifted, never over the shoulders
                double ox = X[i] - x, oz = Z[i] - z;
                double ahead = ox * fx + oz * fz;   // > limit: into the body
                double limit = -OUT_LEAN * i;
                if (ahead > limit) {
                    X[i] -= fx * (ahead - limit);
                    Z[i] -= fz * (ahead - limit);
                }
                double side = ox * rx + oz * rz;
                if (side > SIDE) {
                    X[i] -= rx * (side - SIDE);
                    Z[i] -= rz * (side - SIDE);
                } else if (side < -SIDE) {
                    X[i] -= rx * (side + SIDE);
                    Z[i] -= rz * (side + SIDE);
                }
            }
        }
    }

    // ---- glass (GLSL 120, immediate mode, like the other glass on this version) ----

    private static void draw(Minecraft mc, double rx, double rz, double halfWidth) {
        Framebuffer fb = mc.getFramebuffer();
        if (fb == null || fb.framebufferObject <= 0 || fb.framebufferTextureWidth <= 0 || fb.framebufferTextureHeight <= 0) return;
        int w = fb.framebufferTextureWidth, h = fb.framebufferTextureHeight;

        // each row's outward normal: two segments around the row, at the ends too
        for (int i = 0; i < ROWS; i++) {
            int a = Math.max(0, Math.min(i - 1, ROWS - 3)), b = Math.min(ROWS - 1, Math.max(i + 1, 2));
            double tx = DX[b] - DX[a], ty = DY[b] - DY[a], tz = DZ[b] - DZ[a];
            double nx = ty * rz, ny = tz * rx - tx * rz, nz = -ty * rx;   // tangent x right: away from the back
            double nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (nl < 1.0E-9D) {
                nx = -rz;
                ny = 0.0D;
                nz = rx;
                nl = 1.0D;
            }
            NX[i] = (float) (nx / nl);
            NY[i] = (float) (ny / nl);
            NZ[i] = (float) (nz / nl);
        }
        float hx = (float) (rx * halfWidth), hz = (float) (rz * halfWidth);

        // every GL state the draw touches, put back in the finally below
        int prevFbo = GL11.glGetInteger(GL_FRAMEBUFFER_BINDING);
        VIEWPORT.clear();
        GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT);
        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevUnit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        int srcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB), dstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int srcA = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA), dstA = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        int depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        boolean alphaTest = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        try {
            if (program == 0) build();
            ensureScene(w, h);

            // the finished world, the player's own body included: what the glass bends
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, fb.framebufferObject);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, scene);
            GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, w, h);

            GL11.glViewport(0, 0, w, h);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glDepthMask(false);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL11.GL_ALPHA_TEST);   // the anti-aliased silhouette fades below vanilla's 0.1 cut-off
            // blended only at the silhouette: the shader fades the outer screen pixel for anti-aliased edges
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL20.glUseProgram(program);
            // the world's own modelview and projection place the strip (gl_ModelViewProjectionMatrix in the shader)
            GL20.glUniform4f(uParams, 10.0F, 16.0F * GlassCapeModule.lengthScale(), GlassCapeModule.refractionStrength(), 0.0F);
            int tint = GlassCapeModule.tintColour();
            GL20.glUniform4f(uTint, ((tint >> 16) & 0xFF) / 255.0F, ((tint >> 8) & 0xFF) / 255.0F, (tint & 0xFF) / 255.0F,
                    ((tint >>> 24) & 0xFF) / 255.0F);
            GL20.glUniform4f(uScreen, w, h, 0.0F, 0.0F);
            GL20.glUniform1i(uSampler, 0);
            // 16 segments x 2 triangles: (top-left, top-right, bottom-left), (bottom-left, top-right, bottom-right)
            GL11.glBegin(GL11.GL_TRIANGLES);
            for (int s = 0; s < SEGS; s++) {
                vertex(s, 0, hx, hz);
                vertex(s, 1, hx, hz);
                vertex(s + 1, 0, hx, hz);
                vertex(s + 1, 0, hx, hz);
                vertex(s, 1, hx, hz);
                vertex(s + 1, 1, hx, hz);
            }
            GL11.glEnd();
        } finally {
            GL20.glUseProgram(prevProgram);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);   // unit 0 is still the active one
            GL13.glActiveTexture(prevUnit);
            cap(GL11.GL_BLEND, blend);
            GL14.glBlendFuncSeparate(srcRgb, dstRgb, srcA, dstA);
            cap(GL11.GL_DEPTH_TEST, depth);
            GL11.glDepthFunc(depthFunc);
            GL11.glDepthMask(depthMask);
            cap(GL11.GL_CULL_FACE, cull);
            cap(GL11.GL_SCISSOR_TEST, scissor);
            cap(GL11.GL_ALPHA_TEST, alphaTest);
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, prevFbo);
            GL11.glViewport(VIEWPORT.get(0), VIEWPORT.get(1), VIEWPORT.get(2), VIEWPORT.get(3));
        }
    }

    /** One corner of the strip: row i, left (col 0, u = 0) or right (col 1, u = 1), camera-relative. */
    private static void vertex(int row, int col, float hx, float hz) {
        float cx = (float) (DX[row] - camX), cy = (float) (DY[row] - camY), cz = (float) (DZ[row] - camZ);
        float sgn = col == 0 ? -1.0F : 1.0F;
        GL11.glTexCoord2f(col, row / (float) SEGS);
        GL11.glNormal3f(NX[row], NY[row], NZ[row]);
        GL11.glVertex3f(cx + sgn * hx, cy, cz + sgn * hz);
    }

    private static void cap(int cap, boolean on) {
        if (on) GL11.glEnable(cap);
        else GL11.glDisable(cap);
    }

    /** (Re)allocate the scene copy at the main target's size. The caller has saved the texture binding. */
    private static void ensureScene(int w, int h) {
        if (scene != 0 && sw == w && sh == h) return;
        if (scene != 0) GL11.glDeleteTextures(scene);
        scene = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, scene);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (java.nio.ByteBuffer) null);
        sw = w;
        sh = h;
    }

    /** The program, once. The caller has saved the program binding. */
    private static void build() {
        int vs = compile(GL20.GL_VERTEX_SHADER, read("glass_cape.vsh"), "glass_cape.vsh");
        int fs = compile(GL20.GL_FRAGMENT_SHADER, read("glass_cape.fsh"), "glass_cape.fsh");
        int p = GL20.glCreateProgram();
        GL20.glAttachShader(p, vs);
        GL20.glAttachShader(p, fs);
        GL20.glLinkProgram(p);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(p, 4096);
            GL20.glDeleteProgram(p);
            throw new IllegalStateException("glass_cape link failed: " + log);
        }
        uParams = GL20.glGetUniformLocation(p, "Params");
        uTint = GL20.glGetUniformLocation(p, "Tint");
        uScreen = GL20.glGetUniformLocation(p, "Screen");
        uSampler = GL20.glGetUniformLocation(p, "InSampler");
        program = p;
    }

    private static int compile(int type, String src, String label) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(id, 4096);
            GL20.glDeleteShader(id);
            throw new IllegalStateException(label + " compile failed: " + log);
        }
        return id;
    }

    /** Straight off the classpath, like the other glass programs (Java 8: read by hand). */
    private static String read(String name) {
        String path = "/assets/s1mp1e/shaders/" + name;
        try (InputStream in = GlassCape.class.getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing " + path);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
