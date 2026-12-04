package dev.s1mp1e.client.cape;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.ModuleManager;
import dev.s1mp1e.client.module.GlassCapeModule;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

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
 * <p><b>Glass.</b> At {@code LevelRenderer.render} TAIL the frame's world (with the player's own body in it) is copied,
 * then the strip is drawn into the main target, depth-tested against the world (reversed Z, no depth write, both sides)
 * with {@code glass_cape.vsh/.fsh}: the copy refracted along the surface normal, more toward the rim and at grazing
 * angles, with a little dispersion and frost, a bright rim and a Fresnel edge, the S1mp1e glass look in 3D. The
 * vertices live in a uniform buffer read by {@code gl_VertexID}, so there is no vertex buffer at all.
 *
 * <p>26.2 port of the 26.3 class: blaze3d packages, a pipeline precompiled from this jar's GLSL 330 shaders, textures bound
 * with {@code bindTexture}, and the screen size in the cape's own uniform block (26.2's Globals layout differs).
 *
 * <p>Only the local player, in third person, and not while the Dragon Wings, an elytra, invisibility, swimming,
 * gliding, sleeping or spectating own the back. Render thread only.
 */
public final class GlassCape {
    private GlassCape() {
    }

    /** Segments down the cape (rows = segments + 1); the shaders and the uniform block share these sizes. */
    static final int SEGS = 16;
    private static final int ROWS = SEGS + 1;
    /** The vanilla cape: 10 x 16 px on the player model (0.9375 blocks per 16 px). */
    private static final double WIDTH = 10.0D / 16.0D * 0.9375D;
    private static final double LENGTH = 16.0D / 16.0D * 0.9375D;
    private static final double STEP = 1.0D / 120.0D;
    /** The player's own gravity (0.08 blocks / tick²), so a fall doesn't leave the cape floating behind. */
    private static final double GRAVITY = 32.0D;      // blocks / s²
    /**
     * Velocity kept per step = linear air drag of 3 / s. The cloth's terminal speed is then about 11 blocks / s, so it
     * trails about 22° behind a walk, 28° behind a sprint, 45° behind creative flight, and streams up in a fast fall.
     */
    private static final double DAMP = 0.975D;
    private static final double OUT_LEAN = 0.012D;    // how far each row leans out from the back plane
    /**
     * Sideways room: almost none. The cape is one chain with a fixed width, so a sideways swing would shear the strip;
     * like the vanilla cape it bends in the body's back plane and turns with the body.
     */
    private static final double SIDE = 0.05D;
    /** The highest a point may lift: about 80° from hanging straight, so a fall or a dash never throws it over the head. */
    private static final double LIFT_COS = 0.17D;
    /**
     * Bending stiffness: each step pulls every inner point this far toward the middle of its neighbours. Without it the
     * chain crumpled into a zigzag that the constraints kept re-exciting, and the glass, which follows the surface
     * normal, showed it as waves running down the cape in every walk, fall and jump, still rolling long after landing.
     */
    private static final double BEND = 0.6D;
    /** At most this many steps in one frame (a long hitch drops the rest rather than catching up). */
    private static final int MAX_STEPS = 12;
    /** Substeps keep the shoulders' move per substep under this fraction of a segment, up to MAX_SUB per step. */
    private static final double SUB_FRAC = 0.3D;
    private static final double MAX_SUB = 32.0D;
    /** ViewProj + ViewRot + Params + Tint + Screen + positions (2 per row) + normals (1 per row), std140. */
    private static final int UBO_BYTES = 64 + 64 + 16 + 16 + 16 + ROWS * 2 * 16 + ROWS * 16;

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
    /** The last frame's anchor and body yaw: each step's anchor is taken at the step's own time between frames. */
    private static double lax, lay, laz, lyaw;
    /** Time since the current state's step. */
    private static double acc;
    /** The last substep's length: Verlet carries velocity as a displacement, rescaled when the substep changes. */
    private static double hPrev = STEP;
    private static boolean lastCrouch;
    private static Object lastLevel;

    // ---- this frame's camera (LevelRenderer.render HEAD) ----
    private static final Matrix4f VIEW_PROJ = new Matrix4f(), VIEW = new Matrix4f();
    private static double camX, camY, camZ;
    private static boolean haveCamera;

    // ---- GPU ----
    private static boolean failed;
    private static BindGroupLayout layout;
    private static RenderPipeline pipeline;
    private static GpuFormat pipelineFormat;
    private static GpuBuffer ubo;
    private static final ByteBuffer UBO_DATA = ByteBuffer.allocateDirect(UBO_BYTES).order(ByteOrder.nativeOrder());
    private static GpuTexture scene;
    private static GpuTextureView sceneView;
    private static int sw, sh;

    /** {@code LevelRenderer.render} HEAD: keep this frame's camera. */
    public static void camera(CameraRenderState cam) {
        if (!GlassCapeModule.active() || cam == null || cam.projectionMatrix == null || cam.viewRotationMatrix == null) {
            haveCamera = false;
            return;
        }
        VIEW.set(cam.viewRotationMatrix);
        VIEW_PROJ.set(cam.projectionMatrix).mul(cam.viewRotationMatrix);
        camX = cam.pos.x;
        camY = cam.pos.y;
        camZ = cam.pos.z;
        haveCamera = true;
    }

    /** {@code LevelRenderer.render} TAIL: step the cloth and draw it over the finished world. */
    public static void render() {
        if (failed || !GlassCapeModule.active() || !haveCamera) return;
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
        try { if (sceneView != null) sceneView.close(); } catch (Throwable ignored) { }
        try { if (scene != null) scene.close(); } catch (Throwable ignored) { }
        sceneView = null;
        scene = null;
        sw = 0;
        sh = 0;
        hanging = false;
    }

    /** The vanilla cape layer stands down on the local player while the glass cape owns the back. */
    public static boolean replacesCapeOn(AvatarRenderState state) {
        if (!GlassCapeModule.active() || state == null) return false;
        LocalPlayer p = Minecraft.getInstance().player;
        return p != null && state.id == p.getId() && !wingsOn();
    }

    private static boolean wingsOn() {
        Module wings = ModuleManager.byName("DragonWings");
        return wings != null && wings.enabled;
    }

    private static boolean shows(Minecraft mc, LocalPlayer p) {
        if (mc.options.getCameraType().isFirstPerson() || mc.getCameraEntity() != p) return false;
        if (p.isInvisible() || p.isSleeping() || p.isVisuallySwimming() || p.isFallFlying() || p.isSpectator()) return false;
        if (p.getItemBySlot(EquipmentSlot.CHEST).has(DataComponents.GLIDER)) return false;
        return !wingsOn();
    }

    private static void run() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) return;
        // the frame's game time, from the same millisecond clock as the partial tick the positions are drawn with: a
        // separate clock read at the end of the frame disagreed with the positions across every hitch, and the cloth
        // saw the shoulders stall and then lunge
        double dtRaw = Math.max(0.0D, mc.getDeltaTracker().getGameTimeDeltaTicks() * 0.05D);
        double dt = Math.min(dtRaw, 0.1D);
        if (mc.level != lastLevel) {
            lastLevel = mc.level;
            hanging = false;
        }
        if (!shows(mc, p)) {
            hanging = false;   // hang fresh when it shows again
            return;
        }
        float pt = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);

        // ---- the body frame this frame ----
        Vec3 feet = p.getPosition(pt);
        double yaw = Mth.rotLerp(pt, p.yBodyRotO, p.yBodyRot);
        double yr = Math.toRadians(yaw);
        double fx = -Math.sin(yr), fz = Math.cos(yr);   // forward
        double rx = -fz, rz = fx;                       // right
        double s = p.getScale();
        boolean crouch = p.isCrouching();
        double shoulder = (crouch ? 1.12D : 1.40D) * s;
        double back = (crouch ? 0.30D : 0.15D) * s;
        double nax = feet.x - fx * back, nay = feet.y + shoulder, naz = feet.z - fz * back;
        double seg = LENGTH * GlassCapeModule.lengthScale() * s / SEGS;

        // ---- cloth ----
        // Fixed 120 Hz steps. Each step takes the shoulders where they were at that step's own moment (between the
        // last frame and this one), so the cloth never sees the anchor speed up or stall with the frame rate; frames
        // between steps draw the last two states blended (one step behind), so the shape never stutters.
        double jx = nax - lax, jy = nay - lay, jz = naz - laz;
        if (!hanging || jx * jx + jy * jy + jz * jz > 16.0D) {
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
                // (yanked in one frame, the chain folded up for half a second)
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
                double a = dt > 0.0D ? Mth.clamp(1.0D - (acc - k * STEP) / dt, 0.0D, 1.0D) : 1.0D;
                double ky = Math.toRadians(lyaw + a * Mth.wrapDegrees(yaw - lyaw));
                double kfx = -Math.sin(ky), kfz = Math.cos(ky);
                System.arraycopy(X, 0, QX, 0, ROWS);
                System.arraycopy(Y, 0, QY, 0, ROWS);
                System.arraycopy(Z, 0, QZ, 0, ROWS);
                qax = cax;
                qay = cay;
                qaz = caz;
                double tx = lax + (nax - lax) * a, ty = lay + (nay - lay) * a, tz = laz + (naz - laz) * a;
                // split the step so the shoulders move at most SUB_FRAC of a segment per substep: a fall moves them
                // two to ten segments per step, and the chain could not follow in one go (its top rows folded over)
                double mx = tx - cax, my = ty - cay, mz = tz - caz;
                int m = (int) Mth.clamp(Math.ceil(Math.sqrt(mx * mx + my * my + mz * mz) / (SUB_FRAC * seg)), 1.0D, MAX_SUB);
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
        double al = Mth.clamp(acc / STEP, 0.0D, 1.0D);
        for (int i = 0; i < ROWS; i++) {
            DX[i] = nax + (QX[i] - qax) * (1.0D - al) + (X[i] - cax) * al;
            DY[i] = nay + (QY[i] - qay) * (1.0D - al) + (Y[i] - cay) * al;
            DZ[i] = naz + (QZ[i] - qaz) * (1.0D - al) + (Z[i] - caz) * al;
        }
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

    // ---- glass ----

    private static void draw(Minecraft mc, double rx, double rz, double halfWidth) {
        RenderTarget rt = mc.gameRenderer.mainRenderTarget();
        if (rt == null || rt.width <= 0 || rt.height <= 0 || rt.getColorTexture() == null || rt.getDepthTextureView() == null) return;
        GpuDevice dev = RenderSystem.getDevice();
        GpuFormat format = rt.getColorTexture().getFormat();
        if (pipeline == null || pipelineFormat != format) {
            pipeline = compile(format);
            pipelineFormat = format;
        }
        if (ubo == null) {
            ubo = dev.createBuffer(() -> "s1mp1e glass cape", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, UBO_BYTES);
        }
        if (scene == null || sw != rt.width || sh != rt.height || scene.getFormat() != format) {
            try { if (sceneView != null) sceneView.close(); } catch (Throwable ignored) { }
            try { if (scene != null) scene.close(); } catch (Throwable ignored) { }
            scene = dev.createTexture(() -> "s1mp1e glass cape scene", GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    format, rt.width, rt.height, 1, 1);
            sceneView = dev.createTextureView(scene);
            sw = rt.width;
            sh = rt.height;
        }

        UBO_DATA.clear();
        putMatrix(VIEW_PROJ);
        putMatrix(VIEW);
        float lengthPx = 16.0F * GlassCapeModule.lengthScale();
        UBO_DATA.putFloat(10.0F).putFloat(lengthPx).putFloat(GlassCapeModule.refractionStrength()).putFloat(0.0F);
        int tint = GlassCapeModule.tintColour();
        UBO_DATA.putFloat(((tint >> 16) & 0xFF) / 255.0F).putFloat(((tint >> 8) & 0xFF) / 255.0F)
                .putFloat((tint & 0xFF) / 255.0F).putFloat(((tint >>> 24) & 0xFF) / 255.0F);
        // the screen size in our own block: 26.2's Globals block is laid out differently from 26.3's
        UBO_DATA.putFloat(rt.width).putFloat(rt.height).putFloat(0.0F).putFloat(0.0F);
        for (int i = 0; i < ROWS; i++) {
            float cx = (float) (DX[i] - camX), cy = (float) (DY[i] - camY), cz = (float) (DZ[i] - camZ);
            float hx = (float) (rx * halfWidth), hz = (float) (rz * halfWidth);
            UBO_DATA.putFloat(cx - hx).putFloat(cy).putFloat(cz - hz).putFloat(0.0F);   // u = 0
            UBO_DATA.putFloat(cx + hx).putFloat(cy).putFloat(cz + hz).putFloat(0.0F);   // u = 1
        }
        for (int i = 0; i < ROWS; i++) {
            // two segments around each row, at the ends too (one short end segment wobbles the end normals)
            int a = Math.max(0, Math.min(i - 1, ROWS - 3)), b = Math.min(ROWS - 1, Math.max(i + 1, 2));
            double tx = DX[b] - DX[a], ty = DY[b] - DY[a], tz = DZ[b] - DZ[a];
            // outward normal: tangent x right (points away from the back)
            double nx = ty * rz, ny = tz * rx - tx * rz, nz = -ty * rx;
            double nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (nl < 1.0E-9D) {
                nx = -rz;
                ny = 0.0D;
                nz = rx;
                nl = 1.0D;
            }
            UBO_DATA.putFloat((float) (nx / nl)).putFloat((float) (ny / nl)).putFloat((float) (nz / nl)).putFloat(0.0F);
        }
        UBO_DATA.flip();

        CommandEncoder enc = dev.createCommandEncoder();
        enc.writeToBuffer(ubo.slice(), UBO_DATA);
        // the finished world, the player's own body included: what the glass bends
        enc.copyTextureToTexture(rt.getColorTexture(), scene, 0, 0, 0, 0, 0, rt.width, rt.height);
        GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        try (RenderPass pass = enc.createRenderPass(() -> "s1mp1e glass cape", rt.getColorTextureView(), Optional.empty(),
                rt.getDepthTextureView(), OptionalDouble.empty())) {
            pass.setPipeline(pipeline);
            pass.setUniform("GlassCape", ubo);
            pass.bindTexture("InSampler", sceneView, linear);
            pass.draw(SEGS * 6, 1, 0, 0);
        }
    }

    private static void putMatrix(Matrix4f m) {
        for (int c = 0; c < 4; c++) {
            for (int r = 0; r < 4; r++) UBO_DATA.putFloat(m.get(c, r));   // std140 mat4: four columns
        }
    }

    /** 26.2: our shaders are read from this jar; anything else from the shader manager. */
    private static final ShaderSource SRC = (id, type) -> {
        if ("liquidglass".equals(id.getNamespace())) {
            return readResource("/assets/liquidglass/shaders/" + id.getPath() + (type == ShaderType.VERTEX ? ".vsh" : ".fsh"));
        }
        return Minecraft.getInstance().getShaderManager().getShader(id, type);
    };

    private static String readResource(String path) {
        try (InputStream in = GlassCape.class.getResourceAsStream(path)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 26.2: the pass takes the pipeline itself; it is precompiled once through {@link #SRC}. */
    private static RenderPipeline compile(GpuFormat format) {
        if (layout == null) layout = BindGroupLayout.builder().withUniform("GlassCape", UniformType.UNIFORM_BUFFER).build();
        RenderPipeline p = RenderPipeline.builder()
                // the format is part of the location: the pipeline cache is keyed by it
                .withLocation(Identifier.fromNamespaceAndPath("liquidglass",
                        "pipeline/glass_cape_" + format.name().toLowerCase(Locale.ROOT)))
                .withBindGroupLayout(BindGroupLayouts.IN_SAMPLER)
                .withBindGroupLayout(layout)
                .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass_cape"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass_cape"))
                // blended only at the silhouette: the shader fades the outer screen pixel for anti-aliased edges
                .withColorTargetState(new ColorTargetState(Optional.of(BlendFunction.TRANSLUCENT), format, ColorTargetState.WRITE_ALL))
                // 26.x renders with reversed Z: nearer is greater
                .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
                .withCull(false)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .build();
        CompiledRenderPipeline c = RenderSystem.getDevice().precompilePipeline(p, SRC);
        if (c == null || !c.isValid()) throw new IllegalStateException("glass cape pipeline did not compile");
        return p;
    }
}
